package com.uta.wave.data.spotify

import android.content.Context
import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.player.AppLogger
import com.uta.wave.player.queue.WaveQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Manages authenticated Spotify Web Player sessions via user `sp_dc` cookie (no developer API key),
 * GraphQL queries (playlists, liked songs, tracks), and concurrent match resolution to playable
 * streams via [SpotifyQueuePlanner] + [SpotifyMatchScorer].
 */
class SpotifySessionManager private constructor(context: Context) {

    companion object {
        private const val PREFS_NAME = "uta_wave_spotify_session"
        private const val KEY_SP_DC = "sp_dc"
        private const val KEY_SP_KEY = "sp_key"
        private const val KEY_ACCESS = "access_token"
        private const val KEY_EXPIRES = "expires_at_ms"
        private const val KEY_NAME = "account_name"
        private const val KEY_AVATAR = "account_avatar"
        private const val TOKEN_GRACE_MS = 60_000L
        private const val CANVAS_CACHE_TTL_MS = 12L * 60L * 60L * 1000L
        private const val CANVAS_MISS_TTL_MS = 10L * 60L * 1000L

        const val LOGIN_URL =
            "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
        private const val GQL_URL = "https://api-partner.spotify.com/pathfinder/v2/query"
        private const val TOKEN_URL = "https://open.spotify.com/api/token"
        private const val SERVER_TIME_URL = "https://open.spotify.com/api/server-time"
        private const val NUANCE_GIST_URL =
            "https://api.github.com/gists/22ed9c6ba463899e933427f7de1f0eef"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        @Volatile
        private var INSTANCE: SpotifySessionManager? = null

        fun getInstance(context: Context): SpotifySessionManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: SpotifySessionManager(context.applicationContext).also { INSTANCE = it }
            }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
    private val innerTubeClient = InnerTubeClient()
    private val resolutionSemaphore = Semaphore(6)
    private val canvasCache = ConcurrentHashMap<String, Pair<String?, Long>>()

    @Volatile
    private var cachedNuance: Pair<String, Int> =
        SpotifyTotpHelper.DEFAULT_NUANCE_SECRET to SpotifyTotpHelper.DEFAULT_NUANCE_VERSION
    @Volatile
    private var serverTimeOffsetSec: Long? = null

    private val _session = MutableStateFlow<SpotifyAccountSession?>(loadSession())
    val session: StateFlow<SpotifyAccountSession?> = _session.asStateFlow()

    private fun loadSession(): SpotifyAccountSession? {
        val spDc = prefs.getString(KEY_SP_DC, null)?.takeIf { it.isNotBlank() } ?: return null
        return SpotifyAccountSession(
            spDc = spDc,
            spKey = prefs.getString(KEY_SP_KEY, "") ?: "",
            accessToken = prefs.getString(KEY_ACCESS, null),
            expiresAtMs = prefs.getLong(KEY_EXPIRES, 0L),
            displayName = prefs.getString(KEY_NAME, null),
            avatarUrl = prefs.getString(KEY_AVATAR, null)
        )
    }

    fun clearSession() {
        prefs.edit().clear().apply()
        _session.value = null
    }

