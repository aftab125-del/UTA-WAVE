package com.uta.wave.desktop.connect

import com.uta.wave.core.connect.ConnectAccountBundle
import com.uta.wave.core.connect.ConnectControlRequest
import com.uta.wave.core.connect.ConnectEpisodeDto
import com.uta.wave.core.connect.ConnectHandoffRequest
import com.uta.wave.core.connect.ConnectPairStartRequest
import com.uta.wave.core.connect.ConnectPairVerifyRequest
import com.uta.wave.core.connect.ConnectPairVerifyResponse
import com.uta.wave.core.connect.ConnectPeer
import com.uta.wave.core.connect.ConnectPeerState
import com.uta.wave.core.connect.ConnectPlaylistDto
import com.uta.wave.core.connect.ConnectSyncBundle
import com.uta.wave.core.connect.ConnectSyncDetails
import com.uta.wave.core.connect.ConnectTrackDto
import com.uta.wave.core.connect.ConnectUnpairRequest
import com.uta.wave.core.connect.WaveConnectDefaults
import com.uta.wave.core.connect.WaveConnectHttpClient
import com.uta.wave.core.connect.WaveConnectHttpServer
import com.uta.wave.core.connect.WaveConnectLanBeacon
import com.uta.wave.core.connect.WaveConnectProtocol
import com.uta.wave.core.connect.WaveConnectServerDelegate
import com.uta.wave.core.model.TrackItem
import com.uta.wave.desktop.account.DesktopAccountManager
import com.uta.wave.desktop.data.DesktopDatabase
import com.uta.wave.desktop.data.DesktopPlaylist
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class DesktopPairingSession(
    val peer: ConnectPeer,
    val code: String,
    val expiresAtMs: Long,
    val secondsLeft: Int
)

data class DesktopIncomingPairRequest(
    val peer: ConnectPeer,
    val expiresAtMs: Long,
    val busy: Boolean = false,
    val error: String? = null
)

interface DesktopPlaybackConnectBridge {
    fun captureLocalState(): ConnectPeerState
    fun onRemoteControl(req: ConnectControlRequest): ConnectPeerState
    fun onRemoteHandoff(req: ConnectHandoffRequest): ConnectPeerState
}

/**
 * Windows Desktop counterpart for Wave Connect (LAN broadcast + ADB USB loopback continuity,
 * 6-digit PIN pairing, playback handoff, and bidirectional Account/Playlist/Podcast sync).
 */
class DesktopConnectManager private constructor() {

    companion object {
        @Volatile
        private var INSTANCE: DesktopConnectManager? = null

        fun getInstance(): DesktopConnectManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: DesktopConnectManager().also { INSTANCE = it }
            }

