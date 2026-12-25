package com.uta.wave.desktop.data

import com.uta.wave.core.metadata.MetadataCleaner
import com.uta.wave.core.model.TrackItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

data class DesktopAddonEndpoint(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true
)

data class DesktopAddonTrack(
    val id: String = "",
    val title: String = "",
    val artist: String = "",
    val duration: Int? = null,
    val artworkUrl: String? = null,
    val albumArtworkUrl: String? = null
)

data class DesktopExtraStreamResult(
    val url: String,
    val sourceName: String,
    val qualityLabel: String,
    val codec: String,
    val mimeType: String,
    val bitrateBps: Long = 0L,
    val approxDurationMs: Long = 0L
)

internal data class DesktopParsedSaavnCandidate(
    val url: String,
    val has320Kbps: Boolean
)

/**
 * Pure source routing policies matching UTA-wave APK & Echo Desktop.
 */
object DesktopExtraSourcePolicy {
    fun qualityTagFromSetting(audioQualitySetting: String): String = when {
        audioQualitySetting.contains("Data Saver", ignoreCase = true) -> "DATA_SAVER"
        audioQualitySetting.contains("High Quality", ignoreCase = true) -> "HIGH"
        else -> "LOSSLESS"
    }

    fun shouldPreferMonochromeFirst(
        audioQualitySetting: String,
        enableMonochrome: Boolean,
        preferMonochromeLossless: Boolean
    ): Boolean {
        val tag = qualityTagFromSetting(audioQualitySetting)
        return tag == "LOSSLESS" && enableMonochrome && preferMonochromeLossless
    }

    fun shouldTryAddons(
        audioQualitySetting: String,
        preferExtensionAudio: Boolean,
        addons: List<DesktopAddonEndpoint>
    ): Boolean {
        if (addons.none { it.enabled }) return false
        val tag = qualityTagFromSetting(audioQualitySetting)
        return preferExtensionAudio || tag != "DATA_SAVER"
    }

    fun canUseFallbackSources(
        audioQualitySetting: String,
        enableMonochrome: Boolean,
        enableJioSaavn: Boolean
    ): Boolean {
        val tag = qualityTagFromSetting(audioQualitySetting)
        return tag != "DATA_SAVER" && (enableMonochrome || enableJioSaavn)
    }
}

/**
 * Pure BitChord/Echo add-on URL sanitizer, `/a` & `/c` prefix expander,
 * strict token + qualifier + duration matcher, and JSON parsers.
 */
object DesktopAddonMatcher {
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
        return if (SOURCE_PREFIXES.contains(lastSegment)) trimmed.substring(0, lastSlash) else null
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

