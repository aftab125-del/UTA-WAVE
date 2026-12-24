package com.uta.wave.data.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasPlaybackSupportTest {

    @Test
    fun resolveCanvasMimeType_detectsHlsMp4WebmAndLeavesUnknownNull() {
        assertEquals(
            CanvasPlaybackSupport.MIME_HLS,
            CanvasPlaybackSupport.resolveCanvasMimeType("https://mvod.itunes.apple.com/itunes-assets/Video126/v4/12/34/56/master.m3u8?token=abc")
        )
        assertEquals(
            CanvasPlaybackSupport.MIME_HLS,
            CanvasPlaybackSupport.resolveCanvasMimeType("https://cdn.example.com/stream?format=m3u8")
        )
        assertEquals(
            CanvasPlaybackSupport.MIME_MP4,
            CanvasPlaybackSupport.resolveCanvasMimeType("https://resources.tidal.com/videos/a/b/c/d/e/1280x1280.mp4")
        )
        assertEquals(
            CanvasPlaybackSupport.MIME_WEBM,
            CanvasPlaybackSupport.resolveCanvasMimeType("https://rr1---sn.googlevideo.com/videoplayback?mime=video/webm&itag=248")
        )
        assertNull(
            CanvasPlaybackSupport.resolveCanvasMimeType("https://rr1---sn.googlevideo.com/videoplayback?expire=1700000")
        )
    }

    @Test
    fun buildPlaybackOrderAndNextFallbackUrl_deduplicatesAndChainsCleanly() {
        val candidates = CanvasPlaybackSupport.buildPlaybackOrder(
            primaryUrl = "https://cdn.example.com/canvas.m3u8",
            fallbackUrl = "https://cdn.example.com/canvas.mp4"
        )
        assertEquals(
            listOf("https://cdn.example.com/canvas.m3u8", "https://cdn.example.com/canvas.mp4"),
            candidates
        )
        assertEquals(
            "https://cdn.example.com/canvas.mp4",
            CanvasPlaybackSupport.nextFallbackUrl(candidates, "https://cdn.example.com/canvas.m3u8")
        )
        assertNull(
            CanvasPlaybackSupport.nextFallbackUrl(candidates, "https://cdn.example.com/canvas.mp4")
        )

        val deduped = CanvasPlaybackSupport.buildPlaybackOrder(
            primaryUrl = "https://cdn.example.com/same.mp4",
            fallbackUrl = "https://cdn.example.com/same.mp4"
        )
        assertEquals(1, deduped.size)
    }

    @Test
    fun canvasArtworkPreferredUrl_ignoresBlankAnimatedString() {
        val artwork = CanvasArtwork(
            name = "Track",
            videoUrl = "https://cdn.example.com/video.mp4",
            animated = "   "
        )
        assertEquals("https://cdn.example.com/video.mp4", artwork.preferredAnimationUrl)
        assertNull(CanvasArtwork(name = "Empty", videoUrl = "", animated = null).preferredAnimationUrl)
    }

    @Test
    fun safeCacheFileName_sanitizesSpecialCharactersAndPreventsCollisions() {
        val f1 = CanvasPlaybackSupport.safeCacheFileName("", "AC/DC: Back in Black?", "AC/DC")
        val f2 = CanvasPlaybackSupport.safeCacheFileName("", "Other Track", "AC/DC")
        assertFalse(f1.contains('/'))
        assertFalse(f1.contains('?'))
        assertTrue(f1.startsWith("canvas_v2_") && f1.endsWith(".json"))
        assertNotEquals(f1, f2)
    }

    @Test
    fun isCacheEntryValid_rejectsExpiredAndEmptyEntries() {
        val valid = CanvasArtwork(videoUrl = "https://cdn.example.com/canvas.m3u8")
        val empty = CanvasArtwork(videoUrl = null, animated = "")
        assertTrue(CanvasPlaybackSupport.isCacheEntryValid(valid, expiresAtMs = 2_000L, nowMs = 1_000L))
        assertFalse(CanvasPlaybackSupport.isCacheEntryValid(valid, expiresAtMs = 1_000L, nowMs = 1_000L))
        assertFalse(CanvasPlaybackSupport.isCacheEntryValid(empty, expiresAtMs = 2_000L, nowMs = 1_000L))
        assertFalse(CanvasPlaybackSupport.isCacheEntryValid(null, expiresAtMs = 2_000L, nowMs = 1_000L))
    }

    @Test
    fun resolveEffectiveCanvasMode_honorsStyleRotatingAndDisableFlags() {
        assertEquals(
            CanvasDisplayMode.OFF,
            CanvasPlaybackSupport.resolveEffectiveCanvasMode(
                canvasEnabled = false,
                rotatingThumbnail = false,
                liveCanvasStyle = "FULL_BLEED"
            )
        )
        assertEquals(
            CanvasDisplayMode.OFF,
            CanvasPlaybackSupport.resolveEffectiveCanvasMode(
                canvasEnabled = true,
                rotatingThumbnail = true,
                liveCanvasStyle = "FULL_BLEED"
            )
        )
        assertEquals(
            CanvasDisplayMode.FULL_BLEED,
            CanvasPlaybackSupport.resolveEffectiveCanvasMode(
                canvasEnabled = true,
                rotatingThumbnail = false,
                liveCanvasStyle = "full_bleed"
            )
        )
        assertEquals(
            CanvasDisplayMode.FULL_BLEED,
            CanvasPlaybackSupport.resolveEffectiveCanvasMode(
                canvasEnabled = true,
                rotatingThumbnail = false,
                liveCanvasStyle = "unknown_value"
            )
        )
        assertEquals(
            CanvasDisplayMode.ARTWORK_BOX,
            CanvasPlaybackSupport.resolveEffectiveCanvasMode(
                canvasEnabled = true,
                rotatingThumbnail = false,
                liveCanvasStyle = "artwork_box"
            )
        )
        assertEquals(
            PlayerVisualMode.STATIC,
            CanvasPlaybackSupport.resolvePlayerVisualMode(CanvasDisplayMode.OFF)
        )
        assertEquals(
            PlayerVisualMode.LIVE_CANVAS,
            CanvasPlaybackSupport.resolvePlayerVisualMode(CanvasDisplayMode.FULL_BLEED)
        )
        assertEquals(
            CanvasPlaybackSupport.STYLE_FULL_BLEED,
            CanvasPlaybackSupport.resolveLiveCanvasTargetStyle("OFF")
        )
        assertEquals(
            CanvasPlaybackSupport.STYLE_ARTWORK_BOX,
            CanvasPlaybackSupport.resolveLiveCanvasTargetStyle("artwork_box")
        )
    }

    @Test
    fun canvasPlaybackSupport_coversPortraitUrlsCacheTtlMetadataValidationAndLetterboxCrop() {
        val appleCanvas = CanvasArtwork(
            name = "After Hours",
            artist = "The Weeknd",
            albumName = "After Hours",
            animated = "https://mvod.itunes.apple.com/square.m3u8",
            tallVideoUrl = "https://mvod.itunes.apple.com/tall.m3u8",
            source = "APPLE_MUSIC"
        )
        assertEquals("https://mvod.itunes.apple.com/square.m3u8", appleCanvas.preferredUrl(preferPortrait = false))
        assertEquals("https://mvod.itunes.apple.com/tall.m3u8", appleCanvas.preferredUrl(preferPortrait = true))
        assertEquals(CanvasPlaybackSupport.CACHE_TTL_OFFICIAL_MS, CanvasPlaybackSupport.resolveCacheTtlMs("APPLE_MUSIC"))
        assertEquals(CanvasPlaybackSupport.CACHE_TTL_YOUTUBE_MV_MS, CanvasPlaybackSupport.resolveCacheTtlMs("YOUTUBE_MV"))

        val variants = CanvasPlaybackSupport.buildTitleArtistVariants(
            rawTitle = "Blinding Lights (Official Video)",
            rawArtist = "The Weeknd",
            normalizedTitle = "blinding lights",
            normalizedArtist = "the weeknd"
        )
        assertTrue(variants.contains("blinding lights" to "the weeknd"))
        assertTrue(variants.contains("Blinding Lights (Official Video)" to "the weeknd"))

        assertTrue(
            CanvasPlaybackSupport.isCanvasMetadataMatch(
                requestedTitle = "Blinding Lights",
                requestedArtist = "The Weeknd",
                requestedAlbum = "After Hours",
                artwork = appleCanvas,
                normTitleFn = { it.lowercase() },
                normArtistFn = { it.lowercase() }
            )
        )
        assertFalse(
            CanvasPlaybackSupport.isCanvasMetadataMatch(
                requestedTitle = "Blinding Lights",
                requestedArtist = "Other Artist",
                requestedAlbum = "After Hours",
                artwork = appleCanvas,
                normTitleFn = { it.lowercase() },
                normArtistFn = { it.lowercase() }
            )
        )

        // Widescreen 16:9 MV on portrait screen applies 1.32x letterbox crop
        val mvScale = CanvasPlaybackSupport.computeCenterCropScale(
            viewWidth = 1080,
            viewHeight = 2400,
            videoWidth = 1920,
            videoHeight = 1080
        )!!
        assertTrue(mvScale.first > mvScale.second)
        assertEquals(CanvasPlaybackSupport.LETTERBOX_CROP_ZOOM, mvScale.second, 0.001f)

        // Square 1:1 canvas keeps 1.0x letterbox zoom multiplier
        val squareScale = CanvasPlaybackSupport.computeCenterCropScale(
            viewWidth = 1000,
            viewHeight = 1000,
            videoWidth = 1280,
            videoHeight = 1280
        )!!
        assertEquals(1.0f, squareScale.first, 0.001f)
        assertEquals(1.0f, squareScale.second, 0.001f)
    }
}
