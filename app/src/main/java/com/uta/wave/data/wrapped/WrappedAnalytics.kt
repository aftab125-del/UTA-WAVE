package com.uta.wave.data.wrapped

import com.uta.wave.data.innertube.TrackItem
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.roundToInt

enum class WrappedTimeRange(val label: String) {
    LAST_30_DAYS("Last 30 Days"),
    THIS_YEAR("This Year"),
    ALL_TIME("All Time")
}

enum class SoundStatusType(
    val title: String,
    val subtitle: String,
    val badgeLabel: String
) {
    NIGHT_FREQUENCY(
        title = "The Night Frequency",
        subtitle = "Most alive after midnight",
        badgeLabel = "LATE NIGHT"
    ),
    DEEP_CRATE_DIGGER(
        title = "The Deep Crate Digger",
        subtitle = "Exploring wide scenes & new voices",
        badgeLabel = "EXPLORER"
    ),
    INFINITE_LOOPER(
        title = "The Infinite Looper",
        subtitle = "When a track hits, it stays on lock",
        badgeLabel = "HIGH REPLAY"
    ),
    DAYBREAK_VOYAGER(
        title = "The Daybreak Voyager",
        subtitle = "Soundtracking early mornings & streaks",
        badgeLabel = "SUNRISE"
    ),
    STORY_SEEKER(
        title = "The Story Seeker",
        subtitle = "Full albums, long episodes & deep focus",
        badgeLabel = "LONG-FORM"
    ),
    MAINSTAGE_DEVOTEE(
        title = "The Mainstage Devotee",
        subtitle = "Ride-or-die loyalty to your top artist",
        badgeLabel = "SUPERFAN"
    )
}

data class ListeningEventSample(
    val track: TrackItem,
    val timestampMs: Long,
    val durationSeconds: Int,
    val bpm: Float? = null
)

data class CircadianStats(
    val activeDaysCount: Int,
    val longestStreakDays: Int,
    val peakHour: Int,
    val peakTimeLabel: String,
    val nightShare: Float,
    val morningShare: Float
)

data class WrappedReport(
    val range: WrappedTimeRange,
    val yearLabel: String,
    val totalMinutes: Long,
    val totalPlays: Int,
    val uniqueTracks: Int,
    val uniqueArtists: Int,
    val uniqueAlbums: Int,
    val topSongs: List<Pair<TrackItem, Int>>,
    val topArtists: List<Pair<String, Int>>,
    val topAlbums: List<Pair<String, Int>>,
    val topStyles: List<Pair<String, Int>>,
    val dominantStyle: String,
    val circadian: CircadianStats,
    val soundStatus: SoundStatusType,
    val soundReason: String,
    val replayPct: Int,
    val discoveryPct: Int,
    val loyaltyPct: Int,
    val listeningAge: Int,
    val eraLabel: String,
    val podcastMinutes: Long
) {
    val isEmpty: Boolean
        get() = totalPlays == 0 && topSongs.isEmpty()
}

object WrappedAnalyticsEngine {

    private val STYLE_RULES: List<Pair<String, List<String>>> = listOf(
        "Lo-Fi & Chill" to listOf("lofi", "lo-fi", "chill", "study", "slowed", "reverb", "ambient", "sleep"),
        "Synthwave & Electronic" to listOf("synth", "retrowave", "edm", "house", "techno", "trance", "electronic", "cyber", "remix", "phonk", "dnb"),
        "Hip-Hop & Rap" to listOf("rap", "hip hop", "hip-hop", "trap", "drill", "freestyle", "cypher"),
        "Indie & Alt" to listOf("indie", "alt", "shoegaze", "dream pop", "bedroom"),
        "Rock & Metal" to listOf("rock", "punk", "metal", "grunge", "guitar", "live"),
        "R&B & Soul" to listOf("r&b", "rnb", "soul", "neo", "funk"),
        "Desi & Bollywood" to listOf("bollywood", "hindi", "punjabi", "desi", "sufi", "filmi", "tollywood", "indipop"),
        "J-Pop & OST" to listOf("jpop", "j-pop", "anime", "ost", "soundtrack", "tokyo", "city pop", "score"),
        "K-Pop" to listOf("k-pop", "kpop", "seoul"),
        "Acoustic & Folk" to listOf("acoustic", "unplugged", "folk", "piano", "violin", "classical"),
        "Pop & Hits" to listOf("pop", "dance", "club", "version", "feat", "mix")
    )

