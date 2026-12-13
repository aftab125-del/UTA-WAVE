package com.uta.wave.util

import android.content.Intent
import com.uta.wave.quicksettings.MusicRecognizerTileService
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure JVM-testable deep-link, shared text URL, and app-shortcut router for UTA-wave.
 */
object DeepLinkRouter {

    const val ACTION_SHORTCUT_SEARCH = "com.uta.wave.action.SHORTCUT_SEARCH"
    const val ACTION_SHORTCUT_LIBRARY = "com.uta.wave.action.SHORTCUT_LIBRARY"
    const val ACTION_SHORTCUT_RECOGNIZE = "com.uta.wave.action.SHORTCUT_RECOGNIZE"

    sealed interface DeepLinkTarget {
        data class Tab(val tabIndex: Int) : DeepLinkTarget
        data class Search(val query: String) : DeepLinkTarget
        data class Artist(val artistId: String) : DeepLinkTarget
        data class Album(val albumId: String) : DeepLinkTarget
        data class Playlist(val playlistId: String) : DeepLinkTarget
        data class Watch(val videoId: String, val playlistId: String? = null) : DeepLinkTarget
        data class ListenRoom(val roomCode: String) : DeepLinkTarget
        data class QuickPickTrack(val trackId: String) : DeepLinkTarget
    }

    private val URL_REGEX = Regex("(https?://[^\\s]+|utawave://[^\\s]+)", RegexOption.IGNORE_CASE)

    fun extractFirstUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return URL_REGEX.find(text)?.value?.trimEnd('.', ',', ')', ']', '"', '\'')
    }

    fun resolveIntent(intent: Intent?): DeepLinkTarget? {
        if (intent == null) return null
        if (intent.getBooleanExtra(MusicRecognizerTileService.EXTRA_OPEN_RECOGNIZE, false) ||
            intent.action == MusicRecognizerTileService.ACTION_RECOGNIZE_MUSIC ||
            intent.action == ACTION_SHORTCUT_RECOGNIZE
        ) {
            return DeepLinkTarget.Tab(1)
        }
        when (intent.action) {
            ACTION_SHORTCUT_SEARCH -> return DeepLinkTarget.Tab(3)
            ACTION_SHORTCUT_LIBRARY -> return DeepLinkTarget.Tab(2)
            "android.media.action.MEDIA_PLAY_FROM_SEARCH" -> {
                val q = intent.getStringExtra(android.app.SearchManager.QUERY)?.trim()
                return if (!q.isNullOrEmpty()) DeepLinkTarget.Search(q) else DeepLinkTarget.Tab(3)
            }
        }
        val dataStr = intent.dataString
        if (!dataStr.isNullOrBlank()) {
            parseUrl(dataStr)?.let { return it }
        }
        if (intent.action == Intent.ACTION_SEND) {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            extractFirstUrl(sharedText)?.let { url ->
                parseUrl(url)?.let { return it }
            }
        }
        return null
    }

    fun parseUrl(rawInput: String?): DeepLinkTarget? {
        val cleaned = extractFirstUrl(rawInput) ?: rawInput?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val uri = runCatching { URI(cleaned) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        val segments = uri.path.orEmpty()
            .split("/")
            .filter { it.isNotBlank() }
            .map { decodeParam(it) }
        val query = parseQueryParams(uri.rawQuery)

        if (scheme == "utawave") {
            return when (host) {
                "recognize" -> DeepLinkTarget.Tab(1)
                "library" -> DeepLinkTarget.Tab(2)
                "search" -> {
                    val q = query["q"]?.takeIf { it.isNotBlank() }
                    if (q != null) DeepLinkTarget.Search(q) else DeepLinkTarget.Tab(3)
                }
                "listen" -> {
                    val code = query["code"] ?: query["room"] ?: segments.firstOrNull()
                    code?.takeIf { it.isNotBlank() }?.let { DeepLinkTarget.ListenRoom(it) }
                }
                "play" -> {
                    val vid = query["v"] ?: segments.firstOrNull()
                    vid?.takeIf { it.isNotBlank() }?.let { DeepLinkTarget.Watch(it, query["list"]) }
                }
                else -> DeepLinkTarget.Tab(0)
            }
        }

        val listenCode = query["code"] ?: query["room"] ?: segments.getOrNull(1)
        val isListenPath = segments.firstOrNull() == "listen" || host == "listen"
        if (isListenPath && !listenCode.isNullOrBlank()) {
            return DeepLinkTarget.ListenRoom(listenCode)
        }

        if (host == "youtu.be") {
            val vid = segments.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
            return DeepLinkTarget.Watch(vid, query["list"]?.takeIf { it.isNotBlank() })
        }

        val isYouTubeHost = host.endsWith("youtube.com") || host == "youtube-nocookie.com"
        if (!isYouTubeHost) return null

        val firstSeg = segments.firstOrNull().orEmpty()
        return when (firstSeg) {
            "watch" -> {
                val vid = query["v"]?.takeIf { it.isNotBlank() } ?: return null
                DeepLinkTarget.Watch(vid, query["list"]?.takeIf { it.isNotBlank() })
            }
            "shorts", "live", "v", "embed" -> {
                val vid = segments.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
                DeepLinkTarget.Watch(vid, query["list"]?.takeIf { it.isNotBlank() })
            }
            "playlist" -> {
                val listId = query["list"]?.takeIf { it.isNotBlank() } ?: return null
                if (listId.startsWith("OLAK5uy_")) DeepLinkTarget.Album(listId)
                else DeepLinkTarget.Playlist(listId)
            }
            "browse" -> {
                val browseId = segments.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
                when {
                    browseId.startsWith("UC") -> DeepLinkTarget.Artist(browseId)
                    browseId.startsWith("VL") -> DeepLinkTarget.Playlist(browseId.removePrefix("VL"))
                    else -> DeepLinkTarget.Album(browseId)
                }
            }
            "channel", "c" -> {
                val id = segments.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
                DeepLinkTarget.Artist(id)
            }
            "search" -> {
                val q = query["q"]?.takeIf { it.isNotBlank() }
                if (q != null) DeepLinkTarget.Search(q) else DeepLinkTarget.Tab(3)
            }
            else -> {
                if (firstSeg.startsWith("@")) {
                    DeepLinkTarget.Artist(firstSeg)
                } else {
                    val vid = query["v"]?.takeIf { it.isNotBlank() }
                    val listId = query["list"]?.takeIf { it.isNotBlank() }
                    when {
                        vid != null -> DeepLinkTarget.Watch(vid, listId)
                        listId != null -> DeepLinkTarget.Playlist(listId)
                        else -> null
                    }
                }
            }
        }
    }

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        rawQuery.split("&").forEach { pair ->
            if (pair.isBlank()) return@forEach
            val idx = pair.indexOf('=')
            val key = decodeParam(if (idx >= 0) pair.substring(0, idx) else pair)
            val value = if (idx >= 0) decodeParam(pair.substring(idx + 1)) else ""
            if (key.isNotBlank()) {
                map[key] = value
            }
        }
        return map
    }

    private fun decodeParam(raw: String): String = try {
        URLDecoder.decode(raw, StandardCharsets.UTF_8.name())
    } catch (_: Exception) {
        raw
    }
}
