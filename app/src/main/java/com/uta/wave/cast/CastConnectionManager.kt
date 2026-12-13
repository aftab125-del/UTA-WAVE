package com.uta.wave.cast

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.google.android.gms.cast.MediaError
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManager
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.api.PendingResult
import com.google.android.gms.common.images.WebImage
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Manages Google Cast sessions, RemoteMediaClient playback/volume control, and sliding queue sync.
 */
class CastConnectionManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val resolveStreamUrl: suspend (TrackItem) -> String?,
    private val queueSnapshot: () -> Pair<List<TrackItem>, Int>,
    private val currentTrackProvider: () -> TrackItem?,
    private val currentPositionProvider: () -> Long,
    private val onCastSessionStartedPauseLocal: () -> Unit,
    private val onCastEndingSeekLocal: (Long) -> Unit,
    private val onCastEndedPauseLocal: () -> Unit,
    private val onCastTrackChanged: (String) -> Unit,
    private val onCastFallbackToLocal: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var castContext: CastContext? = null
    private var sessionManager: SessionManager? = null
    private var castSession: CastSession? = null
    private var remoteMediaClient: RemoteMediaClient? = null
    private var listenerRegistered = false

    private val _castState = MutableStateFlow(CastState())
    val castState: StateFlow<CastState> = _castState.asStateFlow()

    private val queueMutationMutex = Mutex()
    private val mirroredQueueCounts = ConcurrentHashMap<String, Int>()

    private var positionUpdateJob: Job? = null
    private var loadJob: Job? = null
    private var currentMediaId: String? = null
    private var lastCastItemId: Int = -1
    private var mediaErrorRetryCount: Int = 0
    @Volatile
    private var isReloadingQueue: Boolean = false

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun mirroredOccurrences(trackId: String): Int = mirroredQueueCounts[trackId] ?: 0

    private fun markOccurrenceMirrored(trackId: String) {
        mirroredQueueCounts[trackId] = mirroredOccurrences(trackId) + 1
    }

    private fun applyDevice(session: CastSession) {
        val dev = session.castDevice
        val name = dev?.friendlyName
        val kind = dev?.let { CastDeviceKind.fromName(it.friendlyName, it.modelName) }
            ?: CastDeviceKind.UNKNOWN
        _castState.update {
            it.copy(
                deviceName = name,
                deviceKind = kind,
                volume = session.volume.toFloat().coerceIn(0f, 1f)
            )
        }
    }

    private val remoteMediaClientCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            val client = remoteMediaClient ?: return
            val status = client.mediaStatus
            val playerState = status?.playerState
            val playing = playerState == MediaStatus.PLAYER_STATE_PLAYING ||
                playerState == MediaStatus.PLAYER_STATE_BUFFERING ||
                playerState == MediaStatus.PLAYER_STATE_LOADING
            val buffering = playerState == MediaStatus.PLAYER_STATE_BUFFERING ||
                playerState == MediaStatus.PLAYER_STATE_LOADING
            val duration = client.streamDuration.coerceAtLeast(0L)
            val realVolume = castSession?.volume?.toFloat()?.coerceIn(0f, 1f)
                ?: _castState.value.volume

            _castState.update {
                it.copy(
                    isPlaying = playing,
                    isBuffering = buffering,
                    durationMs = if (duration > 0L) duration else it.durationMs,
                    volume = realVolume,
                    errorMessage = null
                )
            }

            val currentItemId = status?.currentItemId ?: -1
            if (currentItemId != -1 &&
                currentItemId != lastCastItemId &&
                lastCastItemId != -1 &&
                !isReloadingQueue &&
                status != null
            ) {
                handleCastItemChanged(status)
            }
            lastCastItemId = currentItemId
        }

        override fun onMediaError(error: MediaError) {
            AppLogger.e("Cast media error: reason=${error.reason}")
            if (mediaErrorRetryCount < MAX_MEDIA_ERROR_RETRIES) {
                mediaErrorRetryCount++
                scope.launch {
                    delay(1000L * mediaErrorRetryCount)
                    loadCurrentMedia()
                }
            } else {
                mediaErrorRetryCount = 0
                onCastFallbackToLocal("Cast playback unavailable; resumed on device")
            }
        }
    }

    private val sessionManagerListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) {
            _castState.update { it.copy(isConnecting = true, errorMessage = null) }
        }

        override fun onSessionStarted(session: CastSession, sessionId: String) {
            AppLogger.i("Cast session started: ${session.castDevice?.friendlyName ?: sessionId}")
            onCastSessionStartedPauseLocal()
            castSession = session
            remoteMediaClient?.unregisterCallback(remoteMediaClientCallback)
            remoteMediaClient = session.remoteMediaClient
            remoteMediaClient?.registerCallback(remoteMediaClientCallback)
            _castState.update {
                it.copy(
                    isAvailable = true,
                    isCasting = true,
                    isConnecting = false,
                    errorMessage = null
                )
            }
            applyDevice(session)
            startPositionUpdates()
            loadCurrentMedia()

            scope.launch {
                delay(2000L)
                castSession?.let { s ->
                    _castState.update { st ->
                        st.copy(volume = s.volume.toFloat().coerceIn(0f, 1f))
                    }
                }
            }
        }

        override fun onSessionStartFailed(session: CastSession, error: Int) {
            AppLogger.w("Cast session start failed: code=$error")
            _castState.update {
                it.copy(
                    isCasting = false,
                    isConnecting = false,
                    errorMessage = "Could not connect to Cast device ($error)"
                )
            }
        }

        override fun onSessionEnding(session: CastSession) {
            val pos = runCatching { remoteMediaClient?.approximateStreamPosition }
                .getOrNull()
                ?.takeIf { it > 0L }
                ?: _castState.value.positionMs
            onCastEndingSeekLocal(pos)
        }

        override fun onSessionEnded(session: CastSession, error: Int) {
            AppLogger.i("Cast session ended (error=$error)")
            cleanupSessionRefs()
            _castState.update {
                CastState(isAvailable = it.isAvailable)
            }
            onCastEndedPauseLocal()
        }

        override fun onSessionResuming(session: CastSession, sessionId: String) {
            _castState.update { it.copy(isConnecting = true) }
            applyDevice(session)
        }

        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            castSession = session
            remoteMediaClient?.unregisterCallback(remoteMediaClientCallback)
            remoteMediaClient = session.remoteMediaClient
            remoteMediaClient?.registerCallback(remoteMediaClientCallback)
            _castState.update {
                it.copy(
                    isAvailable = true,
                    isCasting = true,
                    isConnecting = false
                )
            }
            applyDevice(session)
            startPositionUpdates()
            if (wasSuspended && remoteMediaClient?.mediaStatus?.currentItemId == null) {
                scope.launch {
                    delay(800L)
                    loadCurrentMedia()
                }
            }
        }

        override fun onSessionResumeFailed(session: CastSession, error: Int) {
            cleanupSessionRefs()
            _castState.update { CastState(isAvailable = it.isAvailable) }
        }

        override fun onSessionSuspended(session: CastSession, reason: Int) {
            AppLogger.d("Cast session suspended: reason=$reason")
        }
    }

    private fun cleanupSessionRefs() {
        stopPositionUpdates()
        loadJob?.cancel()
        remoteMediaClient?.unregisterCallback(remoteMediaClientCallback)
        remoteMediaClient = null
        castSession = null
        mirroredQueueCounts.clear()
        currentMediaId = null
        lastCastItemId = -1
    }

    fun initialize(): Boolean {
        return try {
            runOnMain {
                try {
                    val ctx = CastContext.getSharedInstance(context)
                    castContext = ctx
                    val mgr = ctx.sessionManager
                    sessionManager = mgr
                    if (!listenerRegistered) {
                        mgr.addSessionManagerListener(sessionManagerListener, CastSession::class.java)
                        listenerRegistered = true
                    }
                    _castState.update { it.copy(isAvailable = true) }
                    val existing = mgr.currentCastSession
                    if (existing != null && existing.isConnected) {
                        castSession = existing
                        remoteMediaClient?.unregisterCallback(remoteMediaClientCallback)
                        remoteMediaClient = existing.remoteMediaClient
                        remoteMediaClient?.registerCallback(remoteMediaClientCallback)
                        _castState.update {
                            it.copy(
                                isAvailable = true,
                                isCasting = true,
                                isConnecting = false
                            )
                        }
                        applyDevice(existing)
                        startPositionUpdates()
                    }
                } catch (t: Throwable) {
                    AppLogger.w("Cast initialize failed: ${t.message}")
                    _castState.update { it.copy(isAvailable = false) }
                }
            }
            true
        } catch (t: Throwable) {
            AppLogger.w("Cast unavailable: ${t.message}")
            _castState.update { it.copy(isAvailable = false) }
            false
        }
    }

    fun disconnect() {
        runOnMain {
            runCatching { sessionManager?.endCurrentSession(true) }
        }
    }

    fun play() {
        runOnMain { runCatching { remoteMediaClient?.play() } }
    }

    fun pause() {
        runOnMain { runCatching { remoteMediaClient?.pause() } }
    }

    fun togglePlayPause() {
        if (_castState.value.isPlaying) pause() else play()
    }

    fun seekTo(positionMs: Long) {
        val safePos = positionMs.coerceAtLeast(0L)
        _castState.update { it.copy(positionMs = safePos) }
        runOnMain {
            val opts = MediaSeekOptions.Builder().setPosition(safePos).build()
            runCatching { remoteMediaClient?.seek(opts) }
        }
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _castState.update { it.copy(volume = clamped) }
        runOnMain {
            try {
                castSession?.let { s ->
                    s.volume = clamped.toDouble()
                    _castState.update { st -> st.copy(volume = s.volume.toFloat().coerceIn(0f, 1f)) }
                }
            } catch (e: Exception) {
                AppLogger.w("Failed to set Cast volume: ${e.message}")
            }
        }
    }

    fun loadCurrentMedia() {
        val track = currentTrackProvider() ?: return
        val (queue, idx) = queueSnapshot()
        val pos = currentPositionProvider()
        loadTrackWithQueue(track, queue, idx, pos)
    }

    /**
     * Jumps directly inside the active Cast queue when already buffered, or reloads the sliding window.
     */
    fun navigateOrLoad(
        track: TrackItem,
        queue: List<TrackItem>,
        targetIndex: Int,
        initialPositionMs: Long = 0L
    ) {
        if (!_castState.value.isCasting) return
        val client = remoteMediaClient
        val status = client?.mediaStatus
        val items = status?.queueItems
        if (initialPositionMs <= 0L && client != null && !items.isNullOrEmpty()) {
            val existing = items.firstOrNull {
                it.media?.customData?.optString("mediaId") == track.id
            }
            if (existing != null) {
                currentMediaId = track.id
                runOnMain {
                    runCatching { client.queueJumpToItem(existing.itemId, JSONObject()) }
                }
                scope.launch { extendQueueIfNeeded(targetIndex, queue) }
                return
            }
        }
        loadTrackWithQueue(track, queue, targetIndex, initialPositionMs)
    }

    fun loadTrackWithQueue(
        track: TrackItem,
        queue: List<TrackItem>,
        currentIndex: Int,
        startPositionMs: Long = 0L
    ) {
        if (!_castState.value.isCasting) return
        loadJob?.cancel()
        loadJob = scope.launch {
            isReloadingQueue = true
            try {
                var retries = 0
                var success = false
                while (!success && retries <= MAX_QUEUE_LOAD_RETRIES) {
                    if (retries > 0) delay(1000L * retries)
                    currentMediaId = track.id
                    lastCastItemId = -1
                    _castState.update { it.copy(isBuffering = true, errorMessage = null) }

                    val window = CastQueuePlanner.buildQueueWindow(
                        queue = if (queue.isNotEmpty()) queue else listOf(track),
                        currentIndex = currentIndex,
                        radius = 2
                    )
                    val mediaQueueItems = mutableListOf<MediaQueueItem>()
                    var targetWindowStart = 0
                    for ((offset, candidate) in window.items.withIndex()) {
                        val info = buildMediaInfo(candidate)
                        if (info != null) {
                            if (offset == window.startIndex) {
                                targetWindowStart = mediaQueueItems.size
                            }
                            mediaQueueItems.add(MediaQueueItem.Builder(info).build())
                        }
                    }

                    if (mediaQueueItems.isEmpty()) {
                        _castState.update { it.copy(isBuffering = false) }
                        onCastFallbackToLocal("Track has no streamable Cast URL; playing on device")
                        return@launch
                    }

                    val ok = runQueueOperation("queueLoad:${track.id}") { client ->
                        client.queueLoad(
                            mediaQueueItems.toTypedArray(),
                            targetWindowStart.coerceIn(0, mediaQueueItems.lastIndex),
                            MediaStatus.REPEAT_MODE_REPEAT_OFF,
                            startPositionMs.coerceAtLeast(0L),
                            JSONObject()
                        )
                    }
                    if (ok) {
                        mirroredQueueCounts.clear()
                        mediaQueueItems.forEach { qi ->
                            qi.media?.customData?.optString("mediaId")?.let(::markOccurrenceMirrored)
                        }
                        mediaErrorRetryCount = 0
                        _castState.update { it.copy(isBuffering = false) }
                        success = true
                    } else {
                        retries++
                    }
                }
                if (!success) {
                    _castState.update { it.copy(isBuffering = false) }
                    onCastFallbackToLocal("Cast receiver failed to load track; playing on device")
                } else {
                    delay(1200L)
                }
            } finally {
                isReloadingQueue = false
            }
        }
    }

    fun syncQueueInsert(track: TrackItem, insertNext: Boolean) {
        if (!_castState.value.isCasting) return
        scope.launch {
            val client = remoteMediaClient ?: return@launch
            val info = buildMediaInfo(track) ?: return@launch
            val item = MediaQueueItem.Builder(info).build()
            val status = client.mediaStatus ?: return@launch
            val queueItems = status.queueItems
            val curIdx = queueItems.indexOfFirst { it.itemId == status.currentItemId }
            val nextItemId = if (insertNext && curIdx in 0 until queueItems.size - 1) {
                queueItems[curIdx + 1].itemId
            } else {
                0
            }
            val ok = runQueueOperation("queueSync:${track.id}") { c ->
                if (insertNext && nextItemId != 0) {
                    c.queueInsertItems(arrayOf(item), nextItemId, JSONObject())
                } else {
                    c.queueAppendItem(item, JSONObject())
                }
            }
            if (ok) markOccurrenceMirrored(track.id)
        }
    }

    fun syncQueueRemove(trackId: String) {
        if (!_castState.value.isCasting) return
        scope.launch {
            val client = remoteMediaClient ?: return@launch
            val clean = trackId.removePrefix("youtube:")
            val match = client.mediaStatus?.queueItems?.firstOrNull {
                val mId = it.media?.customData?.optString("mediaId")
                val vId = it.media?.customData?.optString("videoId")
                mId == trackId || vId == clean
            } ?: return@launch
            val ok = runQueueOperation("queueRemove:$trackId") { c ->
                c.queueRemoveItem(match.itemId, JSONObject())
            }
            if (ok) {
                val prev = mirroredOccurrences(trackId)
                if (prev > 1) mirroredQueueCounts[trackId] = prev - 1 else mirroredQueueCounts.remove(trackId)
            }
        }
    }

    fun syncQueueClearKeepCurrent() {
        if (!_castState.value.isCasting) return
        scope.launch {
            val client = remoteMediaClient ?: return@launch
            val status = client.mediaStatus ?: return@launch
            val currentItemId = status.currentItemId
            val toRemove = status.queueItems
                .filter { it.itemId != currentItemId }
                .map { it.itemId }
                .toIntArray()
            if (toRemove.isEmpty()) return@launch
            val ok = runQueueOperation("queueClear") { c ->
                c.queueRemoveItems(toRemove, JSONObject())
            }
            if (ok) {
                val curMediaId = status.queueItems
                    .firstOrNull { it.itemId == currentItemId }
                    ?.media?.customData?.optString("mediaId")
                mirroredQueueCounts.clear()
                if (!curMediaId.isNullOrBlank()) markOccurrenceMirrored(curMediaId)
            }
        }
    }

    private fun handleCastItemChanged(status: MediaStatus) {
        val queueItems = status.queueItems
        val currentItemId = status.currentItemId
        if (currentItemId == 0 || queueItems.isEmpty()) return
        val currentIdx = queueItems.indexOfFirst { it.itemId == currentItemId }
        if (currentIdx < 0) return
        val castMediaId = queueItems[currentIdx].media?.customData?.optString("mediaId")
            ?.takeIf { it.isNotBlank() }
            ?: return

        if (castMediaId != currentMediaId) {
            currentMediaId = castMediaId
            onCastTrackChanged(castMediaId)
            val (queue, idx) = queueSnapshot()
            scope.launch { extendQueueIfNeeded(idx, queue) }
        }
    }

    private suspend fun extendQueueIfNeeded(localIndex: Int, queue: List<TrackItem>) {
        if (isReloadingQueue || !_castState.value.isCasting) return
        val client = remoteMediaClient ?: return
        if (queue.isEmpty() || localIndex !in queue.indices) return

        isReloadingQueue = true
        try {
            val snapshotCounts = mirroredQueueCounts.toMap()
            val forwardIndices = CastQueuePlanner.nextExtendForwardIndices(queue, localIndex, snapshotCounts, maxItems = 2)
            for (idx in forwardIndices) {
                val candidate = queue[idx]
                val info = buildMediaInfo(candidate) ?: continue
                val qi = MediaQueueItem.Builder(info).build()
                val ok = runQueueOperation("extendFwd:${candidate.id}") { c ->
                    c.queueAppendItem(qi, JSONObject())
                }
                if (ok) markOccurrenceMirrored(candidate.id)
            }

            val firstCastItemId = client.mediaStatus?.queueItems?.firstOrNull()?.itemId ?: 0
            if (firstCastItemId != 0) {
                val backwardIndices = CastQueuePlanner.nextExtendBackwardIndices(
                    queue,
                    localIndex,
                    mirroredQueueCounts.toMap(),
                    maxItems = 2
                )
                for (idx in backwardIndices.asReversed()) {
                    val candidate = queue[idx]
                    val info = buildMediaInfo(candidate) ?: continue
                    val qi = MediaQueueItem.Builder(info).build()
                    val ok = runQueueOperation("extendBwd:${candidate.id}") { c ->
                        c.queueInsertItems(arrayOf(qi), firstCastItemId, JSONObject())
                    }
                    if (ok) markOccurrenceMirrored(candidate.id)
                }
            }
        } finally {
            delay(400L)
            isReloadingQueue = false
        }
    }

    private suspend fun buildMediaInfo(track: TrackItem): MediaInfo? {
        val url = withContext(Dispatchers.IO) { resolveStreamUrl(track) } ?: return null
        if (!CastContentTypeHelper.isHttpStreamUrl(url)) return null

        val meta = MediaMetadata(MediaMetadata.MEDIA_TYPE_MUSIC_TRACK).apply {
            putString(MediaMetadata.KEY_TITLE, track.title)
            putString(MediaMetadata.KEY_ARTIST, track.artist)
            track.album?.takeIf { it.isNotBlank() }?.let { putString(MediaMetadata.KEY_ALBUM_TITLE, it) }
            if (track.artworkUrl.startsWith("http", ignoreCase = true)) {
                addImage(WebImage(Uri.parse(track.artworkUrl)))
            }
        }

        val custom = JSONObject()
            .put("mediaId", track.id)
            .put("videoId", track.videoId)

        return MediaInfo.Builder(url)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(CastContentTypeHelper.inferMimeType(url))
            .setMetadata(meta)
            .setCustomData(custom)
            .build()
    }

    private suspend fun runQueueOperation(
        opName: String,
        execute: (RemoteMediaClient) -> PendingResult<RemoteMediaClient.MediaChannelResult>
    ): Boolean = queueMutationMutex.withLock {
        val client = remoteMediaClient ?: return@withLock false
        withContext(Dispatchers.Main) {
            val outcome = withTimeoutOrNull(10_000L) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    val pending = try {
                        execute(client)
                    } catch (e: Exception) {
                        AppLogger.w("Cast queue op '$opName' threw: ${e.message}")
                        if (cont.isActive) cont.resume(false)
                        return@suspendCancellableCoroutine
                    }
                    pending.setResultCallback { res ->
                        val ok = res.status.isSuccess
                        if (!ok) {
                            AppLogger.w("Cast queue op '$opName' rejected: ${res.status.statusCode}")
                        }
                        if (cont.isActive) cont.resume(ok)
                    }
                }
            } ?: false
            outcome
        }
    }

    private fun startPositionUpdates() {
        positionUpdateJob?.cancel()
        positionUpdateJob = scope.launch {
            while (isActive && _castState.value.isCasting) {
                val pos = runCatching { remoteMediaClient?.approximateStreamPosition }
                    .getOrNull()
                    ?.coerceAtLeast(0L)
                if (pos != null) {
                    _castState.update { it.copy(positionMs = pos) }
                }
                delay(500L)
            }
        }
    }

    private fun stopPositionUpdates() {
        positionUpdateJob?.cancel()
        positionUpdateJob = null
    }

    fun release() {
        cleanupSessionRefs()
        runOnMain {
            if (listenerRegistered) {
                runCatching {
                    sessionManager?.removeSessionManagerListener(sessionManagerListener, CastSession::class.java)
                }
                listenerRegistered = false
            }
        }
    }

    companion object {
        private const val MAX_QUEUE_LOAD_RETRIES = 2
        private const val MAX_MEDIA_ERROR_RETRIES = 2

        fun isCastAvailable(context: Context): Boolean {
            return try {
                CastContext.getSharedInstance(context)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }
}
