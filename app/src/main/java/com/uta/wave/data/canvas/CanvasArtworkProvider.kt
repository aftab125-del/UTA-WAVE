package com.uta.wave.data.canvas

import android.content.Context
import com.uta.wave.data.spotify.SpotifySessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

object CanvasArtworkProvider {

    private const val NEGATIVE_CACHE_TTL_MS = 1000L * 60 * 10 // 10 minutes in-memory only
    private const val CACHE_SCHEMA_VERSION = 5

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
        durationSeconds: Int? = null,
        allowYouTubeMvFallback: Boolean = true
    ): CanvasArtwork? = withContext(Dispatchers.IO) {
        if (title.isBlank()) return@withContext null

        val baseFileKey = CanvasPlaybackSupport.safeCacheFileName(mediaId, title, artist)
        val memKey = "$baseFileKey|mv=${if (allowYouTubeMvFallback) 1 else 0}"
        val lock = keyLocks.getOrPut(baseFileKey) { Mutex() }

        lock.withLock {
            val nowMs = System.currentTimeMillis()

            // 1. Memory Cache
            memCache[memKey]?.let { entry ->
                if (entry.expiresAtMs > nowMs) {
                    return@withLock entry.artwork
                }
                memCache.remove(memKey)
            }

            // 2. Disk Cache (schema v5, ignores YT MV clip if fallback disabled)
            val diskFile = File(context.cacheDir, baseFileKey)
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
                        tallVideoUrl = json.optString("tallVideoUrl").takeIf { it.isNotBlank() },
                        source = json.optString("source").takeIf { it.isNotBlank() },
                        clipStartMs = json.optLong("clipStartMs", -1L).takeIf { it >= 0L },
                        clipEndMs = json.optLong("clipEndMs", -1L).takeIf { it > 0L }
                    )
                    if (schemaVersion >= CACHE_SCHEMA_VERSION &&
                        CanvasPlaybackSupport.isCacheEntryValid(artwork, expiresAtMs, nowMs)
                    ) {
                        if (!artwork.isYouTubeSnippet || allowYouTubeMvFallback) {
                            memCache[memKey] = CacheEntry(artwork, expiresAtMs)
                            return@withLock artwork
                        }
                    } else {
                        diskFile.delete()
                    }
                } catch (_: Exception) {
                    runCatching { diskFile.delete() }
                }
            }

            // 3. Echo-aligned Multi-Source Cascade (all keyless):
            //    Apple Music Album -> Spotify sp_dc Canvas -> Apple Music Song -> optional YouTube MV clip
            val normTitle = normalizeCanvasSongTitle(title)
            val normArtist = normalizeCanvasArtistName(artist)
            val variants = CanvasPlaybackSupport.buildTitleArtistVariants(
                rawTitle = title,
                rawArtist = artist,
                normalizedTitle = normTitle,
                normalizedArtist = normArtist
            )
            val storefront = AppleMusicCanvasProvider.defaultStorefront()
            val cleanAlbum = album?.trim()?.takeIf { it.isNotBlank() }

            var found: CanvasArtwork? = null
            var anyNetworkFailure = false

            // 3a. Apple Music Album motion first (when album metadata is available)
            if (!cleanAlbum.isNullOrBlank()) {
                val artistCandidates = variants.map { it.second }.filter { it.isNotBlank() }.distinct()
                for (artistCand in artistCandidates) {
                    val outcome = AppleMusicCanvasProvider.getByAlbumArtistResult(
                        album = cleanAlbum,
                        artist = artistCand,
                        storefront = storefront
                    )
                    anyNetworkFailure = anyNetworkFailure || outcome.networkFailed
                    val candidate = outcome.artwork
                    if (candidate != null && !candidate.preferredAnimationUrl.isNullOrBlank() &&
                        validateMatch(title, artist, cleanAlbum, candidate)
                    ) {
                        found = candidate
                        break
                    }
                }
            }

            // 3b. Spotify vertical track Canvas (keyless via connected sp_dc session)
            if (found == null) {
                val spotifyMgr = SpotifySessionManager.getInstance(context)
                for ((s, a) in variants) {
                    val spotifyUrl = spotifyMgr.getCanvasForSong(s, a)
                    if (!spotifyUrl.isNullOrBlank()) {
                        found = CanvasArtwork(
                            name = s,
                            artist = a,
                            albumName = cleanAlbum,
                            animated = spotifyUrl,
                            tallVideoUrl = spotifyUrl,
                            source = "SPOTIFY"
                        )
                        break
                    }
                }
            }

            // 3c. Apple Music Song motion lookup across title/artist variants
            if (found == null) {
                for ((s, a) in variants) {
                    if (a.isBlank()) continue
                    val outcome = AppleMusicCanvasProvider.getBySongArtistResult(
                        song = s,
                        artist = a,
                        album = cleanAlbum,
                        storefront = storefront
                    )
                    anyNetworkFailure = anyNetworkFailure || outcome.networkFailed
                    val candidate = outcome.artwork
                    if (candidate != null && !candidate.preferredAnimationUrl.isNullOrBlank() &&
                        validateMatch(title, artist, cleanAlbum, candidate)
                    ) {
                        found = candidate
                        break
                    }
                }
            }

            // 3d. Official YouTube Music Video center snippet fallback (when enabled)
            if (found == null && allowYouTubeMvFallback) {
                val youtubeOutcome = YouTubeVideoCanvasProvider.getCanvasForTrack(
                    mediaId = mediaId,
                    title = title,
                    artist = artist,
                    durationSeconds = durationSeconds?.toLong()
                )
                anyNetworkFailure = anyNetworkFailure || youtubeOutcome.networkFailed
                val candidate = youtubeOutcome.artwork
                if (candidate != null && !candidate.preferredAnimationUrl.isNullOrBlank()) {
                    found = candidate
                }
            }

            if (found != null && !found.preferredAnimationUrl.isNullOrBlank()) {
                val expiresAtMs = nowMs + CanvasPlaybackSupport.resolveCacheTtlMs(found.source)
                memCache[memKey] = CacheEntry(found, expiresAtMs)
                try {
                    val json = JSONObject().apply {
                        put("schemaVersion", CACHE_SCHEMA_VERSION)
                        put("expiresAtMs", expiresAtMs)
                        put("name", found.name.orEmpty())
                        put("artist", found.artist.orEmpty())
                        put("albumName", found.albumName.orEmpty())
                        put("videoUrl", found.videoUrl.orEmpty())
                        put("animated", found.animated.orEmpty())
                        put("tallVideoUrl", found.tallVideoUrl.orEmpty())
                        put("source", found.source.orEmpty())
                        found.clipStartMs?.let { put("clipStartMs", it) }
                        found.clipEndMs?.let { put("clipEndMs", it) }
                    }
                    diskFile.writeText(json.toString())
                } catch (_: Exception) {
                    // ignore disk write errors
                }
            } else if (!anyNetworkFailure) {
                // Brief memory-only miss cache; never poison disk cache.
                memCache[memKey] = CacheEntry(null, nowMs + NEGATIVE_CACHE_TTL_MS)
            }

            found
        }
    }

    suspend fun getAlbumOrArtistCanvas(
        albumOrTopSong: String,
        artist: String
    ): CanvasArtwork? = withContext(Dispatchers.IO) {
        if (artist.isBlank()) return@withContext null
        val cleanArtist = normalizeCanvasArtistName(artist).ifBlank { artist.trim() }
        val cleanTerm = normalizeCanvasSongTitle(albumOrTopSong).ifBlank { albumOrTopSong.trim() }
        AppleMusicCanvasProvider.getByAlbumArtist(cleanTerm, cleanArtist)
            ?: if (cleanTerm.isNotBlank()) {
                AppleMusicCanvasProvider.getBySongArtistResult(cleanTerm, cleanArtist).artwork
            } else null
    }

    private fun validateMatch(
        requestedTitle: String,
        requestedArtist: String,
        requestedAlbum: String?,
        artwork: CanvasArtwork
    ): Boolean {
        return CanvasPlaybackSupport.isCanvasMetadataMatch(
            requestedTitle = requestedTitle,
            requestedArtist = requestedArtist,
            requestedAlbum = requestedAlbum,
            artwork = artwork,
            normTitleFn = ::normalizeCanvasSongTitle,
            normArtistFn = ::normalizeCanvasArtistName
        )
    }
}
