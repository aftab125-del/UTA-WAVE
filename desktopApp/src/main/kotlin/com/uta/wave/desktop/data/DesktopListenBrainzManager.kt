package com.uta.wave.desktop.data

import com.uta.wave.core.model.TrackItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

data class DesktopPendingListen(
    val title: String,
    val artist: String,
    val release: String? = null,
    val durationMs: Long = 0L,
    val startedAtEpochSec: Long = System.currentTimeMillis() / 1000L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("title", title)
        put("artist", artist)
        if (!release.isNullOrBlank()) put("release", release)
        put("durationMs", durationMs)
        put("startedAtEpochSec", startedAtEpochSec)
    }

    companion object {
        fun fromJson(obj: JSONObject): DesktopPendingListen? {
            val title = obj.optString("title", "").trim()
            if (title.isBlank()) return null
            return DesktopPendingListen(
                title = title,
                artist = obj.optString("artist", "").trim().ifBlank { "Unknown Artist" },
                release = obj.optString("release", "").takeIf { it.isNotBlank() },
                durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
                startedAtEpochSec = obj.optLong("startedAtEpochSec", 0L)
            )
        }
    }
}

data class DesktopListenBrainzStatus(
    val pendingQueueCount: Int = 0,
    val lastScrobbledTitle: String? = null,
    val lastSubmittedAtMs: Long? = null,
    val lastError: String? = null
)

object DesktopListenBrainzPolicy {
    private const val MIN_VALID_EPOCH_SEC = 1_033_430_400L

    fun shouldScrobble(
        playedSec: Long,
        durationSec: Long,
        isPodcast: Boolean = false,
        minDurationSec: Int = 30,
        delayPercent: Float = 0.5f,
        maxDelaySec: Int = 60
    ): Boolean {
        if (isPodcast) return false
        if (durationSec > 0L && durationSec < minDurationSec) return false
        val effectiveDuration = if (durationSec > 0L) durationSec else 240L
        val pctTarget = (effectiveDuration * delayPercent.coerceIn(0.1f, 0.9f)).toLong().coerceAtLeast(15L)
        val threshold = minOf(pctTarget, maxDelaySec.toLong().coerceAtLeast(15L))
        return playedSec >= threshold
    }

    fun normalizeListenEpochSec(startedAtMs: Long, nowMs: Long = System.currentTimeMillis()): Long {
        val candidate = startedAtMs / 1000L
        return if (candidate >= MIN_VALID_EPOCH_SEC) candidate else (nowMs / 1000L)
    }

    fun buildPlayingNowJson(
        artist: String,
        track: String,
        release: String?,
        durationMs: Long,
        positionMs: Long,
        clientVersion: String = "1.2.5"
    ): String {
        val additional = JSONObject().apply {
            if (durationMs > 0L) put("duration_ms", durationMs)
            if (positionMs >= 0L) put("position_ms", positionMs)
            put("submission_client", "UTA-wave-Desktop")
            put("submission_client_version", clientVersion)
        }
        val meta = JSONObject().apply {
            put("artist_name", artist.ifBlank { "Unknown Artist" })
            put("track_name", track)
            if (!release.isNullOrBlank()) put("release_name", release)
            put("additional_info", additional)
        }
        return JSONObject()
            .put("listen_type", "playing_now")
            .put("payload", JSONArray().put(JSONObject().put("track_metadata", meta)))
            .toString()
    }

    fun buildListensJson(listens: List<DesktopPendingListen>, clientVersion: String = "1.2.5"): String {
        val payload = JSONArray()
        listens.forEach { item ->
            val additional = JSONObject().apply {
                if (item.durationMs > 0L) put("duration_ms", item.durationMs)
                put("submission_client", "UTA-wave-Desktop")
                put("submission_client_version", clientVersion)
            }
            val meta = JSONObject().apply {
                put("artist_name", item.artist.ifBlank { "Unknown Artist" })
                put("track_name", item.title)
                if (!item.release.isNullOrBlank()) put("release_name", item.release)
                put("additional_info", additional)
            }
            payload.put(
                JSONObject()
                    .put("listened_at", normalizeListenEpochSec(item.startedAtEpochSec * 1000L))
                    .put("track_metadata", meta)
            )
        }
        return JSONObject()
            .put("listen_type", if (listens.size == 1) "single" else "import")
            .put("payload", payload)
            .toString()
    }

    fun parseValidateTokenUsername(json: JSONObject): String? {
        if (!json.optBoolean("valid", false)) return null
        return json.optString("user_name", "").takeIf { it.isNotBlank() }
    }
}

/**
 * ListenBrainz Desktop scrobbler with personal token auth and disk-backed offline retry queue.
 */
class DesktopListenBrainzManager private constructor() {
    companion object {
        private const val BASE_URL = "https://api.listenbrainz.org/1"
        private const val MAX_QUEUED = 200

        @Volatile
        private var INSTANCE: DesktopListenBrainzManager? = null

        fun getInstance(): DesktopListenBrainzManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: DesktopListenBrainzManager().also { INSTANCE = it }
            }

