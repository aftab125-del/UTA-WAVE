package com.uta.wave.core.connect

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.SecureRandom

object WaveConnectProtocol {
    internal val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    fun encodeControl(req: ConnectControlRequest): String = json.encodeToString(req)
    fun decodeControl(raw: String): ConnectControlRequest? =
        runCatching { json.decodeFromString<ConnectControlRequest>(raw) }.getOrNull()

    fun encodeHandoff(req: ConnectHandoffRequest): String = json.encodeToString(req)
    fun decodeHandoff(raw: String): ConnectHandoffRequest? =
        runCatching { json.decodeFromString<ConnectHandoffRequest>(raw) }.getOrNull()

    fun encodePairStart(req: ConnectPairStartRequest): String = json.encodeToString(req)
    fun decodePairStart(raw: String): ConnectPairStartRequest? =
        runCatching { json.decodeFromString<ConnectPairStartRequest>(raw) }.getOrNull()

    fun encodePairVerify(req: ConnectPairVerifyRequest): String = json.encodeToString(req)
    fun decodePairVerifyResponse(raw: String): ConnectPairVerifyResponse? =
        runCatching { json.decodeFromString<ConnectPairVerifyResponse>(raw) }.getOrNull()

    fun encodeUnpair(req: ConnectUnpairRequest): String = json.encodeToString(req)

    fun encodePeerState(st: ConnectPeerState): String = json.encodeToString(st)
    fun decodePeerState(raw: String): ConnectPeerState? =
        runCatching { json.decodeFromString<ConnectPeerState>(raw) }.getOrNull()

    fun encodeSyncBundle(bundle: ConnectSyncBundle): String = json.encodeToString(bundle)
    fun decodeSyncBundle(raw: String): ConnectSyncBundle? =
        runCatching { json.decodeFromString<ConnectSyncBundle>(raw) }.getOrNull()

    fun encodeEpisodes(list: List<ConnectEpisodeDto>): String = json.encodeToString(list)
    fun decodeEpisodes(raw: String): List<ConnectEpisodeDto> =
        runCatching { json.decodeFromString<List<ConnectEpisodeDto>>(raw) }.getOrDefault(emptyList())

    private val NON_LAN_PREFIXES = listOf("rmnet", "v4-", "ccmni", "clat", "tun", "ppp", "dummy", "ipsec")
    private val secureRandom = SecureRandom()

    fun generatePairingCode(): String =
        (100_000 + secureRandom.nextInt(900_000)).toString()

    fun verifyPairingCode(
        expectedCode: String?,
        submittedCode: String,
        expiresAtMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<Boolean, String?> {
        if (expectedCode.isNullOrBlank() || nowMs > expiresAtMs) {
            return false to "Pairing code expired. Start pairing again."
        }
        if (submittedCode.trim() != expectedCode.trim()) {
            return false to "Incorrect 6-digit pairing code."
        }
        return true to null
    }

    fun isUsableLanIpv4(addr: InetAddress): Boolean {
        if (addr !is Inet4Address) return false
        if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress) return false
        val b = addr.address
        if (b.size != 4) return false
        val first = b[0].toInt() and 0xFF
        val second = b[1].toInt() and 0xFF
        val third = b[2].toInt() and 0xFF
        val fourth = b[3].toInt() and 0xFF
        // Reject 464XLAT CLAT (192.0.0.0/29) & carrier-grade NAT / Tailscale (100.64.0.0/10)
        if (first == 192 && second == 0 && third == 0 && fourth <= 7) return false
        if (first == 100 && second in 64..127) return false
        return true
    }

    fun findLocalLanIpv4(): String? {
        return try {
            val candidates = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().flatMap { iface ->
                val name = iface.name.orEmpty().lowercase()
                val skip = !iface.isUp ||
                    iface.isLoopback ||
                    iface.isPointToPoint ||
                    NON_LAN_PREFIXES.any { name.startsWith(it) }
                if (skip) emptyList()
                else iface.inetAddresses?.toList().orEmpty().filter { isUsableLanIpv4(it) }
            }
            (candidates.firstOrNull { it.isSiteLocalAddress } ?: candidates.firstOrNull())?.hostAddress
        } catch (_: Exception) {
            null
        }
    }

