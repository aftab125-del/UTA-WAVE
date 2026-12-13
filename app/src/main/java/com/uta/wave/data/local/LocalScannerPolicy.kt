package com.uta.wave.data.local

import org.json.JSONArray
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

data class LocalScanFilterConfig(
    val minDurationSeconds: Int = 15,
    val excludeJunkFolders: Boolean = true,
    val includedFolders: Set<String> = emptySet(),
    val excludedFolders: Set<String> = emptySet()
)

/**
 * Pure JVM-testable filtering rules and SAF DocumentTree path extraction for local audio scanning.
 */
object LocalScannerPolicy {

    val DEFAULT_JUNK_SEGMENTS = setOf(
        "/whatsapp/media/whatsapp audio",
        "/whatsapp/media/whatsapp voice notes",
        "/telegram/telegram audio",
        "/alarms",
        "/ringtones",
        "/notifications",
        "/audiobooks",
        "/recordings",
        "/callrecordings",
        "/sound_recorder",
        "/voice_recorder"
    )

    fun encodeFolderSet(paths: Set<String>): String {
        val arr = JSONArray()
        paths.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { arr.put(it) }
        return arr.toString()
    }

    fun decodeFolderSet(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return try {
            val arr = JSONArray(raw)
            val out = LinkedHashSet<String>()
            for (i in 0 until arr.length()) {
                val item = arr.optString(i).trim()
                if (item.isNotEmpty()) out.add(item)
            }
            out
        } catch (_: Exception) {
            raw.split("|").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }
    }

    fun normalizePath(path: String): String =
        path.replace('\\', '/').trim().lowercase(Locale.US)

    /**
     * Converts either a raw filesystem path or an SAF DocumentTree URI string
     * (`content://com.android.externalstorage.documents/tree/primary%3AMusic%2FFLAC`)
     * into a normalized path suffix for portable matching & display.
     */
    fun extractFilterSegment(rawEntry: String): String {
        val trimmed = rawEntry.trim()
        if (trimmed.isEmpty()) return ""
        if (!trimmed.startsWith("content://", ignoreCase = true)) {
            val norm = normalizePath(trimmed)
            return if (norm.startsWith("/")) norm else "/$norm"
        }
        val decoded = runCatching { URLDecoder.decode(trimmed, StandardCharsets.UTF_8.name()) }.getOrDefault(trimmed)
        val afterTree = decoded.substringAfter("/tree/", decoded)
        val relPath = afterTree.substringAfter(':', afterTree).trim('/')
        return if (relPath.isEmpty()) "/" else "/${normalizePath(relPath)}"
    }

    fun formatFolderDisplayLabel(rawEntry: String): String {
        val seg = extractFilterSegment(rawEntry).trim('/')
        return seg.ifBlank { "Root Storage" }
    }

    fun matchesPathAndDuration(
        filePath: String?,
        durationMs: Long,
        config: LocalScanFilterConfig
    ): Boolean {
        val minMs = config.minDurationSeconds.coerceAtLeast(0) * 1000L
        if (minMs > 0L && durationMs in 1L until minMs) {
            return false
        }
        if (durationMs == 0L && minMs > 0L) {
            return false
        }
        val normPath = filePath?.let { normalizePath(it) }.orEmpty()
        if (normPath.isEmpty()) {
            return config.includedFolders.isEmpty()
        }
        if (config.excludeJunkFolders && DEFAULT_JUNK_SEGMENTS.any { normPath.contains(it) }) {
            return false
        }
        val excludedSegs = config.excludedFolders.map(::extractFilterSegment).filter { it.isNotEmpty() && it != "/" }
        if (excludedSegs.any { seg -> normPath.contains(seg) }) {
            return false
        }
        val includedSegs = config.includedFolders.map(::extractFilterSegment).filter { it.isNotEmpty() && it != "/" }
        if (includedSegs.isNotEmpty()) {
            return includedSegs.any { seg -> normPath.contains(seg) }
        }
        return true
    }
}