    fun findAddonForFullId(fullId: String, addons: List<DesktopAddonEndpoint>): Pair<DesktopAddonEndpoint, String>? {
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

    fun uploadIdentity(title: String): Pair<String, String>? {
        val cleanedTitle = MetadataCleaner.clean(title, "").cleanTitle.ifBlank { title }
        val parts = cleanedTitle.split(Regex("\\s+[-–—]\\s+"), limit = 2)
        if (parts.size != 2) return null
        val left = parts[0].trim()
        val right = parts[1].trim()
        if (left.isEmpty() || right.isEmpty()) return null
        return right to left
    }

    fun buildSearchCandidates(title: String, artist: String): List<Triple<String, String, String>> {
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
        tracks: List<DesktopAddonTrack>,
        title: String,
        artist: String,
        durationMs: Long?
    ): DesktopAddonTrack? {
        if (tracks.isEmpty()) return null
        val wantTokens = tokenize(title)
        if (wantTokens.isEmpty()) return null
        val wantQualifiers = wantTokens.filter { it in QUALIFIER_TOKENS }.toSet()
        val wantBase = wantTokens.filterNot { it in QUALIFIER_TOKENS || it in CREDIT_TOKENS }
        if (wantBase.isEmpty()) return null
        val artistTokens = tokenize(artist)

        var best: DesktopAddonTrack? = null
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

    fun parseSearchTracksJson(body: String): List<DesktopAddonTrack> {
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
                        DesktopAddonTrack(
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

    fun parseStreamResponseJson(body: String, sourceName: String): DesktopExtraStreamResult? {
        if (body.isBlank()) return null
        return runCatching {
            val obj = JSONObject(body)
            val url = obj.optString("url", "").trim()
            if (url.isBlank()) return@runCatching null
            val format = obj.optString("format", "").trim()
            val codecRaw = obj.optString("codec", "").ifBlank { format }.ifBlank { "LOSSLESS" }
            val quality = obj.optString("quality", "").ifBlank {
                obj.optString("streamQuality", "").ifBlank {
                    obj.optString("audioQuality", "").ifBlank { codecRaw.uppercase(Locale.ROOT) }
                }
            }
            val mime = when (format.lowercase(Locale.ROOT)) {
                "flac" -> "audio/flac"
                "mp3" -> "audio/mpeg"
                "m4a", "mp4", "aac", "alac" -> "audio/mp4"
                "ogg", "opus", "vorbis" -> "audio/ogg"
                "wav" -> "audio/wav"
                else -> if (codecRaw.contains("flac", ignoreCase = true)) "audio/flac" else "audio/mp4"
            }
            val durSec = obj.optInt("duration", 0)
            DesktopExtraStreamResult(
                url = url,
                sourceName = sourceName,
                qualityLabel = quality,
                codec = codecRaw.uppercase(Locale.ROOT),
                mimeType = mime,
                bitrateBps = if (mime == "audio/flac") 900_000L else 320_000L,
                approxDurationMs = if (durSec > 0) durSec * 1000L else 0L
            )
        }.getOrNull()
    }

    fun parseManifestNameJson(body: String): String? {
        if (body.isBlank()) return null
        return runCatching {
            JSONObject(body).optString("name", "").trim().takeIf { it.isNotBlank() }
        }.getOrNull()
    }
}

/**
 * Resolves login-free Monochrome FLAC, JioSaavn 320 kbps AAC, and user-configured
 * BitChord/Echo HTTP Add-on extensions on Desktop.
 */
object DesktopExtraSources {

    private const val SAAVN_API = "https://www.jiosaavn.com/api.php"
    private const val SAAVN_MEDIA_KEY = "38346591"
    private const val MONOCHROME_SERVER = "https://tracks.monochrome.st"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    private val BITRATE_PATTERN = Regex("_(12|48|96|160|320)\\.(mp4|m4a|aac|mp3)(?=[?#]|$)", RegexOption.IGNORE_CASE)
    private val TOKEN_SPLIT = Regex("[^\\p{L}\\p{Nd}]+")

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    internal fun decryptSaavnUrl(encryptedBase64: String): String? {
        if (encryptedBase64.isBlank()) return null
        return runCatching {
            val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(SAAVN_MEDIA_KEY.toByteArray(Charsets.US_ASCII), "DES"))
            val decoded = Base64.getDecoder().decode(encryptedBase64.trim())
            String(cipher.doFinal(decoded), Charsets.UTF_8).trim()
        }.getOrNull()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    internal fun candidateBitrateUrl(url: String, kbps: Int = 320): String? {
        val match = BITRATE_PATTERN.find(url) ?: return null
        return url.replaceRange(match.range, "_$kbps.${match.groupValues[2]}")
    }

    internal fun matchesExpectedTitle(candidateTitle: String?, expectedTitle: String): Boolean {
        if (candidateTitle.isNullOrBlank()) return true
        val cleanedExpected = MetadataCleaner.clean(expectedTitle, "").cleanTitle.ifBlank { expectedTitle }
        val expectedTokens = normalizeTokens(cleanedExpected)
        val candidateTokens = normalizeTokens(candidateTitle)
        if (expectedTokens.isEmpty() || candidateTokens.isEmpty()) return true
        return expectedTokens.any { it in candidateTokens }
    }

    private fun normalizeTokens(input: String): Set<String> {
        return input.lowercase(Locale.ROOT)
            .split(TOKEN_SPLIT)
            .filter { it.length >= 2 }
            .toSet()
    }

    internal fun parseMonochromeTrackId(jsonBody: String, expectedTitle: String): String? {
        return runCatching {
            val root = JSONObject(jsonBody)
            val tracks = root.optJSONArray("tracks") ?: JSONArray()
            for (i in 0 until tracks.length()) {
                val obj = tracks.optJSONObject(i) ?: continue
                if (obj.has("playable") && !obj.optBoolean("playable", true)) continue
                val candidateTitle = obj.optString("title", "").ifBlank { obj.optString("name", "") }.ifBlank { null }
                if (!matchesExpectedTitle(candidateTitle, expectedTitle)) continue
                val id = obj.optString("trackId", "").ifBlank { obj.optString("id", "") }
                if (id.isNotBlank()) return@runCatching id
            }
            null
        }.getOrNull()
    }

    internal fun parseJioSaavnCandidate(jsonBody: String, expectedTitle: String): DesktopParsedSaavnCandidate? {
        return runCatching {
            val root = JSONObject(jsonBody)
            val results = root.optJSONArray("results") ?: JSONArray()
            for (i in 0 until results.length()) {
                val song = results.optJSONObject(i) ?: continue
                val candidateTitle = song.optString("title", "").ifBlank { song.optString("song", "") }.ifBlank { null }
                if (!matchesExpectedTitle(candidateTitle, expectedTitle)) continue
                val more = song.optJSONObject("more_info") ?: continue
                val encrypted = more.optString("encrypted_media_url", "").trim()
                if (encrypted.isBlank()) continue
                val decrypted = decryptSaavnUrl(encrypted) ?: continue
                val has320 = more.optString("320kbps", "").equals("true", ignoreCase = true) ||
                    more.optBoolean("320kbps", false)
                return@runCatching DesktopParsedSaavnCandidate(url = decrypted, has320Kbps = has320)
            }
            null
        }.getOrNull()
    }

    fun buildSearchQuery(title: String, artist: String): String {
        val cleaned = MetadataCleaner.clean(title, artist)
        val cleanTitle = cleaned.cleanTitle.ifBlank { title.trim() }
        val cleanArtist = cleaned.primaryArtist.ifBlank { artist.trim() }
        if (cleanTitle.isBlank()) return cleanArtist
        if (cleanArtist.isBlank()) return cleanTitle
        return if (cleanTitle.lowercase(Locale.ROOT).contains(cleanArtist.lowercase(Locale.ROOT))) {
            cleanTitle
        } else {
            "$cleanTitle $cleanArtist"
        }
    }

    suspend fun testMonochrome(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$MONOCHROME_SERVER/search/tracks?q=test&limit=1")
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                "Monochrome reachable (Lossless FLAC)"
            }
        }
    }

    suspend fun testJioSaavn(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$SAAVN_API?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=android&p=1&n=1&q=test")
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .header("Cookie", "explicit_content=1")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                "JioSaavn reachable (AAC up to 320 kbps)"
            }
        }
    }

