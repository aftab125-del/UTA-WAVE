package com.uta.wave.desktop.data

import com.uta.wave.core.metadata.MetadataCleaner
import com.uta.wave.core.model.TrackItem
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
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.floor

data class DesktopSpotifySession(
    val spDc: String,
    val spKey: String = "",
    val accessToken: String? = null,
    val expiresAtMs: Long = 0L,
    val displayName: String? = null,
    val avatarUrl: String? = null
)

data class DesktopSpotifyPlaylistSummary(
    val id: String,
    val name: String,
    val ownerName: String? = null,
    val trackCount: Int = 0,
    val imageUrl: String? = null
)

data class DesktopSpotifyTrack(
    val title: String,
    val artists: List<String>,
    val album: String? = null,
    val durationMs: Int = 0,
    val imageUrl: String? = null
)

/**
 * Pure TOTP, Spotify GraphQL parser, public embed playlist parser, and URL extractor.
 */
object DesktopSpotifyParser {
    private val HASHES = ConcurrentHashMap(
        mapOf(
            "profileAttributes" to "53bcb064f6cd18c23f752bc324a791194d20df612d8e1239c735144ab0399ced",
            "libraryV3" to "973e511ca44261fda7eebac8b653155e7caee3675abb4fb110cc1b8c78b091c3",
            "fetchPlaylist" to "346811f856fb0b7e4f6c59f8ebea78dd081c6e2fb01b77c954b26259d5fc6763",
            "fetchLibraryTracks" to "087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240"
        )
    )
    const val DEFAULT_NUANCE_SECRET =
        "GM3TMMJTGYZTQNZVGM4DINJZHA4TGOBYGMZTCMRTGEYDSMJRHE4TEOBUG4YTCMRUGQ4DQOJUGQYTAMRRGA2TCMJSHE3TCMBY"
    const val DEFAULT_NUANCE_VERSION = 61

