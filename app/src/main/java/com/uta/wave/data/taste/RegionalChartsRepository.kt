package com.uta.wave.data.taste

import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ChartRegion(
    val code: String,
    val label: String,
    val appleStorefront: String,
    val youtubeCountry: String
)

enum class ChartSource(val label: String) {
    APPLE_MUSIC_TOP_100("Apple Music Top 100"),
    YOUTUBE_MUSIC_CHARTS("YouTube Music Charts")
}

data class ChartFeedResult(
    val source: ChartSource,
    val region: ChartRegion,
    val tracks: List<TrackItem>,
    val isFallbackUsed: Boolean = false
)

object RegionalChartsParser {

    val SUPPORTED_REGIONS: List<ChartRegion> = listOf(
        ChartRegion("GLOBAL", "Global", "us", "US"),
        ChartRegion("US", "United States", "us", "US"),
        ChartRegion("IN", "India", "in", "IN"),
        ChartRegion("JP", "Japan", "jp", "JP"),
        ChartRegion("GB", "United Kingdom", "gb", "GB"),
        ChartRegion("KR", "South Korea", "kr", "KR"),
        ChartRegion("DE", "Germany", "de", "DE"),
        ChartRegion("CA", "Canada", "ca", "CA"),
        ChartRegion("BR", "Brazil", "br", "BR"),
        ChartRegion("AU", "Australia", "au", "AU"),
        ChartRegion("FR", "France", "fr", "FR")
    )

    fun regionForCode(code: String): ChartRegion {
        val norm = code.uppercase(Locale.ROOT).trim()
        return SUPPORTED_REGIONS.firstOrNull { it.code == norm } ?: SUPPORTED_REGIONS.first()
    }

    /**
     * Parses Apple Marketing Tools RSS v2 top-songs JSON:
     * `https://rss.marketingtools.apple.com/api/v2/{storefront}/music/most-played/100/songs.json`
     */
    fun parseAppleMarketingToolsRssJson(rawJson: String): List<TrackItem> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            val results = JSONObject(rawJson)
                .optJSONObject("feed")
                ?.optJSONArray("results") ?: return@runCatching emptyList()

            val tracks = ArrayList<TrackItem>(results.length())
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val id = item.optString("id", "").trim()
                val title = item.optString("name", "").trim()
                val artist = item.optString("artistName", "").trim()
                if (id.isBlank() || title.isBlank() || artist.isBlank()) continue

                val rawThumb = item.optString("artworkUrl100", "").trim()
                val artworkUrl = rawThumb
                    .replace("100x100bb", "512x512bb")
                    .replace("100x100", "512x512")

                val contentRating = item.optString("contentAdvisoryRating", "")
                tracks.add(
                    TrackItem(
                        id = "apple:$id",
                        videoId = "apple:$id",
                        title = title,
                        artist = artist,
                        album = item.optString("collectionName", "").takeIf { it.isNotBlank() },
                        artworkUrl = artworkUrl,
                        durationSeconds = 0,
                        isExplicit = contentRating.equals("Explicit", ignoreCase = true)
                    )
                )
            }
            tracks
        }.getOrDefault(emptyList())
    }

    /**
     * Parses legacy iTunes RSS Top Songs feed:
     * `https://itunes.apple.com/{storefront}/rss/topsongs/limit=50/json`
     */
    fun parseITunesRssFallbackJson(rawJson: String): List<TrackItem> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            val entries = JSONObject(rawJson)
                .optJSONObject("feed")
                ?.optJSONArray("entry") ?: return@runCatching emptyList()

            val tracks = ArrayList<TrackItem>(entries.length())
            for (i in 0 until entries.length()) {
                val entry = entries.optJSONObject(i) ?: continue
                val title = entry.optJSONObject("im:name")?.optString("label", "")?.trim().orEmpty()
                val artist = entry.optJSONObject("im:artist")?.optString("label", "")?.trim().orEmpty()
                val id = entry.optJSONObject("id")
                    ?.optJSONObject("attributes")
                    ?.optString("im:id", "")
                    ?.trim()
                    .orEmpty()
                if (id.isBlank() || title.isBlank() || artist.isBlank()) continue

                val images = entry.optJSONArray("im:image")
                val rawThumb = if (images != null && images.length() > 0) {
                    images.optJSONObject(images.length() - 1)?.optString("label", "").orEmpty()
                } else ""
                val artworkUrl = rawThumb.replace(Regex("\\d+x\\d+bb"), "512x512bb")
                val albumTitle = entry.optJSONObject("im:collection")
                    ?.optJSONObject("im:name")
                    ?.optString("label", "")
                    ?.takeIf { it.isNotBlank() }

                tracks.add(
                    TrackItem(
                        id = "apple:$id",
                        videoId = "apple:$id",
                        title = title,
                        artist = artist,
                        album = albumTitle,
                        artworkUrl = artworkUrl,
                        durationSeconds = 0
                    )
                )
            }
            tracks
        }.getOrDefault(emptyList())
    }
}

class RegionalChartsRepository(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build(),
    private val innerTubeClient: InnerTubeClient = InnerTubeClient()
) {

    suspend fun fetchCharts(
        source: ChartSource,
        countryCode: String,
        hiddenTrackIds: Set<String> = emptySet(),
        excludedArtists: Set<String> = emptySet(),
        skipCounts: Map<String, Int> = emptyMap()
    ): ChartFeedResult = withContext(Dispatchers.IO) {
        val region = RegionalChartsParser.regionForCode(countryCode)
        var fallbackUsed = false

        val rawTracks = when (source) {
            ChartSource.APPLE_MUSIC_TOP_100 -> {
                fetchAppleTopSongs(region.appleStorefront).ifEmpty {
                    fallbackUsed = true
                    innerTubeClient.getTrending(region.youtubeCountry)
                }
            }
            ChartSource.YOUTUBE_MUSIC_CHARTS -> {
                innerTubeClient.getTrending(region.youtubeCountry)
            }
        }

        val filtered = ExclusionFilter.filterTracks(
            tracks = rawTracks,
            hiddenTrackIds = hiddenTrackIds,
            excludedArtists = excludedArtists,
            skipCounts = skipCounts
        )

        ChartFeedResult(
            source = source,
            region = region,
            tracks = filtered,
            isFallbackUsed = fallbackUsed
        )
    }

    private fun fetchAppleTopSongs(storefront: String): List<TrackItem> {
        val primaryUrl = "https://rss.marketingtools.apple.com/api/v2/$storefront/music/most-played/100/songs.json"
        val primary = requestJson(primaryUrl)?.let { RegionalChartsParser.parseAppleMarketingToolsRssJson(it) }.orEmpty()
        if (primary.isNotEmpty()) return primary

        val legacyUrl = "https://itunes.apple.com/$storefront/rss/topsongs/limit=50/json"
        return requestJson(legacyUrl)?.let { RegionalChartsParser.parseITunesRssFallbackJson(it) }.orEmpty()
    }

    private fun requestJson(url: String): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "UTA-Wave/1.0 (Android Music Player)")
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    AppLogger.w("Regional chart HTTP ${resp.code} for $url")
                    return null
                }
                resp.body?.string()
            }
        } catch (e: Exception) {
            AppLogger.w("Regional chart fetch failed ($url): ${e.message}")
            null
        }
    }
}
