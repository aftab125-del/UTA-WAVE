package com.uta.wave.data.scrobble

import android.content.Context
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.podcast.PodcastEpisodePolicy
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ListenBrainzStatus(
    val pendingQueueCount: Int = 0,
    val lastScrobbledTitle: String? = null,
    val lastSubmittedAtMs: Long? = null,
    val lastError: String? = null
)

/**
 * ListenBrainz scrobbler powered solely by the user's personal ListenBrainz token
 * (no developer API key required), with offline SharedPreferences retry queue.
 */
class ListenBrainzManager private constructor(context: Context) {

    companion object {
        private const val PREFS_NAME = "uta_wave_listenbrainz_queue"
        private const val KEY_QUEUE = "pending_listens_json"
        private const val MAX_QUEUED = 200
        private const val BASE_URL = "https://api.listenbrainz.org/1"

        @Volatile
        private var INSTANCE: ListenBrainzManager? = null

        fun getInstance(context: Context): ListenBrainzManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: ListenBrainzManager(context.applicationContext).also { INSTANCE = it }
            }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val _status = MutableStateFlow(ListenBrainzStatus(pendingQueueCount = loadQueue().size))
    val status: StateFlow<ListenBrainzStatus> = _status.asStateFlow()

    @Volatile
    private var activeTrackId: String? = null
    @Volatile
    private var activeStartedAtMs: Long = 0L
    @Volatile
    private var accumulatedPlayMs: Long = 0L
    @Volatile
    private var activeAlreadyScrobbled: Boolean = false

