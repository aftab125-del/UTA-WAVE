package com.uta.wave.connect

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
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
import com.uta.wave.data.account.AccountManager
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.podcast.EpisodeProgressRecord
import com.uta.wave.data.podcast.PodcastEpisodePolicy
import com.uta.wave.data.spotify.SpotifySessionManager
import com.uta.wave.player.AppLogger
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
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class AndroidPairingSession(
    val peer: ConnectPeer,
    val code: String,
    val expiresAtMs: Long,
    val secondsLeft: Int
)

data class AndroidIncomingPairRequest(
    val peer: ConnectPeer,
    val expiresAtMs: Long,
    val busy: Boolean = false,
    val error: String? = null
)

interface AndroidPlaybackConnectBridge {
    fun captureLocalState(): ConnectPeerState
    suspend fun onRemoteControl(req: ConnectControlRequest): ConnectPeerState
    suspend fun onRemoteHandoff(req: ConnectHandoffRequest): ConnectPeerState
    fun pauseLocalForRemoteControl()
}

object WaveConnectMapper {
    fun trackToDto(track: TrackItem): ConnectTrackDto = ConnectTrackDto(
        videoId = track.videoId.ifBlank { track.id },
        title = track.title,
        artist = track.artist,
        album = track.album,
        artworkUrl = track.artworkUrl,
        durationSec = track.durationSeconds.coerceAtLeast(0),
        isPodcast = PodcastEpisodePolicy.isPodcastEpisode(track)
    )

    fun dtoToTrack(dto: ConnectTrackDto): TrackItem = TrackItem(
        id = dto.videoId,
        videoId = dto.videoId,
        title = dto.title,
        artist = dto.artist,
        album = dto.album,
        artworkUrl = dto.artworkUrl,
        durationSeconds = dto.durationSec.coerceAtLeast(0)
    )

    fun episodeToDto(rec: EpisodeProgressRecord): ConnectEpisodeDto = ConnectEpisodeDto(
        videoId = rec.videoId,
        positionMs = rec.positionMs,
        durationMs = rec.durationMs,
        finished = rec.finished,
        updatedAt = rec.updatedAt,
        title = rec.title,
        show = rec.showName,
        artworkUrl = rec.artworkUrl
    )

    fun dtoToEpisode(dto: ConnectEpisodeDto): EpisodeProgressRecord = EpisodeProgressRecord(
        episodeId = dto.videoId,
        videoId = dto.videoId,
        title = dto.title ?: "Podcast Episode",
        showName = dto.show ?: "Podcast",
        showBrowseId = null,
        artworkUrl = dto.artworkUrl,
        positionMs = dto.positionMs.coerceAtLeast(0L),
        durationMs = dto.durationMs.coerceAtLeast(0L),
        finished = dto.finished,
        dismissed = false,
        updatedAt = dto.updatedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
    )
}

/**
 * Android Wave Connect manager: NSD (_utawave._tcp.) + UDP LAN broadcast + ADB USB (127.0.0.1:45871),
 * 6-digit PIN pairing, playback handoff/remote control, and bidirectional sync with UTA-wave Desktop.
 */
class WaveConnectManager private constructor(private val appContext: Context) {

