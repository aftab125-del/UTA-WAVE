package com.uta.wave.data.backup

import com.uta.wave.util.DeepLinkRouter
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class CsvImportState(
    val previewRows: List<List<String>> = emptyList(),
    val artistColumnIndex: Int = 0,
    val titleColumnIndex: Int = 1,
    val urlColumnIndex: Int = -1,
    val hasHeader: Boolean = true,
    val defaultPlaylistName: String = "Imported CSV Playlist"
)

data class ImportedSongCandidate(
    val title: String,
    val artist: String,
    val sourceUrl: String = "",
    val videoId: String? = null
)

data class BackupArchivePayload(
    val libraryJson: String?,
    val preferencesJson: String?,
    val manifestVersion: String?,
    val entriesFound: List<String>
)

/**
 * Pure JVM-testable ZIP backup codec, M3U/M3U8 parser, and RFC-4180 CSV parser.
 */
object BackupCodec {

    const val ENTRY_MANIFEST = "manifest.json"
    const val ENTRY_LIBRARY_JSON = "library_backup.json"
    const val ENTRY_PREFERENCES_JSON = "preferences.json"
    const val MAX_AUTO_BACKUPS_KEPT = 5

    fun writeBackupZip(
        output: OutputStream,
        libraryJson: String,
        preferencesJson: String,
        appVersionName: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val manifest = JSONObject().apply {
            put("format", "uta-wave-zip-v1")
            put("createdAt", nowMs)
            put("appVersion", appVersionName)
        }.toString(2)

        ZipOutputStream(output.buffered()).use { zos ->
            writeZipEntry(zos, ENTRY_MANIFEST, manifest.toByteArray(StandardCharsets.UTF_8))
            writeZipEntry(zos, ENTRY_LIBRARY_JSON, libraryJson.toByteArray(StandardCharsets.UTF_8))
            writeZipEntry(zos, ENTRY_PREFERENCES_JSON, preferencesJson.toByteArray(StandardCharsets.UTF_8))
        }
    }

