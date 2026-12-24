package com.uta.wave.ui.settings

import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ServiceHealthPolicyTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val client = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .build()

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun statusClassificationRejects4xxAnd5xxIncluding403And404() {
        assertTrue(ServiceHealthPolicy.isHealthyHttpStatus(200))
        assertTrue(ServiceHealthPolicy.isHealthyHttpStatus(204))
        assertTrue(ServiceHealthPolicy.isHealthyHttpStatus(206))
        assertTrue(ServiceHealthPolicy.isHealthyHttpStatus(302))

        assertFalse(ServiceHealthPolicy.isHealthyHttpStatus(400))
        assertFalse(ServiceHealthPolicy.isHealthyHttpStatus(403))
        assertFalse(ServiceHealthPolicy.isHealthyHttpStatus(404))
        assertFalse(ServiceHealthPolicy.isHealthyHttpStatus(405))
        assertFalse(ServiceHealthPolicy.isHealthyHttpStatus(500))
        assertFalse(ServiceHealthPolicy.isHealthyHttpStatus(503))
    }

    @Test
    fun probeEndpoint_fallsBackFrom405HeadToRangeGetAndMarks403AsOffline() {
        val getCount = AtomicInteger(0)
        server.createContext("/head-405") { ex ->
            if (ex.requestMethod.equals("HEAD", ignoreCase = true)) {
                ex.sendResponseHeaders(405, -1)
            } else {
                getCount.incrementAndGet()
                val range = ex.requestHeaders.getFirst("Range")
                assertEquals("bytes=0-0", range)
                val body = byteArrayOf(42)
                ex.responseHeaders.add("Content-Range", "bytes 0-0/10")
                ex.sendResponseHeaders(206, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            ex.close()
        }
        server.createContext("/blocked-403") { ex ->
            ex.sendResponseHeaders(403, -1)
            ex.close()
        }
        server.createContext("/missing-404") { ex ->
            ex.sendResponseHeaders(404, -1)
            ex.close()
        }

        val (ok405, text405) = ServiceHealthPolicy.probeEndpoint(client, "$baseUrl/head-405")
        assertTrue(ok405)
        assertEquals("HTTP 206", text405)
        assertEquals(1, getCount.get())

        val (ok403, text403) = ServiceHealthPolicy.probeEndpoint(client, "$baseUrl/blocked-403")
        assertFalse(ok403)
        assertEquals("HTTP 403", text403)

        val (ok404, text404) = ServiceHealthPolicy.probeEndpoint(client, "$baseUrl/missing-404")
        assertFalse(ok404)
        assertEquals("HTTP 404", text404)
    }

    @Test
    fun defaultServices_replacesDeadTidalAndShazamAndIncludesYouTubeInnerTube() {
        val endpoints = ServiceHealthPolicy.defaultServices()
        assertFalse(endpoints.any { it.endpoint.contains("api.tidal.com/v1") })
        assertFalse(endpoints.any { it.endpoint == "https://amp.shazam.com" })
        assertTrue(endpoints.any { it.name == "Tidal Catalog" && it.endpoint == "https://listen.tidal.com" })
        assertTrue(endpoints.any { it.name == "Shazam Match API" && it.endpoint == "https://www.shazam.com" })
        assertTrue(endpoints.any { it.name == "YouTube InnerTube Player" })
    }
}
