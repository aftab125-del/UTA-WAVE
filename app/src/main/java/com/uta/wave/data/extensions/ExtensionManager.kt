package com.uta.wave.data.extensions

import android.content.Context
import android.net.Uri
import com.uta.wave.core.metadata.MetadataCleaner
import com.uta.wave.data.innertube.StreamNetworkConfig
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class AddonEndpoint(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true
)

data class AddonTrack(
    val id: String = "",
    val title: String = "",
    val artist: String = "",
    val duration: Int? = null,
    val artworkUrl: String? = null,
    val albumArtworkUrl: String? = null
)

data class AddonStreamResponse(
    val url: String = "",
    val format: String = "",
    val quality: String = "",
    val streamQuality: String = "",
    val audioQuality: String = "",
    val codec: String? = null,
    val sourceName: String = ""
)

/**
 * Pure URL normalization, BitChord prefix expansion, strict track matching,
 * and JSON parsing helpers for HTTP Addon Extensions.
 */
object ExtensionMatcher {
    private val BASE_ALTERNATIVES = listOf("", "/c", "/a")
    private val SOURCE_PREFIXES = setOf("a", "b", "c")
    private const val MIN_TOKEN_MATCH_LEN = 3
    private const val MAX_PREFIX_SUFFIX_LEN = 4

    private val QUALIFIER_TOKENS = setOf(
        "remix", "rmx", "remaster", "remastered", "live", "instrumental",
        "acoustic", "extended", "radio", "edit", "demo", "deluxe",
        "version", "sped", "slowed", "reverb", "cover", "karaoke",
        "mix", "unplugged"
    )
    private val CREDIT_TOKENS = setOf("feat", "ft", "featuring", "prod")
    private val ARTIST_STOP_TOKENS = setOf("the", "and", "of", "with", "feat", "ft", "featuring", "prod", "vs")
    private val PUNCT_REGEX = Regex("[\\p{Punct}]")
    private val SPACE_REGEX = Regex("\\s+")

    fun sanitizeUrl(url: String): String {
        var u = url.trim()
        if (u.isEmpty()) return ""
        if (!u.startsWith("http://", ignoreCase = true) && !u.startsWith("https://", ignoreCase = true)) {
            u = "https://$u"
        }
        u = u.removeSuffix("/")
        if (u.endsWith("/manifest.json", ignoreCase = true)) {
            u = u.substringBeforeLast("/manifest.json")
        }
        return u.removeSuffix("/")
    }