    suspend fun testAddonEndpoint(rawUrl: String): Result<Pair<String?, String>> = withContext(Dispatchers.IO) {
        val clean = DesktopAddonMatcher.sanitizeUrl(rawUrl)
        if (clean.isBlank()) return@withContext Result.failure(IllegalArgumentException("Empty URL"))
        runCatching {
            val manifestReq = Request.Builder().url("$clean/manifest.json").build()
            httpClient.newCall(manifestReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val name = DesktopAddonMatcher.parseManifestNameJson(resp.body?.string().orEmpty())
                    return@runCatching name to (name?.let { "Connected: $it" } ?: "Connected (HTTP ${resp.code})")
                }
            }
            val searchReq = Request.Builder().url("$clean/search?q=test").build()
            httpClient.newCall(searchReq).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                null to "Connected (Search HTTP ${resp.code})"
            }
        }
    }

    suspend fun fetchAddonName(rawUrl: String): String? = withContext(Dispatchers.IO) {
        val clean = DesktopAddonMatcher.sanitizeUrl(rawUrl)
        if (clean.isBlank()) return@withContext null
        runCatching {
            httpClient.newCall(Request.Builder().url("$clean/manifest.json").build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                DesktopAddonMatcher.parseManifestNameJson(resp.body?.string().orEmpty())
            }
        }.getOrNull()
    }

    suspend fun searchAddons(query: String, addons: List<DesktopAddonEndpoint>): List<TrackItem> = withContext(Dispatchers.IO) {
        val enabled = addons.filter { it.enabled }
        if (enabled.isEmpty() || query.isBlank()) return@withContext emptyList()
        val encoded = encodeQuery(query)
        val out = mutableListOf<TrackItem>()
        for (addon in enabled) {
            runCatching {
                val url = "${DesktopAddonMatcher.sanitizeUrl(addon.url)}/search?q=$encoded"
                httpClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val tracks = DesktopAddonMatcher.parseSearchTracksJson(resp.body?.string().orEmpty())
                    tracks.forEach { t ->
                        val fullId = "addon_${addon.id}_${t.id}"
                        out += TrackItem(
                            id = fullId,
                            videoId = fullId,
                            title = t.title,
                            artist = t.artist,
                            album = "${addon.name} (Add-on)",
                            artworkUrl = t.artworkUrl ?: t.albumArtworkUrl ?: "",
                            durationSeconds = t.duration ?: 0
                        )
                    }
                }
            }
        }
        out
    }

    suspend fun resolveAddonStream(
        videoId: String,
        title: String?,
        artist: String?,
        durationMs: Long?,
        addons: List<DesktopAddonEndpoint>,
        preferredAddonId: String? = null
    ): DesktopExtraStreamResult? = withContext(Dispatchers.IO) {
        val enabled = addons.filter { it.enabled }
        if (enabled.isEmpty()) return@withContext null
        val selected = preferredAddonId?.takeIf { it.isNotBlank() }?.let { id -> enabled.filter { it.id == id } } ?: enabled
        if (selected.isEmpty()) return@withContext null

        if (videoId.startsWith("addon_")) {
            val direct = DesktopAddonMatcher.findAddonForFullId(videoId, selected)
            if (direct != null && direct.second.isNotBlank()) {
                val (addon, trackId) = direct
                val streamUrl = "${DesktopAddonMatcher.sanitizeUrl(addon.url)}/stream/${encodePathSegment(trackId)}?quality=LOSSLESS"
                return@withContext fetchAddonStream(streamUrl, addon.name)
            }
            return@withContext null
        }

        if (title.isNullOrBlank() || artist.isNullOrBlank()) return@withContext null
        val candidates = DesktopAddonMatcher.buildSearchCandidates(title, artist)

        for (addon in selected) {
            for (searchBase in DesktopAddonMatcher.searchBasesFor(addon.url)) {
                var matched: DesktopAddonTrack? = null
                for ((query, wantTitle, wantArtist) in candidates) {
                    val searchUrl = "$searchBase/search?q=${encodeQuery(query)}"
                    val tracks = runCatching {
                        httpClient.newCall(Request.Builder().url(searchUrl).build()).execute().use { resp ->
                            if (!resp.isSuccessful) return@use emptyList()
                            DesktopAddonMatcher.parseSearchTracksJson(resp.body?.string().orEmpty())
                        }
                    }.getOrDefault(emptyList())
                    val best = DesktopAddonMatcher.selectBestMatch(tracks, wantTitle, wantArtist, durationMs)
                    if (best != null) {
                        matched = best
                        break
                    }
                }
                if (matched != null) {
                    val streamUrl = "$searchBase/stream/${encodePathSegment(matched.id)}?quality=LOSSLESS"
                    fetchAddonStream(streamUrl, addon.name)?.let { return@withContext it }
                }
            }
        }
        null
    }

    suspend fun resolveBuiltInExtras(
        title: String,
        artist: String,
        enableMonochrome: Boolean,
        enableJioSaavn: Boolean
    ): DesktopExtraStreamResult? = withContext(Dispatchers.IO) {
        val query = buildSearchQuery(title, artist)
        if (query.isBlank()) return@withContext null
        val cleanedTitle = MetadataCleaner.clean(title, artist).cleanTitle.ifBlank { title }

        if (enableMonochrome) {
            resolveMonochrome(query, cleanedTitle)?.let { return@withContext it }
        }
        if (enableJioSaavn) {
            resolveJioSaavn(query, cleanedTitle)?.let { return@withContext it }
        }
        null
    }

    suspend fun resolveMonochromeOnly(title: String, artist: String): DesktopExtraStreamResult? =
        resolveBuiltInExtras(title, artist, enableMonochrome = true, enableJioSaavn = false)

    private fun resolveMonochrome(query: String, expectedTitle: String): DesktopExtraStreamResult? {
        return runCatching {
            val searchReq = Request.Builder()
                .url("$MONOCHROME_SERVER/search/tracks?q=${encodeQuery(query)}&limit=5")
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .build()
            val body = httpClient.newCall(searchReq).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()
            } ?: return@runCatching null

            val trackId = parseMonochromeTrackId(body, expectedTitle) ?: return@runCatching null
            val streamUrl = "$MONOCHROME_SERVER/track/$trackId"
            val probeReq = Request.Builder()
                .url(streamUrl)
                .header("User-Agent", USER_AGENT)
                .header("Range", "bytes=0-41")
                .build()
            val probeOk = httpClient.newCall(probeReq).execute().use { it.isSuccessful }
            if (!probeOk) return@runCatching null

            DesktopExtraStreamResult(
                url = streamUrl,
                sourceName = "Monochrome",
                qualityLabel = "FLAC Lossless",
                codec = "FLAC",
                mimeType = "audio/flac",
                bitrateBps = 900_000L
            )
        }.getOrNull()
    }

    private fun resolveJioSaavn(query: String, expectedTitle: String): DesktopExtraStreamResult? {
        return runCatching {
            val url = "$SAAVN_API?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=android&p=1&n=5&q=${encodeQuery(query)}"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .header("Cookie", "explicit_content=1")
                .build()
            val body = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()
            } ?: return@runCatching null

            val candidate = parseJioSaavnCandidate(body, expectedTitle) ?: return@runCatching null
            val finalUrl = if (candidate.has320Kbps) {
                upgradeSaavnBitrate(candidate.url)
            } else {
                candidate.url
            }
            val actual320 = finalUrl.contains("_320.", ignoreCase = true)

            DesktopExtraStreamResult(
                url = finalUrl,
                sourceName = "JioSaavn",
                qualityLabel = if (actual320) "AAC 320k" else "AAC 160k",
                codec = "AAC",
                mimeType = "audio/mp4",
                bitrateBps = if (actual320) 320_000L else 160_000L
            )
        }.getOrNull()
    }

    private fun upgradeSaavnBitrate(originalUrl: String): String {
        val candidate = candidateBitrateUrl(originalUrl, 320) ?: return originalUrl
        if (candidate == originalUrl) return originalUrl
        val probeReq = Request.Builder()
            .url(candidate)
            .header("User-Agent", USER_AGENT)
            .header("Range", "bytes=0-1")
            .build()
        val ok = runCatching { httpClient.newCall(probeReq).execute().use { it.isSuccessful } }.getOrDefault(false)
        return if (ok) candidate else originalUrl
    }

    private fun fetchAddonStream(streamEndpointUrl: String, addonName: String): DesktopExtraStreamResult? {
        return runCatching {
            val req = Request.Builder().url(streamEndpointUrl).header("Accept", "application/json").build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string().orEmpty()
                DesktopAddonMatcher.parseStreamResponseJson(body, addonName)
            }
        }.getOrNull()
    }

    private fun encodeQuery(text: String): String =
        URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    private fun encodePathSegment(seg: String): String =
        URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
}