    fun buildCandidateBaseUrls(peer: ConnectPeer): List<String> {
        val primary = "http://${peer.host}:${peer.port}"
        return if (peer.host == "127.0.0.1") {
            listOf(primary)
        } else {
            listOf(primary, "http://127.0.0.1:${peer.port}")
        }
    }

    fun mergeEpisodeProgress(
        local: List<ConnectEpisodeDto>,
        remote: List<ConnectEpisodeDto>
    ): List<ConnectEpisodeDto> {
        val map = LinkedHashMap<String, ConnectEpisodeDto>()
        local.forEach { ep -> map[ep.videoId] = ep }
        remote.forEach { incoming ->
            val existing = map[incoming.videoId]
            if (existing == null) {
                map[incoming.videoId] = incoming
            } else {
                val winner = when {
                    incoming.updatedAt > existing.updatedAt -> incoming
                    existing.updatedAt > incoming.updatedAt -> existing
                    incoming.finished && !existing.finished -> incoming
                    existing.finished && !incoming.finished -> existing
                    incoming.positionMs > existing.positionMs -> incoming
                    else -> existing
                }
                map[incoming.videoId] = winner
            }
        }
        return map.values.sortedByDescending { it.updatedAt }
    }
}

interface WaveConnectServerDelegate {
    suspend fun getLocalState(): ConnectPeerState
    suspend fun applyControl(req: ConnectControlRequest): ConnectPeerState
    suspend fun applyHandoff(req: ConnectHandoffRequest): ConnectPeerState
    suspend fun syncEpisodes(remote: List<ConnectEpisodeDto>): List<ConnectEpisodeDto>
    suspend fun onPairStart(req: ConnectPairStartRequest, remoteHost: String): Boolean
    suspend fun onPairVerify(req: ConnectPairVerifyRequest): ConnectPairVerifyResponse
    suspend fun onUnpair(req: ConnectUnpairRequest): Boolean
    suspend fun onSyncBundle(incoming: ConnectSyncBundle): ConnectSyncBundle
}

/**
 * Lightweight zero-dependency embedded HTTP/1.1 JSON server for Wave Connect (runs on Android & Windows).
 */
