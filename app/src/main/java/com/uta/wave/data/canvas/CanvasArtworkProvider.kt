package com.uta.wave.data.canvas

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object CanvasArtworkProvider {

    private const val TIDAL_BASE_URL = "https://api.tidal.com/v1/"
    private const val TIDAL_TOKEN = "vNVdglQOjFJJGG2U"
    private const val CACHE_TTL_MS = 1000L * 60 * 60 * 24 // 24 hours
    private const val NEGATIVE_CACHE_TTL_MS = 1000L * 60 * 10 // 10 minutes in-memory only
    private const val CACHE_SCHEMA_VERSION = 4

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .build()
    }

    private val memCache = ConcurrentHashMap<String, CacheEntry>()
    private val keyLocks = ConcurrentHashMap<String, Mutex>()

    private data class CacheEntry(
        val artwork: CanvasArtwork?,
        val expiresAtMs: Long
    )

    fun normalizeCanvasSongTitle(raw: String): String {
        val cleaned = com.uta.wave.core.metadata.MetadataCleaner.clean(raw)
        return cleaned.cleanTitle.lowercase(Locale.ROOT).trim()
    }

    fun normalizeCanvasArtistName(raw: String): String {
        val cleaned = com.uta.wave.core.metadata.MetadataCleaner.clean("", raw)
        return cleaned.primaryArtist.ifBlank { cleaned.cleanArtist }.lowercase(Locale.ROOT).trim()
    }

    suspend fun getCanvas(
        context: Context,
        mediaId: String,
        title: String,
        artist: String,
        album: String? = null,
        durationSeconds: Int? = null
    ): CanvasArtwork? = withContext(Dispatchers.IO) {
        if (title.isBlank()) return@withContext null

        val cacheFileName = CanvasPlaybackSupport.safeCacheFileName(mediaId, title, artist)
        val lock = keyLocks.getOrPut(cacheFileName) { Mutex() }

        lock.withLock {
            val nowMs = System.currentTimeMillis()

            // 1. Memory Cache (positive entries & short-lived verified empty misses)
            memCache[cacheFileName]?.let { entry ->
                if (entry.expiresAtMs > nowMs) {
                    return@withLock entry.artwork
                }
                memCache.remove(cacheFileName)
            }

            // 2. Disk Cache (positive entries only, schema & TTL validated)
            val diskFile = File(context.cacheDir, cacheFileName)
            if (diskFile.exists() && diskFile.length() > 0L) {
                try {
                    val json = JSONObject(diskFile.readText())
                    val schemaVersion = json.optInt("schemaVersion", 1)
                    val expiresAtMs = json.optLong("expiresAtMs", 0L)
                    val artwork = CanvasArtwork(
                        name = json.optString("name").takeIf { it.isNotBlank() },
                        artist = json.optString("artist").takeIf { it.isNotBlank() },
                        albumName = json.optString("albumName").takeIf { it.isNotBlank() },
                        videoUrl = json.optString("videoUrl").takeIf { it.isNotBlank() },
                        animated = json.optString("animated").takeIf { it.isNotBlank() },
                        source = json.optString("source").takeIf { it.isNotBlank() },
                        clipStartMs = json.optLong("clipStartMs", -1L).takeIf { it >= 0L },
                        clipEndMs = json.optLong("clipEndMs", -1L).takeIf { it > 0L }
                    )
                    if (schemaVersion >= CACHE_SCHEMA_VERSION &&
                        CanvasPlaybackSupport.isCacheEntryValid(artwork, expiresAtMs, nowMs)
                    ) {
                        memCache[cacheFileName] = CacheEntry(artwork, expiresAtMs)
                        return@withLock artwork
                    }
                    diskFile.delete()
                } catch (_: Exception) {
                    runCatching { diskFile.delete() }
                }
            }

            // 3. Keyless Multi-Source Cascade: Tidal -> Apple Music HLS Motion -> ArchiveTune
            val tidalOutcome = searchTidalCanvas(title, artist, album)
            var found = tidalOutcome.artwork
            var anyNetworkFailure = tidalOutcome.networkFailed

            if (found == null) {
                val appleOutcome = AppleMusicCanvasProvider.getBySongArtistResult(
                    song = title,
                    artist = artist,
                    album = album
                )
                found = appleOutcome.artwork
                anyNetworkFailure = anyNetworkFailure || appleOutcome.networkFailed
            }

            if (found == null) {
                val archiveOutcome = ArchiveTuneCanvasProvider.getBySongArtistResult(
                    song = title,
                    artist = artist,
                    album = album,
                    durationSeconds = durationSeconds
                )
                found = archiveOutcome.artwork
                anyNetworkFailure = anyNetworkFailure || archiveOutcome.networkFailed
            }

            if (found == null) {
                val youtubeOutcome = YouTubeVideoCanvasProvider.getCanvasForTrack(
                    mediaId = mediaId,
                    title = title,
                    artist = artist,
                    durationSeconds = durationSeconds?.toLong()
                )
                found = youtubeOutcome.artwork
                anyNetworkFailure = anyNetworkFailure || youtubeOutcome.networkFailed
            }

            if (found != null && !found.preferredAnimationUrl.isNullOrBlank()) {
                val expiresAtMs = nowMs + CACHE_TTL_MS
                memCache[cacheFileName] = CacheEntry(found, expiresAtMs)
                try {
                    val json = JSONObject().apply {
                        put("schemaVersion", CACHE_SCHEMA_VERSION)
                        put("expiresAtMs", expiresAtMs)
                        put("name", found.name.orEmpty())
                        put("artist", found.artist.orEmpty())
                        put("albumName", found.albumName.orEmpty())
                        put("videoUrl", found.videoUrl.orEmpty())
                        put("animated", found.animated.orEmpty())
                        put("source", found.source.orEmpty())
                        found.clipStartMs?.let { put("clipStartMs", it) }
                        found.clipEndMs?.let { put("clipEndMs", it) }
                    }
                    diskFile.writeText(json.toString())
                } catch (_: Exception) {
                    // ignore disk write errors
                }
            } else if (!anyNetworkFailure) {
                // Cache confirmed empty lookup briefly in memory only; never poison disk cache.
                memCache[cacheFileName] = CacheEntry(null, nowMs + NEGATIVE_CACHE_TTL_MS)
            }

            found
        }
    }

    suspend fun getAlbumOrArtistCanvas(
        albumOrTopSong: String,
        artist: String
    ): CanvasArtwork? = withContext(Dispatchers.IO) {
        if (artist.isBlank()) return@withContext null
        AppleMusicCanvasProvider.getByAlbumArtist(albumOrTopSong, artist)
            ?: if (albumOrTopSong.isNotBlank()) {
                ArchiveTuneCanvasProvider.getBySongArtistResult(albumOrTopSong, artist).artwork
            } else null
    }

    private fun searchTidalCanvas(
        song: String,
        artist: String,
        album: String?
    ): CanvasProviderOutcome {
        val normSong = normalizeCanvasSongTitle(song)
        val normArtist = normalizeCanvasArtistName(artist)

        val query = if (!album.isNullOrBlank()) "$album $artist $song" else "$artist $song"
        val encodedQuery = java.net.URLEncoder.encode(query, "UTF-8")
        val url = "${TIDAL_BASE_URL}search?query=$encodedQuery&limit=10&types=TRACKS&countryCode=US"

        val request = Request.Builder()
            .url(url)
            .addHeader("X-Tidal-Token", TIDAL_TOKEN)
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return CanvasProviderOutcome(networkFailed = true)
                }
                val bodyStr = response.body?.string() ?: return CanvasProviderOutcome(networkFailed = true)
                val root = JSONObject(bodyStr)
                val tracks = root.optJSONObject("tracks") ?: return CanvasProviderOutcome()
                val items = tracks.optJSONArray("items") ?: return CanvasProviderOutcome()

                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val title = item.optString("title", "")

                    val normResultTitle = normalizeCanvasSongTitle(title)
                    val titleMatches = normResultTitle.contains(normSong) || normSong.contains(normResultTitle)

                    val artistsArray = item.optJSONArray("artists")
                    var primaryArtist = item.optJSONObject("artist")?.optString("name", "") ?: ""
                    if (primaryArtist.isBlank() && artistsArray != null && artistsArray.length() > 0) {
                        primaryArtist = artistsArray.optJSONObject(0)?.optString("name", "") ?: ""
                    }
                    val normResultArtist = normalizeCanvasArtistName(primaryArtist)
                    val artistMatches = normArtist.isBlank() ||
                        normResultArtist.contains(normArtist) ||
                        normArtist.contains(normResultArtist)

                    val albumObj = item.optJSONObject("album")
                    val videoCover = albumObj?.optString("videoCover", "")?.takeIf { it.isNotBlank() }
                        ?: item.optString("videoCover", "").takeIf { it.isNotBlank() }

                    if (!videoCover.isNullOrBlank() && (titleMatches || artistMatches)) {
                        val videoUrl = formatTidalVideoUrl(videoCover)
                        if (videoUrl != null) {
                            return CanvasProviderOutcome(
                                artwork = CanvasArtwork(
                                    name = title,
                                    artist = primaryArtist,
                                    albumName = albumObj?.optString("title"),
                                    videoUrl = videoUrl,
                                    animated = videoUrl,
                                    source = "TIDAL"
                                )
                            )
                        }
                    }
                }
                CanvasProviderOutcome()
            }
        } catch (_: Exception) {
            CanvasProviderOutcome(networkFailed = true)
        }
    }

    private fun formatTidalVideoUrl(id: String): String? {
        val parts = id.split("-")
        if (parts.size != 5) return null
        return "https://resources.tidal.com/videos/${parts[0]}/${parts[1]}/${parts[2]}/${parts[3]}/${parts[4]}/1280x1280.mp4"
    }
}
