package com.uta.wave.desktop.audio

import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

data class CachedAudioEntry(
    val videoId: String,
    val file: File,
    val mimeType: String,
    val bitrateBps: Long,
    val itag: Int,
    val clientId: String,
    val codecLabel: String,
    val audioQualityLabel: String,
    val loudnessDb: Double? = null,
    val approxDurationMs: Long = 0L,
    val lastUsedMs: Long = System.currentTimeMillis()
)

private data class WarmRequest(
    val videoId: String,
    val streamUrl: String,
    val mimeType: String,
    val bitrateBps: Long,
    val itag: Int,
    val clientId: String,
    val codecLabel: String,
    val audioQualityLabel: String,
    val loudnessDb: Double?,
    val approxDurationMs: Long
)

/**
 * Bounded LRU disk cache for played audio streams under `%LOCALAPPDATA%\UTA-wave\audio_cache`.
 * Enables instant offline replay and zero re-buffering when skipping back across recent tracks.
 */
class DesktopAudioCache private constructor() {
    companion object {
        @Volatile
        private var INSTANCE: DesktopAudioCache? = null

        const val DEFAULT_LIMIT_TRACKS = 25
        val SUPPORTED_LIMITS = listOf(0, 10, 25, 50, 100)

        fun getInstance(): DesktopAudioCache {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: DesktopAudioCache().also { INSTANCE = it }
            }
        }

        fun getCacheDir(): File {
            val localAppData = System.getenv("LOCALAPPDATA")
                ?: (System.getProperty("user.home") + File.separator + "AppData" + File.separator + "Local")
            val dir = File(localAppData, "UTA-wave${File.separator}audio_cache")
            if (!dir.exists()) dir.mkdirs()
            return dir
        }

