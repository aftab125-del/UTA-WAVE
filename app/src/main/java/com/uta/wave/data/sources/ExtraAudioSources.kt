package com.uta.wave.data.sources

import com.uta.wave.core.metadata.MetadataCleaner
import com.uta.wave.data.innertube.StreamNetworkConfig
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

data class ExtraStreamResult(
    val url: String,
    val sourceName: String,
    val qualityLabel: String,
    val codec: String
)

internal data class ParsedSaavnCandidate(
    val url: String,
    val has320Kbps: Boolean
)

/**
 * Pure policy helpers deciding when login-free Monochrome FLAC or JioSaavn AAC
 * streams should be preferred or consulted as fallback.
 */
object ExtraSourcePolicy {
    fun shouldPreferMonochromeFirst(
        dataSaverEnabled: Boolean,
        enableMonochrome: Boolean,
        preferMonochromeLossless: Boolean,
        qualityTag: String
    ): Boolean = !dataSaverEnabled &&
        enableMonochrome &&
        preferMonochromeLossless &&
        qualityTag.equals("LOSSLESS", ignoreCase = true)

    fun canUseFallbackSources(
        dataSaverEnabled: Boolean,
        enableMonochrome: Boolean,
        enableJioSaavn: Boolean
    ): Boolean = !dataSaverEnabled && (enableMonochrome || enableJioSaavn)
}

/**
 * Login-free alternative audio stream resolvers (Monochrome FLAC + JioSaavn 320 kbps AAC).
 */
object ExtraAudioSources {

    private const val SAAVN_API = "https://www.jiosaavn.com/api.php"
    private const val SAAVN_MEDIA_KEY = "38346591"
    private const val MONOCHROME_SERVER = "https://tracks.monochrome.st"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    private val BITRATE_PATTERN = Regex("_(12|48|96|160|320)\\.(mp4|m4a|aac|mp3)(?=[?#]|$)", RegexOption.IGNORE_CASE)
    private val TOKEN_SPLIT = Regex("[^\\p{L}\\p{Nd}]+")

    private fun buildClient(): OkHttpClient {
        return StreamNetworkConfig.applyToOkHttp(
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
        ).build()
    }

    internal fun buildSearchQuery(title: String, artist: String): String {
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

    internal fun parseJioSaavnCandidate(jsonBody: String, expectedTitle: String): ParsedSaavnCandidate? {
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
                return@runCatching ParsedSaavnCandidate(url = decrypted, has320Kbps = has320)
            }
            null
        }.getOrNull()
    }

    suspend fun testJioSaavn(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "$SAAVN_API?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=android&p=1&n=1&q=test"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .header("Cookie", "explicit_content=1")
                .build()
            buildClient().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                "JioSaavn reachable (AAC up to 320 kbps)"
            }
        }
    }

    suspend fun testMonochrome(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "$MONOCHROME_SERVER/search/tracks?q=test&limit=1"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .build()
            buildClient().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                "Monochrome reachable (Lossless FLAC)"
            }
        }
    }

    suspend fun resolveStream(
        title: String,
        artist: String,
        enableMonochrome: Boolean,
        enableJioSaavn: Boolean
    ): ExtraStreamResult? = withContext(Dispatchers.IO) {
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

    private fun resolveMonochrome(query: String, expectedTitle: String): ExtraStreamResult? {
        return runCatching {
            val client = buildClient()
            val url = "$MONOCHROME_SERVER/search/tracks?q=${encodeQuery(query)}&limit=5"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .build()
            val body = client.newCall(req).execute().use { resp ->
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
            val probeOk = client.newCall(probeReq).execute().use { it.isSuccessful }
            if (!probeOk) return@runCatching null

            ExtraStreamResult(
                url = streamUrl,
                sourceName = "Monochrome",
                qualityLabel = "FLAC Lossless",
                codec = "FLAC"
            )
        }.getOrNull()
    }

    private fun resolveJioSaavn(query: String, expectedTitle: String): ExtraStreamResult? {
        return runCatching {
            val client = buildClient()
            val url = "$SAAVN_API?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=android&p=1&n=5&q=${encodeQuery(query)}"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .header("Cookie", "explicit_content=1")
                .build()
            val body = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()
            } ?: return@runCatching null

            val candidate = parseJioSaavnCandidate(body, expectedTitle) ?: return@runCatching null
            val finalUrl = if (candidate.has320Kbps) {
                upgradeSaavnBitrate(client, candidate.url)
            } else {
                candidate.url
            }
            val actual320 = finalUrl.contains("_320.", ignoreCase = true)

            ExtraStreamResult(
                url = finalUrl,
                sourceName = "JioSaavn",
                qualityLabel = if (actual320) "AAC 320" else "AAC 160",
                codec = "AAC"
            )
        }.getOrNull()
    }

    private fun upgradeSaavnBitrate(client: OkHttpClient, originalUrl: String): String {
        val candidate = candidateBitrateUrl(originalUrl, 320) ?: return originalUrl
        if (candidate == originalUrl) return originalUrl
        val probeReq = Request.Builder()
            .url(candidate)
            .header("User-Agent", USER_AGENT)
            .header("Range", "bytes=0-1")
            .build()
        val ok = runCatching { client.newCall(probeReq).execute().use { it.isSuccessful } }.getOrDefault(false)
        return if (ok) candidate else originalUrl
    }

    private fun encodeQuery(text: String): String =
        URLEncoder.encode(text, "UTF-8").replace("+", "%20")
}
