package com.uta.wave.desktop.data

import com.uta.wave.core.model.TrackItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Calendar

data class DesktopPlayEvent(
    val videoId: String,
    val title: String,
    val artist: String,
    val artworkUrl: String = "",
    val durationMs: Long = 0L,
    val playedMs: Long = 0L,
    val playedAtMs: Long = System.currentTimeMillis()
) {
    fun toTrackItem(): TrackItem = TrackItem(
        id = videoId,
        videoId = videoId,
        title = title,
        artist = artist,
        artworkUrl = artworkUrl,
        durationSeconds = (durationMs / 1000L).toInt()
    )
}

data class WrappedTopItem(
    val label: String,
    val subtitle: String,
    val artworkUrl: String = "",
    val playCount: Int,
    val totalMinutes: Long
)

data class DesktopWrappedStats(
    val totalMinutes: Long = 0L,
    val totalPlays: Int = 0,
    val uniqueTracks: Int = 0,
    val topTracks: List<WrappedTopItem> = emptyList(),
    val topArtists: List<WrappedTopItem> = emptyList(),
    val peakHourLabel: String = "Evening",
    val recentEvents: List<DesktopPlayEvent> = emptyList()
)

/**
 * Tracks persistent listening history and computes Listening Stats / Wrapped analytics.
 */
class DesktopStatsAndHistory private constructor() {
    companion object {
        private const val MAX_HISTORY = 2000

        @Volatile
        private var INSTANCE: DesktopStatsAndHistory? = null

        fun getInstance(): DesktopStatsAndHistory =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: DesktopStatsAndHistory().also { INSTANCE = it }
            }

        private fun getFile(): File {
            val localAppData = System.getenv("LOCALAPPDATA")
                ?: (System.getProperty("user.home") + File.separator + "AppData" + File.separator + "Local")
            val dir = File(localAppData, "UTA-wave")
            if (!dir.exists()) dir.mkdirs()
            return File(dir, "history.json")
        }

        fun computeWrapped(events: List<DesktopPlayEvent>): DesktopWrappedStats {
            if (events.isEmpty()) return DesktopWrappedStats()
            val totalMs = events.sumOf { it.playedMs.coerceAtLeast(30_000L) }
            val topTracks = events
                .groupBy { it.videoId }
                .values
                .map { group ->
                    val first = group.maxByOrNull { it.playedAtMs }!!
                    WrappedTopItem(
                        label = first.title,
                        subtitle = first.artist,
                        artworkUrl = first.artworkUrl,
                        playCount = group.size,
                        totalMinutes = group.sumOf { it.playedMs.coerceAtLeast(30_000L) } / 60_000L
                    )
                }
                .sortedByDescending { it.playCount }
                .take(8)

            val topArtists = events
                .groupBy { it.artist.trim().lowercase() }
                .values
                .map { group ->
                    val first = group.maxByOrNull { it.playedAtMs }!!
                    WrappedTopItem(
                        label = first.artist.ifBlank { "Unknown Artist" },
                        subtitle = "${group.size} plays",
                        artworkUrl = first.artworkUrl,
                        playCount = group.size,
                        totalMinutes = group.sumOf { it.playedMs.coerceAtLeast(30_000L) } / 60_000L
                    )
                }
                .sortedByDescending { it.playCount }
                .take(6)

            val cal = Calendar.getInstance()
            val peakHour = events
                .groupingBy {
                    cal.timeInMillis = it.playedAtMs
                    cal.get(Calendar.HOUR_OF_DAY)
                }
                .eachCount()
                .maxByOrNull { it.value }?.key ?: 20
            val peakLabel = when (peakHour) {
                in 5..11 -> "Morning ($peakHour:00)"
                in 12..16 -> "Afternoon ($peakHour:00)"
                in 17..21 -> "Evening ($peakHour:00)"
                else -> "Late Night ($peakHour:00)"
            }

            return DesktopWrappedStats(
                totalMinutes = totalMs / 60_000L,
                totalPlays = events.size,
                uniqueTracks = events.map { it.videoId }.distinct().size,
                topTracks = topTracks,
                topArtists = topArtists,
                peakHourLabel = peakLabel,
                recentEvents = events.sortedByDescending { it.playedAtMs }.take(60)
            )
        }
    }

    private val lock = Any()
    private val file = getFile()
    private val events = mutableListOf<DesktopPlayEvent>()
    private val _stats = MutableStateFlow(DesktopWrappedStats())
    val stats: StateFlow<DesktopWrappedStats> = _stats.asStateFlow()

    init {
        load()
    }

    fun recordPlay(track: TrackItem, playedMs: Long, totalDurationMs: Long = 0L) {
        val vid = track.videoId.ifBlank { track.id }
        if (vid.isBlank() || track.title.isBlank() || playedMs < 10_000L) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val last = events.lastOrNull()
            if (last != null && last.videoId == vid && now - last.playedAtMs < 90_000L) {
                events[events.lastIndex] = last.copy(playedMs = maxOf(last.playedMs, playedMs))
            } else {
                events += DesktopPlayEvent(
                    videoId = vid,
                    title = track.title,
                    artist = track.artist,
                    artworkUrl = track.artworkUrl,
                    durationMs = totalDurationMs.takeIf { it > 0L } ?: (track.durationSeconds * 1000L),
                    playedMs = playedMs,
                    playedAtMs = now
                )
                if (events.size > MAX_HISTORY) {
                    events.removeAt(0)
                }
            }
            saveLocked()
            _stats.value = computeWrapped(events)
        }
    }

    fun clearHistory() {
        synchronized(lock) {
            events.clear()
            saveLocked()
            _stats.value = DesktopWrappedStats()
        }
    }

    private fun load() {
        synchronized(lock) {
            events.clear()
            if (file.exists()) {
                runCatching {
                    val arr = JSONArray(file.readText(Charsets.UTF_8))
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val vid = o.optString("videoId", "")
                        val t = o.optString("title", "")
                        if (vid.isNotBlank() && t.isNotBlank()) {
                            events += DesktopPlayEvent(
                                videoId = vid,
                                title = t,
                                artist = o.optString("artist", ""),
                                artworkUrl = o.optString("artworkUrl", ""),
                                durationMs = o.optLong("durationMs", 0L),
                                playedMs = o.optLong("playedMs", 0L),
                                playedAtMs = o.optLong("playedAtMs", 0L)
                            )
                        }
                    }
                }
            }
            _stats.value = computeWrapped(events)
        }
    }

    private fun saveLocked() {
        runCatching {
            val arr = JSONArray()
            events.forEach { e ->
                arr.put(JSONObject().apply {
                    put("videoId", e.videoId)
                    put("title", e.title)
                    put("artist", e.artist)
                    put("artworkUrl", e.artworkUrl)
                    put("durationMs", e.durationMs)
                    put("playedMs", e.playedMs)
                    put("playedAtMs", e.playedAtMs)
                })
            }
            val tmp = File(file.parentFile, "history.json.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