    suspend fun validateToken(token: String): Result<String> = withContext(Dispatchers.IO) {
        val clean = token.trim()
        if (clean.isBlank()) return@withContext Result.failure(IllegalArgumentException("Token cannot be empty"))
        try {
            val req = Request.Builder()
                .url("$BASE_URL/validate-token")
                .addHeader("Authorization", "Token $clean")
                .addHeader("User-Agent", "UTA-wave/1.1.11")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(Exception("HTTP ${resp.code}: $body"))
                }
                val username = ListenBrainzPayloadBuilder.parseValidateTokenUsername(JSONObject(body))
                    ?: return@withContext Result.failure(Exception("Token rejected by ListenBrainz"))
                Result.success(username)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun onTrackStarted(
        track: TrackItem,
        durationMs: Long,
        positionMs: Long,
        enabled: Boolean,
        token: String
    ) {
        if (activeTrackId != track.id) {
            activeTrackId = track.id
            activeStartedAtMs = System.currentTimeMillis()
            accumulatedPlayMs = 0L
            activeAlreadyScrobbled = false
        }
        if (!enabled || token.isBlank()) return
        if (PodcastEpisodePolicy.isPodcastEpisode(track, durationMs)) return

        val effectiveDurMs = durationMs.takeIf { it > 0L }
            ?: (track.durationSeconds * 1000L).coerceAtLeast(0L)
        scope.launch {
            submitPlayingNow(
                token = token,
                artist = track.artist,
                title = track.title,
                release = track.album,
                durationMs = effectiveDurMs,
                positionMs = positionMs
            )
        }
    }

    fun onPlaybackTick(
        track: TrackItem,
        deltaPlayMs: Long,
        durationMs: Long,
        enabled: Boolean,
        token: String
    ) {
        if (!enabled || token.isBlank() || deltaPlayMs <= 0L) return
        if (activeTrackId != track.id) {
            onTrackStarted(track, durationMs, 0L, enabled = true, token = token)
        }
        if (activeAlreadyScrobbled) return
        accumulatedPlayMs += deltaPlayMs
        val effectiveDurSec = (durationMs / 1000L).takeIf { it > 0L }
            ?: track.durationSeconds.toLong().coerceAtLeast(0L)
        val isPod = PodcastEpisodePolicy.isPodcastEpisode(track, durationMs)
        if (ListenBrainzPolicy.shouldScrobble(
                playedSec = accumulatedPlayMs / 1000L,
                durationSec = effectiveDurSec,
                isPodcast = isPod
            )
        ) {
            activeAlreadyScrobbled = true
            val item = PendingListen(
                title = track.title,
                artist = track.artist,
                release = track.album,
                durationMs = durationMs.takeIf { it > 0L } ?: (track.durationSeconds * 1000L),
                startedAtEpochSec = ListenBrainzPolicy.normalizeListenEpochSec(activeStartedAtMs)
            )
            scope.launch {
                submitOrQueueAndFlush(token, item)
            }
        }
    }

    suspend fun flushPendingQueue(token: String): Result<Int> = withContext(Dispatchers.IO) {
        val clean = token.trim()
        if (clean.isBlank()) return@withContext Result.failure(IllegalStateException("Missing ListenBrainz token"))
        val queued = loadQueue()
        if (queued.isEmpty()) return@withContext Result.success(0)
        val ok = postSubmitListens(clean, ListenBrainzPayloadBuilder.buildListensJson(queued))
        if (ok) {
            saveQueue(emptyList())
            _status.update {
                it.copy(
                    pendingQueueCount = 0,
                    lastSubmittedAtMs = System.currentTimeMillis(),
                    lastError = null
                )
            }
            Result.success(queued.size)
        } else {
            Result.failure(Exception(_status.value.lastError ?: "ListenBrainz upload failed"))
        }
    }

    private fun submitPlayingNow(
        token: String,
        artist: String,
        title: String,
        release: String?,
        durationMs: Long,
        positionMs: Long
    ) {
        val json = ListenBrainzPayloadBuilder.buildPlayingNowJson(
            artist = artist,
            track = title,
            release = release,
            durationMs = durationMs,
            positionMs = positionMs
        )
        postSubmitListens(token, json)
    }

    private fun submitOrQueueAndFlush(token: String, listen: PendingListen) {
        val existing = loadQueue().toMutableList()
        existing.add(listen)
        val capped = if (existing.size > MAX_QUEUED) existing.takeLast(MAX_QUEUED) else existing
        val json = ListenBrainzPayloadBuilder.buildListensJson(capped)
        if (postSubmitListens(token, json)) {
            saveQueue(emptyList())
            _status.update {
                it.copy(
                    pendingQueueCount = 0,
                    lastScrobbledTitle = listen.title,
                    lastSubmittedAtMs = System.currentTimeMillis(),
                    lastError = null
                )
            }
            AppLogger.i("ListenBrainz scrobbled (${capped.size}): ${listen.title}")
        } else {
            saveQueue(capped)
            _status.update { it.copy(pendingQueueCount = capped.size) }
        }
    }

    private fun postSubmitListens(token: String, jsonBody: String): Boolean {
        return try {
            val body = jsonBody.toRequestBody("application/json".toMediaType())
            val req = Request.Builder()
                .url("$BASE_URL/submit-listens")
                .post(body)
                .addHeader("Authorization", "Token ${token.trim()}")
                .addHeader("Content-Type", "application/json")
                .addHeader("User-Agent", "UTA-wave/1.1.11")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = "HTTP ${resp.code}: ${resp.body?.string().orEmpty().take(120)}"
                    _status.update { it.copy(lastError = err) }
                    AppLogger.w("ListenBrainz submit failed: $err")
                    false
                } else {
                    true
                }
            }
        } catch (e: Exception) {
            _status.update { it.copy(lastError = e.message ?: "Network error") }
            AppLogger.w("ListenBrainz submit exception: ${e.message}")
            false
        }
    }

    @Synchronized
    private fun loadQueue(): List<PendingListen> {
        val raw = prefs.getString(KEY_QUEUE, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<PendingListen>()
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { obj ->
                    PendingListen.fromJson(obj)?.let(list::add)
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    private fun saveQueue(list: List<PendingListen>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(KEY_QUEUE, arr.toString()).apply()
    }
}