class WaveConnectHttpServer(
    private val preferredPort: Int,
    private val scope: CoroutineScope,
    private val delegate: WaveConnectServerDelegate
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    @Volatile
    var boundPort: Int = -1
        private set

    fun start(): Int {
        if (serverSocket != null && boundPort > 0) return boundPort
        val ss = runCatching { ServerSocket(preferredPort) }
            .getOrElse { ServerSocket(0) }
        serverSocket = ss
        boundPort = ss.localPort
        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && !ss.isClosed) {
                try {
                    val client = ss.accept()
                    launch(Dispatchers.IO) { handleClient(client) }
                } catch (_: Exception) {
                    if (ss.isClosed) break
                }
            }
        }
        return boundPort
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        boundPort = -1
    }

    private suspend fun handleClient(socket: Socket) {
        try {
            socket.use { sock ->
                sock.soTimeout = 5_000
                val input = BufferedInputStream(sock.getInputStream())
                val requestLine = readAsciiLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val path = parts[1].substringBefore("?")

                var contentLength = 0
                while (true) {
                    val header = readAsciiLine(input) ?: break
                    if (header.isEmpty()) break
                    if (header.startsWith("Content-Length:", ignoreCase = true)) {
                        contentLength = header.substringAfter(":").trim().toIntOrNull() ?: 0
                    }
                }

                val bodyBytes = if (contentLength in 1..(8 * 1024 * 1024)) {
                    ByteArray(contentLength).also { buf ->
                        var total = 0
                        while (total < contentLength) {
                            val n = input.read(buf, total, contentLength - total)
                            if (n <= 0) break
                            total += n
                        }
                    }
                } else {
                    ByteArray(0)
                }
                val bodyStr = String(bodyBytes, StandardCharsets.UTF_8)
                val remoteIp = sock.inetAddress?.hostAddress ?: "127.0.0.1"
                val json = WaveConnectProtocol.json

                val (code, status, responseBody) = when {
                    method == "GET" && path == "/v1/state" -> {
                        val st = delegate.getLocalState()
                        Triple(200, "OK", json.encodeToString(st))
                    }
                    method == "POST" && path == "/v1/control" -> {
                        val req = json.decodeFromString<ConnectControlRequest>(bodyStr)
                        val st = delegate.applyControl(req)
                        Triple(200, "OK", json.encodeToString(st))
                    }
                    method == "POST" && path == "/v1/handoff" -> {
                        val req = json.decodeFromString<ConnectHandoffRequest>(bodyStr)
                        val st = delegate.applyHandoff(req)
                        Triple(200, "OK", json.encodeToString(st))
                    }
                    method == "POST" && path == "/v1/episodes/sync" -> {
                        val req = json.decodeFromString<ConnectEpisodesSyncRequest>(bodyStr)
                        val merged = delegate.syncEpisodes(req.episodes)
                        Triple(200, "OK", json.encodeToString(ConnectEpisodesSyncRequest(merged)))
                    }
                    method == "POST" && path == "/v1/pair/start" -> {
                        val req = json.decodeFromString<ConnectPairStartRequest>(bodyStr)
                        val ok = delegate.onPairStart(req, remoteIp)
                        Triple(200, "OK", """{"ok":$ok}""")
                    }
                    method == "POST" && path == "/v1/pair/verify" -> {
                        val req = json.decodeFromString<ConnectPairVerifyRequest>(bodyStr)
                        val res = delegate.onPairVerify(req)
                        Triple(200, "OK", json.encodeToString(res))
                    }
                    method == "POST" && path == "/v1/pair/unpair" -> {
                        val req = json.decodeFromString<ConnectUnpairRequest>(bodyStr)
                        val ok = delegate.onUnpair(req)
                        Triple(200, "OK", """{"ok":$ok}""")
                    }
                    method == "POST" && path == "/v1/sync" -> {
                        val req = json.decodeFromString<ConnectSyncBundle>(bodyStr)
                        val resp = delegate.onSyncBundle(req)
                        Triple(200, "OK", json.encodeToString(resp))
                    }
                    else -> Triple(404, "Not Found", """{"error":"not_found"}""")
                }

                writeHttpResponse(sock, code, status, responseBody)
            }
        } catch (_: Exception) {
            // Peer closed early or invalid packet
        }
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else out.toString(StandardCharsets.UTF_8.name())
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private fun writeHttpResponse(socket: Socket, code: Int, status: String, bodyJson: String) {
        val bytes = bodyJson.toByteArray(StandardCharsets.UTF_8)
        val headers = "HTTP/1.1 $code $status\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        val out = BufferedOutputStream(socket.getOutputStream())
        out.write(headers.toByteArray(StandardCharsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }
}

/**
 * Pure JVM HTTP/1.1 client for Wave Connect with automatic ADB USB (127.0.0.1) fallback.
 */
object WaveConnectHttpClient {
    suspend fun getWithFallback(peer: ConnectPeer, path: String, timeoutMs: Int = 1500): String? =
        withContext(Dispatchers.IO) {
            for (baseUrl in WaveConnectProtocol.buildCandidateBaseUrls(peer)) {
                val res = execute("GET", "$baseUrl$path", null, timeoutMs)
                if (res != null) return@withContext res
            }
            null
        }

    suspend fun postWithFallback(
        peer: ConnectPeer,
        path: String,
        bodyJson: String,
        timeoutMs: Int = 2500
    ): String? = withContext(Dispatchers.IO) {
        for (baseUrl in WaveConnectProtocol.buildCandidateBaseUrls(peer)) {
            val res = execute("POST", "$baseUrl$path", bodyJson, timeoutMs)
            if (res != null) return@withContext res
        }
        null
    }

    suspend fun probeLoopbackPeer(port: Int): ConnectPeer? = withContext(Dispatchers.IO) {
        val raw = execute("GET", "http://127.0.0.1:$port/v1/state", null, 700) ?: return@withContext null
        runCatching {
            val state = WaveConnectProtocol.json.decodeFromString<ConnectPeerState>(raw)
            ConnectPeer(
                id = state.deviceId,
                name = "${state.deviceName} (USB)",
                platform = state.platform,
                host = "127.0.0.1",
                port = port,
                lastSeenMs = System.currentTimeMillis()
            )
        }.getOrNull()
    }

    private fun execute(method: String, fullUrl: String, bodyJson: String?, timeoutMs: Int): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = timeoutMs
                readTimeout = (timeoutMs * 2).coerceAtLeast(3000)
                useCaches = false
                if (bodyJson != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            if (bodyJson != null) {
                conn.outputStream.use { os ->
                    os.write(bodyJson.toByteArray(StandardCharsets.UTF_8))
                }
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}

/**
 * UDP broadcast discovery beacon (port 45872) so Android and Windows PCs find each other
 * even when Windows doesn't run a system Bonjour/mDNS responder.
 */
class WaveConnectLanBeacon(
    private val deviceId: String,
    private val deviceName: String,
    private val platform: String,
    private val httpPortProvider: () -> Int,
    private val scope: CoroutineScope,
    private val onPeerDiscovered: (ConnectPeer) -> Unit
) {
    private var listenJob: Job? = null
    private var broadcastJob: Job? = null
    private var rxSocket: DatagramSocket? = null

    fun start() {
        stop()
        listenJob = scope.launch(Dispatchers.IO) {
            try {
                val sock = DatagramSocket(WaveConnectDefaults.DISCOVERY_UDP_PORT).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 2000
                }
                rxSocket = sock
                val buf = ByteArray(2048)
                while (isActive && !sock.isClosed) {
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(pkt)
                        val text = String(pkt.data, 0, pkt.length, StandardCharsets.UTF_8)
                        val beacon = runCatching {
                            WaveConnectProtocol.json.decodeFromString<ConnectDiscoveryBeacon>(text)
                        }.getOrNull() ?: continue
                        if (beacon.deviceId == deviceId || beacon.httpPort <= 0) continue
                        val senderHost = beacon.host.takeIf { it.isNotBlank() && it != "127.0.0.1" }
                            ?: pkt.address?.hostAddress
                            ?: continue
                        onPeerDiscovered(
                            ConnectPeer(
                                id = beacon.deviceId,
                                name = beacon.deviceName,
                                platform = beacon.platform,
                                host = senderHost,
                                port = beacon.httpPort,
                                lastSeenMs = System.currentTimeMillis()
                            )
                        )
                    } catch (_: Exception) {
                        // Socket timeout / malformed packet
                    }
                }
            } catch (_: Exception) {
                // Port busy on secondary local instance
            }
        }

        broadcastJob = scope.launch(Dispatchers.IO) {
            DatagramSocket().use { tx ->
                tx.broadcast = true
                while (isActive) {
                    val httpPort = httpPortProvider()
                    val ip = WaveConnectProtocol.findLocalLanIpv4()
                    if (httpPort > 0 && ip != null) {
                        val payload = WaveConnectProtocol.json.encodeToString(
                            ConnectDiscoveryBeacon(
                                deviceId = deviceId,
                                deviceName = deviceName,
                                platform = platform,
                                host = ip,
                                httpPort = httpPort
                            )
                        ).toByteArray(StandardCharsets.UTF_8)
                        runCatching {
                            val packet = DatagramPacket(
                                payload,
                                payload.size,
                                InetAddress.getByName("255.255.255.255"),
                                WaveConnectDefaults.DISCOVERY_UDP_PORT
                            )
                            tx.send(packet)
                        }
                    }
                    delay(4_000L)
                }
            }
        }
    }

    fun stop() {
        listenJob?.cancel()
        listenJob = null
        broadcastJob?.cancel()
        broadcastJob = null
        runCatching { rxSocket?.close() }
        rxSocket = null
    }
}
