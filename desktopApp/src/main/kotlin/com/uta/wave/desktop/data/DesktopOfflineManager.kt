package com.uta.wave.desktop.data

import com.uta.wave.core.model.TrackItem
import com.uta.wave.desktop.audio.DesktopAudioCache
import com.uta.wave.desktop.audio.DesktopStreamDownloader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentLinkedQueue

data class DesktopDownloadedSong(
    val videoId: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val artworkUrl: String = "",
    val durationSeconds: Int = 0,
    val fileName: String,
    val mimeType: String = "audio/mp4",
    val codecLabel: String = "Audio",
    val audioQualityLabel: String = "Offline",
    val bitrateBps: Long = 0L,
    val sourceName: String = "Offline Download",
    val loudnessDb: Double? = null,
    val fileSizeBytes: Long = 0L,
    val downloadedAtMs: Long = System.currentTimeMillis(),
    val singleTrack: Boolean = true
) {
    fun toTrackItem(): TrackItem = TrackItem(
        id = videoId,
        videoId = videoId,
        title = title,
        artist = artist,
        album = album,
        artworkUrl = artworkUrl,
        durationSeconds = durationSeconds
    )
}

data class DesktopDownloadedCollection(
    val id: String,
    val name: String,
    val subtitle: String = "",
    val coverUrl: String? = null,
    val isAlbum: Boolean = false,
    val trackIds: List<String> = emptyList(),
    val addedAtMs: Long = System.currentTimeMillis()
)

data class DesktopOfflineState(
    val songs: List<DesktopDownloadedSong> = emptyList(),
    val collections: List<DesktopDownloadedCollection> = emptyList(),
    val activeVideoId: String? = null,
    val activeTitle: String = "",
    val activeProgress: Float = 0f,
    val queuedVideoIds: List<String> = emptyList(),
    val totalBytes: Long = 0L,
    val errorMessage: String? = null
)

private data class QueuedDownload(
    val track: TrackItem,
    val single: Boolean
)

/**
 * Manages permanent offline audio downloads under `%LOCALAPPDATA%\UTA-wave\downloads\`
 * with atomic manifest persistence, cache reuse, progress tracking, and collection support.
 */