    companion object {
        private const val PREFS_NAME = "uta_wave_connect"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_PAIRED_ID = "paired_peer_id"
        private const val KEY_PAIRED_NAME = "paired_peer_name"
        private const val KEY_PAIR_TOKEN = "pair_token"

        @Volatile
        private var INSTANCE: WaveConnectManager? = null

        fun getInstance(context: Context): WaveConnectManager =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: WaveConnectManager(context.applicationContext).also { INSTANCE = it }
            }
    }

    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val peerMap = ConcurrentHashMap<String, ConnectPeer>()

    @Volatile
    private var bridge: AndroidPlaybackConnectBridge? = null

    val deviceId: String = prefs.getString(KEY_DEVICE_ID, null)
        ?: UUID.randomUUID().toString().replace("-", "").take(12).also { id ->
            prefs.edit().putString(KEY_DEVICE_ID, id).apply()
        }

    val deviceName: String
        get() = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android Device"

    private val _peers = MutableStateFlow<List<ConnectPeer>>(emptyList())
    val peers: StateFlow<List<ConnectPeer>> = _peers.asStateFlow()

    private val _pairedPeerId = MutableStateFlow<String?>(prefs.getString(KEY_PAIRED_ID, null))
    val pairedPeerId: StateFlow<String?> = _pairedPeerId.asStateFlow()

    private val _pairedPeerName = MutableStateFlow<String?>(prefs.getString(KEY_PAIRED_NAME, null))
    val pairedPeerName: StateFlow<String?> = _pairedPeerName.asStateFlow()

    private val _pairingSession = MutableStateFlow<AndroidPairingSession?>(null)
    val pairingSession: StateFlow<AndroidPairingSession?> = _pairingSession.asStateFlow()

    private val _incomingPairRequest = MutableStateFlow<AndroidIncomingPairRequest?>(null)
    val incomingPairRequest: StateFlow<AndroidIncomingPairRequest?> = _incomingPairRequest.asStateFlow()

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

    private var nsdManager: NsdManager? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var httpServer: WaveConnectHttpServer? = null
    private var lanBeacon: WaveConnectLanBeacon? = null
    private var adbProbeJob: Job? = null
    private var remotePollJob: Job? = null
    private var syncLoopJob: Job? = null
    private var pairingJob: Job? = null

    @Volatile
    private var running = false

    @Volatile
    private var foregroundDiscoveryActive = true

    fun attachBridge(playbackBridge: AndroidPlaybackConnectBridge) {
        bridge = playbackBridge
    }

    @Synchronized
    fun setForegroundDiscoveryActive(active: Boolean) {
        foregroundDiscoveryActive = active
        if (!running) return
        if (active) {
            startDiscoveryTransports()
        } else {
            val pairingInFlight = _pairingSession.value != null || _incomingPairRequest.value != null
            if (!pairingInFlight) {
                stopDiscoveryTransports()
            }
        }
    }

    @Synchronized
    fun start() {
        if (running) return
        running = true

        val delegate = object : WaveConnectServerDelegate {
            override suspend fun getLocalState(): ConnectPeerState {
                val b = bridge
                return if (b != null) {
                    withContext(Dispatchers.Main) { b.captureLocalState() }
                } else {
                    ConnectPeerState(deviceId, deviceName, "android")
                }
            }

            override suspend fun applyControl(req: ConnectControlRequest): ConnectPeerState {
                if (req.action == "pause" && !req.controllerPeerId.isNullOrBlank()) {
                    peerMap[req.controllerPeerId]?.let { peer ->
                        _activeRemotePeer.value = peer
                        startRemotePolling(peer)
                    }
                }
                val b = bridge ?: return getLocalState()
                return withContext(Dispatchers.Main) { b.onRemoteControl(req) }
            }

            override suspend fun applyHandoff(req: ConnectHandoffRequest): ConnectPeerState {
                _activeRemotePeer.value = null
                remotePollJob?.cancel()
                if (req.episodes.isNotEmpty()) {
                    mergeEpisodesIntoLocalDb(req.episodes)
                }
                val b = bridge ?: return getLocalState()
                return withContext(Dispatchers.Main) { b.onRemoteHandoff(req) }
            }

            override suspend fun syncEpisodes(remote: List<ConnectEpisodeDto>): List<ConnectEpisodeDto> {
                return mergeEpisodesIntoLocalDb(remote)
            }

            override suspend fun onPairStart(req: ConnectPairStartRequest, remoteHost: String): Boolean {
                val peer = peerMap[req.deviceId] ?: ConnectPeer(
                    id = req.deviceId,
                    name = req.deviceName.ifBlank { "UTA-wave Desktop" },
                    platform = req.platform.ifBlank { "desktop" },
                    host = req.host?.takeIf { it.isNotBlank() } ?: remoteHost,
                    port = req.port.takeIf { it > 0 } ?: WaveConnectDefaults.DESKTOP_PORT,
                    lastSeenMs = System.currentTimeMillis()
                )
                peerMap[peer.id] = peer
                publishPeers()
                _incomingPairRequest.value = AndroidIncomingPairRequest(peer = peer, expiresAtMs = req.expiresAtMs)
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
                savePairing(boundId, boundName, token)
                cancelPairing()
                _statusMessage.value = "Paired with $boundName"
                appendLog("Paired with $boundName")
                return ConnectPairVerifyResponse(ok = true, pairToken = token)
            }

            override suspend fun onUnpair(req: ConnectUnpairRequest): Boolean {
                if (_pairedPeerId.value == null || _pairedPeerId.value == req.deviceId) {
                    clearPairing("Unpaired by remote device")
                }
                return true
            }

            override suspend fun onSyncBundle(incoming: ConnectSyncBundle): ConnectSyncBundle {
                applyIncomingSyncBundle(incoming)
                return buildLocalSyncBundle()
            }
        }

        val server = WaveConnectHttpServer(WaveConnectDefaults.ANDROID_PORT, scope, delegate)
        val localPort = server.start()
        httpServer = server
        _listeningPort.value = localPort

        if (foregroundDiscoveryActive) {
            startDiscoveryTransports()
        }

        syncLoopJob = scope.launch {
            while (isActive && running) {
                delay(300_000L)
                if (_pairedPeerId.value != null) {
                    forceSyncNow()
                }
            }
        }
        AppLogger.i("WaveConnectManager started on port $localPort as $deviceName ($deviceId)")
    }

    @Synchronized
    private fun startDiscoveryTransports() {
        if (!running) return
        if (multicastLock?.isHeld != true) {
            runCatching {
                val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                multicastLock = wifi?.createMulticastLock("UtaWaveConnectLock")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        }
        val port = _listeningPort.value
        if (port > 0 && registrationListener == null) {
            registerNsdService(port)
        }
        if (discoveryListener == null) {
            startNsdDiscovery()
        }
        if (lanBeacon == null) {
            val beacon = WaveConnectLanBeacon(
                deviceId = deviceId,
                deviceName = deviceName,
                platform = "android",
                httpPortProvider = { _listeningPort.value },
                scope = scope,
                onPeerDiscovered = { peer ->
                    peerMap[peer.id] = peer
                    publishPeers()
                }
            )
            beacon.start()
            lanBeacon = beacon
        }
        if (adbProbeJob?.isActive != true) {
            adbProbeJob = scope.launch {
                while (isActive && running && foregroundDiscoveryActive) {
                    probeAdbUsbDesktop()
                    delay(25_000L)
                }
            }
        }
    }

    @Synchronized
    private fun stopDiscoveryTransports() {
        adbProbeJob?.cancel()
        adbProbeJob = null
        lanBeacon?.stop()
        lanBeacon = null
        val nsd = nsdManager
        registrationListener?.let { runCatching { nsd?.unregisterService(it) } }
        discoveryListener?.let { runCatching { nsd?.stopServiceDiscovery(it) } }
        registrationListener = null
        discoveryListener = null
        runCatching { multicastLock?.takeIf { it.isHeld }?.release() }
        multicastLock = null
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        pairingJob?.cancel()
        syncLoopJob?.cancel()
        remotePollJob?.cancel()
        httpServer?.stop()
        stopDiscoveryTransports()
        peerMap.clear()
        _peers.value = emptyList()
    }

    fun localLanIpv4(): String? {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val cmIp = runCatching {
            cm?.allNetworks?.firstNotNullOfOrNull { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@firstNotNullOfOrNull null
                val isLan = !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
                if (!isLan) return@firstNotNullOfOrNull null
                cm.getLinkProperties(net)?.linkAddresses
                    ?.map { it.address }
                    ?.firstOrNull { it is Inet4Address && WaveConnectProtocol.isUsableLanIpv4(it) }
                    ?.hostAddress
            }
        }.getOrNull()
        return cmIp ?: WaveConnectProtocol.findLocalLanIpv4()
    }

    suspend fun probeAdbUsbDesktop(): ConnectPeer? {
        val peer = WaveConnectHttpClient.probeLoopbackPeer(WaveConnectDefaults.DESKTOP_PORT)
            ?: return null
        if (peer.id == deviceId) return null
        peerMap[peer.id] = peer
        publishPeers()
        return peer
    }

    fun probeManualHost(hostInput: String = "127.0.0.1", port: Int = WaveConnectDefaults.DESKTOP_PORT) {
        scope.launch {
            val probeTarget = ConnectPeer("manual_$hostInput", hostInput, "desktop", hostInput.trim(), port)
            val raw = WaveConnectHttpClient.getWithFallback(probeTarget, "/v1/state")
            if (raw == null) {
                _statusMessage.value = "No UTA-wave Desktop reachable at $hostInput:$port"
                return@launch
            }
            val st = WaveConnectProtocol.decodePeerState(raw)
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
                _statusMessage.value = "Found ${peer.name}"
            }
        }
    }

    private fun registerNsdService(port: Int) {
        val nsd = (appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager) ?: return
        nsdManager = nsd
        val info = NsdServiceInfo().apply {
            serviceName = "UTAWave-${deviceId.take(8)}"
            serviceType = WaveConnectDefaults.SERVICE_TYPE
            setPort(port)
            setAttribute("id", deviceId)
            setAttribute("name", deviceName)
            setAttribute("platform", "android")
            localLanIpv4()?.let { setAttribute("ip", it) }
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        registrationListener = listener
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    private fun startNsdDiscovery() {
        val nsd = (appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager) ?: return
        nsdManager = nsd
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.contains("_utawave")) return
                if (serviceInfo.serviceName.contains(deviceId.take(8))) return
                resolveNsdPeer(serviceInfo)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val removed = peerMap.entries.removeIf { (_, p) ->
                    serviceInfo.serviceName.contains(p.id.take(8)) || p.name == serviceInfo.serviceName
                }
                if (removed) publishPeers()
            }

            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        discoveryListener = listener
        runCatching { nsd.discoverServices(WaveConnectDefaults.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    @Suppress("DEPRECATION")
    private fun resolveNsdPeer(serviceInfo: NsdServiceInfo) {
        val nsd = nsdManager ?: return
        runCatching {
            nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    val host = resolved.host?.hostAddress ?: return
                    val port = resolved.port.takeIf { it > 0 } ?: return
                    val attrs = resolved.attributes
                    val id = attrs["id"]?.toString(StandardCharsets.UTF_8)?.takeIf { it.isNotBlank() }
                        ?: resolved.serviceName
                    if (id == deviceId) return
                    val name = attrs["name"]?.toString(StandardCharsets.UTF_8)?.takeIf { it.isNotBlank() }
                        ?: resolved.serviceName
                    val platform = attrs["platform"]?.toString(StandardCharsets.UTF_8)?.takeIf { it.isNotBlank() }
                        ?: "desktop"
                    peerMap[id] = ConnectPeer(id, name, platform, host, port, System.currentTimeMillis())
                    publishPeers()
                }
            })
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
                _pairingSession.value = AndroidPairingSession(peer, code, exp, 60)
                val req = ConnectPairStartRequest(
                    deviceId = deviceId,
                    deviceName = deviceName,
                    platform = "android",
                    host = localLanIpv4(),
                    port = _listeningPort.value.takeIf { it > 0 } ?: WaveConnectDefaults.ANDROID_PORT,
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
            _incomingPairRequest.value = req.copy(error = "Enter 6-digit code")
            return
        }
        _incomingPairRequest.value = req.copy(busy = true, error = null)
        scope.launch {
            val verifyJson = WaveConnectProtocol.encodePairVerify(
                ConnectPairVerifyRequest(deviceId = deviceId, deviceName = deviceName, code = clean)
            )
            val raw = WaveConnectHttpClient.postWithFallback(req.peer, "/v1/pair/verify", verifyJson)
            val resp = raw?.let { WaveConnectProtocol.decodePairVerifyResponse(it) }
            if (resp?.ok == true) {
                savePairing(req.peer.id, req.peer.name, resp.pairToken.orEmpty())
                _incomingPairRequest.value = null
                _statusMessage.value = "Paired with ${req.peer.name}"
                appendLog("Paired with ${req.peer.name}")
                forceSyncNow(req.peer)
            } else {
                _incomingPairRequest.value = req.copy(
                    busy = false,
                    error = resp?.error ?: "Invalid or expired code"
                )
            }
        }
    }

    fun unpair() {
        val target = _peers.value.firstOrNull { it.id == _pairedPeerId.value }
        clearPairing("Unpaired")
        if (target != null) {
            scope.launch {
                val payload = WaveConnectProtocol.encodeUnpair(ConnectUnpairRequest(deviceId))
                WaveConnectHttpClient.postWithFallback(target, "/v1/pair/unpair", payload)
            }
        }
    }

    private fun savePairing(peerId: String, peerName: String, token: String) {
        prefs.edit()
            .putString(KEY_PAIRED_ID, peerId)
            .putString(KEY_PAIRED_NAME, peerName)
            .putString(KEY_PAIR_TOKEN, token)
            .apply()
        _pairedPeerId.value = peerId
        _pairedPeerName.value = peerName
    }

    private fun clearPairing(reason: String) {
        prefs.edit()
            .remove(KEY_PAIRED_ID)
            .remove(KEY_PAIRED_NAME)
            .remove(KEY_PAIR_TOKEN)
            .apply()
        _pairedPeerId.value = null
        _pairedPeerName.value = null
        disconnectRemoteControl()
        cancelPairing()
        _statusMessage.value = reason
        appendLog(reason)
    }

    fun handoffToPeer(peer: ConnectPeer) {
        val b = bridge ?: return
        _activeRemotePeer.value = peer
        startRemotePolling(peer)
        scope.launch {
            val st = withContext(Dispatchers.Main) {
                val s = b.captureLocalState()
                b.pauseLocalForRemoteControl()
                s
            }
            val items = st.queue.ifEmpty { listOfNotNull(st.current) }
            if (items.isEmpty()) {
                _statusMessage.value = "Controlling ${peer.name}"
                return@launch
            }
            val eps = localEpisodeDtos()
            val req = WaveConnectProtocol.encodeHandoff(
                ConnectHandoffRequest(
                    items = items,
                    index = st.index.coerceIn(0, items.lastIndex),
                    positionMs = st.positionMs,
                    source = st.source ?: "android_handoff",
                    playImmediately = true,
                    episodes = eps
                )
            )
            val raw = WaveConnectHttpClient.postWithFallback(peer, "/v1/handoff", req)
            if (raw != null) {
                WaveConnectProtocol.decodePeerState(raw)?.let { _remoteState.value = it }
                _statusMessage.value = "Playing on ${peer.name}"
            } else {
                _statusMessage.value = "Could not handoff to ${peer.name}"
            }
        }
    }

    fun continueFromPeer(peer: ConnectPeer) {
        remotePollJob?.cancel()
        _activeRemotePeer.value = null
        _remoteState.value = null
        val b = bridge ?: return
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
                if (st.episodes.isNotEmpty()) {
                    mergeEpisodesIntoLocalDb(st.episodes)
                }
                withContext(Dispatchers.Main) {
                    b.onRemoteHandoff(
                        ConnectHandoffRequest(
                            items = items,
                            index = st.index,
                            positionMs = st.positionMs,
                            source = st.source,
                            playImmediately = true,
                            episodes = st.episodes
                        )
                    )
                }
                _statusMessage.value = "Moved playback to this phone"
            }
        }
    }

    fun disconnectRemoteControl() {
        remotePollJob?.cancel()
        _activeRemotePeer.value = null
        _remoteState.value = null
    }

    fun sendRemoteControl(
        action: String,
        positionMs: Long? = null,
        volume: Float? = null,
        index: Int? = null,
        shuffle: Boolean? = null,
        repeat: String? = null
    ) {
        val peer = _activeRemotePeer.value ?: return
        scope.launch {
            val payload = WaveConnectProtocol.encodeControl(
                ConnectControlRequest(
                    action = action,
                    positionMs = positionMs,
                    volume = volume,
                    index = index,
                    shuffle = shuffle,
                    repeat = repeat
                )
            )
            val raw = WaveConnectHttpClient.postWithFallback(peer, "/v1/control", payload)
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
                delay(750L)
            }
        }
    }

    fun forceSyncNow(peerOverride: ConnectPeer? = null) {
        val target = peerOverride ?: _peers.value.firstOrNull { it.id == _pairedPeerId.value } ?: return
        if (_syncBusy.value) return
        _syncBusy.value = true
        scope.launch {
            try {
                val localBundle = buildLocalSyncBundle()
                val raw = WaveConnectHttpClient.postWithFallback(
                    target,
                    "/v1/sync",
                    WaveConnectProtocol.encodeSyncBundle(localBundle),
                    timeoutMs = 8_000
                )
                if (raw != null) {
                    val incoming = WaveConnectProtocol.decodeSyncBundle(raw) ?: error("Invalid sync bundle")
                    applyIncomingSyncBundle(incoming)
                    _statusMessage.value = "Sync complete with ${target.name}"
                } else {
                    _statusMessage.value = "Sync failed: ${target.name} unreachable"
                }
            } catch (e: Exception) {
                _statusMessage.value = "Sync failed: ${e.message}"
                appendLog("Sync failed: ${e.message}")
            } finally {
                _syncBusy.value = false
            }
        }
    }

    private suspend fun buildLocalSyncBundle(): ConnectSyncBundle = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val acct = AccountManager.getInstance(appContext).currentProfile
        val db = LocalDatabase.getInstance(appContext)
        val spotifyMgr = SpotifySessionManager.getInstance(appContext)

        val accountBundle = if (acct.isLoggedIn && !acct.cookie.isNullOrBlank()) {
            ConnectAccountBundle(
                cookie = acct.cookie,
                sapisid = acct.sapisid,
                name = acct.name,
                email = acct.email,
                handle = acct.handle
            )
        } else null

        val allPlaylists = mutableListOf<ConnectPlaylistDto>()
        var localCount = 0
        db.getPlaylists().forEach { pl ->
            val tracks = db.getPlaylistTracks(pl.id).map(WaveConnectMapper::trackToDto)
            allPlaylists.add(
                ConnectPlaylistDto(
                    syncId = pl.id,
                    title = pl.name,
                    artworkUrl = tracks.firstOrNull()?.artworkUrl,
                    isSpotify = false,
                    updatedAtMs = now,
                    tracks = tracks
                )
            )
            localCount++
        }

        var spotifyCount = 0
        if (spotifyMgr.session.value != null) {
            val spPlaylists = spotifyMgr.getMyPlaylists().getOrDefault(emptyList())
            for (sp in spPlaylists.take(15)) {
                val spTracks = spotifyMgr.getPlaylistTracks(sp.id, maxTracks = 80).getOrDefault(emptyList())
                allPlaylists.add(
                    ConnectPlaylistDto(
                        syncId = "spotify:${sp.id}",
                        title = "[Spotify] ${sp.name}",
                        artworkUrl = sp.imageUrl,
                        isSpotify = true,
                        updatedAtMs = now,
                        tracks = spTracks.map { st ->
                            ConnectTrackDto(
                                videoId = "",
                                title = st.title,
                                artist = st.artists.joinToString(", "),
                                album = st.album,
                                artworkUrl = st.imageUrl.orEmpty(),
                                durationSec = (st.durationMs / 1000).coerceAtLeast(0)
                            )
                        }
                    )
                )
                spotifyCount++
            }
        }

        val episodes = localEpisodeDtos()
        _syncDetails.value = _syncDetails.value.copy(
            lastSyncAtMs = now,
            accountStatus = if (accountBundle != null) "Sent (${acct.name})" else "Not signed in",
            playlistsStatus = "$localCount playlists sent",
            spotifyStatus = if (spotifyCount > 0) "$spotifyCount playlists sent" else "Not connected",
            episodesStatus = "${episodes.size} episodes"
        )

        ConnectSyncBundle(
            senderId = deviceId,
            senderName = deviceName,
            sentAtMs = now,
            googleAccount = accountBundle,
            playlists = allPlaylists,
            episodes = episodes
        )
    }

    private suspend fun applyIncomingSyncBundle(incoming: ConnectSyncBundle) = withContext(Dispatchers.IO) {
        val acctMgr = AccountManager.getInstance(appContext)
        val curProfile = acctMgr.currentProfile
        val incAcct = incoming.googleAccount
        if (incAcct != null && incAcct.cookie.isNotBlank() && (!curProfile.isLoggedIn || curProfile.cookie.isNullOrBlank())) {
            acctMgr.saveSession(
                cookieHeader = incAcct.cookie,
                userName = incAcct.name.ifBlank { "Connected User" },
                userEmail = incAcct.email.ifBlank { "Synced via Wave Connect" },
                handle = incAcct.handle
            )
            appendLog("Account signed in from ${incoming.senderName}")
        }

        val db = LocalDatabase.getInstance(appContext)
        var importedPls = 0
        for (plDto in incoming.playlists) {
            if (plDto.tracks.isEmpty()) continue
            val tracks = plDto.tracks.filter { it.videoId.isNotBlank() }.map(WaveConnectMapper::dtoToTrack)
            if (tracks.isEmpty()) continue
            val existing = db.getPlaylistByNameSync(plDto.title)
            if (existing == null) {
                val newId = db.createPlaylist(plDto.title, "Synced via Wave Connect")
                db.addTracksToPlaylist(newId, tracks)
                importedPls++
            }
        }

        val mergedEps = mergeEpisodesIntoLocalDb(incoming.episodes)
        _syncDetails.value = _syncDetails.value.copy(
            lastSyncAtMs = System.currentTimeMillis(),
            playlistsStatus = "$importedPls playlists merged",
            episodesStatus = "${mergedEps.size} episodes"
        )
        appendLog("Sync with ${incoming.senderName}: $importedPls new playlists, ${mergedEps.size} episodes")
    }

    private fun localEpisodeDtos(): List<ConnectEpisodeDto> {
        val map = LocalDatabase.getInstance(appContext).getAllEpisodeProgressMapSync()
        return map.values.distinctBy { it.videoId }.map(WaveConnectMapper::episodeToDto)
    }

    private fun mergeEpisodesIntoLocalDb(remote: List<ConnectEpisodeDto>): List<ConnectEpisodeDto> {
        val db = LocalDatabase.getInstance(appContext)
        val local = localEpisodeDtos()
        val merged = WaveConnectProtocol.mergeEpisodeProgress(local, remote)
        merged.forEach { dto ->
            db.upsertEpisodeProgressSync(WaveConnectMapper.dtoToEpisode(dto))
        }
        return merged
    }

    private fun appendLog(entry: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        _syncLogs.value = (listOf("$stamp · $entry") + _syncLogs.value).take(25)
    }
}