        private fun getConnectFile(): File {
            val localAppData = System.getenv("LOCALAPPDATA")
                ?: (System.getProperty("user.home") + File.separator + "AppData" + File.separator + "Local")
            val dir = File(localAppData, "UTA-wave")
            if (!dir.exists()) dir.mkdirs()
            return File(dir, "wave_connect.json")
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectFile = getConnectFile()
    private val peerMap = ConcurrentHashMap<String, ConnectPeer>()

    @Volatile
    private var playbackBridge: DesktopPlaybackConnectBridge? = null

    val deviceId: String
    val deviceName: String = runCatching { InetAddress.getLocalHost().hostName }
        .getOrNull()?.takeIf { it.isNotBlank() } ?: "UTA-wave Desktop"

    private val _pairedPeerId = MutableStateFlow<String?>(null)
    val pairedPeerId: StateFlow<String?> = _pairedPeerId.asStateFlow()

    private val _pairedPeerName = MutableStateFlow<String?>(null)
    val pairedPeerName: StateFlow<String?> = _pairedPeerName.asStateFlow()

    private var pairToken: String? = null
    private var episodesStore = listOf<ConnectEpisodeDto>()

    private val _peers = MutableStateFlow<List<ConnectPeer>>(emptyList())
    val peers: StateFlow<List<ConnectPeer>> = _peers.asStateFlow()

    private val _pairingSession = MutableStateFlow<DesktopPairingSession?>(null)
    val pairingSession: StateFlow<DesktopPairingSession?> = _pairingSession.asStateFlow()

    private val _incomingPairRequest = MutableStateFlow<DesktopIncomingPairRequest?>(null)
    val incomingPairRequest: StateFlow<DesktopIncomingPairRequest?> = _incomingPairRequest.asStateFlow()

    private val _activeRemotePeer = MutableStateFlow<ConnectPeer?>(null)
    val activeRemotePeer: StateFlow<ConnectPeer?> = _activeRemotePeer.asStateFlow()

    private val _remoteState = MutableStateFlow<ConnectPeerState?>(null)
    val remoteState: StateFlow<ConnectPeerState?> = _remoteState.asStateFlow()

    private val _syncBusy = MutableStateFlow(false)
    val syncBusy: StateFlow<Boolean> = _syncBusy.asStateFlow()

    private val _syncDetails = MutableStateFlow(ConnectSyncDetails())
    val syncDetails: StateFlow<ConnectSyncDetails> = _syncDetails.asStateFlow()

    private val _syncLogs = MutableStateFlow<List<String>>(emptyList())
    val syncLogs: StateFlow<List<String>> = _syncLogs.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _listeningPort = MutableStateFlow(-1)
    val listeningPort: StateFlow<Int> = _listeningPort.asStateFlow()

    private var httpServer: WaveConnectHttpServer? = null
    private var lanBeacon: WaveConnectLanBeacon? = null
    private var adbProbeJob: Job? = null
    private var syncLoopJob: Job? = null
    private var remotePollJob: Job? = null
    private var pairingJob: Job? = null
    @Volatile
    private var running = false

    init {
        val loaded = loadPersistedConfig()
        deviceId = loaded.deviceId
        _pairedPeerId.value = loaded.pairedPeerId
        _pairedPeerName.value = loaded.pairedPeerName
        pairToken = loaded.pairToken
        episodesStore = loaded.episodes
    }

    private data class PersistedConnectState(
        val deviceId: String,
        val pairedPeerId: String?,
        val pairedPeerName: String?,
        val pairToken: String?,
        val episodes: List<ConnectEpisodeDto>
    )

    private fun loadPersistedConfig(): PersistedConnectState {
        return try {
            if (!connectFile.exists()) {
                val id = UUID.randomUUID().toString().replace("-", "").take(12)
                return PersistedConnectState(id, null, null, null, emptyList())
            }
            val obj = JSONObject(connectFile.readText(Charsets.UTF_8))
            val id = obj.optString("deviceId", "").ifBlank {
                UUID.randomUUID().toString().replace("-", "").take(12)
            }
            val epsRaw = obj.optJSONArray("episodes")?.toString()
            val eps = if (!epsRaw.isNullOrBlank()) {
                WaveConnectProtocol.decodeEpisodes(epsRaw)
            } else emptyList()
            PersistedConnectState(
                deviceId = id,
                pairedPeerId = obj.optString("pairedPeerId", "").takeIf { it.isNotBlank() },
                pairedPeerName = obj.optString("pairedPeerName", "").takeIf { it.isNotBlank() },
                pairToken = obj.optString("pairToken", "").takeIf { it.isNotBlank() },
                episodes = eps
            )
        } catch (_: Exception) {
            PersistedConnectState(
                deviceId = UUID.randomUUID().toString().replace("-", "").take(12),
                pairedPeerId = null,
                pairedPeerName = null,
                pairToken = null,
                episodes = emptyList()
            )
        }
    }

    @Synchronized
    private fun persistConfig() {
        runCatching {
            val epsJson = WaveConnectProtocol.encodeEpisodes(episodesStore)
            val obj = JSONObject().apply {
                put("deviceId", deviceId)
                _pairedPeerId.value?.let { put("pairedPeerId", it) }
                _pairedPeerName.value?.let { put("pairedPeerName", it) }
                pairToken?.let { put("pairToken", it) }
                put("episodes", JSONArray(epsJson))
            }
            connectFile.writeText(obj.toString(2), Charsets.UTF_8)
        }
    }

    fun attachPlaybackBridge(bridge: DesktopPlaybackConnectBridge) {
        playbackBridge = bridge
    }

    @Synchronized
    fun start() {
        if (running) return
        running = true

        val delegate = object : WaveConnectServerDelegate {
            override suspend fun getLocalState(): ConnectPeerState {
                return playbackBridge?.captureLocalState() ?: ConnectPeerState(
                    deviceId = deviceId,
                    deviceName = deviceName,
                    platform = "desktop",
                    episodes = episodesStore
                )
            }

            override suspend fun applyControl(req: ConnectControlRequest): ConnectPeerState {
                if (req.action == "pause" && !req.controllerPeerId.isNullOrBlank()) {
                    peerMap[req.controllerPeerId]?.let { peer ->
                        _activeRemotePeer.value = peer
                        startRemotePolling(peer)
                    }
                }
                return playbackBridge?.onRemoteControl(req) ?: getLocalState()
            }

            override suspend fun applyHandoff(req: ConnectHandoffRequest): ConnectPeerState {
                _activeRemotePeer.value = null
                remotePollJob?.cancel()
                if (req.episodes.isNotEmpty()) {
                    episodesStore = WaveConnectProtocol.mergeEpisodeProgress(episodesStore, req.episodes)
                    persistConfig()
                }
                return playbackBridge?.onRemoteHandoff(req) ?: getLocalState()
            }

            override suspend fun syncEpisodes(remote: List<ConnectEpisodeDto>): List<ConnectEpisodeDto> {
                episodesStore = WaveConnectProtocol.mergeEpisodeProgress(episodesStore, remote)
                persistConfig()
                return episodesStore
            }

            override suspend fun onPairStart(req: ConnectPairStartRequest, remoteHost: String): Boolean {
                val peer = peerMap[req.deviceId] ?: ConnectPeer(
                    id = req.deviceId,
                    name = req.deviceName.ifBlank { "Android Phone" },
                    platform = req.platform.ifBlank { "android" },
                    host = req.host?.takeIf { it.isNotBlank() } ?: remoteHost,
                    port = req.port.takeIf { it > 0 } ?: WaveConnectDefaults.ANDROID_PORT,
                    lastSeenMs = System.currentTimeMillis()
                )
                peerMap[peer.id] = peer
                publishPeers()
                _incomingPairRequest.value = DesktopIncomingPairRequest(peer = peer, expiresAtMs = req.expiresAtMs)
                return true
            }

            override suspend fun onPairVerify(req: ConnectPairVerifyRequest): ConnectPairVerifyResponse {
                val session = _pairingSession.value
                val (ok, err) = WaveConnectProtocol.verifyPairingCode(
                    expectedCode = session?.code,
                    submittedCode = req.code,
                    expiresAtMs = session?.expiresAtMs ?: 0L
                )
                if (!ok) return ConnectPairVerifyResponse(ok = false, error = err)

                val token = UUID.randomUUID().toString().replace("-", "")
                val boundId = req.deviceId.ifBlank { session!!.peer.id }
                val boundName = req.deviceName.ifBlank { session!!.peer.name }
                _pairedPeerId.value = boundId
                _pairedPeerName.value = boundName
                pairToken = token
                persistConfig()
                cancelPairing()
                _statusMessage.value = "Paired with $boundName"
                appendLog("Paired with $boundName")
                return ConnectPairVerifyResponse(ok = true, pairToken = token)
            }

            override suspend fun onUnpair(req: ConnectUnpairRequest): Boolean {
                if (_pairedPeerId.value == null || _pairedPeerId.value == req.deviceId) {
                    _pairedPeerId.value = null
                    _pairedPeerName.value = null
                    pairToken = null
                    persistConfig()
                    _statusMessage.value = "Unpaired by remote device"
                    appendLog("Unpaired by remote device")
                }
                return true
            }

            override suspend fun onSyncBundle(incoming: ConnectSyncBundle): ConnectSyncBundle {
                applyIncomingSyncBundle(incoming)
                return buildLocalSyncBundle()
            }
        }

        val server = WaveConnectHttpServer(WaveConnectDefaults.DESKTOP_PORT, scope, delegate)
        val port = server.start()
        httpServer = server
        _listeningPort.value = port

        val beacon = WaveConnectLanBeacon(
            deviceId = deviceId,
            deviceName = deviceName,
            platform = "desktop",
            httpPortProvider = { _listeningPort.value },
            scope = scope,
            onPeerDiscovered = { peer ->
                peerMap[peer.id] = peer
                publishPeers()
            }
        )
        beacon.start()
        lanBeacon = beacon

        adbProbeJob = scope.launch {
            while (isActive && running) {
                probeAdbLoopback()
                delay(6_000L)
            }
        }

        syncLoopJob = scope.launch {
            while (isActive && running) {
                delay(300_000L)
                if (_pairedPeerId.value != null) {
                    forceSyncNow()
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        pairingJob?.cancel()
        adbProbeJob?.cancel()
        syncLoopJob?.cancel()
        remotePollJob?.cancel()
        lanBeacon?.stop()
        httpServer?.stop()
        lanBeacon = null
        httpServer = null
    }

    suspend fun probeAdbLoopback(): ConnectPeer? {
        val peer = WaveConnectHttpClient.probeLoopbackPeer(WaveConnectDefaults.ANDROID_PORT)
            ?: return null
        if (peer.id == deviceId) return null
        peerMap[peer.id] = peer
        publishPeers()
        return peer
    }

    fun addManualUsbOrLanPeer(hostInput: String = "127.0.0.1", port: Int = WaveConnectDefaults.ANDROID_PORT) {
        scope.launch {
            val probeTarget = ConnectPeer("manual_$hostInput", hostInput, "android", hostInput.trim(), port)
            val body = WaveConnectHttpClient.getWithFallback(probeTarget, "/v1/state")
            if (body == null) {
                _statusMessage.value = "No UTA-wave phone found at $hostInput:$port"
                return@launch
            }
            val st = WaveConnectProtocol.decodePeerState(body)
            if (st != null && st.deviceId != deviceId) {
                val peer = ConnectPeer(
                    id = st.deviceId,
                    name = if (hostInput == "127.0.0.1") "${st.deviceName} (USB)" else st.deviceName,
                    platform = st.platform,
                    host = hostInput.trim(),
                    port = port,
                    lastSeenMs = System.currentTimeMillis()
                )
                peerMap[peer.id] = peer
                publishPeers()
                _statusMessage.value = "Connected to ${peer.name}"
            }
        }
    }

    private fun publishPeers() {
        _peers.value = peerMap.values.sortedBy { it.name.lowercase() }
    }

    fun startPairing(peer: ConnectPeer) {
        pairingJob?.cancel()
        pairingJob = scope.launch {
            while (isActive && _pairedPeerId.value != peer.id) {
                val code = WaveConnectProtocol.generatePairingCode()
                val exp = System.currentTimeMillis() + WaveConnectDefaults.PAIR_CODE_TTL_MS
                _pairingSession.value = DesktopPairingSession(peer, code, exp, 60)
                val req = ConnectPairStartRequest(
                    deviceId = deviceId,
                    deviceName = deviceName,
                    platform = "desktop",
                    host = WaveConnectProtocol.findLocalLanIpv4(),
                    port = _listeningPort.value.takeIf { it > 0 } ?: WaveConnectDefaults.DESKTOP_PORT,
                    expiresAtMs = exp
                )
                WaveConnectHttpClient.postWithFallback(
                    peer,
                    "/v1/pair/start",
                    WaveConnectProtocol.encodePairStart(req)
                )
                for (sec in 59 downTo 0) {
                    delay(1000L)
                    val cur = _pairingSession.value ?: return@launch
                    if (_pairedPeerId.value == peer.id) return@launch
                    _pairingSession.value = cur.copy(secondsLeft = sec)
                }
            }
        }
    }

    fun cancelPairing() {
        pairingJob?.cancel()
        pairingJob = null
        _pairingSession.value = null
    }

    fun dismissIncomingPairRequest() {
        _incomingPairRequest.value = null
    }

    fun submitIncomingPairCode(code: String) {
        val req = _incomingPairRequest.value ?: return
        val clean = code.trim()
        if (clean.length != 6) {
            _incomingPairRequest.value = req.copy(error = "Enter the 6-digit code shown on your phone")
            return
        }
        _incomingPairRequest.value = req.copy(busy = true, error = null)
        scope.launch {
            val verifyJson = WaveConnectProtocol.encodePairVerify(
                ConnectPairVerifyRequest(deviceId = deviceId, deviceName = deviceName, code = clean)
            )
            val body = WaveConnectHttpClient.postWithFallback(req.peer, "/v1/pair/verify", verifyJson)
            val resp = body?.let { WaveConnectProtocol.decodePairVerifyResponse(it) }
            if (resp?.ok == true) {
                _pairedPeerId.value = req.peer.id
                _pairedPeerName.value = req.peer.name
                pairToken = resp.pairToken
                persistConfig()
                _incomingPairRequest.value = null
                _statusMessage.value = "Paired with ${req.peer.name}"
                appendLog("Paired with ${req.peer.name}")
                forceSyncNow(req.peer)
            } else {
                _incomingPairRequest.value = req.copy(
                    busy = false,
                    error = resp?.error ?: "Invalid code or phone unreachable"
                )
            }
        }
    }

    fun unpair() {
        val target = _peers.value.firstOrNull { it.id == _pairedPeerId.value }
        _pairedPeerId.value = null
        _pairedPeerName.value = null
        pairToken = null
        _activeRemotePeer.value = null
        remotePollJob?.cancel()
        persistConfig()
        _statusMessage.value = "Unpaired"
        appendLog("Unpaired")
        if (target != null) {
            scope.launch {
                val json = WaveConnectProtocol.encodeUnpair(ConnectUnpairRequest(deviceId))
                WaveConnectHttpClient.postWithFallback(target, "/v1/pair/unpair", json)
            }
        }
    }

    fun handoffToPeer(peer: ConnectPeer) {
        val bridge = playbackBridge ?: return
        _activeRemotePeer.value = peer
        startRemotePolling(peer)
        scope.launch {
            val st = bridge.captureLocalState()
            bridge.onRemoteControl(ConnectControlRequest(action = "pause"))
            val items = st.queue.ifEmpty { listOfNotNull(st.current) }
            if (items.isEmpty()) {
                _statusMessage.value = "Connected to ${peer.name}"
                return@launch
            }
            val payload = WaveConnectProtocol.encodeHandoff(
                ConnectHandoffRequest(
                    items = items,
                    index = st.index.coerceIn(0, items.lastIndex),
                    positionMs = st.positionMs,
                    source = st.source ?: "desktop_handoff",
                    playImmediately = true,
                    episodes = episodesStore
                )
            )
            val raw = WaveConnectHttpClient.postWithFallback(peer, "/v1/handoff", payload)
            if (raw != null) {
                WaveConnectProtocol.decodePeerState(raw)?.let { _remoteState.value = it }
                _statusMessage.value = "Playing on ${peer.name}"
            } else {
                _statusMessage.value = "Handoff to ${peer.name} failed"
            }
        }
    }

    fun continueFromPeer(peer: ConnectPeer) {
        remotePollJob?.cancel()
        _activeRemotePeer.value = null
        _remoteState.value = null
        val bridge = playbackBridge ?: return
        scope.launch {
            val raw = WaveConnectHttpClient.getWithFallback(peer, "/v1/state") ?: run {
                _statusMessage.value = "Could not reach ${peer.name}"
                return@launch
            }
            val st = WaveConnectProtocol.decodePeerState(raw)
                ?: return@launch
            val pauseJson = WaveConnectProtocol.encodeControl(
                ConnectControlRequest(action = "pause", controllerPeerId = deviceId)
            )
            WaveConnectHttpClient.postWithFallback(peer, "/v1/control", pauseJson)
            val items = st.queue.ifEmpty { listOfNotNull(st.current) }
            if (items.isNotEmpty()) {
                bridge.onRemoteHandoff(
                    ConnectHandoffRequest(
                        items = items,
                        index = st.index,
                        positionMs = st.positionMs,
                        source = st.source,
                        playImmediately = true,
                        episodes = st.episodes
                    )
                )
                _statusMessage.value = "Continued from ${peer.name}"
            }
        }
    }

    fun disconnectRemoteControl() {
        remotePollJob?.cancel()
        _activeRemotePeer.value = null
        _remoteState.value = null
    }

    fun sendRemoteControl(action: String, positionMs: Long? = null, volume: Float? = null) {
        val peer = _activeRemotePeer.value ?: return
        scope.launch {
            val req = WaveConnectProtocol.encodeControl(
                ConnectControlRequest(action = action, positionMs = positionMs, volume = volume)
            )
            val raw = WaveConnectHttpClient.postWithFallback(peer, "/v1/control", req)
            if (raw != null) {
                WaveConnectProtocol.decodePeerState(raw)?.let { _remoteState.value = it }
            }
        }
    }

    private fun startRemotePolling(peer: ConnectPeer) {
        remotePollJob?.cancel()
        remotePollJob = scope.launch {
            while (isActive && _activeRemotePeer.value?.id == peer.id) {
                val raw = WaveConnectHttpClient.getWithFallback(peer, "/v1/state")
                if (raw != null) {
                    WaveConnectProtocol.decodePeerState(raw)?.let { _remoteState.value = it }
                }
                delay(1_000L)
            }
        }
    }

    fun forceSyncNow(peerOverride: ConnectPeer? = null) {
        val target = peerOverride ?: _peers.value.firstOrNull { it.id == _pairedPeerId.value } ?: return
        if (_syncBusy.value) return
        _syncBusy.value = true
        scope.launch {
            try {
                val bundle = buildLocalSyncBundle()
                val raw = WaveConnectHttpClient.postWithFallback(
                    target,
                    "/v1/sync",
                    WaveConnectProtocol.encodeSyncBundle(bundle),
                    timeoutMs = 6_000
                )
                if (raw != null) {
                    val incoming = WaveConnectProtocol.decodeSyncBundle(raw) ?: error("Invalid sync bundle")
                    applyIncomingSyncBundle(incoming)
                    _statusMessage.value = "Synced with ${target.name}"
                } else {
                    _statusMessage.value = "Sync failed: peer unreachable"
                }
            } catch (e: Exception) {
                _statusMessage.value = "Sync error: ${e.message}"
                appendLog("Sync error: ${e.message}")
            } finally {
                _syncBusy.value = false
            }
        }
    }

    private fun buildLocalSyncBundle(): ConnectSyncBundle {
        val acct = DesktopAccountManager.getInstance().currentProfile
        val db = DesktopDatabase.getInstance()
        val lib = db.loadLibrary()
        val accountBundle = if (acct.isLoggedIn && !acct.cookie.isNullOrBlank()) {
            ConnectAccountBundle(
                cookie = acct.cookie,
                sapisid = acct.sapisid,
                name = acct.name,
                email = acct.email,
                handle = acct.handle
            )
        } else null

        val pls = lib.playlists.map { pl ->
            ConnectPlaylistDto(
                syncId = pl.id,
                title = pl.name,
                artworkUrl = pl.coverUrl,
                isSpotify = pl.name.contains("Spotify", ignoreCase = true),
                tracks = pl.tracks.map { tr ->
                    ConnectTrackDto(
                        videoId = tr.videoId,
                        title = tr.title,
                        artist = tr.artist,
                        album = tr.album,
                        artworkUrl = tr.artworkUrl,
                        durationSec = tr.durationSeconds
                    )
                }
            )
        }
        return ConnectSyncBundle(
            senderId = deviceId,
            senderName = deviceName,
            sentAtMs = System.currentTimeMillis(),
            googleAccount = accountBundle,
            playlists = pls,
            episodes = episodesStore
        )
    }

    private fun applyIncomingSyncBundle(incoming: ConnectSyncBundle) {
        val now = System.currentTimeMillis()
        val acctMgr = DesktopAccountManager.getInstance()
        val curProfile = acctMgr.currentProfile
        val incAcct = incoming.googleAccount
        val acctStatus = if (incAcct != null && incAcct.cookie.isNotBlank()) {
            if (!curProfile.isLoggedIn || curProfile.cookie.isNullOrBlank()) {
                acctMgr.saveSession(
                    cookieHeader = incAcct.cookie,
                    userName = incAcct.name.ifBlank { "Connected User" },
                    userEmail = incAcct.email.ifBlank { "Synced via Wave Connect" },
                    handle = incAcct.handle
                )
                appendLog("Signed into YouTube Music via ${incoming.senderName}")
                "Signed in (${incAcct.name.ifBlank { "Active" }})"
            } else {
                "Synced (${curProfile.name})"
            }
        } else {
            if (curProfile.isLoggedIn) "Active (${curProfile.name})" else "Not signed in"
        }

        val db = DesktopDatabase.getInstance()
        val existingPls = db.loadLibrary().playlists
        var mergedCount = 0
        var spotifyCount = 0
        incoming.playlists.forEach { plDto ->
            if (plDto.isSpotify) spotifyCount++
            val tracks = plDto.tracks.map { dto ->
                val vid = dto.videoId.ifBlank { "search:${dto.artist} ${dto.title}" }
                TrackItem(
                    id = vid,
                    videoId = vid,
                    title = dto.title,
                    artist = dto.artist,
                    album = dto.album,
                    artworkUrl = dto.artworkUrl,
                    durationSeconds = dto.durationSec
                )
            }
            val match: DesktopPlaylist? = existingPls.firstOrNull {
                it.name.equals(plDto.title, ignoreCase = true)
            }
            if (match == null) {
                val created = db.createPlaylist(plDto.title, tracks.firstOrNull())
                if (tracks.size > 1) {
                    db.updatePlaylistTracks(created.id, tracks)
                }
                mergedCount++
            } else if (tracks.isNotEmpty()) {
                val existingKeys = match.tracks.map { "${it.title.lowercase()}|${it.artist.lowercase()}" }.toSet()
                val newOnly = tracks.filter { "${it.title.lowercase()}|${it.artist.lowercase()}" !in existingKeys }
                if (newOnly.isNotEmpty()) {
                    db.updatePlaylistTracks(match.id, match.tracks + newOnly)
                    mergedCount++
                }
            }
        }

        episodesStore = WaveConnectProtocol.mergeEpisodeProgress(episodesStore, incoming.episodes)
        persistConfig()

        _syncDetails.value = ConnectSyncDetails(
            lastSyncAtMs = now,
            accountStatus = acctStatus,
            playlistsStatus = "$mergedCount playlists updated (${incoming.playlists.size} received)",
            spotifyStatus = "$spotifyCount Spotify playlists",
            episodesStatus = "${episodesStore.size} episodes"
        )
        appendLog("Sync with ${incoming.senderName}: $mergedCount playlists, ${episodesStore.size} episodes")
    }

    private fun appendLog(entry: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        _syncLogs.value = (listOf("$stamp · $entry") + _syncLogs.value).take(25)
    }
}
