package com.uta.wave.data.lyrics

import com.uta.wave.data.innertube.LyricsResult

data class LyricsQuery(
    val title: String,
    val artist: String,
    val durationSeconds: Int = 0,
    val album: String? = null,
    val videoId: String? = null
)

interface KeylessLyricsProvider {
    val id: String
    val displayName: String
    suspend fun fetchLyrics(query: LyricsQuery): LyricsResult?
}

/**
 * Canonical registry, priority serializer, and fallback policy for all 9 keyless lyrics providers.
 */
object LyricsProviderRegistry {

    val DEFAULT_ORDER: List<String> = listOf(
        "YouLyPlus",
        "Paxsenix",
        "BetterLyrics",
        "Unison",
        "SimpMusic",
        "LrcLib",
        "KuGou",
        "YouTubeSubtitle",
        "YouTubeMusic"
    )

    fun deserializeOrder(orderString: String): List<String> {
        if (orderString.isBlank()) return DEFAULT_ORDER
        val saved = orderString.split(",")
            .map { it.trim() }
            .filter { it in DEFAULT_ORDER }
            .distinct()
        return saved + DEFAULT_ORDER.filter { it !in saved }
    }

    fun serializeOrder(providers: List<String>): String =
        providers.filter { it in DEFAULT_ORDER }.distinct().joinToString(",")

    fun deserializeDisabledSet(disabledString: String): Set<String> {
        if (disabledString.isBlank()) return emptySet()
        return disabledString.split(",")
            .map { it.trim() }
            .filter { it in DEFAULT_ORDER }
            .toSet()
    }

    fun serializeDisabledSet(disabled: Set<String>): String =
        disabled.filter { it in DEFAULT_ORDER }.distinct().sorted().joinToString(",")

    fun getDisplayName(id: String): String = when (id) {
        "YouLyPlus" -> "YouLyPlus (Syllable)"
        "Paxsenix" -> "PaxSenix (Apple Music TTML)"
        "BetterLyrics" -> "BetterLyrics (TTML)"
        "Unison" -> "Unison"
        "SimpMusic" -> "SimpMusic"
        "LrcLib" -> "LrcLib"
        "KuGou" -> "KuGou"
        "YouTubeSubtitle" -> "YouTube Subtitles"
        "YouTubeMusic" -> "YouTube Music"
        else -> id
    }
}