class DesktopOfflineManager private constructor() {
    companion object {
        @Volatile
        private var INSTANCE: DesktopOfflineManager? = null

        fun getInstance(): DesktopOfflineManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: DesktopOfflineManager().also { INSTANCE = it }
            }
        }

        fun getDownloadsDir(): File {
            val localAppData = System.getenv("LOCALAPPDATA")
                ?: (System.getProperty("user.home") + File.separator + "AppData" + File.separator + "Local")
            val dir = File(localAppData, "UTA-wave${File.separator}downloads")
            if (!dir.exists()) dir.mkdirs()
            return dir
        }
    }

    private val lock = Any()
    private val dir = getDownloadsDir()
    private val manifestFile = File(dir, "library.json")
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val queue = ConcurrentLinkedQueue<QueuedDownload>()

    @Volatile
    var streamResolver: (suspend (TrackItem) -> DesktopStreamResult?)? = null

    private val songsMap = linkedMapOf<String, DesktopDownloadedSong>()
    private val collectionsMap = linkedMapOf<String, DesktopDownloadedCollection>()
    private var workerJob: Job? = null

    @Volatile
    private var activeId: String? = null

    @Volatile
    private var activeTrackTitle: String = ""

    @Volatile
    private var activeFraction: Float = 0f

    @Volatile
    private var cancelCurrentRequested: Boolean = false

    @Volatile
    private var lastError: String? = null

    private val _state = MutableStateFlow(DesktopOfflineState())
    val state: StateFlow<DesktopOfflineState> = _state.asStateFlow()

    init {
        loadManifest()
        publishState()
    }

    fun getDownloadedSong(videoId: String): DesktopDownloadedSong? = synchronized(lock) {
        val song = songsMap[videoId] ?: return null
        val file = File(dir, song.fileName)
        if (!file.exists() || file.length() < 4096L) {
            songsMap.remove(videoId)
            saveManifestLocked()
            return null
        }
        song
    }

    fun getDownloadedFile(videoId: String): File? {
        val song = getDownloadedSong(videoId) ?: return null
        return File(dir, song.fileName)
    }

    fun isDownloaded(videoId: String): Boolean = getDownloadedSong(videoId) != null

    fun isDownloadingOrQueued(videoId: String): Boolean {
        if (activeId == videoId) return true
        return queue.any { it.track.videoId == videoId }
    }

    fun downloadTrack(track: TrackItem, single: Boolean = true) {
        val vid = track.videoId.ifBlank { track.id }
        if (vid.isBlank()) return
        val normalized = track.copy(id = vid, videoId = vid)

        synchronized(lock) {
            val existing = getDownloadedSong(vid)
            if (existing != null) {
                if (single && !existing.singleTrack) {
                    songsMap[vid] = existing.copy(singleTrack = true)
                    saveManifestLocked()
                    publishStateLocked()
                }
                return
            }
            if (activeId == vid || queue.any { it.track.videoId == vid }) return
            queue.add(QueuedDownload(normalized, single))
            lastError = null
        }
        publishState()
        ensureWorkerRunning()
    }

    fun downloadCollection(
        id: String,
        name: String,
        subtitle: String = "",
        coverUrl: String? = null,
        isAlbum: Boolean = false,
        tracks: List<TrackItem>
    ) {
        if (id.isBlank() || tracks.isEmpty()) return
        val trackIds = tracks.mapNotNull { it.videoId.ifBlank { it.id }.takeIf { v -> v.isNotBlank() } }.distinct()
        if (trackIds.isEmpty()) return

        synchronized(lock) {
            val collection = DesktopDownloadedCollection(
                id = id,
                name = name,
                subtitle = subtitle,
                coverUrl = coverUrl ?: tracks.firstOrNull()?.artworkUrl,
                isAlbum = isAlbum,
                trackIds = trackIds
            )
            collectionsMap[id] = collection
            saveManifestLocked()
        }

        tracks.forEach { t ->
            val trackWithArt = if (t.artworkUrl.isBlank() && !coverUrl.isNullOrBlank()) {
                t.copy(artworkUrl = coverUrl)
            } else t
            downloadTrack(trackWithArt, single = false)
        }
        publishState()
    }

    fun deleteDownloadedSong(videoId: String) {
        synchronized(lock) {
            val removed = songsMap.remove(videoId)
            if (removed != null) {
                runCatching { File(dir, removed.fileName).delete() }
            }
            // Strip from collections that are now empty only if all deleted
            val updated = collectionsMap.mapValues { (_, c) ->
                c.copy(trackIds = c.trackIds.filterNot { it == videoId })
            }.filterValues { it.trackIds.isNotEmpty() }
            collectionsMap.clear()
            collectionsMap.putAll(updated)
            saveManifestLocked()
        }
        publishState()
    }

    fun deleteDownloadedCollection(collectionId: String, deleteTracks: Boolean = true) {
        synchronized(lock) {
            val removed = collectionsMap.remove(collectionId) ?: return
            if (deleteTracks) {
                val otherCollectionTracks = collectionsMap.values.flatMap { it.trackIds }.toSet()
                removed.trackIds.forEach { vid ->
                    val song = songsMap[vid]
                    if (song != null && !song.singleTrack && vid !in otherCollectionTracks) {
                        songsMap.remove(vid)
                        runCatching { File(dir, song.fileName).delete() }
                    }
                }
            }
            saveManifestLocked()
        }
        publishState()
    }

    fun cancelDownloads() {
        synchronized(lock) {
            cancelCurrentRequested = true
            queue.clear()
        }
        publishState()
    }

    fun openDownloadsFolder(): Boolean = runCatching {
        if (java.awt.Desktop.isDesktopSupported()) {
            java.awt.Desktop.getDesktop().open(dir)
            true
        } else {
            ProcessBuilder("explorer.exe", dir.absolutePath).start()
            true
        }
    }.getOrDefault(false)

    private fun ensureWorkerRunning() {
        synchronized(lock) {
            if (workerJob?.isActive == true) return
            workerJob = scope.launch {
                while (true) {
                    val next = synchronized(lock) {
                        if (cancelCurrentRequested) {
                            cancelCurrentRequested = false
                        }
                        queue.poll()
                    } ?: break

                    val track = next.track
                    activeId = track.videoId
                    activeTrackTitle = track.title
                    activeFraction = 0f
                    publishState()

                    try {
                        downloadSingleItem(track, next.single)
                    } catch (e: Exception) {
                        lastError = "${track.title}: ${e.message ?: "Download failed"}"
                        println("[OfflineManager] Failed downloading ${track.videoId}: ${e.message}")
                    } finally {
                        activeId = null
                        activeTrackTitle = ""
                        activeFraction = 0f
                        publishState()
                    }
                }
            }
        }
    }

    private suspend fun downloadSingleItem(track: TrackItem, single: Boolean) {
        val vid = track.videoId
        val key = DesktopAudioCache.keyForVideoId(vid)

        // Fast path: promote already-warmed LRU cache entry directly without re-downloading!
        val cached = DesktopAudioCache.getInstance().getCachedEntry(vid)
        if (cached != null && cached.file.exists()) {
            val ext = ".${cached.file.extension.ifBlank { "m4a" }}"
            val destFile = File(dir, "$key$ext")
            Files.copy(cached.file.toPath(), destFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            recordCompletedSong(
                track = track,
                file = destFile,
                mimeType = cached.mimeType,
                codecLabel = cached.codecLabel,
                qualityLabel = cached.audioQualityLabel,
                bitrateBps = cached.bitrateBps,
                sourceName = "Cached Offline",
                loudnessDb = cached.loudnessDb,
                single = single
            )
            return
        }

        val resolver = streamResolver ?: throw IllegalStateException("Stream resolver unavailable")
        val resolved = resolver(track) ?: throw IllegalStateException("No playable stream found")
        if (resolved.url.startsWith("file:", ignoreCase = true)) {
            val src = File(java.net.URI(resolved.url))
            if (src.exists()) {
                val ext = ".${src.extension.ifBlank { "m4a" }}"
                val destFile = File(dir, "$key$ext")
                Files.copy(src.toPath(), destFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                recordCompletedSong(
                    track = track,
                    file = destFile,
                    mimeType = resolved.mimeType,
                    codecLabel = resolved.sourceName.ifBlank { resolved.mimeType },
                    qualityLabel = "Offline",
                    bitrateBps = resolved.bitrateBps,
                    sourceName = resolved.sourceName.ifBlank { "Offline Download" },
                    loudnessDb = resolved.loudnessDb,
                    single = single
                )
                return
            }
        }

        val ext = DesktopStreamDownloader.guessAudioExtension(resolved.mimeType, resolved.url, resolved.sourceName)
        val destFile = File(dir, "$key$ext")

        DesktopStreamDownloader.downloadToFile(
            streamUrl = resolved.url,
            destFile = destFile,
            isCancelled = { cancelCurrentRequested },
            onProgress = { got, total ->
                val pct = if (total > 0L) (got.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0.1f
                if (kotlin.math.abs(pct - activeFraction) >= 0.02f || pct >= 0.99f) {
                    activeFraction = pct
                    publishState()
                }
            }
        )

        val codecLabel = when {
            resolved.mimeType.contains("flac", ignoreCase = true) -> "FLAC"
            resolved.mimeType.contains("opus", ignoreCase = true) || resolved.mimeType.contains("webm", ignoreCase = true) -> "Opus"
            resolved.mimeType.contains("mpeg", ignoreCase = true) -> "MP3"
            else -> "AAC"
        }
        val kbps = (resolved.bitrateBps / 1000L).toInt()
        val qualityLabel = if (kbps > 0) "$codecLabel · ${kbps}kbps" else codecLabel

        recordCompletedSong(
            track = track,
            file = destFile,
            mimeType = resolved.mimeType,
            codecLabel = codecLabel,
            qualityLabel = qualityLabel,
            bitrateBps = resolved.bitrateBps,
            sourceName = resolved.sourceName.ifBlank { resolved.clientId },
            loudnessDb = resolved.loudnessDb,
            single = single
        )
    }

    private fun recordCompletedSong(
        track: TrackItem,
        file: File,
        mimeType: String,
        codecLabel: String,
        qualityLabel: String,
        bitrateBps: Long,
        sourceName: String,
        loudnessDb: Double?,
        single: Boolean
    ) {
        synchronized(lock) {
            songsMap[track.videoId] = DesktopDownloadedSong(
                videoId = track.videoId,
                title = track.title,
                artist = track.artist,
                album = track.album.orEmpty(),
                artworkUrl = track.artworkUrl,
                durationSeconds = track.durationSeconds,
                fileName = file.name,
                mimeType = mimeType,
                codecLabel = codecLabel,
                audioQualityLabel = qualityLabel,
                bitrateBps = bitrateBps,
                sourceName = sourceName,
                loudnessDb = loudnessDb,
                fileSizeBytes = file.length(),
                downloadedAtMs = System.currentTimeMillis(),
                singleTrack = single
            )
            saveManifestLocked()
        }
        publishState()
    }

    private fun loadManifest() {
        synchronized(lock) {
            songsMap.clear()
            collectionsMap.clear()
            if (!manifestFile.exists()) return
            runCatching {
                val root = JSONObject(manifestFile.readText(Charsets.UTF_8))
                val songsArr = root.optJSONArray("songs") ?: JSONArray()
                for (i in 0 until songsArr.length()) {
                    val obj = songsArr.optJSONObject(i) ?: continue
                    val vid = obj.optString("videoId", "")
                    val fileName = obj.optString("fileName", "")
                    val audioFile = File(dir, fileName)
                    if (vid.isBlank() || fileName.isBlank() || !audioFile.exists() || audioFile.length() < 4096L) continue
                    songsMap[vid] = DesktopDownloadedSong(
                        videoId = vid,
                        title = obj.optString("title", "Unknown"),
                        artist = obj.optString("artist", ""),
                        album = obj.optString("album", ""),
                        artworkUrl = obj.optString("artworkUrl", ""),
                        durationSeconds = obj.optInt("durationSeconds", 0),
                        fileName = fileName,
                        mimeType = obj.optString("mimeType", "audio/mp4"),
                        codecLabel = obj.optString("codecLabel", "Audio"),
                        audioQualityLabel = obj.optString("audioQualityLabel", "Offline"),
                        bitrateBps = obj.optLong("bitrateBps", 0L),
                        sourceName = obj.optString("sourceName", "Offline Download"),
                        loudnessDb = if (obj.has("loudnessDb")) obj.optDouble("loudnessDb") else null,
                        fileSizeBytes = audioFile.length(),
                        downloadedAtMs = obj.optLong("downloadedAtMs", System.currentTimeMillis()),
                        singleTrack = obj.optBoolean("singleTrack", true)
                    )
                }

                val colsArr = root.optJSONArray("collections") ?: JSONArray()
                for (i in 0 until colsArr.length()) {
                    val obj = colsArr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "")
                    if (id.isBlank()) continue
                    val idsArr = obj.optJSONArray("trackIds") ?: JSONArray()
                    val ids = (0 until idsArr.length()).mapNotNull { idx -> idsArr.optString(idx).takeIf { it.isNotBlank() } }
                    if (ids.isEmpty()) continue
                    collectionsMap[id] = DesktopDownloadedCollection(
                        id = id,
                        name = obj.optString("name", "Offline Collection"),
                        subtitle = obj.optString("subtitle", ""),
                        coverUrl = obj.optString("coverUrl", "").ifBlank { null },
                        isAlbum = obj.optBoolean("isAlbum", false),
                        trackIds = ids,
                        addedAtMs = obj.optLong("addedAtMs", System.currentTimeMillis())
                    )
                }
            }
        }
    }

    private fun saveManifestLocked() {
        runCatching {
            val root = JSONObject().apply {
                put("songs", JSONArray().apply {
                    songsMap.values.forEach { s ->
                        put(JSONObject().apply {
                            put("videoId", s.videoId)
                            put("title", s.title)
                            put("artist", s.artist)
                            put("album", s.album)
                            put("artworkUrl", s.artworkUrl)
                            put("durationSeconds", s.durationSeconds)
                            put("fileName", s.fileName)
                            put("mimeType", s.mimeType)
                            put("codecLabel", s.codecLabel)
                            put("audioQualityLabel", s.audioQualityLabel)
                            put("bitrateBps", s.bitrateBps)
                            put("sourceName", s.sourceName)
                            if (s.loudnessDb != null && s.loudnessDb.isFinite()) put("loudnessDb", s.loudnessDb)
                            put("fileSizeBytes", s.fileSizeBytes)
                            put("downloadedAtMs", s.downloadedAtMs)
                            put("singleTrack", s.singleTrack)
                        })
                    }
                })
                put("collections", JSONArray().apply {
                    collectionsMap.values.forEach { c ->
                        put(JSONObject().apply {
                            put("id", c.id)
                            put("name", c.name)
                            put("subtitle", c.subtitle)
                            if (!c.coverUrl.isNullOrBlank()) put("coverUrl", c.coverUrl)
                            put("isAlbum", c.isAlbum)
                            put("trackIds", JSONArray(c.trackIds))
                            put("addedAtMs", c.addedAtMs)
                        })
                    }
                })
            }
            val tmp = File(dir, "library.json.tmp")
            tmp.writeText(root.toString(2), Charsets.UTF_8)
            Files.move(tmp.toPath(), manifestFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun publishState() {
        synchronized(lock) { publishStateLocked() }
    }

    private fun publishStateLocked() {
        val songList = songsMap.values.sortedByDescending { it.downloadedAtMs }
        val total = songList.sumOf { it.fileSizeBytes }
        _state.value = DesktopOfflineState(
            songs = songList,
            collections = collectionsMap.values.sortedByDescending { it.addedAtMs },
            activeVideoId = activeId,
            activeTitle = activeTrackTitle,
            activeProgress = activeFraction,
            queuedVideoIds = queue.map { it.track.videoId },
            totalBytes = total,
            errorMessage = lastError
        )
    }
}
