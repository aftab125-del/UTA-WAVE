package com.uta.wave.data.canvas

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object ArchiveTuneCanvasProvider {

    private const val BASE_URL = "https://artwork-archivetune.koiiverse.cloud/"
    private const val CACHE_TTL_MS = 60_000L

    private data class CacheEntry(
        val value: CanvasArtwork?,
        val expiresAtMs: Long
    )

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private val memCache = ConcurrentHashMap<String, CacheEntry>()

    suspend fun getBySongArtistResult(
        song: String,
        artist: String,
        album: String? = null,
        durationSeconds: Int? = null
    ): CanvasProviderOutcome = withContext(Dispatchers.IO) {
        if (song.isBlank() || artist.isBlank()) return@withContext CanvasProviderOutcome()

        val key = listOf("sa", song, artist, album.orEmpty(), durationSeconds?.toString().orEmpty())
            .joinToString("|") { it.trim().lowercase(Locale.ROOT) }

        val now = System.currentTimeMillis()
        memCache[key]?.let { entry ->
            if (entry.expiresAtMs > now) {
                return@withContext CanvasProviderOutcome(artwork = entry.value)
            }
            memCache.remove(key)
        }

        val urlBuilder = BASE_URL.toHttpUrl().newBuilder()
            .addQueryParameter("s", song)
            .addQueryParameter("a", artist)
        if (!album.isNullOrBlank()) {
            urlBuilder.addQueryParameter("al", album)
        }
        if (durationSeconds != null && durationSeconds > 0) {
            urlBuilder.addQueryParameter("d", durationSeconds.toString())
        }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .build()

        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext CanvasProviderOutcome(networkFailed = true)
                }
                val body = response.body?.string() ?: return@withContext CanvasProviderOutcome()
                val artwork = parseResponse(body)
                if (artwork != null) {
                    memCache[key] = CacheEntry(artwork, now + CACHE_TTL_MS)
                }
                CanvasProviderOutcome(artwork = artwork)
            }
        } catch (_: Exception) {
            CanvasProviderOutcome(networkFailed = true)
        }
    }

    internal fun parseResponse(jsonStr: String): CanvasArtwork? {
        if (jsonStr.isBlank()) return null
        return runCatching {
            val json = JSONObject(jsonStr)
            val animated = json.optString("animated").takeIf { it.isNotBlank() }
            val videoUrl = json.optString("videoUrl").takeIf { it.isNotBlank() }
            if (animated == null && videoUrl == null) return@runCatching null

            CanvasArtwork(
                name = json.optString("name").takeIf { it.isNotBlank() },
                artist = json.optString("artist").takeIf { it.isNotBlank() },
                albumName = json.optString("albumId").takeIf { it.isNotBlank() },
                videoUrl = videoUrl,
                animated = animated ?: videoUrl,
                source = "ARCHIVETUNE"
            )
        }.getOrNull()
    }
}
