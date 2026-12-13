package com.uta.wave.core.connect

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class WaveConnectProtocolTest {

    @Test
    fun pinVerificationAndLanIpFiltering_behaveDeterministically() {
        val code = WaveConnectProtocol.generatePairingCode()
        assertEquals(6, code.length)

        val (validOk, validErr) = WaveConnectProtocol.verifyPairingCode(
            expectedCode = "482910",
            submittedCode = "482910",
            expiresAtMs = 2_000_000L,
            nowMs = 1_999_000L
        )
        assertTrue(validOk)
        assertEquals(null, validErr)

        val (wrongOk, _) = WaveConnectProtocol.verifyPairingCode("482910", "000000", 2_000_000L, 1_999_000L)
        assertFalse(wrongOk)

        val (expiredOk, _) = WaveConnectProtocol.verifyPairingCode("482910", "482910", 1_000L, 2_000L)
        assertFalse(expiredOk)

        assertTrue(WaveConnectProtocol.isUsableLanIpv4(InetAddress.getByName("192.168.1.25")))
        assertTrue(WaveConnectProtocol.isUsableLanIpv4(InetAddress.getByName("10.0.0.14")))
        assertFalse(WaveConnectProtocol.isUsableLanIpv4(InetAddress.getByName("127.0.0.1")))
        assertFalse(WaveConnectProtocol.isUsableLanIpv4(InetAddress.getByName("192.0.0.2"))) // 464XLAT CLAT
        assertFalse(WaveConnectProtocol.isUsableLanIpv4(InetAddress.getByName("100.64.1.5"))) // CGNAT

        val urls = WaveConnectProtocol.buildCandidateBaseUrls(
            ConnectPeer("p1", "Desktop", "desktop", "192.168.1.8", 45871)
        )
        assertEquals(listOf("http://192.168.1.8:45871", "http://127.0.0.1:45871"), urls)
    }

    @Test
    fun mergeEpisodeProgress_prefersLatestAndFinishedStates() {
        val local = listOf(
            ConnectEpisodeDto("ep1", positionMs = 15_000L, finished = false, updatedAt = 100L),
            ConnectEpisodeDto("ep2", positionMs = 90_000L, finished = false, updatedAt = 300L)
        )
        val remote = listOf(
            ConnectEpisodeDto("ep1", positionMs = 60_000L, finished = true, updatedAt = 250L),
            ConnectEpisodeDto("ep2", positionMs = 45_000L, finished = false, updatedAt = 200L),
            ConnectEpisodeDto("ep3", positionMs = 12_000L, finished = false, updatedAt = 50L)
        )
        val merged = WaveConnectProtocol.mergeEpisodeProgress(local, remote).associateBy { it.videoId }
        assertEquals(3, merged.size)
        assertTrue(merged["ep1"]!!.finished)
        assertEquals(60_000L, merged["ep1"]!!.positionMs)
        assertEquals(90_000L, merged["ep2"]!!.positionMs)
        assertEquals(12_000L, merged["ep3"]!!.positionMs)
    }

    @Test
    fun httpServerAndClient_roundTripStateHandoffPairAndSync() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val delegate = object : WaveConnectServerDelegate {
            var state = ConnectPeerState(
                deviceId = "desk_1",
                deviceName = "Workstation",
                platform = "desktop",
                playing = true,
                volume = 0.8f,
                positionMs = 42_500L,
                durationMs = 210_000L,
                current = ConnectTrackDto("v1", "Starfall", "Hoshimachi")
            )

            override suspend fun getLocalState(): ConnectPeerState = state

            override suspend fun applyControl(req: ConnectControlRequest): ConnectPeerState {
                if (req.action == "seek" && req.positionMs != null) {
                    state = state.copy(positionMs = req.positionMs)
                } else if (req.action == "pause") {
                    state = state.copy(playing = false)
                }
                return state
            }

            override suspend fun applyHandoff(req: ConnectHandoffRequest): ConnectPeerState {
                state = state.copy(
                    queue = req.items,
                    index = req.index,
                    current = req.items.getOrNull(req.index),
                    positionMs = req.positionMs,
                    playing = req.playImmediately
                )
                return state
            }

            override suspend fun syncEpisodes(remote: List<ConnectEpisodeDto>): List<ConnectEpisodeDto> =
                WaveConnectProtocol.mergeEpisodeProgress(state.episodes, remote)

            override suspend fun onPairStart(req: ConnectPairStartRequest, remoteHost: String): Boolean = true

            override suspend fun onPairVerify(req: ConnectPairVerifyRequest): ConnectPairVerifyResponse =
                if (req.code == "654321") ConnectPairVerifyResponse(true, pairToken = "tok_99")
                else ConnectPairVerifyResponse(false, error = "Invalid")

            override suspend fun onUnpair(req: ConnectUnpairRequest): Boolean = true

            override suspend fun onSyncBundle(incoming: ConnectSyncBundle): ConnectSyncBundle = incoming
        }

        val server = WaveConnectHttpServer(preferredPort = 0, scope = scope, delegate = delegate)
        val port = server.start()
        try {
            val peer = WaveConnectHttpClient.probeLoopbackPeer(port)
            assertNotNull(peer)
            assertEquals("desk_1", peer!!.id)

            val pairJson = WaveConnectHttpClient.postWithFallback(
                peer,
                "/v1/pair/verify",
                WaveConnectProtocol.json.encodeToString(
                    ConnectPairVerifyRequest.serializer(),
                    ConnectPairVerifyRequest("ph_1", "Phone", "654321")
                )
            )
            assertNotNull(pairJson)
            val pairResp = WaveConnectProtocol.json.decodeFromString<ConnectPairVerifyResponse>(pairJson!!)
            assertTrue(pairResp.ok)
            assertEquals("tok_99", pairResp.pairToken)

            val handoffJson = WaveConnectHttpClient.postWithFallback(
                peer,
                "/v1/handoff",
                WaveConnectProtocol.json.encodeToString(
                    ConnectHandoffRequest.serializer(),
                    ConnectHandoffRequest(
                        items = listOf(ConnectTrackDto("vid_x", "Blue Moon", "UTA")),
                        index = 0,
                        positionMs = 15_000L
                    )
                )
            )
            assertNotNull(handoffJson)
            val newState = WaveConnectProtocol.json.decodeFromString<ConnectPeerState>(handoffJson!!)
            assertEquals("vid_x", newState.current?.videoId)
            assertEquals(15_000L, newState.positionMs)
        } finally {
            server.stop()
            scope.cancel()
        }
    }
}