    suspend fun loginWithSpDc(spDc: String, spKey: String = ""): Result<SpotifyAccountSession> =
        withContext(Dispatchers.IO) {
            val cleanDc = spDc.trim()
            if (cleanDc.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("sp_dc cookie is empty"))
            }
            try {
                val token = fetchAccessToken(cleanDc, spKey.trim(), forceRefreshNuance = false)
                val baseSession = SpotifyAccountSession(
                    spDc = cleanDc,
                    spKey = spKey.trim(),
                    accessToken = token.accessToken,
                    expiresAtMs = token.expiresAtMs
                )
                saveSessionInternal(baseSession)
                val (name, avatar) = fetchProfileAttributes(token.accessToken)
                val full = baseSession.copy(displayName = name, avatarUrl = avatar)
                saveSessionInternal(full)
                Result.success(full)
            } catch (e: Exception) {
                AppLogger.w("Spotify sp_dc login failed: ${e.message}")
                Result.failure(e)
            }
        }

    private fun saveSessionInternal(s: SpotifyAccountSession) {
        prefs.edit()
            .putString(KEY_SP_DC, s.spDc)
            .putString(KEY_SP_KEY, s.spKey)
            .putString(KEY_ACCESS, s.accessToken)
            .putLong(KEY_EXPIRES, s.expiresAtMs)
            .putString(KEY_NAME, s.displayName)
            .putString(KEY_AVATAR, s.avatarUrl)
            .apply()
        _session.value = s
    }

    suspend fun getValidAccessToken(): String? = withContext(Dispatchers.IO) {
        val current = loadSession() ?: return@withContext null
        val cached = current.accessToken
        if (!cached.isNullOrBlank() && current.expiresAtMs > System.currentTimeMillis() + TOKEN_GRACE_MS) {
            return@withContext cached
        }
        return@withContext try {
            val refreshed = fetchAccessToken(current.spDc, current.spKey, forceRefreshNuance = false)
            saveSessionInternal(current.copy(accessToken = refreshed.accessToken, expiresAtMs = refreshed.expiresAtMs))
            refreshed.accessToken
        } catch (e: Exception) {
            AppLogger.w("Failed refreshing Spotify sp_dc token: ${e.message}")
            null
        }
    }

    suspend fun getMyPlaylists(): Result<List<SpotifyPlaylistSummary>> = withContext(Dispatchers.IO) {
        val token = getValidAccessToken()
            ?: return@withContext Result.failure(IllegalStateException("Spotify not connected"))
        runCatching {
            val vars = JSONObject().apply {
                put("filters", JSONArray().put("Playlists"))
                put("order", JSONObject.NULL)
                put("textFilter", "")
                put("features", JSONArray().apply {
                    put("LIKED_SONGS")
                    put("YOUR_EPISODES_V2")
                    put("PRERELEASES")
                    put("EVENTS")
                })
                put("limit", 50)
                put("offset", 0)
                put("flatten", true)
                put("expandedFolders", JSONArray())
                put("folderUri", JSONObject.NULL)
                put("includeFoldersWhenFlattening", false)
            }
            val resp = graphqlPost(token, "libraryV3", vars)
            SpotifyTotpHelper.parseLibraryPlaylists(resp)
        }
    }

    suspend fun getCanvasForSong(title: String, artist: String): String? = withContext(Dispatchers.IO) {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        if (cleanTitle.isBlank() || loadSession() == null) return@withContext null

        val cacheKey = "${cleanTitle.lowercase()}|${cleanArtist.lowercase()}"
        val now = System.currentTimeMillis()
        canvasCache[cacheKey]?.let { (url, expiresAt) ->
            if (expiresAt > now) return@withContext url
            canvasCache.remove(cacheKey)
        }

        val token = getValidAccessToken() ?: return@withContext null
        val query = listOf(cleanTitle, cleanArtist).filter { it.isNotBlank() }.joinToString(" ")
        val resolvedUrl = runCatching {
            val searchVars = JSONObject().apply {
                put("searchTerm", query)
                put("offset", 0)
                put("limit", 5)
                put("numberOfTopResults", 5)
                put("includeAudiobooks", false)
                put("includeArtistHasConcertsField", false)
                put("includePreReleases", false)
                put("includeLocalConcertsField", false)
                put("includeAuthors", false)
            }
            val searchResp = graphqlPost(token, "searchDesktop", searchVars)
            val candidates = SpotifyTotpHelper.parseSearchTracks(searchResp)
            val best = candidates
                .map { it to SpotifyMatchScorer.scoreTitleArtist(cleanTitle, cleanArtist, it) }
                .maxByOrNull { it.second }
                ?.takeIf { (_, score) -> score >= if (cleanArtist.isBlank()) 0.65 else 0.50 }
                ?.first
                ?: return@runCatching null

            val canvasVars = JSONObject().apply {
                put("trackUri", "spotify:track:${best.id}")
            }
            val canvasResp = graphqlPost(token, "canvas", canvasVars)
            SpotifyTotpHelper.parseCanvasUrl(canvasResp)
        }.getOrNull()

        val ttl = if (!resolvedUrl.isNullOrBlank()) CANVAS_CACHE_TTL_MS else CANVAS_MISS_TTL_MS
        canvasCache[cacheKey] = resolvedUrl to (now + ttl)
        resolvedUrl
    }

    suspend fun getPlaylistTracks(
        playlistId: String,
        maxTracks: Int = 200
    ): Result<List<SpotifyTrackEntry>> = withContext(Dispatchers.IO) {
        val token = getValidAccessToken()
            ?: return@withContext Result.failure(IllegalStateException("Spotify not connected"))
        runCatching {
            val collected = mutableListOf<SpotifyTrackEntry>()
            var offset = 0
            while (collected.size < maxTracks) {
                val vars = JSONObject().apply {
                    put("uri", "spotify:playlist:$playlistId")
                    put("offset", offset)
                    put("limit", 100)
                    put("enableWatchFeedEntrypoint", false)
                }
                val resp = graphqlPost(token, "fetchPlaylist", vars)
                val (page, total) = SpotifyTotpHelper.parsePlaylistTracks(resp)
                if (page.isEmpty()) break
                collected.addAll(page)
                offset += page.size
                if (offset >= total) break
            }
            collected.take(maxTracks)
        }
    }

    suspend fun getLikedTracks(maxTracks: Int = 200): Result<List<SpotifyTrackEntry>> =
        withContext(Dispatchers.IO) {
            val token = getValidAccessToken()
                ?: return@withContext Result.failure(IllegalStateException("Spotify not connected"))
            runCatching {
                val collected = mutableListOf<SpotifyTrackEntry>()
                var offset = 0
                while (collected.size < maxTracks) {
                    val vars = JSONObject().apply {
                        put("offset", offset)
                        put("limit", 50)
                    }
                    val resp = graphqlPost(token, "fetchLibraryTracks", vars)
                    val (page, total) = SpotifyTotpHelper.parseLikedTracks(resp)
                    if (page.isEmpty()) break
                    collected.addAll(page)
                    offset += page.size
                    if (offset >= total) break
                }
                collected.take(maxTracks)
            }
        }

    suspend fun resolveTrackToPlayable(
        entry: SpotifyTrackEntry,
        onErrorAllowFallback: Boolean = true
    ): TrackItem? = resolutionSemaphore.withPermit {
        val firstArtist = entry.artists.firstOrNull().orEmpty()
        val queries = listOfNotNull(
            "$firstArtist ${entry.title}".trim().takeIf { it.isNotBlank() },
            entry.title.trim().takeIf { it.isNotBlank() }
        ).distinct()

        var bestItem: TrackItem? = null
        var bestScore = 0.0
        for (q in queries) {
            val candidates = runCatching { innerTubeClient.search(q) }.getOrDefault(emptyList())
            for (cand in candidates) {
                val score = SpotifyMatchScorer.matchScore(entry, cand)
                if (score > bestScore) {
                    bestScore = score
                    bestItem = cand
                }
                if (bestScore >= 0.85) return@withPermit bestItem
            }
            if (bestScore >= 0.55) return@withPermit bestItem
        }
        if (bestScore >= 0.35) return@withPermit bestItem
        return@withPermit if (onErrorAllowFallback) {
            runCatching {
                innerTubeClient.search("${entry.title} $firstArtist".trim()).firstOrNull()
            }.getOrNull()
        } else null
    }

    suspend fun resolveBatch(entries: List<SpotifyTrackEntry>): List<TrackItem> = coroutineScope {
        entries.map { entry ->
            async { resolveTrackToPlayable(entry) }
        }.awaitAll().filterNotNull()
    }

    fun buildWaveQueue(title: String, entries: List<SpotifyTrackEntry>, startIndex: Int): WaveQueue =
        object : WaveQueue {
            override val title: String = title
            private val slice = SpotifyQueuePlanner.sliceInitialWindow(entries, startIndex)
            private var cursor = 0

            override suspend fun getInitialTracks(): List<TrackItem> =
                resolveBatch(slice.initialWindow)

            override fun hasNextPage(): Boolean = cursor < slice.remainingTracks.size

            override suspend fun nextPage(): List<TrackItem> {
                if (!hasNextPage()) return emptyList()
                val nextChunk = slice.remainingTracks
                    .drop(cursor)
                    .take(SpotifyQueuePlanner.PAGE_SIZE)
                cursor += nextChunk.size
                return resolveBatch(nextChunk)
            }
        }

    private fun fetchProfileAttributes(accessToken: String): Pair<String?, String?> {
        return try {
            val resp = graphqlPost(accessToken, "profileAttributes", JSONObject())
            SpotifyTotpHelper.parseProfileAttributes(resp)
        } catch (_: Exception) {
            null to null
        }
    }

    private fun fetchAccessToken(
        spDc: String,
        spKey: String,
        forceRefreshNuance: Boolean
    ): SpotifyInternalToken {
        val nuance = if (forceRefreshNuance) refreshNuance() else cachedNuance
        val serverTimeSec = fetchServerTime()
        val totp = SpotifyTotpHelper.generateTotp(nuance.first, serverTimeSec)
        val url = "$TOKEN_URL?reason=transport&productType=web-player&totp=$totp&totpServer=$totp&totpVer=${nuance.second}"
        val cookieHeader = buildString {
            append("sp_dc=$spDc")
            if (spKey.isNotBlank()) append("; sp_key=$spKey")
        }
        val req = Request.Builder()
            .url(url)
            .addHeader("Cookie", cookieHeader)
            .addHeader("User-Agent", USER_AGENT)
            .addHeader("Accept", "application/json")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw Exception("Token HTTP ${resp.code}")
            val token = SpotifyTotpHelper.parseTokenResponse(JSONObject(resp.body?.string().orEmpty()))
                ?: throw Exception("Empty Spotify token payload")
            if (token.isAnonymous) {
                if (!forceRefreshNuance) {
                    return fetchAccessToken(spDc, spKey, forceRefreshNuance = true)
                }
                throw Exception("Received anonymous token — sp_dc is invalid or expired")
            }
            return token
        }
    }

    private fun refreshNuance(): Pair<String, Int> {
        return try {
            val req = Request.Builder().url(NUANCE_GIST_URL).addHeader("User-Agent", USER_AGENT).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    SpotifyTotpHelper.parseNuanceGist(JSONObject(resp.body?.string().orEmpty()))?.let {
                        cachedNuance = it
                    }
                }
            }
            cachedNuance
        } catch (_: Exception) {
            cachedNuance
        }
    }

    private fun fetchServerTime(): Long {
        val now = System.currentTimeMillis() / 1000L
        serverTimeOffsetSec?.let { return now + it }
        val serverTime = try {
            val req = Request.Builder().url(SERVER_TIME_URL).addHeader("User-Agent", USER_AGENT).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    SpotifyTotpHelper.parseServerTime(JSONObject(resp.body?.string().orEmpty()), now)
                } else now
            }
        } catch (_: Exception) {
            now
        }
        serverTimeOffsetSec = serverTime - now
        return serverTime
    }

    private fun graphqlPost(
        accessToken: String,
        operationName: String,
        variables: JSONObject
    ): JSONObject {
        val hash = SpotifyHashProvider.getHash(operationName)
        val payload = JSONObject().apply {
            put("variables", variables)
            put("operationName", operationName)
            put("extensions", JSONObject().put("persistedQuery", JSONObject().put("version", 1).put("sha256Hash", hash)))
        }.toString().toRequestBody("application/json".toMediaType())

        val req = Request.Builder()
            .url(GQL_URL)
            .addHeader("Authorization", "Bearer $accessToken")
            .addHeader("User-Agent", USER_AGENT)
            .addHeader("app-platform", "WebPlayer")
            .addHeader("Origin", "https://open.spotify.com")
            .addHeader("Referer", "https://open.spotify.com/")
            .post(payload)
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw Exception("Spotify GQL $operationName HTTP ${resp.code}")
            return JSONObject(raw)
        }
    }
}