    private val NEXT_DATA_REGEX = Regex("""<script id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
    private val PLAYLIST_URL_REGEX = Regex("""playlist[:/]([A-Za-z0-9]+)""")

    fun getHash(op: String): String = HASHES[op] ?: error("Unknown Spotify op: $op")

    fun extractPlaylistId(rawUrlOrId: String): String? {
        val trimmed = rawUrlOrId.trim()
        if (trimmed.isBlank()) return null
        PLAYLIST_URL_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        return if (trimmed.all { it.isLetterOrDigit() } && trimmed.length >= 10) trimmed else null
    }

    fun base32Decode(input: String): ByteArray {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val cleaned = input.uppercase(Locale.ROOT).replace("=", "")
        val out = mutableListOf<Byte>()
        var buffer = 0
        var bitsLeft = 0
        for (c in cleaned) {
            val v = alphabet.indexOf(c)
            if (v < 0) continue
            buffer = (buffer shl 5) or v
            bitsLeft += 5
            if (bitsLeft >= 8) {
                bitsLeft -= 8
                out.add(((buffer shr bitsLeft) and 0xFF).toByte())
            }
        }
        return out.toByteArray()
    }

    fun generateTotp(secretBase32: String, serverTimeSec: Long): String {
        val key = base32Decode(secretBase32)
        val timeStep = floor(serverTimeSec.toDouble() / 30.0).toLong()
        val timeBytes = ByteArray(8)
        var v = timeStep
        for (i in 7 downTo 0) {
            timeBytes[i] = (v and 0xFF).toByte()
            v = v ushr 8
        }
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key, "HmacSHA1"))
        val hash = mac.doFinal(timeBytes)
        val offset = hash[hash.lastIndex].toInt() and 0x0F
        val code = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)
        return (code % 1_000_000).toString().padStart(6, '0')
    }

    fun parseLibraryPlaylists(json: JSONObject): List<DesktopSpotifyPlaylistSummary> {
        val items = json.optJSONObject("data")?.optJSONObject("me")
            ?.optJSONObject("libraryV3")?.optJSONArray("items") ?: return emptyList()
        return buildList {
            for (i in 0 until items.length()) {
                val wrapper = items.optJSONObject(i)?.optJSONObject("item") ?: continue
                if (wrapper.optString("__typename") != "PlaylistResponseWrapper") continue
                val data = wrapper.optJSONObject("data") ?: continue
                if (data.optString("__typename") != "Playlist") continue
                val uri = wrapper.optString("_uri", "").ifBlank { wrapper.optString("uri", "") }
                val id = uri.substringAfterLast(":").trim()
                if (id.isBlank()) continue
                val ownerName = data.optJSONObject("ownerV2")?.optJSONObject("data")?.optString("name")?.takeIf { it.isNotBlank() }
                val imageUrl = data.optJSONObject("images")?.optJSONArray("items")?.optJSONObject(0)
                    ?.optJSONArray("sources")?.optJSONObject(0)?.optString("url")?.takeIf { it.isNotBlank() }
                val count = data.optJSONObject("content")?.optInt("totalCount", -1)?.takeIf { it >= 0 }
                    ?: data.optJSONObject("tracks")?.optInt("totalCount", 0) ?: 0
                add(DesktopSpotifyPlaylistSummary(id, data.optString("name", "Spotify Playlist"), ownerName, count, imageUrl))
            }
        }
    }

    fun parsePlaylistTracksJson(json: JSONObject): Pair<List<DesktopSpotifyTrack>, Int> {
        val content = json.optJSONObject("data")?.optJSONObject("playlistV2")?.optJSONObject("content")
            ?: return emptyList<DesktopSpotifyTrack>() to 0
        val total = content.optInt("totalCount", 0)
        val items = content.optJSONArray("items") ?: return emptyList<DesktopSpotifyTrack>() to total
        val out = mutableListOf<DesktopSpotifyTrack>()
        for (i in 0 until items.length()) {
            val data = items.optJSONObject(i)?.optJSONObject("itemV2")?.optJSONObject("data") ?: continue
            if (data.optString("__typename") != "Track") continue
            val name = data.optString("name", "").trim()
            if (name.isBlank()) continue
            val artistArr = data.optJSONObject("artists")?.optJSONArray("items")
            val artists = buildList {
                if (artistArr != null) {
                    for (a in 0 until artistArr.length()) {
                        artistArr.optJSONObject(a)?.optJSONObject("profile")?.optString("name")?.takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                }
            }
            val albumData = data.optJSONObject("albumOfTrack")
            val albumName = albumData?.optString("name")?.takeIf { it.isNotBlank() }
            val imageUrl = albumData?.optJSONObject("coverArt")?.optJSONArray("sources")?.optJSONObject(0)?.optString("url")
            val durMs = data.optJSONObject("trackDuration")?.optInt("totalMilliseconds", 0) ?: 0
            out += DesktopSpotifyTrack(name, artists, albumName, durMs, imageUrl)
        }
        return out to total
    }

    fun parseEmbedPlaylistHtml(html: String): Pair<String, List<DesktopSpotifyTrack>>? {
        val nextJsonStr = NEXT_DATA_REGEX.find(html)?.groupValues?.getOrNull(1) ?: return null
        return runCatching {
            val entity = JSONObject(nextJsonStr).optJSONObject("props")?.optJSONObject("pageProps")
                ?.optJSONObject("state")?.optJSONObject("data")?.optJSONObject("entity") ?: return@runCatching null
            val playlistName = entity.optString("name", "").ifBlank { entity.optString("title", "Spotify Import") }
            val listArr = entity.optJSONArray("trackList") ?: JSONArray()
            val tracks = buildList {
                for (i in 0 until listArr.length()) {
                    val row = listArr.optJSONObject(i) ?: continue
                    val title = row.optString("title", "").trim()
                    if (title.isBlank()) continue
                    val subtitle = row.optString("subtitle", "").split(",").map { it.trim() }.filter { it.isNotBlank() }
                    val dur = row.optInt("duration", 0)
                    add(DesktopSpotifyTrack(title = title, artists = subtitle, durationMs = dur))
                }
            }
            if (tracks.isEmpty()) null else playlistName to tracks
        }.getOrNull()
    }
}

/**
 * Desktop Spotify session & public/authenticated playlist importer that resolves Spotify playlists
 * concurrently onto playable YouTube Music tracks and saves them directly into [DesktopDatabase].
 */
class DesktopSpotifyManager private constructor() {
    companion object {
        private const val GQL_URL = "https://api-partner.spotify.com/pathfinder/v2/query"
        private const val TOKEN_URL = "https://open.spotify.com/api/token"
        private const val SERVER_TIME_URL = "https://open.spotify.com/api/server-time"
        private const val NUANCE_GIST_URL = "https://api.github.com/gists/22ed9c6ba463899e933427f7de1f0eef"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        @Volatile
        private var INSTANCE: DesktopSpotifyManager? = null

        fun getInstance(): DesktopSpotifyManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: DesktopSpotifyManager().also { INSTANCE = it }
            }

        private fun getSessionFile(): File {
            val localAppData = System.getenv("LOCALAPPDATA")
                ?: (System.getProperty("user.home") + File.separator + "AppData" + File.separator + "Local")
            val dir = File(localAppData, "UTA-wave")
            if (!dir.exists()) dir.mkdirs()
            return File(dir, "spotify_session.json")
        }
    }

    private val file = getSessionFile()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
    private val resolveSemaphore = Semaphore(5)

    @Volatile private var cachedNuance = DesktopSpotifyParser.DEFAULT_NUANCE_SECRET to DesktopSpotifyParser.DEFAULT_NUANCE_VERSION
    @Volatile private var serverTimeOffsetSec: Long? = null

    private val _session = MutableStateFlow(loadSession())
    val session: StateFlow<DesktopSpotifySession?> = _session.asStateFlow()

    fun clearSession() {
        runCatching { file.delete() }
        _session.value = null
    }

    suspend fun loginWithSpDc(spDc: String, spKey: String = ""): Result<DesktopSpotifySession> = withContext(Dispatchers.IO) {
        val clean = spDc.trim()
        if (clean.isBlank()) return@withContext Result.failure(IllegalArgumentException("sp_dc cookie is empty"))
        runCatching {
            val (token, expires) = fetchAccessToken(clean, spKey.trim(), forceRefreshNuance = false)
            val base = DesktopSpotifySession(spDc = clean, spKey = spKey.trim(), accessToken = token, expiresAtMs = expires)
            saveSession(base)
            val (name, avatar) = fetchProfileAttributes(token)
            val full = base.copy(displayName = name, avatarUrl = avatar)
            saveSession(full)
            full
        }
    }

    suspend fun getMyPlaylists(): Result<List<DesktopSpotifyPlaylistSummary>> = withContext(Dispatchers.IO) {
        val token = getValidAccessToken() ?: return@withContext Result.failure(IllegalStateException("Connect Spotify sp_dc first"))
        runCatching {
            val vars = JSONObject().apply {
                put("filters", JSONArray().put("Playlists"))
                put("order", JSONObject.NULL)
                put("textFilter", "")
                put("features", JSONArray().apply { put("LIKED_SONGS"); put("YOUR_EPISODES_V2") })
                put("limit", 50)
                put("offset", 0)
                put("flatten", true)
                put("expandedFolders", JSONArray())
                put("folderUri", JSONObject.NULL)
                put("includeFoldersWhenFlattening", false)
            }
            val resp = graphqlPost(token, "libraryV3", vars)
            DesktopSpotifyParser.parseLibraryPlaylists(resp)
        }
    }

    suspend fun importPlaylistByIdOrUrl(
        playlistUrlOrId: String,
        preferredTitle: String? = null,
        musicService: DesktopMusicService,
        database: DesktopDatabase,
        onProgress: (matchedCount: Int, totalCount: Int) -> Unit = { _, _ -> }
    ): Result<DesktopPlaylist> = withContext(Dispatchers.IO) {
        val playlistId = DesktopSpotifyParser.extractPlaylistId(playlistUrlOrId)
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid Spotify playlist URL or ID"))

        val (rawTitle, spotifyTracks) = fetchPlaylistTracksAny(playlistId)
            ?: return@withContext Result.failure(IllegalStateException("Could not load Spotify playlist (private without sp_dc or unavailable)"))

        val finalName = preferredTitle?.takeIf { it.isNotBlank() } ?: rawTitle
        val total = spotifyTracks.size
        var doneCount = 0

        val resolved = coroutineScope {
            spotifyTracks.take(150).map { entry ->
                async {
                    val track = resolveSingleSpotifyTrack(entry, musicService)
                    doneCount++
                    onProgress(doneCount, minOf(total, 150))
                    track
                }
            }.awaitAll().filterNotNull()
        }

        if (resolved.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("No matching playable tracks found for \"$finalName\""))
        }

        val desktopPlaylistId = "spotify_$playlistId"
        val playlist = database.upsertImportedPlaylist(
            id = desktopPlaylistId,
            name = finalName,
            description = "Imported from Spotify (${resolved.size}/$total matched)",
            tracks = resolved,
            coverUrl = spotifyTracks.firstOrNull()?.imageUrl ?: resolved.firstOrNull()?.artworkUrl
        )
        Result.success(playlist)
    }

    private suspend fun fetchPlaylistTracksAny(playlistId: String): Pair<String, List<DesktopSpotifyTrack>>? {
        // 1. Authenticated GraphQL fetchPlaylist if user has sp_dc connected
        val token = getValidAccessToken()
        if (!token.isNullOrBlank()) {
            val gql = runCatching {
                val out = mutableListOf<DesktopSpotifyTrack>()
                var offset = 0
                var plName = "Spotify Playlist"
                while (out.size < 200) {
                    val vars = JSONObject().apply {
                        put("uri", "spotify:playlist:$playlistId")
                        put("offset", offset)
                        put("limit", 50)
                    }
                    val root = graphqlPost(token, "fetchPlaylist", vars)
                    plName = root.optJSONObject("data")?.optJSONObject("playlistV2")?.optString("name", plName) ?: plName
                    val (page, total) = DesktopSpotifyParser.parsePlaylistTracksJson(root)
                    if (page.isEmpty()) break
                    out.addAll(page)
                    offset += page.size
                    if (offset >= total) break
                }
                if (out.isEmpty()) null else plName to out
            }.getOrNull()
            if (gql != null) return gql
        }

        // 2. Public login-free Spotify Embed page fallback (works for any public Spotify playlist URL!)
        return runCatching {
            val req = Request.Builder()
                .url("https://open.spotify.com/embed/playlist/$playlistId")
                .header("User-Agent", USER_AGENT)
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                DesktopSpotifyParser.parseEmbedPlaylistHtml(resp.body?.string().orEmpty())
            }
        }.getOrNull()
    }

    private suspend fun resolveSingleSpotifyTrack(entry: DesktopSpotifyTrack, musicService: DesktopMusicService): TrackItem? =
        resolveSemaphore.withPermit {
            val artist = entry.artists.firstOrNull().orEmpty()
            val cleaned = MetadataCleaner.clean(entry.title, artist)
            val query = listOf(cleaned.cleanTitle.ifBlank { entry.title }, cleaned.primaryArtist.ifBlank { artist })
                .filter { it.isNotBlank() }
                .joinToString(" ")
            val candidates = runCatching { musicService.searchSongs(query) }.getOrDefault(emptyList())
            val wantDurSec = entry.durationMs / 1000
            candidates.minByOrNull { c ->
                val durPenalty = if (wantDurSec > 0 && c.durationSeconds > 0) abs(c.durationSeconds - wantDurSec) else 15
                val titlePenalty = if (c.title.contains(cleaned.cleanTitle, ignoreCase = true)) 0 else 40
                durPenalty + titlePenalty
            } ?: candidates.firstOrNull()
        }

    private fun getValidAccessToken(): String? {
        val current = _session.value ?: return null
        if (!current.accessToken.isNullOrBlank() && current.expiresAtMs > System.currentTimeMillis() + 60_000L) {
            return current.accessToken
        }
        return runCatching {
            val (tok, exp) = fetchAccessToken(current.spDc, current.spKey, forceRefreshNuance = false)
            saveSession(current.copy(accessToken = tok, expiresAtMs = exp))
            tok
        }.getOrNull()
    }

    private fun fetchAccessToken(spDc: String, spKey: String, forceRefreshNuance: Boolean): Pair<String, Long> {
        val nuance = if (forceRefreshNuance) refreshNuance() else cachedNuance
        val now = System.currentTimeMillis() / 1000L
        val serverTime = serverTimeOffsetSec?.let { now + it } ?: run {
            val fetched = runCatching {
                httpClient.newCall(Request.Builder().url(SERVER_TIME_URL).header("User-Agent", USER_AGENT).build()).execute().use { r ->
                    if (r.isSuccessful) JSONObject(r.body?.string().orEmpty()).optLong("serverTime", now) else now
                }
            }.getOrDefault(now)
            serverTimeOffsetSec = fetched - now
            fetched
        }
        val totp = DesktopSpotifyParser.generateTotp(nuance.first, serverTime)
        val url = "$TOKEN_URL?reason=transport&productType=web-player&totp=$totp&totpServer=$totp&totpVer=${nuance.second}"
        val cookieHeader = buildString {
            append("sp_dc=$spDc")
            if (spKey.isNotBlank()) append("; sp_key=$spKey")
        }
        httpClient.newCall(
            Request.Builder().url(url).addHeader("Cookie", cookieHeader).addHeader("User-Agent", USER_AGENT).build()
        ).execute().use { resp ->
            if (!resp.isSuccessful) error("Token HTTP ${resp.code}")
            val obj = JSONObject(resp.body?.string().orEmpty())
            val tok = obj.optString("accessToken", "").trim()
            val anon = obj.optBoolean("isAnonymous", true)
            if (tok.isBlank() || anon) {
                if (!forceRefreshNuance) return fetchAccessToken(spDc, spKey, forceRefreshNuance = true)
                error("Invalid or expired sp_dc cookie")
            }
            val exp = obj.optLong("accessTokenExpirationTimestampMs", System.currentTimeMillis() + 3_000_000L)
            return tok to exp
        }
    }

    private fun refreshNuance(): Pair<String, Int> {
        runCatching {
            httpClient.newCall(Request.Builder().url(NUANCE_GIST_URL).header("User-Agent", USER_AGENT).build()).execute().use { resp ->
                if (resp.isSuccessful) {
                    val files = JSONObject(resp.body?.string().orEmpty()).optJSONObject("files") ?: return@use
                    val keys = files.keys()
                    if (keys.hasNext()) {
                        val content = files.optJSONObject(keys.next())?.optString("content").orEmpty()
                        val arr = JSONArray(content)
                        var best: Pair<String, Int>? = null
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            val s = o.optString("s", "")
                            val v = o.optInt("v", 0)
                            if (s.isNotBlank() && (best == null || v > best.second)) best = s to v
                        }
                        if (best != null) cachedNuance = best
                    }
                }
            }
        }
        return cachedNuance
    }

    private fun fetchProfileAttributes(token: String): Pair<String?, String?> {
        return runCatching {
            val root = graphqlPost(token, "profileAttributes", JSONObject())
            val profile = root.optJSONObject("data")?.optJSONObject("me")?.optJSONObject("profile")
            val name = profile?.optString("name")?.takeIf { it.isNotBlank() }
            val avatar = profile?.optJSONObject("avatar")?.optJSONArray("sources")?.optJSONObject(0)?.optString("url")?.takeIf { it.isNotBlank() }
            name to avatar
        }.getOrDefault(null to null)
    }

    private fun graphqlPost(token: String, op: String, variables: JSONObject): JSONObject {
        val payload = JSONObject().apply {
            put("variables", variables)
            put("operationName", op)
            put("extensions", JSONObject().put("persistedQuery", JSONObject().put("version", 1).put("sha256Hash", DesktopSpotifyParser.getHash(op))))
        }.toString().toRequestBody("application/json".toMediaType())

        val req = Request.Builder()
            .url(GQL_URL)
            .addHeader("Authorization", "Bearer $token")
            .addHeader("User-Agent", USER_AGENT)
            .addHeader("app-platform", "WebPlayer")
            .addHeader("Origin", "https://open.spotify.com")
            .addHeader("Referer", "https://open.spotify.com/")
            .post(payload)
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("Spotify GQL $op HTTP ${resp.code}")
            return JSONObject(raw)
        }
    }

    private fun loadSession(): DesktopSpotifySession? {
        if (!file.exists()) return null
        return runCatching {
            val j = JSONObject(file.readText(Charsets.UTF_8))
            val dc = j.optString("spDc", "").trim()
            if (dc.isBlank()) return@runCatching null
            DesktopSpotifySession(
                spDc = dc,
                spKey = j.optString("spKey", ""),
                accessToken = j.optString("accessToken", "").takeIf { it.isNotBlank() },
                expiresAtMs = j.optLong("expiresAtMs", 0L),
                displayName = j.optString("displayName", "").takeIf { it.isNotBlank() },
                avatarUrl = j.optString("avatarUrl", "").takeIf { it.isNotBlank() }
            )
        }.getOrNull()
    }

    private fun saveSession(s: DesktopSpotifySession) {
        _session.value = s
        runCatching {
            val j = JSONObject().apply {
                put("spDc", s.spDc)
                put("spKey", s.spKey)
                put("accessToken", s.accessToken ?: "")
                put("expiresAtMs", s.expiresAtMs)
                put("displayName", s.displayName ?: "")
                put("avatarUrl", s.avatarUrl ?: "")
            }
            file.writeText(j.toString(2), Charsets.UTF_8)
        }
    }
}
