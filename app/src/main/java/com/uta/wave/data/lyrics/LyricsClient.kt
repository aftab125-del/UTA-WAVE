package com.uta.wave.data.lyrics

import android.content.Context
import com.uta.wave.core.metadata.MetadataCleaner
import com.uta.wave.data.innertube.LyricLine
import com.uta.wave.data.innertube.LyricsResult
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.lyrics.providers.BetterLyricsProvider
import com.uta.wave.data.lyrics.providers.KuGouLyricsProvider
import com.uta.wave.data.lyrics.providers.PaxsenixLyricsProvider
import com.uta.wave.data.lyrics.providers.SimpMusicLyricsProvider
import com.uta.wave.data.lyrics.providers.UnisonLyricsProvider
import com.uta.wave.data.lyrics.providers.YouLyPlusLyricsProvider
import com.uta.wave.data.lyrics.providers.YouTubeMusicLyricsProvider
import com.uta.wave.data.lyrics.providers.YouTubeSubtitleLyricsProvider
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class LyricsClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
) {
    private val lrcLibProvider = LrcLibLyricsProvider(client)
    private val providerMap: Map<String, KeylessLyricsProvider> = mapOf(
        "YouLyPlus" to YouLyPlusLyricsProvider(),
        "Paxsenix" to PaxsenixLyricsProvider(),
        "BetterLyrics" to BetterLyricsProvider(),
        "Unison" to UnisonLyricsProvider(),
        "SimpMusic" to SimpMusicLyricsProvider(),
        "LrcLib" to lrcLibProvider,
        "KuGou" to KuGouLyricsProvider(),
        "YouTubeSubtitle" to YouTubeSubtitleLyricsProvider(),
        "YouTubeMusic" to YouTubeMusicLyricsProvider()
    )

    companion object {
        private const val LRCLIB_API_URL = "https://lrclib.net/api/get"
        private val memoryCache = ConcurrentHashMap<String, LyricsResult>()

        @Volatile
        private var appContext: Context? = null

        fun init(context: Context) {
            appContext = context.applicationContext
        }

        fun getCachedLyrics(title: String, artist: String): LyricsResult? {
            return memoryCache[cacheKey(title, artist)]
        }

        internal fun cacheKey(title: String, artist: String): String {
            return "${title.trim().lowercase(Locale.ROOT)}|${artist.trim().lowercase(Locale.ROOT)}"
        }
    }

    suspend fun getLyrics(
        title: String,
        artist: String,
        durationSeconds: Int = 0,
        videoId: String? = null,
        album: String? = null,
        context: Context? = null,
        trackId: String? = null,
        bypassCustomOverride: Boolean = false
    ): LyricsResult = withContext(Dispatchers.IO) {
        val ctx = context?.applicationContext ?: appContext
        if (!bypassCustomOverride && ctx != null) {
            val customEdit = LocalDatabase.getInstance(ctx).getSongCustomEditSync(
                trackId = trackId.orEmpty(),
                videoId = videoId
            )
            val customLrcText = customEdit?.customLrc
            if (!customLrcText.isNullOrBlank()) {
                CustomLyricsHelper.parseCustomLrcToResult(customLrcText)?.let { custom ->
                    return@withContext custom
                }
            }
        }

        val cleaned = MetadataCleaner.clean(title, artist)
        val cleanTitle = cleaned.cleanTitle.ifBlank { cleanSearchQuery(title) }
        val cleanArtist = cleaned.primaryArtist.ifBlank { cleanSearchQuery(artist) }

        val exactKey = cacheKey(title, artist)
        val cleanKey = cacheKey(cleanTitle, cleanArtist)
        memoryCache[exactKey]?.let { return@withContext it }
        memoryCache[cleanKey]?.let { return@withContext it }

        val prefs = ctx?.let { UserPreferences.getInstance(it).currentSettings }
        val providerOrder = LyricsProviderRegistry.deserializeOrder(prefs?.lyricsProviderOrder.orEmpty())
        val disabledProviders = LyricsProviderRegistry.deserializeDisabledSet(prefs?.disabledLyricsProviders.orEmpty())

        val query = LyricsQuery(
            title = cleanTitle,
            artist = cleanArtist,
            durationSeconds = durationSeconds,
            album = album?.takeIf { it.isNotBlank() },
            videoId = videoId?.takeIf { it.isNotBlank() }
        )

        var plainFallback: LyricsResult? = null

        for (providerId in providerOrder) {
            if (providerId in disabledProviders) continue
            val provider = providerMap[providerId] ?: continue
            val result = withTimeoutOrNull(9_000L) {
                runCatching { provider.fetchLyrics(query) }.getOrNull()
            } ?: continue

            if (result.lines.isEmpty()) continue

            if (result.isSynced || result.hasWordSync) {
                cacheResult(exactKey, cleanKey, result)
                AppLogger.i("🎼 Lyrics resolved via ${result.provider} (wordSync=${result.hasWordSync}) for \"$cleanTitle\"")
                return@withContext result
            } else if (plainFallback == null) {
                plainFallback = result
            }
        }

        plainFallback?.let { plain ->
            cacheResult(exactKey, cleanKey, plain)
            AppLogger.i("🎼 Plain lyrics resolved via ${plain.provider} for \"$cleanTitle\"")
            return@withContext plain
        }

        emptyLyrics()
    }

    private fun cacheResult(exactKey: String, cleanKey: String, result: LyricsResult) {
        if (memoryCache.size > 250) memoryCache.clear()
        memoryCache[exactKey] = result
        memoryCache[cleanKey] = result
    }

    private inner class LrcLibLyricsProvider(
        private val httpClient: OkHttpClient
    ) : KeylessLyricsProvider {
        override val id: String = "LrcLib"
        override val displayName: String = "LrcLib"

        override suspend fun fetchLyrics(query: LyricsQuery): LyricsResult? {
            val urlBuilder = LRCLIB_API_URL.toHttpUrlOrNull()?.newBuilder() ?: return null
            urlBuilder.addQueryParameter("track_name", query.title)
            urlBuilder.addQueryParameter("artist_name", query.artist)
            if (query.durationSeconds > 0) {
                urlBuilder.addQueryParameter("duration", query.durationSeconds.toString())
            }
            if (!query.album.isNullOrBlank()) {
                urlBuilder.addQueryParameter("album_name", query.album)
            }

            val request = Request.Builder()
                .url(urlBuilder.build())
                .addHeader("User-Agent", "UTA-wave/1.1 (Android; https://github.com/aftab125-del/UTA-VERSE)")
                .get()
                .build()

            return runCatching {
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@runCatching null
                    val body = response.body?.string() ?: return@runCatching null
                    val json = JSONObject(body)
                    val syncedLyrics = json.optString("syncedLyrics", "").trim()
                    val plainLyrics = json.optString("plainLyrics", "").trim()

                    if (syncedLyrics.isNotBlank()) {
                        val lines = LyricsParsers.parseRichLrcToLines(syncedLyrics)
                        if (lines.isNotEmpty()) {
                            return@runCatching LyricsResult(
                                lines = lines,
                                isSynced = true,
                                plainText = plainLyrics.ifBlank { lines.joinToString("\n") { it.text } },
                                provider = "LrcLib",
                                hasWordSync = lines.any { it.words.isNotEmpty() }
                            )
                        }
                    }

                    if (plainLyrics.isNotBlank()) {
                        val plainLines = LyricsParsers.parsePlainTextToLines(plainLyrics)
                        if (plainLines.isNotEmpty()) {
                            return@runCatching LyricsResult(
                                lines = plainLines,
                                isSynced = false,
                                plainText = plainLyrics,
                                provider = "LrcLib",
                                hasWordSync = false
                            )
                        }
                    }
                    null
                }
            }.getOrNull()
        }
    }

    private fun cleanSearchQuery(text: String): String {
        return text
            .replace(Regex("(?i)\\[official.*?video\\]"), "")
            .replace(Regex("(?i)\\(official.*?video\\)"), "")
            .replace(Regex("(?i)\\[official.*?audio\\]"), "")
            .replace(Regex("(?i)\\(official.*?audio\\)"), "")
            .replace(Regex("(?i)\\[lyrics?\\]"), "")
            .replace(Regex("(?i)\\(lyrics?\\)"), "")
            .replace(Regex("(?i)ft\\..*"), "")
            .replace(Regex("(?i)feat\\..*"), "")
            .trim()
    }

    private fun emptyLyrics() = LyricsResult(
        lines = emptyList(),
        isSynced = false,
        plainText = "No lyrics found for this track.",
        provider = "None"
    )
}