    fun classifyTrackStyle(sample: ListeningEventSample): String {
        val text = "${sample.track.title} ${sample.track.artist} ${sample.track.album.orEmpty()}".lowercase(Locale.ROOT)
        for ((style, keywords) in STYLE_RULES) {
            if (keywords.any { kw -> text.contains(kw) }) {
                return style
            }
        }
        val bpm = sample.bpm
        if (bpm != null && bpm > 0f) {
            return when {
                bpm < 88f -> "Mellow & Downtempo"
                bpm < 116f -> "Mid-Tempo Groove"
                bpm < 134f -> "Pop & Upbeat"
                else -> "High-Energy Beats"
            }
        }
        return "Eclectic Mix"
    }

    fun inferGenreBuckets(events: List<ListeningEventSample>, limit: Int = 5): List<Pair<String, Int>> {
        if (events.isEmpty()) return emptyList()
        val durationByStyle = LinkedHashMap<String, Long>()
        var totalWeight = 0L
        for (ev in events) {
            val weight = ev.durationSeconds.coerceAtLeast(30).toLong()
            val style = classifyTrackStyle(ev)
            durationByStyle[style] = (durationByStyle[style] ?: 0L) + weight
            totalWeight += weight
        }
        if (totalWeight <= 0L) return emptyList()

        val topEntries = durationByStyle.entries
            .sortedByDescending { it.value }
            .take(limit)
        val topSum = topEntries.sumOf { it.value }.coerceAtLeast(1L)

        val result = topEntries.mapIndexed { idx, entry ->
            val pct = ((entry.value * 100.0) / topSum).roundToInt().coerceAtLeast(1)
            entry.key to pct
        }.toMutableList()

        // Normalize rounding remainder onto largest bucket so bars sum cleanly to 100%
        val diff = 100 - result.sumOf { it.second }
        if (result.isNotEmpty() && diff != 0) {
            result[0] = result[0].first to (result[0].second + diff).coerceIn(1, 100)
        }
        return result
    }

    fun computeStyleGrowthPercent(
        currentEvents: List<ListeningEventSample>,
        previousEvents: List<ListeningEventSample>
    ): Int {
        val curMinutes = currentEvents.sumOf { it.durationSeconds.coerceAtLeast(0).toLong() } / 60L
        if (curMinutes == 0L) return 0
        val prevMinutes = previousEvents.sumOf { it.durationSeconds.coerceAtLeast(0).toLong() } / 60L
        if (prevMinutes <= 0L) return 100
        val deltaPct = (((curMinutes - prevMinutes).toDouble() / prevMinutes.toDouble()) * 100.0).roundToInt()
        return deltaPct.coerceIn(-99, 300)
    }

    fun computeCircadianStats(
        events: List<ListeningEventSample>,
        timeZone: TimeZone = TimeZone.getDefault()
    ): CircadianStats {
        if (events.isEmpty()) {
            return CircadianStats(
                activeDaysCount = 0,
                longestStreakDays = 0,
                peakHour = 21,
                peakTimeLabel = "Evening",
                nightShare = 0f,
                morningShare = 0f
            )
        }

        val hourWeights = LongArray(24)
        val dayKeys = HashSet<Int>() // yyyy * 1000 + dayOfYear for monotonic consecutive check per year
        val epochDayIndices = HashSet<Long>()
        val cal = Calendar.getInstance(timeZone)
        var totalWeight = 0L

        for (ev in events) {
            cal.timeInMillis = ev.timestampMs
            val h = cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
            val w = ev.durationSeconds.coerceAtLeast(30).toLong()
            hourWeights[h] += w
            totalWeight += w

            // Compute UTC-shifted local day index for accurate cross-year streak calculation
            val offsetMs = timeZone.getOffset(ev.timestampMs)
            epochDayIndices.add((ev.timestampMs + offsetMs) / 86_400_000L)
            dayKeys.add(cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR))
        }