    fun stripSourcePrefix(baseUrl: String): String? {
        val trimmed = baseUrl.removeSuffix("/")
        val lastSlash = trimmed.lastIndexOf('/')
        if (lastSlash < 0) return null
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd >= 0 && lastSlash <= schemeEnd + 2) return null
        val lastSegment = trimmed.substring(lastSlash + 1)
        return if (SOURCE_PREFIXES.contains(lastSegment)) {
            trimmed.substring(0, lastSlash)
        } else {
            null
        }
    }

    fun searchBasesFor(baseUrl: String): List<String> = buildList {
        val clean = sanitizeUrl(baseUrl)
        if (clean.isBlank()) return@buildList
        add(clean)
        val root = stripSourcePrefix(clean)
        if (root != null) {
            BASE_ALTERNATIVES.forEach { alt ->
                val candidate = root + alt
                if (candidate !in this) add(candidate)
            }
        }
    }

    fun findAddonForFullId(fullId: String, addons: List<AddonEndpoint>): Pair<AddonEndpoint, String>? {
        if (!fullId.startsWith("addon_")) return null
        val rest = fullId.removePrefix("addon_")
        for (addon in addons.sortedByDescending { it.id.length }) {
            if (rest == addon.id) return addon to ""
            if (rest.startsWith("${addon.id}_")) {
                return addon to rest.removePrefix("${addon.id}_")
            }
        }
        return null
    }

    internal fun uploadIdentity(title: String): Pair<String, String>? {
        val cleanedTitle = MetadataCleaner.clean(title, "").cleanTitle.ifBlank { title }
        val parts = cleanedTitle.split(Regex("\\s+[-–—]\\s+"), limit = 2)
        if (parts.size != 2) return null
        val left = parts[0].trim()
        val right = parts[1].trim()
        if (left.isEmpty() || right.isEmpty()) return null
        return right to left
    }

    internal fun buildSearchCandidates(title: String, artist: String): List<Triple<String, String, String>> {
        val identities = buildList {
            add(title to artist)
            uploadIdentity(title)?.let { if (it !in this) add(it) }
        }
        return buildList {
            for ((wantTitle, wantArtist) in identities) {
                val cleanTitle = MetadataCleaner.clean(wantTitle, wantArtist).cleanTitle.ifBlank { wantTitle }
                val primaryArtist = wantArtist.split(",", "&", "•", ";", "/").firstOrNull()?.trim().orEmpty()
                val q1 = listOf(cleanTitle, primaryArtist).filter { it.isNotBlank() }.joinToString(" ").trim()
                if (q1.isNotBlank()) add(Triple(q1, wantTitle, wantArtist))
                val q2 = listOf(wantTitle.trim(), wantArtist.trim()).filter { it.isNotBlank() }.joinToString(" ").trim()
                if (q2.isNotBlank() && q2 != q1) add(Triple(q2, wantTitle, wantArtist))
            }
        }
    }

    fun selectBestMatch(
        tracks: List<AddonTrack>,
        title: String,
        artist: String,
        durationMs: Long?
    ): AddonTrack? {
        if (tracks.isEmpty()) return null
        val wantTokens = tokenize(title)
        if (wantTokens.isEmpty()) return null
        val wantQualifiers = wantTokens.filter { it in QUALIFIER_TOKENS }.toSet()
        val wantBase = wantTokens.filterNot { it in QUALIFIER_TOKENS || it in CREDIT_TOKENS }
        if (wantBase.isEmpty()) return null
        val artistTokens = tokenize(artist)

        var best: AddonTrack? = null
        var bestScore = Int.MIN_VALUE
        for (track in tracks) {
            if (track.id.isBlank() || track.title.isBlank()) continue
            val gotTokens = tokenize(track.title)
            if (gotTokens.isEmpty()) continue
            val gotQualifiers = gotTokens.filter { it in QUALIFIER_TOKENS }.toSet()
            val gotBase = gotTokens.filterNot { it in QUALIFIER_TOKENS || it in CREDIT_TOKENS }
            if (gotBase.isEmpty()) continue
            if (!coversAllTokens(gotBase, wantBase)) continue
            if (!wantQualifiers.all { wanted -> gotQualifiers.any { tokensMatch(it, wanted) } }) {
                continue
            }
            val artistMatched = artistMatches(artistTokens, tokenize(track.artist))
            if (artistTokens.isNotEmpty() && !artistMatched) continue

            var score = if (gotBase == wantBase) {
                100
            } else {
                (gotBase.count { got -> wantBase.any { tokensMatch(got, it) } }.toFloat() /
                    maxOf(gotBase.size, wantBase.size) * 60f).toInt()
            }
            if (artistMatched) score += 60
            if (gotQualifiers == wantQualifiers) {
                score += 20
            } else if (wantQualifiers.isEmpty()) {
                score -= gotQualifiers.size * 5
            }
            if (durationMs != null && durationMs > 0L && track.duration != null && track.duration > 0) {
                val diffMs = abs(track.duration * 1000L - durationMs)
                if (diffMs <= 8_000L) score += 10 else if (diffMs <= 20_000L) score += 3
            }
            if (score > bestScore) {
                bestScore = score
                best = track
            }
        }
        return best
    }

    private fun tokenize(value: String): List<String> =
        value.lowercase(Locale.ROOT)
            .replace(PUNCT_REGEX, " ")
            .replace(SPACE_REGEX, " ")
            .trim()
            .split(" ")
            .filter { it.isNotBlank() }

    private fun artistMatches(want: List<String>, got: List<String>): Boolean {
        val wantSig = want.filter { it.length >= 2 && it !in ARTIST_STOP_TOKENS }
        val gotSig = got.filter { it.length >= 2 && it !in ARTIST_STOP_TOKENS }
        if (wantSig.isEmpty() || gotSig.isEmpty()) return false
        return wantSig.any { it in gotSig }
    }

    private fun coversAllTokens(shorter: List<String>, longer: List<String>): Boolean {
        if (shorter.isEmpty() || longer.isEmpty()) return false
        val (fewer, more) = if (shorter.size <= longer.size) shorter to longer else longer to shorter
        return fewer.all { token -> more.any { tokensMatch(token, it) } }
    }

    private fun tokensMatch(a: String, b: String): Boolean {
        if (a == b) return true
        val shorter = if (a.length <= b.length) a else b
        val longer = if (a.length <= b.length) b else a
        if (shorter.length < MIN_TOKEN_MATCH_LEN) return false
        return longer.startsWith(shorter) && longer.length - shorter.length <= MAX_PREFIX_SUFFIX_LEN
    }

    internal fun encodeAddonsJson(addons: List<AddonEndpoint>): String {
        val arr = JSONArray()
        addons.forEach { addon ->
            arr.put(
                JSONObject().apply {
                    put("id", addon.id)
                    put("name", addon.name)
                    put("url", sanitizeUrl(addon.url))
                    put("enabled", addon.enabled)
                }
            )
        }
        return arr.toString()
    }

    internal fun parseAddonsJson(jsonStr: String): List<AddonEndpoint> {
        if (jsonStr.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(jsonStr)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    val url = sanitizeUrl(obj.optString("url", ""))
                    if (id.isBlank() || url.isBlank()) continue
                    add(
                        AddonEndpoint(
                            id = id,
                            name = obj.optString("name", "Custom Addon").ifBlank { "Custom Addon" },
                            url = url,
                            enabled = obj.optBoolean("enabled", true)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    internal fun parseSearchTracksJson(body: String): List<AddonTrack> {
        if (body.isBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(body)
            val arr = root.optJSONArray("tracks") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    if (id.isBlank()) continue
                    val durationVal = if (obj.has("duration") && !obj.isNull("duration")) obj.optInt("duration", 0) else null
                    add(
                        AddonTrack(
                            id = id,
                            title = obj.optString("title", ""),
                            artist = obj.optString("artist", ""),
                            duration = durationVal?.takeIf { it > 0 },
                            artworkUrl = obj.optString("artworkURL", "").ifBlank { null },
                            albumArtworkUrl = obj.optString("albumArtworkURL", "").ifBlank { null }
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    internal fun parseStreamResponseJson(body: String, sourceName: String): AddonStreamResponse? {
        if (body.isBlank()) return null
        return runCatching {
            val obj = JSONObject(body)
            val url = obj.optString("url", "").trim()
            if (url.isBlank()) return@runCatching null
            AddonStreamResponse(
                url = url,
                format = obj.optString("format", ""),
                quality = obj.optString("quality", ""),
                streamQuality = obj.optString("streamQuality", ""),
                audioQuality = obj.optString("audioQuality", ""),
                codec = obj.optString("codec", "").ifBlank { null },
                sourceName = sourceName
            )
        }.getOrNull()
    }

    internal fun parseManifestNameJson(body: String): String? {
        if (body.isBlank()) return null
        return runCatching {
            JSONObject(body).optString("name", "").trim().takeIf { it.isNotBlank() }
        }.getOrNull()
    }
}

class ExtensionManager private constructor(context: Context) {

    companion object {
        private const val PREFS_NAME = "uta_wave_extensions"
        private const val KEY_ADDONS_JSON = "extensions_addons_list"

        @Volatile
        private var INSTANCE: ExtensionManager? = null

        fun getInstance(context: Context): ExtensionManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: ExtensionManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _addonsFlow = MutableStateFlow(loadStoredAddons())
    val addonsFlow: StateFlow<List<AddonEndpoint>> = _addonsFlow.asStateFlow()

    private fun buildClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val system = runCatching { Dns.SYSTEM.lookup(hostname) }.getOrDefault(emptyList())
                    if (hostname.endsWith(".vercel.app", ignoreCase = true) && StreamNetworkConfig.proxy == null) {
                        val vercelIps = listOfNotNull(
                            runCatching { InetAddress.getByName("76.76.21.21") }.getOrNull(),
                            runCatching { InetAddress.getByName("76.76.21.22") }.getOrNull()
                        )
                        return (vercelIps + system).distinct()
                    }
                    return system.ifEmpty { Dns.SYSTEM.lookup(hostname) }
                }
            })
        return StreamNetworkConfig.applyToOkHttp(builder).build()
    }

    private fun loadStoredAddons(): List<AddonEndpoint> {
        return ExtensionMatcher.parseAddonsJson(prefs.getString(KEY_ADDONS_JSON, "[]") ?: "[]")
    }

    private fun persistAddons(list: List<AddonEndpoint>) {
        prefs.edit().putString(KEY_ADDONS_JSON, ExtensionMatcher.encodeAddonsJson(list)).apply()
        _addonsFlow.value = list
    }

    fun getAddons(): List<AddonEndpoint> = _addonsFlow.value

    fun hasEnabledAddons(): Boolean = _addonsFlow.value.any { it.enabled }

    suspend fun fetchAddonName(baseUrl: String): String? = withContext(Dispatchers.IO) {
        val clean = ExtensionMatcher.sanitizeUrl(baseUrl)
        if (clean.isBlank()) return@withContext null
        runCatching {
            val req = Request.Builder().url("$clean/manifest.json").build()
            buildClient().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string().orEmpty()
                ExtensionMatcher.parseManifestNameJson(body)
            }
        }.getOrNull()
    }

    suspend fun testEndpoint(baseUrl: String): Result<String> = withContext(Dispatchers.IO) {
        val clean = ExtensionMatcher.sanitizeUrl(baseUrl)
        if (clean.isBlank()) return@withContext Result.failure(IllegalArgumentException("Empty URL"))
        runCatching {
            val client = buildClient()
            val manifestReq = Request.Builder().url("$clean/manifest.json").build()
            client.newCall(manifestReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val name = ExtensionMatcher.parseManifestNameJson(resp.body?.string().orEmpty())
                    return@runCatching name?.let { "Connected: $it" } ?: "Connected (HTTP ${resp.code})"
                }
            }
            val searchReq = Request.Builder().url("$clean/search?q=test").build()
            client.newCall(searchReq).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                "Connected (Search HTTP ${resp.code})"
            }
        }
    }

    suspend fun addAddon(name: String, rawUrl: String): AddonEndpoint? {
        val sanitizedUrl = ExtensionMatcher.sanitizeUrl(rawUrl)
        if (sanitizedUrl.isBlank()) return null
        val resolvedName = name.trim().ifBlank { fetchAddonName(sanitizedUrl) ?: "Custom Addon" }
        val entry = AddonEndpoint(
            id = UUID.randomUUID().toString().replace("-", "").take(12),
            name = resolvedName,
            url = sanitizedUrl,
            enabled = true
        )
        persistAddons(_addonsFlow.value + entry)
        return entry
    }

    fun toggleAddon(id: String, enabled: Boolean) {
        persistAddons(_addonsFlow.value.map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    fun removeAddon(id: String) {
        persistAddons(_addonsFlow.value.filterNot { it.id == id })
    }

    suspend fun search(query: String): List<TrackItem> = withContext(Dispatchers.IO) {
        val addons = getAddons().filter { it.enabled }
        if (addons.isEmpty() || query.isBlank()) return@withContext emptyList()
        val client = buildClient()
        val encoded = encodeQuery(query)
        val out = mutableListOf<TrackItem>()

        for (addon in addons) {
            runCatching {
                val url = "${addon.url}/search?q=$encoded"
                client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string().orEmpty()
                    val tracks = ExtensionMatcher.parseSearchTracksJson(body)
                    tracks.forEach { t ->
                        val fullId = "addon_${addon.id}_${t.id}"
                        out += TrackItem(
                            id = fullId,
                            videoId = fullId,
                            title = t.title,
                            artist = t.artist,
                            album = addon.name,
                            artworkUrl = t.artworkUrl ?: t.albumArtworkUrl ?: "",
                            durationSeconds = t.duration ?: 0
                        )
                    }
                }
            }.onFailure { e ->
                AppLogger.w("Extension search failed for ${addon.name}: ${e.message}")
            }
        }
        out
    }

    suspend fun resolveStream(
        title: String?,
        artist: String?,
        durationMs: Long?,
        videoId: String,
        preferredAddonId: String? = null
    ): AddonStreamResponse? = withContext(Dispatchers.IO) {
        val enabled = getAddons().filter { it.enabled }
        if (enabled.isEmpty()) return@withContext null

        val preferred = preferredAddonId?.takeIf { it.isNotBlank() }?.let { id -> enabled.firstOrNull { it.id == id } }
        val selected = if (preferred != null) listOf(preferred) else enabled
        val client = buildClient()

        if (videoId.startsWith("addon_")) {
            val direct = ExtensionMatcher.findAddonForFullId(videoId, selected)
            if (direct != null && direct.second.isNotBlank()) {
                val (addon, trackId) = direct
                val streamUrl = "${addon.url}/stream/${Uri.encode(trackId)}?quality=LOSSLESS"
                return@withContext fetchStream(client, streamUrl, addon.name)
            } else if (preferredAddonId.isNullOrBlank()) {
                return@withContext null
            }
        }

        if (title.isNullOrBlank() || artist.isNullOrBlank()) return@withContext null
        val candidates = ExtensionMatcher.buildSearchCandidates(title, artist)

        for (addon in selected) {
            val bases = ExtensionMatcher.searchBasesFor(addon.url)
            for (searchBase in bases) {
                var matched: AddonTrack? = null
                for ((query, wantTitle, wantArtist) in candidates) {
                    val searchUrl = "$searchBase/search?q=${encodeQuery(query)}"
                    val tracks = try {
                        client.newCall(Request.Builder().url(searchUrl).build()).execute().use { resp ->
                            if (!resp.isSuccessful) emptyList() else ExtensionMatcher.parseSearchTracksJson(resp.body?.string().orEmpty())
                        }
                    } catch (e: Exception) {
                        if (isHostUnreachable(e)) {
                            matched = null
                            break
                        }
                        emptyList()
                    }
                    val best = ExtensionMatcher.selectBestMatch(tracks, wantTitle, wantArtist, durationMs)
                    if (best != null) {
                        matched = best
                        break
                    }
                }
                if (matched != null) {
                    val streamUrl = "$searchBase/stream/${Uri.encode(matched.id)}?quality=LOSSLESS"
                    fetchStream(client, streamUrl, addon.name)?.let { return@withContext it }
                }
            }
        }
        null
    }

    private fun fetchStream(client: OkHttpClient, url: String, sourceName: String): AddonStreamResponse? {
        return runCatching {
            client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                ExtensionMatcher.parseStreamResponseJson(resp.body?.string().orEmpty(), sourceName)
            }
        }.getOrNull()
    }

    private fun isHostUnreachable(e: Exception): Boolean = when (e) {
        is java.net.UnknownHostException,
        is java.net.ConnectException,
        is java.net.NoRouteToHostException -> true
        is java.net.SocketTimeoutException -> e.message?.contains("connect", ignoreCase = true) == true
        else -> false
    }

    private fun encodeQuery(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