    private fun writeZipEntry(zos: ZipOutputStream, name: String, bytes: ByteArray) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(bytes)
        zos.closeEntry()
    }

    fun readBackupArchive(bytes: ByteArray): BackupArchivePayload? {
        if (bytes.isEmpty()) return null
        val trimmed = String(bytes, StandardCharsets.UTF_8).trimStart()
        if (trimmed.startsWith("{")) {
            return BackupArchivePayload(
                libraryJson = String(bytes, StandardCharsets.UTF_8),
                preferencesJson = null,
                manifestVersion = "raw-json",
                entriesFound = listOf(ENTRY_LIBRARY_JSON)
            )
        }
        return readBackupZip(ByteArrayInputStream(bytes))
    }

    fun readBackupZip(input: InputStream): BackupArchivePayload? {
        var libraryJson: String? = null
        var prefsJson: String? = null
        var manifestVersion: String? = null
        val entries = mutableListOf<String>()

        return runCatching {
            ZipInputStream(input.buffered()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val name = entry.name.substringAfterLast('/')
                        entries.add(name)
                        val text = zis.readBytes().toString(StandardCharsets.UTF_8)
                        when (name) {
                            ENTRY_LIBRARY_JSON -> libraryJson = text
                            ENTRY_PREFERENCES_JSON -> prefsJson = text
                            ENTRY_MANIFEST -> manifestVersion = runCatching {
                                JSONObject(text).optString("format", "unknown")
                            }.getOrNull()
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            if (entries.isEmpty()) null
            else BackupArchivePayload(libraryJson, prefsJson, manifestVersion, entries)
        }.getOrNull()
    }

    fun parseCsvLine(line: String): List<String> {
        val result = ArrayList<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        current.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == ',' && !inQuotes -> {
                    result.add(current.toString().trim())
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
            i++
        }
        result.add(current.toString().trim())
        return result
    }

    fun buildCsvPreviewState(
        lines: List<String>,
        defaultPlaylistName: String = "Imported CSV Playlist"
    ): CsvImportState {
        val parsedRows = lines.asSequence()
            .filter { it.isNotBlank() }
            .take(6)
            .map(::parseCsvLine)
            .filter { it.isNotEmpty() }
            .toList()
        if (parsedRows.isEmpty()) {
            return CsvImportState(defaultPlaylistName = defaultPlaylistName)
        }
        val first = parsedRows.first()
        var detectedTitle = -1
        var detectedArtist = -1
        var detectedUrl = -1
        var looksLikeHeader = false

        first.forEachIndexed { idx, col ->
            val lower = col.lowercase(Locale.US)
            if (detectedTitle < 0 && (lower.contains("title") || lower.contains("track name") || lower == "track" || lower == "song")) {
                detectedTitle = idx
                looksLikeHeader = true
            }
            if (detectedArtist < 0 && lower.contains("artist")) {
                detectedArtist = idx
                looksLikeHeader = true
            }
            if (detectedUrl < 0 && (lower.contains("url") || lower.contains("uri") || lower.contains("youtube") || lower.contains("link"))) {
                detectedUrl = idx
                looksLikeHeader = true
            }
        }

        val maxCols = first.size.coerceAtLeast(1)
        if (detectedArtist < 0) detectedArtist = 0
        if (detectedTitle < 0) detectedTitle = if (maxCols > 1) 1 else 0

        return CsvImportState(
            previewRows = parsedRows.take(5),
            artistColumnIndex = detectedArtist.coerceIn(0, maxCols - 1),
            titleColumnIndex = detectedTitle.coerceIn(0, maxCols - 1),
            urlColumnIndex = detectedUrl,
            hasHeader = looksLikeHeader,
            defaultPlaylistName = defaultPlaylistName
        )
    }

    fun extractCsvCandidates(
        lines: List<String>,
        mapping: CsvImportState
    ): List<ImportedSongCandidate> {
        val start = if (mapping.hasHeader) 1 else 0
        val out = ArrayList<ImportedSongCandidate>()
        for (idx in start until lines.size) {
            val line = lines[idx]
            if (line.isBlank()) continue
            val cols = parseCsvLine(line)
            val title = cols.getOrNull(mapping.titleColumnIndex)?.trim().orEmpty()
            val artist = cols.getOrNull(mapping.artistColumnIndex)?.trim().orEmpty()
            val url = if (mapping.urlColumnIndex >= 0) cols.getOrNull(mapping.urlColumnIndex)?.trim().orEmpty() else ""
            val vid = extractVideoIdFromUrl(url)
            if (title.isNotEmpty() || vid != null) {
                out.add(
                    ImportedSongCandidate(
                        title = title.ifBlank { vid ?: "Unknown Track" },
                        artist = artist,
                        sourceUrl = url,
                        videoId = vid
                    )
                )
            }
        }
        return out
    }

    fun parseM3uLines(lines: List<String>): List<ImportedSongCandidate> {
        val candidates = ArrayList<ImportedSongCandidate>()
        var pendingExtInfo: Pair<String, String>? = null
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#EXTM3U")) continue
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                val display = line.substringAfter(',').trim()
                val dashIdx = display.indexOf(" - ")
                pendingExtInfo = if (dashIdx >= 0) {
                    val artist = display.substring(0, dashIdx).trim()
                    val title = display.substring(dashIdx + 3).trim()
                    artist to title
                } else {
                    "" to display
                }
                continue
            }
            if (line.startsWith("#")) continue

            val vid = extractVideoIdFromUrl(line)
            val info = pendingExtInfo
            pendingExtInfo = null
            if (info != null) {
                candidates.add(
                    ImportedSongCandidate(
                        title = info.second.ifBlank { vid ?: "Track" },
                        artist = info.first,
                        sourceUrl = line,
                        videoId = vid
                    )
                )
            } else {
                val baseName = line.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.')
                val dashIdx = baseName.indexOf(" - ")
                if (vid != null) {
                    candidates.add(ImportedSongCandidate(title = vid, artist = "", sourceUrl = line, videoId = vid))
                } else if (dashIdx >= 0) {
                    candidates.add(
                        ImportedSongCandidate(
                            title = baseName.substring(dashIdx + 3).trim(),
                            artist = baseName.substring(0, dashIdx).trim(),
                            sourceUrl = line
                        )
                    )
                } else if (baseName.isNotBlank()) {
                    candidates.add(ImportedSongCandidate(title = baseName, artist = "", sourceUrl = line))
                }
            }
        }
        return candidates
    }

    fun pruneOldAutoBackups(dir: File, keepCount: Int = MAX_AUTO_BACKUPS_KEPT) {
        val files = dir.listFiles { f -> f.isFile && (f.name.endsWith(".zip") || f.name.endsWith(".backup")) }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        files.drop(keepCount).forEach { runCatching { it.delete() } }
    }

    private fun extractVideoIdFromUrl(url: String): String? {
        if (url.isBlank()) return null
        val target = DeepLinkRouter.parseUrl(url)
        return (target as? DeepLinkRouter.DeepLinkTarget.Watch)?.videoId
    }
}