        private fun getQueueFile(): File {
            val localAppData = System.getenv("LOCALAPPDATA")
                ?: (System.getProperty("user.home") + File.separator + "AppData" + File.separator + "Local")
            val dir = File(localAppData, "UTA-wave")
            if (!dir.exists()) dir.mkdirs()
            return File(dir, "listenbrainz_queue.json")
        }
    }

    private val queueFile = getQueueFile()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .build()

    private val _status = MutableStateFlow(DesktopListenBrainzStatus(pendingQueueCount = loadQueue().size))
    val status: StateFlow<DesktopListenBrainzStatus> = _status.asStateFlow()

    @Volatile private var activeTrackId: String? = null
    @Volatile private var activeStartedAtMs: Long = 0L
    @Volatile private var accumulatedPlayMs: Long = 0L
    @Volatile private var activeAlreadyScrobbled: Boolean = false

    suspend fun validateToken(token: String): Result<String> = withContext(Dispatchers.IO) {
        val clean = token.trim()
        if (clean.isBlank()) return@withContext Result.failure(IllegalArgumentException("Token cannot be empty"))
        runCatching {
            val req = Request.Builder()
                .url("$BASE_URL/validate-token")
                .addHeader("Authorization", "Token $clean")
                .addHeader("User-Agent", "UTA-wave-Desktop/1.2.5")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("HTTP ${resp.code}: $body")
                DesktopListenBrainzPolicy.parseValidateTokenUsername(JSONObject(body))
                    ?: error("Invalid ListenBrainz token")
            }
        }
    }

    fun onTrackStarted(track: TrackItem, durationMs: Long, positionMs: Long, enabled: Boolean, token: String) {
        val vid = track.videoId.ifBlank { track.id }
        if (activeTrackId != vid) {
            activeTrackId = vid
            activeStartedAtMs = System.currentTimeMillis()
            accumulatedPlayMs = 0L
            activeAlreadyScrobbled = false
        }
        if (!enabled || token.isBlank() || track.title.isBlank()) return
        val effDurMs = durationMs.takeIf { it > 0L } ?: (track.durationSeconds * 1000L).coerceAtLeast(0L)
        scope.launch {
            val json = DesktopListenBrainzPolicy.buildPlayingNowJson(
                artist = track.artist,
                track = track.title,
                release = track.album,
                durationMs = effDurMs,
                positionMs = positionMs
            )
            postSubmitListens(token, json)
        }
    }

    fun onPlaybackTick(track: TrackItem, deltaPlayMs: Long, durationMs: Long, enabled: Boolean, token: String) {
        if (!enabled || token.isBlank() || deltaPlayMs <= 0L || track.title.isBlank()) return
        val vid = track.videoId.ifBlank { track.id }
        if (activeTrackId != vid) {
            onTrackStarted(track, durationMs, 0L, enabled = true, token = token)
        }
        if (activeAlreadyScrobbled) return
        accumulatedPlayMs += deltaPlayMs

        val durSec = (durationMs / 1000L).takeIf { it > 0L } ?: track.durationSeconds.toLong().coerceAtLeast(0L)
        if (DesktopListenBrainzPolicy.shouldScrobble(accumulatedPlayMs / 1000L, durSec)) {
            activeAlreadyScrobbled = true
            val item = DesktopPendingListen(
                title = track.title,
                artist = track.artist,
                release = track.album,
                durationMs = durationMs.takeIf { it > 0L } ?: (track.durationSeconds * 1000L),
                startedAtEpochSec = DesktopListenBrainzPolicy.normalizeListenEpochSec(activeStartedAtMs)
            )
            scope.launch { submitOrQueueAndFlush(token, item) }
        }
    }

    suspend fun flushPendingQueue(token: String): Result<Int> = withContext(Dispatchers.IO) {
        val clean = token.trim()
        if (clean.isBlank()) return@withContext Result.failure(IllegalStateException("Missing ListenBrainz token"))
        val queued = loadQueue()
        if (queued.isEmpty()) return@withContext Result.success(0)
        val ok = postSubmitListens(clean, DesktopListenBrainzPolicy.buildListensJson(queued))
        if (ok) {
            saveQueue(emptyList())
            _status.value = _status.value.copy(
                pendingQueueCount = 0,
                lastSubmittedAtMs = System.currentTimeMillis(),
                lastError = null
            )
            Result.success(queued.size)
        } else {
            Result.failure(Exception(_status.value.lastError ?: "ListenBrainz upload failed"))
        }
    }

    @Synchronized
    private fun submitOrQueueAndFlush(token: String, listen: DesktopPendingListen) {
        val existing = loadQueue().toMutableList()
        existing.add(listen)
        val capped = if (existing.size > MAX_QUEUED) existing.takeLast(MAX_QUEUED) else existing
        val json = DesktopListenBrainzPolicy.buildListensJson(capped)
        if (postSubmitListens(token, json)) {
            saveQueue(emptyList())
            _status.value = DesktopListenBrainzStatus(
                pendingQueueCount = 0,
                lastScrobbledTitle = listen.title,
                lastSubmittedAtMs = System.currentTimeMillis(),
                lastError = null
            )
        } else {
            saveQueue(capped)
            _status.value = _status.value.copy(pendingQueueCount = capped.size)
        }
    }

    private fun postSubmitListens(token: String, jsonBody: String): Boolean {
        return try {
            val req = Request.Builder()
                .url("$BASE_URL/submit-listens")
                .post(jsonBody.toRequestBody("application/json".toMediaType()))
                .addHeader("Authorization", "Token ${token.trim()}")
                .addHeader("Content-Type", "application/json")
                .addHeader("User-Agent", "UTA-wave-Desktop/1.2.5")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = "HTTP ${resp.code}: ${resp.body?.string().orEmpty().take(120)}"
                    _status.value = _status.value.copy(lastError = err)
                    false
                } else true
            }
        } catch (e: Exception) {
            _status.value = _status.value.copy(lastError = e.message ?: "Network error")
            false
        }
    }

    @Synchronized
    private fun loadQueue(): List<DesktopPendingListen> {
        if (!queueFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(queueFile.readText(Charsets.UTF_8))
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let(DesktopPendingListen::fromJson)
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    private fun saveQueue(list: List<DesktopPendingListen>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            val tmp = File(queueFile.parentFile, "listenbrainz_queue.json.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            Files.move(tmp.toPath(), queueFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
