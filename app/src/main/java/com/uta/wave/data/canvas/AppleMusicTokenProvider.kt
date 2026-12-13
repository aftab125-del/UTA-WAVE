package com.uta.wave.data.canvas

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.TimeUnit

object AppleMusicTokenProvider {
    private var cachedToken: String? = null
    private var tokenExpiryMs: Long = 0L
    private val mutex = Mutex()

    private const val FALLBACK_TOKEN =
        "eyJ0eXAiOiJKV1QiLCJhbGciOiJFUzI1NiIsImtpZCI6IldlYlBsYXlLaWQifQ.eyJpc3MiOiJBTVBXZWJQbGF5IiwiaWF0IjoxNzkzOTAwNzA4LCJleHAiOjE3OTk5NDg3MDgsInJvb3RfaHR0cHNfb3JpZ2luIjpbImFwcGxlLmNvbSJdfQ.7L-PYJHjO8PpFdhKS-OSkf_snyFvg5cq-JDERUs_N_UcUX9Vk0kf1WLatgDeEvhB_Arg1b5Tl-99G1v6hUwH0A"

    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val BUNDLE_REGEX = Regex("""/assets/index[^"'\s]*\.js""")
    private val TOKEN_REGEX = Regex("""eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+""")

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    suspend fun clearToken() {
        mutex.withLock {
            cachedToken = null
            tokenExpiryMs = 0L
        }
    }

    suspend fun getToken(): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            val now = System.currentTimeMillis()
            val existing = cachedToken
            if (!existing.isNullOrBlank() && tokenExpiryMs > now + 300_000L) {
                return@withLock existing
            }
            val live = runCatching { fetchLiveToken(now) }.getOrNull()
            if (live != null) {
                cachedToken = live.first
                tokenExpiryMs = live.second
                return@withLock live.first
            }
            cachedToken = FALLBACK_TOKEN
            tokenExpiryMs = now + 86_400_000L
            FALLBACK_TOKEN
        }
    }

    private fun fetchLiveToken(nowMs: Long): Pair<String, Long>? {
        val candidateUrls = listOf("https://music.apple.com/us/browse", "https://beta.music.apple.com")
        for (pageUrl in candidateUrls) {
            try {
                val htmlBody = httpGetText(pageUrl, acceptHtml = true) ?: continue
                val bundleMatch = BUNDLE_REGEX.find(htmlBody)?.value ?: continue
                val jsUrl = if (bundleMatch.startsWith("http")) {
                    bundleMatch
                } else {
                    "https://music.apple.com$bundleMatch"
                }
                val jsBody = httpGetText(jsUrl, acceptHtml = false) ?: continue
                val parsed = parseValidTokenFromJs(jsBody, nowMs)
                if (parsed != null) return parsed
            } catch (_: Exception) {
                continue
            }
        }
        return null
    }

    internal fun parseValidTokenFromJs(jsBody: String, nowMs: Long = System.currentTimeMillis()): Pair<String, Long>? {
        return TOKEN_REGEX
            .findAll(jsBody)
            .mapNotNull { match ->
                val candidate = match.value
                runCatching {
                    val parts = candidate.split('.')
                    if (parts.size != 3) return@runCatching null
                    val payloadBytes = Base64.getUrlDecoder().decode(parts[1])
                    val payloadJson = JSONObject(String(payloadBytes, Charsets.UTF_8))
                    val iss = payloadJson.optString("iss", "")
                    val expMs = payloadJson.optLong("exp", 0L) * 1000L
                    if (iss == "AMPWebPlay" && expMs > nowMs + 300_000L) {
                        candidate to expMs
                    } else {
                        null
                    }
                }.getOrNull()
            }
            .maxByOrNull { it.second }
    }

    private fun httpGetText(url: String, acceptHtml: Boolean): String? {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
        if (acceptHtml) {
            builder.header("Accept", "text/html")
        }
        return httpClient.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) return@use null
            response.body?.string()
        }
    }
}