        internal fun keyForVideoId(videoId: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(videoId.toByteArray(Charsets.UTF_8))
            return digest.take(16).joinToString("") { "%02x".format(it) }
        }
    }

    private val lock = Any()
    private val cacheDir = getCacheDir()
    private val entries = ConcurrentHashMap<String, CachedAudioEntry>()
    private val pendingIds = ConcurrentHashMap.newKeySet<String>()
    private val warmQueue = LinkedBlockingQueue<WarmRequest>()

    @Volatile
    private var limitTracks: Int = DEFAULT_LIMIT_TRACKS

    @Volatile
    private var clearRequestedSeq: Int = 0

    init {
        scanExistingFiles()
        startWorkerThread()
    }

    fun setLimit(tracksLimit: Int) {
        val normalized = tracksLimit.coerceIn(0, 500)
        synchronized(lock) {
            limitTracks = normalized
            trimLocked()
        }
    }

    fun getCachedEntry(videoId: String): CachedAudioEntry? {
        if (videoId.isBlank() || limitTracks <= 0) return null
        val entry = entries[videoId] ?: return null
        if (!entry.file.exists() || entry.file.length() < 4096L) {
            entries.remove(videoId)
            return null
        }
        val now = System.currentTimeMillis()
        val updated = entry.copy(lastUsedMs = now)
        entries[videoId] = updated
        runCatching { entry.file.setLastModified(now) }
        return updated
    }

    fun enqueueWarm(
        videoId: String,
        streamUrl: String,
        mimeType: String,
        bitrateBps: Long,
        itag: Int,
        clientId: String,
        codecLabel: String,
        audioQualityLabel: String,
        loudnessDb: Double?,
        approxDurationMs: Long
    ) {
        if (limitTracks <= 0 || videoId.isBlank() || streamUrl.isBlank()) return
        if (streamUrl.startsWith("file:", ignoreCase = true) || streamUrl.startsWith("http://127.0.0.1")) return
        if (getCachedEntry(videoId) != null) return
        if (!pendingIds.add(videoId)) return

        warmQueue.offer(
            WarmRequest(
                videoId = videoId,
                streamUrl = streamUrl,
                mimeType = mimeType,
                bitrateBps = bitrateBps,
                itag = itag,
                clientId = clientId,
                codecLabel = codecLabel,
                audioQualityLabel = audioQualityLabel,
                loudnessDb = loudnessDb,
                approxDurationMs = approxDurationMs
            )
        )
    }

    fun cachedTrackCount(): Int = synchronized(lock) { entries.size }

    fun totalCacheBytes(): Long = synchronized(lock) {
        entries.values.sumOf { if (it.file.exists()) it.file.length() else 0L }
    }

    fun clearAll() {
        synchronized(lock) {
            clearRequestedSeq++
            warmQueue.clear()
            pendingIds.clear()
            entries.clear()
            cacheDir.listFiles()?.forEach { f ->
                if (f.isFile) runCatching { f.delete() }
            }
        }
    }

    private fun scanExistingFiles() {
        synchronized(lock) {
            entries.clear()
            val files = cacheDir.listFiles() ?: return
            val metas = files.filter { it.isFile && it.name.endsWith(".meta.json") }
            for (metaFile in metas) {
                runCatching {
                    val json = JSONObject(metaFile.readText(Charsets.UTF_8))
                    val videoId = json.optString("videoId", "")
                    val audioName = json.optString("fileName", "")
                    val audioFile = File(cacheDir, audioName)
                    if (videoId.isBlank() || audioName.isBlank() || !audioFile.exists() || audioFile.length() < 4096L) {
                        metaFile.delete()
                        if (audioFile.exists()) audioFile.delete()
                        return@runCatching
                    }
                    entries[videoId] = CachedAudioEntry(
                        videoId = videoId,
                        file = audioFile,
                        mimeType = json.optString("mimeType", ""),
                        bitrateBps = json.optLong("bitrateBps", 0L),
                        itag = json.optInt("itag", 0),
                        clientId = json.optString("clientId", "CACHE"),
                        codecLabel = json.optString("codecLabel", "Audio"),
                        audioQualityLabel = json.optString("audioQualityLabel", "Cached"),
                        loudnessDb = if (json.has("loudnessDb")) json.optDouble("loudnessDb") else null,
                        approxDurationMs = json.optLong("approxDurationMs", 0L),
                        lastUsedMs = audioFile.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis()
                    )
                }.onFailure {
                    metaFile.delete()
                }
            }
            trimLocked()
        }
    }

    private fun startWorkerThread() {
        thread(isDaemon = true, name = "UtaAudioCacheWorker") {
            while (true) {
                try {
                    val req = warmQueue.take()
                    val seqAtStart = clearRequestedSeq
                    if (limitTracks <= 0 || entries.containsKey(req.videoId)) {
                        pendingIds.remove(req.videoId)
                        continue
                    }

                    val key = keyForVideoId(req.videoId)
                    val ext = DesktopStreamDownloader.guessAudioExtension(req.mimeType, req.streamUrl, req.codecLabel)
                    val audioFile = File(cacheDir, "$key$ext")
                    val metaFile = File(cacheDir, "$key.meta.json")

                    try {
                        DesktopStreamDownloader.downloadToFile(
                            streamUrl = req.streamUrl,
                            destFile = audioFile,
                            isCancelled = { clearRequestedSeq != seqAtStart || limitTracks <= 0 }
                        )

                        if (clearRequestedSeq != seqAtStart || limitTracks <= 0) {
                            audioFile.delete()
                            metaFile.delete()
                            continue
                        }

                        val now = System.currentTimeMillis()
                        val metaJson = JSONObject().apply {
                            put("videoId", req.videoId)
                            put("fileName", audioFile.name)
                            put("mimeType", req.mimeType)
                            put("bitrateBps", req.bitrateBps)
                            put("itag", req.itag)
                            put("clientId", req.clientId)
                            put("codecLabel", req.codecLabel)
                            put("audioQualityLabel", req.audioQualityLabel)
                            if (req.loudnessDb != null && req.loudnessDb.isFinite()) {
                                put("loudnessDb", req.loudnessDb)
                            }
                            put("approxDurationMs", req.approxDurationMs)
                        }
                        metaFile.writeText(metaJson.toString(), Charsets.UTF_8)

                        synchronized(lock) {
                            entries[req.videoId] = CachedAudioEntry(
                                videoId = req.videoId,
                                file = audioFile,
                                mimeType = req.mimeType,
                                bitrateBps = req.bitrateBps,
                                itag = req.itag,
                                clientId = req.clientId,
                                codecLabel = req.codecLabel,
                                audioQualityLabel = req.audioQualityLabel,
                                loudnessDb = req.loudnessDb,
                                approxDurationMs = req.approxDurationMs,
                                lastUsedMs = now
                            )
                            trimLocked()
                        }
                    } catch (_: InterruptedException) {
                        audioFile.delete()
                        metaFile.delete()
                    } catch (e: Exception) {
                        audioFile.delete()
                        metaFile.delete()
                        println("[DesktopAudioCache] Warm failed for ${req.videoId}: ${e.message}")
                    } finally {
                        pendingIds.remove(req.videoId)
                    }
                } catch (_: InterruptedException) {
                    return@thread
                } catch (t: Throwable) {
                    println("[DesktopAudioCache] Worker error: ${t.message}")
                }
            }
        }
    }

    private fun trimLocked() {
        val cap = limitTracks
        if (cap <= 0) {
            entries.values.forEach { removeEntryFiles(it) }
            entries.clear()
            return
        }
        if (entries.size <= cap) return
        val sortedOldestFirst = entries.values.sortedBy { it.lastUsedMs }
        val toEvict = sortedOldestFirst.take(entries.size - cap)
        toEvict.forEach { entry ->
            entries.remove(entry.videoId)
            removeEntryFiles(entry)
        }
    }

    private fun removeEntryFiles(entry: CachedAudioEntry) {
        runCatching { entry.file.delete() }
        val key = keyForVideoId(entry.videoId)
        runCatching { File(cacheDir, "$key.meta.json").delete() }
    }
}