        val sortedDays = epochDayIndices.sorted()
        var longestStreak = 0
        var currentStreak = 0
        var prevDay: Long? = null
        for (d in sortedDays) {
            currentStreak = if (prevDay != null && d == prevDay + 1L) currentStreak + 1 else 1
            if (currentStreak > longestStreak) longestStreak = currentStreak
            prevDay = d
        }

        val peakHour = hourWeights.indices.maxByOrNull { hourWeights[it] } ?: 20
        val peakLabel = when (peakHour) {
            in 5..11 -> "Morning Listener"
            in 12..16 -> "Afternoon Cruiser"
            in 17..20 -> "Evening Unwinder"
            else -> "Late Night Owl"
        }

        val nightWeight = (22..23).sumOf { hourWeights[it] } + (0..4).sumOf { hourWeights[it] }
        val morningWeight = (5..11).sumOf { hourWeights[it] }
        val denom = totalWeight.coerceAtLeast(1L).toFloat()

        return CircadianStats(
            activeDaysCount = sortedDays.size,
            longestStreakDays = longestStreak,
            peakHour = peakHour,
            peakTimeLabel = peakLabel,
            nightShare = (nightWeight / denom).coerceIn(0f, 1f),
            morningShare = (morningWeight / denom).coerceIn(0f, 1f)
        )
    }

    fun buildWrappedReport(
        range: WrappedTimeRange,
        yearLabel: String,
        events: List<ListeningEventSample>,
        skipCounts: Map<String, Int> = emptyMap(),
        podcastMinutes: Long = 0L,
        timeZone: TimeZone = TimeZone.getDefault()
    ): WrappedReport {
        val totalSeconds = events.sumOf { it.durationSeconds.coerceAtLeast(0).toLong() }
        val totalMinutes = totalSeconds / 60L
        val totalPlays = events.size

        val songCounts = LinkedHashMap<String, Pair<TrackItem, Int>>()
        val artistCounts = LinkedHashMap<String, Int>()
        val albumCounts = LinkedHashMap<String, Int>()

        for (ev in events) {
            val prevSong = songCounts[ev.track.id]
            songCounts[ev.track.id] = ev.track to ((prevSong?.second ?: 0) + 1)

            val artist = ev.track.artist.ifBlank { "Unknown Artist" }
            artistCounts[artist] = (artistCounts[artist] ?: 0) + 1

            val alb = ev.track.album?.takeIf { it.isNotBlank() && !it.equals("Unknown Album", ignoreCase = true) }
            if (alb != null) {
                albumCounts[alb] = (albumCounts[alb] ?: 0) + 1
            }
        }

        val topSongs = songCounts.values.sortedByDescending { it.second }.take(5)
        val topArtists = artistCounts.entries.sortedByDescending { it.value }.map { it.key to it.value }.take(5)
        val topAlbums = albumCounts.entries.sortedByDescending { it.value }.map { it.key to it.value }.take(5)
        val topStyles = inferGenreBuckets(events)
        val dominantStyle = topStyles.firstOrNull()?.first ?: "No Listening Data Yet"

        val uniqueTracks = songCounts.size
        val uniqueArtists = artistCounts.size
        val uniqueAlbums = albumCounts.size

        val circadian = computeCircadianStats(events, timeZone)

        val replayRatio = if (uniqueTracks > 0) totalPlays.toFloat() / uniqueTracks.toFloat() else 1f
        val topArtistShare = if (totalPlays > 0 && topArtists.isNotEmpty()) {
            topArtists.first().second.toFloat() / totalPlays.toFloat()
        } else 0f
        val top3Share = if (totalPlays > 0 && topSongs.isNotEmpty()) {
            topSongs.take(3).sumOf { it.second }.toFloat() / totalPlays.toFloat()
        } else 0f
        val skipTotal = events.map { it.track.id }.distinct().sumOf { skipCounts[it] ?: 0 }
        val skipRatio = (skipTotal.toFloat() / max(totalPlays, 1).toFloat()).coerceIn(0f, 1f)
        val diversityRatio = (uniqueArtists.toFloat() / max(uniqueTracks, 1).toFloat()).coerceIn(0f, 1f)

        val scores = mapOf(
            SoundStatusType.NIGHT_FREQUENCY to (circadian.nightShare * 1.8f + if (circadian.peakHour >= 22 || circadian.peakHour <= 3) 0.45f else 0f),
            SoundStatusType.DEEP_CRATE_DIGGER to (diversityRatio * 1.15f + (topStyles.size.coerceAtMost(5) / 8f)),
            SoundStatusType.INFINITE_LOOPER to ((replayRatio / 5f).coerceIn(0f, 1.3f) + top3Share * 1.3f - skipRatio * 0.4f),
            SoundStatusType.DAYBREAK_VOYAGER to (circadian.morningShare * 1.6f + (circadian.longestStreakDays / 14f).coerceIn(0f, 1f) * 0.9f),
            SoundStatusType.STORY_SEEKER to ((podcastMinutes / 90f).coerceIn(0f, 1.2f) + (uniqueAlbums.coerceAtMost(20) / 25f)),
            SoundStatusType.MAINSTAGE_DEVOTEE to (topArtistShare * 1.9f + (1f - skipRatio) * 0.4f)
        )

        val soundStatus = if (events.isEmpty()) {
            SoundStatusType.DEEP_CRATE_DIGGER
        } else {
            scores.maxByOrNull { it.value }?.key ?: SoundStatusType.DEEP_CRATE_DIGGER
        }

        val soundReason = when {
            events.isEmpty() -> "Play a few songs and podcasts to unlock your sonic archetype."
            soundStatus == SoundStatusType.NIGHT_FREQUENCY ->
                "${(circadian.nightShare * 100f).roundToInt()}% of your streams spun between 10 PM and 4 AM."
            soundStatus == SoundStatusType.DEEP_CRATE_DIGGER ->
                "You explored $uniqueArtists distinct artists across $uniqueTracks tracks."
            soundStatus == SoundStatusType.INFINITE_LOOPER ->
                "Averaging ${String.format(Locale.US, "%.1f", replayRatio)} plays per song with favorites on heavy repeat."
            soundStatus == SoundStatusType.DAYBREAK_VOYAGER ->
                "You maintained a ${max(circadian.longestStreakDays, 1)}-day listening streak anchored by morning energy."
            soundStatus == SoundStatusType.STORY_SEEKER ->
                if (podcastMinutes > 0L) "Paired ${podcastMinutes}m of episode listening with $uniqueAlbums albums."
                else "Anchored your rotation in $uniqueAlbums full albums and long sessions."
            else ->
                "${topArtists.firstOrNull()?.first ?: "Your top artist"} commanded ${(topArtistShare * 100f).roundToInt()}% of your plays."
        }

        val replayPct = if (events.isEmpty()) 0 else ((replayRatio / 6f) * 100f).roundToInt().coerceIn(20, 99)
        val discoveryPct = if (events.isEmpty()) 0 else (diversityRatio * 100f).roundToInt().coerceIn(20, 99)
        val loyaltyPct = if (events.isEmpty()) 0 else ((topArtistShare * 180f) + 25f).roundToInt().coerceIn(20, 99)

        val eraTuple = when {
            dominantStyle.contains("Rock", ignoreCase = true) || dominantStyle.contains("Acoustic", ignoreCase = true) -> 29 to "Classic & Timeless"
            dominantStyle.contains("Synthwave", ignoreCase = true) -> 26 to "Neon Retro"
            dominantStyle.contains("Lo-Fi", ignoreCase = true) || dominantStyle.contains("K-Pop", ignoreCase = true) -> 21 to "2020s Wave"
            else -> 24 to "Modern Blend"
        }

        return WrappedReport(
            range = range,
            yearLabel = yearLabel,
            totalMinutes = totalMinutes,
            totalPlays = totalPlays,
            uniqueTracks = uniqueTracks,
            uniqueArtists = uniqueArtists,
            uniqueAlbums = uniqueAlbums,
            topSongs = topSongs,
            topArtists = topArtists,
            topAlbums = topAlbums,
            topStyles = topStyles,
            dominantStyle = dominantStyle,
            circadian = circadian,
            soundStatus = soundStatus,
            soundReason = soundReason,
            replayPct = replayPct,
            discoveryPct = discoveryPct,
            loyaltyPct = loyaltyPct,
            listeningAge = eraTuple.first,
            eraLabel = eraTuple.second,
            podcastMinutes = podcastMinutes
        )
    }
}
