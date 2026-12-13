package com.uta.wave.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class DeepLinkAndCrashTest {

    @Test
    fun deepLinkRouter_parsesAllYoutubeAndCustomUrls() {
        val watch = DeepLinkRouter.parseUrl("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVMdQw4w9WgXcQ")
            as? DeepLinkRouter.DeepLinkTarget.Watch
        assertNotNull(watch)
        assertEquals("dQw4w9WgXcQ", watch!!.videoId)
        assertEquals("RDAMVMdQw4w9WgXcQ", watch.playlistId)

        val shortUrl = DeepLinkRouter.parseUrl("Hey listen to this! https://youtu.be/9bZkp7q19f0?si=xyz")
            as? DeepLinkRouter.DeepLinkTarget.Watch
        assertEquals("9bZkp7q19f0", shortUrl?.videoId)

        val shorts = DeepLinkRouter.parseUrl("https://www.youtube.com/shorts/abc123XYZ")
            as? DeepLinkRouter.DeepLinkTarget.Watch
        assertEquals("abc123XYZ", shorts?.videoId)

        val albumBrowse = DeepLinkRouter.parseUrl("https://music.youtube.com/browse/MPREb_12345")
            as? DeepLinkRouter.DeepLinkTarget.Album
        assertEquals("MPREb_12345", albumBrowse?.albumId)

        val artistChannel = DeepLinkRouter.parseUrl("https://music.youtube.com/channel/UC123456")
            as? DeepLinkRouter.DeepLinkTarget.Artist
        assertEquals("UC123456", artistChannel?.artistId)

        val olakPlaylist = DeepLinkRouter.parseUrl("https://music.youtube.com/playlist?list=OLAK5uy_abc")
            as? DeepLinkRouter.DeepLinkTarget.Album
        assertEquals("OLAK5uy_abc", olakPlaylist?.albumId)

        val playlist = DeepLinkRouter.parseUrl("https://www.youtube.com/playlist?list=PL9999")
            as? DeepLinkRouter.DeepLinkTarget.Playlist
        assertEquals("PL9999", playlist?.playlistId)

        val search = DeepLinkRouter.parseUrl("https://music.youtube.com/search?q=lofi+beats")
            as? DeepLinkRouter.DeepLinkTarget.Search
        assertEquals("lofi beats", search?.query)

        val room = DeepLinkRouter.parseUrl("utawave://listen?code=WAVE42")
            as? DeepLinkRouter.DeepLinkTarget.ListenRoom
        assertEquals("WAVE42", room?.roomCode)

        assertNull(DeepLinkRouter.parseUrl("https://example.com/not-youtube"))
    }

    @Test
    fun crashHandler_formatsLogAndClassifiesNetworkErrorsSafely() {
        val timeout = SocketTimeoutException("read timed out")
        val wrapped = IllegalStateException("stream failed", UnknownHostException("music.youtube.com"))
        val oom = IllegalStateException("fatal bug")

        assertTrue(WaveCrashHandler.isTransientNetworkFailure(timeout))
        assertTrue(WaveCrashHandler.isTransientNetworkFailure(wrapped))
        assertFalse(WaveCrashHandler.isTransientNetworkFailure(oom))

        val log = WaveCrashHandler.buildCrashLog(
            throwable = wrapped,
            threadName = "main",
            appVersionName = "1.1.12",
            appVersionCode = 14L,
            deviceLabel = "Pixel 9",
            androidRelease = "15",
            sdkInt = 35
        )
        assertTrue(log.contains("1.1.12 (14)"))
        assertTrue(log.contains("Pixel 9"))
        assertTrue(log.contains("IllegalStateException: stream failed"))
    }
}
