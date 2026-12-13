package com.uta.wave.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalScannerPolicyTest {

    @Test
    fun pathAndDurationFilters_blockShortAndJunkAudioFolders() {
        val defaultCfg = LocalScanFilterConfig(minDurationSeconds = 15, excludeJunkFolders = true)

        assertFalse(
            LocalScannerPolicy.matchesPathAndDuration(
                "/storage/emulated/0/Music/intro_chime.mp3",
                durationMs = 8_000L,
                config = defaultCfg
            )
        )
        assertFalse(
            LocalScannerPolicy.matchesPathAndDuration(
                "/storage/emulated/0/WhatsApp/Media/WhatsApp Voice Notes/PTT-001.opus",
                durationMs = 45_000L,
                config = defaultCfg
            )
        )
        assertFalse(
            LocalScannerPolicy.matchesPathAndDuration(
                "/storage/emulated/0/Notifications/ping.ogg",
                durationMs = 20_000L,
                config = defaultCfg
            )
        )
        assertTrue(
            LocalScannerPolicy.matchesPathAndDuration(
                "/storage/emulated/0/Music/FLAC/Starfall.flac",
                durationMs = 210_000L,
                config = defaultCfg
            )
        )
    }

    @Test
    fun safTreeUriWhitelistAndFolderCodec_behaveAccurately() {
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FLossless"
        val seg = LocalScannerPolicy.extractFilterSegment(safUri)
        assertEquals("/music/lossless", seg)

        val encoded = LocalScannerPolicy.encodeFolderSet(setOf(safUri))
        val decoded = LocalScannerPolicy.decodeFolderSet(encoded)
        assertEquals(setOf(safUri), decoded)

        val cfg = LocalScanFilterConfig(
            minDurationSeconds = 10,
            excludeJunkFolders = true,
            includedFolders = decoded,
            excludedFolders = setOf("/music/lossless/demos")
        )
        assertTrue(
            LocalScannerPolicy.matchesPathAndDuration(
                "/storage/emulated/0/Music/Lossless/Album/track01.flac",
                durationMs = 190_000L,
                config = cfg
            )
        )
        assertFalse(
            LocalScannerPolicy.matchesPathAndDuration(
                "/storage/emulated/0/Music/Lossless/Demos/wip.flac",
                durationMs = 190_000L,
                config = cfg
            )
        )
        assertFalse(
            LocalScannerPolicy.matchesPathAndDuration(
                "/storage/emulated/0/Download/random.mp3",
                durationMs = 190_000L,
                config = cfg
            )
        )
    }
}
