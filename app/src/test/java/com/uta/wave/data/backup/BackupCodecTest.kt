package com.uta.wave.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class BackupCodecTest {

    @Test
    fun backupZipRoundTrip_preservesLibraryAndPreferencesJson() {
        val baos = ByteArrayOutputStream()
        val sampleLib = """{"version":1,"favorites":[{"id":"yt:1"}]}"""
        val samplePrefs = """{"theme_mode":{"type":"string","value":"OBSIDIAN"}}"""

        BackupCodec.writeBackupZip(
            output = baos,
            libraryJson = sampleLib,
            preferencesJson = samplePrefs,
            appVersionName = "1.1.12",
            nowMs = 1_700_000_000_000L
        )
        val decoded = BackupCodec.readBackupArchive(baos.toByteArray())
        assertNotNull(decoded)
        assertEquals("uta-wave-zip-v1", decoded!!.manifestVersion)
        assertEquals(sampleLib, decoded.libraryJson)
        assertEquals(samplePrefs, decoded.preferencesJson)
        assertTrue(decoded.entriesFound.contains(BackupCodec.ENTRY_MANIFEST))

        // Plain JSON fallback also works seamlessly
        val jsonFallback = BackupCodec.readBackupArchive(sampleLib.toByteArray())
        assertEquals("raw-json", jsonFallback?.manifestVersion)
        assertEquals(sampleLib, jsonFallback?.libraryJson)
    }

    @Test
    fun csvParserAndColumnMapper_handleQuotesAndExtractTracks() {
        val lines = listOf(
            "Track Name,Artist Name(s),Track URI",
            "\"Get Lucky\",\"Daft Punk, Pharrell Williams\",https://music.youtube.com/watch?v=5NV6Rdv1a3I",
            "Nightcall,Kavinsky,"
        )
        val preview = BackupCodec.buildCsvPreviewState(lines, "Test Mix")
        assertTrue(preview.hasHeader)
        assertEquals(0, preview.titleColumnIndex)
        assertEquals(1, preview.artistColumnIndex)
        assertEquals(2, preview.urlColumnIndex)

        val candidates = BackupCodec.extractCsvCandidates(lines, preview)
        assertEquals(2, candidates.size)
        assertEquals("Get Lucky", candidates[0].title)
        assertEquals("Daft Punk, Pharrell Williams", candidates[0].artist)
        assertEquals("5NV6Rdv1a3I", candidates[0].videoId)
        assertEquals("Nightcall", candidates[1].title)
        assertEquals(null, candidates[1].videoId)
    }

    @Test
    fun m3uParserAndAutoBackupPruning_workReliably() {
        val m3u = listOf(
            "#EXTM3U",
            "#EXTINF:215,Ado - Show",
            "/Music/Ado - Show.mp3",
            "https://youtu.be/pgN-vvVVxMA",
            "/storage/emulated/0/Music/YOASOBI - Idol.flac"
        )
        val candidates = BackupCodec.parseM3uLines(m3u)
        assertEquals(3, candidates.size)
        assertEquals("Ado", candidates[0].artist)
        assertEquals("Show", candidates[0].title)
        assertEquals("pgN-vvVVxMA", candidates[1].videoId)
        assertEquals("YOASOBI", candidates[2].artist)
        assertEquals("Idol", candidates[2].title)

        val tempDir = Files.createTempDirectory("wave_backup_test").toFile()
        try {
            (1..7).forEach { idx ->
                File(tempDir, "snap_$idx.backup").apply {
                    writeText("x")
                    setLastModified(idx * 10_000L)
                }
            }
            BackupCodec.pruneOldAutoBackups(tempDir, keepCount = 5)
            val remaining = tempDir.listFiles()?.map { it.name }?.sorted().orEmpty()
            assertEquals(listOf("snap_3.backup", "snap_4.backup", "snap_5.backup", "snap_6.backup", "snap_7.backup"), remaining)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
