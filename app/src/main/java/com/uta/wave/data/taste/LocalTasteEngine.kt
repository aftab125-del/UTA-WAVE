package com.uta.wave.data.taste

import android.content.Context
import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale
import kotlin.math.ln

data class TasteTrackStat(
    val track: TrackItem,
    val playCount: Int,
    val lastPlayedAtMs: Long,
    val totalPlaySeconds: Long,
    val skipCount: Int = 0,
    val isLiked: Boolean = false
)

data class ScoredTasteTrack(
    val stat: TasteTrackStat,
    val score: Float
)

data class HomeTasteProfile(
    val quickPicks: List<TrackItem>,
    val speedDialItems: List<TrackItem>,
    val forgottenFavorites: List<TrackItem>,
    val dailyMixTracks: List<TrackItem>,
    val shortsMixTracks: List<TrackItem>,
    val topArtists: List<String>,
    val timeSlotLabel: String
)

enum class TasteTimeSlot(val displayLabel: String) {
    MORNING("Morning Energizers"),
    AFTERNOON("Afternoon Focus & Hits"),
    EVENING("Evening Unwind"),
    NIGHT("Late Night Heavy Rotation")
}

object TasteScoringPolicy {

    const val PLAY_WEIGHT = 2.0f
    const val PLAY_COUNT_WEIGHT = 1.25f
    const val LIKED_BONUS = 5.0f
    const val RECENCY_BONUS = 1.5f
    const val SKIP_PENALTY = 3.0f
    const val TIME_OF_DAY_BONUS = 1.3f

    private const val DAY_MS = 86_400_000L

    fun timeSlotForHour(hour24: Int): TasteTimeSlot {
        return when (hour24.coerceIn(0, 23)) {
            in 6..11 -> TasteTimeSlot.MORNING
            in 12..17 -> TasteTimeSlot.AFTERNOON
            in 18..21 -> TasteTimeSlot.EVENING
            else -> TasteTimeSlot.NIGHT
        }
    }

    fun isEarlySkipSuppressed(stat: TasteTrackStat): Boolean {
        return stat.skipCount >= ExclusionFilter.EARLY_SKIP_THRESHOLD &&
            stat.totalPlaySeconds < 45L &&
            stat.playCount < ExclusionFilter.MIN_REPLAYS_TO_OVERRIDE_SKIP
    }

    fun scoreTasteStat(
        stat: TasteTrackStat,
        timeSlot: TasteTimeSlot,
        nowMs: Long
    ): Float {
        val playMinutes = stat.totalPlaySeconds.coerceAtLeast(0L) / 60.0
        val countFactor = ln(1.0 + stat.playCount.coerceAtLeast(0)).toFloat() * PLAY_COUNT_WEIGHT
        var score = ln(1.0 + playMinutes).toFloat() * PLAY_WEIGHT + countFactor

        val ageMs = (nowMs - stat.lastPlayedAtMs).coerceAtLeast(0L)
        val isRecent = stat.lastPlayedAtMs > 0L && ageMs <= 7L * DAY_MS

        if (stat.isLiked) score += LIKED_BONUS
        if (isRecent) score += RECENCY_BONUS
        score -= stat.skipCount.coerceAtLeast(0).toFloat() * SKIP_PENALTY

        val timeMultiplier = when (timeSlot) {
            TasteTimeSlot.MORNING -> if (isRecent) TIME_OF_DAY_BONUS else 1.0f
            TasteTimeSlot.AFTERNOON -> if (stat.playCount >= 3) TIME_OF_DAY_BONUS else 1.0f
            TasteTimeSlot.EVENING -> if (stat.isLiked || stat.playCount >= 2) 1.15f else 1.0f
            TasteTimeSlot.NIGHT -> if (stat.isLiked) TIME_OF_DAY_BONUS else 1.0f
        }
        return (score * timeMultiplier).coerceAtLeast(0f)
    }

    fun rankTasteStats(
        stats: List<TasteTrackStat>,
        hiddenTrackIds: Set<String> = emptySet(),
        excludedArtists: Set<String> = emptySet(),
        skipCounts: Map<String, Int> = emptyMap(),
        timeSlot: TasteTimeSlot = timeSlotForHour(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)),
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 40
    ): List<ScoredTasteTrack> {
        val playCounts = stats.associate { it.track.id to it.playCount }
        return stats
            .filter { stat ->
                !isEarlySkipSuppressed(stat) &&
                    !ExclusionFilter.isTrackExcluded(
                        track = stat.track,
                        hiddenTrackIds = hiddenTrackIds,
                        excludedArtists = excludedArtists,
                        skipCounts = skipCounts,
                        playCounts = playCounts
                    )
            }
            .map { stat -> ScoredTasteTrack(stat, scoreTasteStat(stat, timeSlot, nowMs)) }
            .sortedWith(
                compareByDescending<ScoredTasteTrack> { it.score }
                    .thenByDescending { it.stat.lastPlayedAtMs }
            )
            .take(limit)
    }

    fun extractTopArtists(
        scoredTracks: List<ScoredTasteTrack>,
        excludedArtists: Set<String> = emptySet(),
        limit: Int = 3
    ): List<String> {
        val scoresByKey = LinkedHashMap<String, Pair<String, Float>>()
        for (item in scoredTracks) {
            val rawArtist = item.stat.track.artist
            if (ExclusionFilter.isArtistExcluded(rawArtist, excludedArtists)) continue
            val primaryDisplay = rawArtist.split(",", "&", "•")
                .firstOrNull()
                ?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true) }
                ?: continue
            val key = ExclusionFilter.normalizeToken(primaryDisplay)
            val prev = scoresByKey[key]
            scoresByKey[key] = (prev?.first ?: primaryDisplay) to ((prev?.second ?: 0f) + item.score + 0.5f)
        }
        return scoresByKey.values
            .sortedByDescending { it.second }
            .map { it.first }
            .take(limit)
    }

    fun buildForgottenFavorites(
        stats: List<TasteTrackStat>,
        favorites: List<TrackItem>,
        hiddenTrackIds: Set<String> = emptySet(),
        excludedArtists: Set<String> = emptySet(),
        skipCounts: Map<String, Int> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
        staleDays: Int = 14,
        limit: Int = 15
    ): List<TrackItem> {
        val staleCutoffMs = nowMs - staleDays * DAY_MS
        val statsById = stats.associateBy { it.track.id }
        val playCounts = stats.associate { it.track.id to it.playCount }

        val candidates = mutableListOf<Pair<TrackItem, Long>>()
        val seenIds = HashSet<String>()

        for (fav in favorites) {
            val st = statsById[fav.id]
            val lastPlayed = st?.lastPlayedAtMs ?: 0L
            if (lastPlayed == 0L || lastPlayed < staleCutoffMs) {
                if (seenIds.add(fav.id)) candidates.add(fav to lastPlayed)
            }
        }

        for (st in stats) {
            if (st.playCount >= 2 && st.lastPlayedAtMs in 1L until staleCutoffMs) {
                if (seenIds.add(st.track.id)) candidates.add(st.track to st.lastPlayedAtMs)
            }
        }

        return ExclusionFilter.filterTracks(
            tracks = candidates
                .sortedBy { it.second } // Oldest-since-played surface first
                .map { it.first },
            hiddenTrackIds = hiddenTrackIds,
            excludedArtists = excludedArtists,
            skipCounts = skipCounts,
            playCounts = playCounts
        ).take(limit)
    }

    fun assembleQuickPicksAndMix(
        scoredSeeds: List<ScoredTasteTrack>,
        favorites: List<TrackItem>,
        trendingTracks: List<TrackItem>,
        hiddenTrackIds: Set<String> = emptySet(),
        excludedArtists: Set<String> = emptySet(),
        skipCounts: Map<String, Int> = emptyMap(),
        limit: Int = 25
    ): List<TrackItem> {
        val playCounts = scoredSeeds.associate { it.stat.track.id to it.stat.playCount }
        val merged = LinkedHashMap<String, TrackItem>()

        fun offerAll(list: List<TrackItem>) {
            for (t in list) {
                if (t.id in merged) continue
                if (!ExclusionFilter.isTrackExcluded(
                        track = t,
                        hiddenTrackIds = hiddenTrackIds,
                        excludedArtists = excludedArtists,
                        skipCounts = skipCounts,
                        playCounts = playCounts
                    )
                ) {
                    merged[t.id] = t
                }
                if (merged.size >= limit) break
            }
        }

        val seedTracks = scoredSeeds.map { it.stat.track }
        // Interleave personal seeds + fresh charts + favorites so Quick Picks isn't repetitive
        val seedIter = seedTracks.iterator()
        val trendIter = trendingTracks.iterator()
        val favIter = favorites.iterator()
        while (merged.size < limit && (seedIter.hasNext() || trendIter.hasNext() || favIter.hasNext())) {
            if (seedIter.hasNext()) offerAll(listOf(seedIter.next()))
            if (favIter.hasNext()) offerAll(listOf(favIter.next()))
            if (trendIter.hasNext()) offerAll(listOf(trendIter.next()))
        }
        return merged.values.toList()
    }
}

class LocalTasteEngine(
    private val context: Context,
    private val database: LocalDatabase = LocalDatabase.getInstance(context),
    private val userPrefs: UserPreferences = UserPreferences.getInstance(context),
    private val innerTubeClient: InnerTubeClient = InnerTubeClient()
) {

    suspend fun computeHomePersonalization(trendingTracks: List<TrackItem>): HomeTasteProfile =
        withContext(Dispatchers.IO) {
            val settings = userPrefs.settingsFlow.value
            val hiddenIds = database.queryHiddenTrackIdsSync()
            val excludedArtists = ExclusionFilter.deserializeStringSet(settings.excludedArtistsRaw)
            val skipCounts = ExclusionFilter.deserializeIntMap(settings.trackSkipCountsRaw)

            val favorites = database.getFavoritesSync()
            val stats = database.queryTasteStatsSync(skipCounts = skipCounts, favorites = favorites)
            val playCounts = stats.associate { it.track.id to it.playCount }

            val nowMs = System.currentTimeMillis()
            val timeSlot = TasteScoringPolicy.timeSlotForHour(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
            val scoredSeeds = TasteScoringPolicy.rankTasteStats(
                stats = stats,
                hiddenTrackIds = hiddenIds,
                excludedArtists = excludedArtists,
                skipCounts = skipCounts,
                timeSlot = timeSlot,
                nowMs = nowMs,
                limit = 40
            )

            val pinnedSpeedDial = ExclusionFilter.filterTracks(
                tracks = database.querySpeedDialTracksSync(),
                hiddenTrackIds = hiddenIds,
                excludedArtists = excludedArtists,
                skipCounts = skipCounts,
                playCounts = playCounts
            )

            val filteredTrending = ExclusionFilter.filterTracks(
                tracks = trendingTracks,
                hiddenTrackIds = hiddenIds,
                excludedArtists = excludedArtists,
                skipCounts = skipCounts,
                playCounts = playCounts
            )

            val quickPicks = TasteScoringPolicy.assembleQuickPicksAndMix(
                scoredSeeds = scoredSeeds,
                favorites = favorites,
                trendingTracks = filteredTrending,
                hiddenTrackIds = hiddenIds,
                excludedArtists = excludedArtists,
                skipCounts = skipCounts,
                limit = 16
            )

            val speedDialItems = (pinnedSpeedDial + scoredSeeds.map { it.stat.track } + filteredTrending)
                .distinctBy { it.id }
                .take(9)

            val forgottenFavorites = TasteScoringPolicy.buildForgottenFavorites(
                stats = stats,
                favorites = favorites,
                hiddenTrackIds = hiddenIds,
                excludedArtists = excludedArtists,
                skipCounts = skipCounts,
                nowMs = nowMs,
                staleDays = 14,
                limit = 12
            )

            val dailyMixTracks = (scoredSeeds.map { it.stat.track } + favorites + filteredTrending)
                .distinctBy { it.id }
                .filterNot {
                    ExclusionFilter.isTrackExcluded(
                        track = it,
                        hiddenTrackIds = hiddenIds,
                        excludedArtists = excludedArtists,
                        skipCounts = skipCounts,
                        playCounts = playCounts
                    )
                }
                .take(25)

            val shortsMixTracks = (filteredTrending + favorites + scoredSeeds.map { it.stat.track })
                .distinctBy { it.id }
                .filter { it.durationSeconds in 15..165 }
                .ifEmpty { filteredTrending.drop(5).take(12) }

            val tasteTopArtists = TasteScoringPolicy.extractTopArtists(
                scoredTracks = scoredSeeds,
                excludedArtists = excludedArtists,
                limit = 3
            ).ifEmpty {
                // Fall back to favorites or trending only if user has zero listening history
                ExclusionFilter.filterTracks(
                    tracks = (favorites + filteredTrending),
                    hiddenTrackIds = hiddenIds,
                    excludedArtists = excludedArtists
                ).mapNotNull { t ->
                    ExclusionFilter.primaryArtistToken(t.artist)
                        .takeIf { it.isNotBlank() }
                        ?.let { t.artist.split(",", "&", "•").firstOrNull()?.trim() }
                }.distinct().take(2)
            }

            HomeTasteProfile(
                quickPicks = quickPicks,
                speedDialItems = speedDialItems,
                forgottenFavorites = forgottenFavorites,
                dailyMixTracks = dailyMixTracks,
                shortsMixTracks = shortsMixTracks,
                topArtists = tasteTopArtists,
                timeSlotLabel = timeSlot.displayLabel
            )
        }

    suspend fun refreshTasteMixPlaylist(count: Int = 25): Pair<String, List<TrackItem>>? =
        withContext(Dispatchers.IO) {
            try {
                val settings = userPrefs.settingsFlow.value
                val hiddenIds = database.queryHiddenTrackIdsSync()
                val excludedArtists = ExclusionFilter.deserializeStringSet(settings.excludedArtistsRaw)
                val skipCounts = ExclusionFilter.deserializeIntMap(settings.trackSkipCountsRaw)

                val favorites = database.getFavoritesSync()
                val stats = database.queryTasteStatsSync(skipCounts = skipCounts, favorites = favorites)
                val scoredSeeds = TasteScoringPolicy.rankTasteStats(
                    stats = stats,
                    hiddenTrackIds = hiddenIds,
                    excludedArtists = excludedArtists,
                    skipCounts = skipCounts,
                    limit = 15
                )

                val seedVideoIds = scoredSeeds.mapNotNull {
                    it.stat.track.videoId.takeIf { vid -> vid.length == 11 }
                }.distinct().take(4)

                val expanded = mutableListOf<TrackItem>()
                for (vid in seedVideoIds) {
                    val next = runCatching { innerTubeClient.getNext(videoId = vid) }.getOrNull()
                    if (next != null) {
                        expanded.addAll(next.items)
                    }
                    if (expanded.size >= count * 2) break
                }

                val playCounts = stats.associate { it.track.id to it.playCount }
                val finalTracks = ExclusionFilter.filterTracks(
                    tracks = (expanded + scoredSeeds.map { it.stat.track } + favorites).distinctBy { it.videoId },
                    hiddenTrackIds = hiddenIds,
                    excludedArtists = excludedArtists,
                    skipCounts = skipCounts,
                    playCounts = playCounts
                ).take(count)

                if (finalTracks.isEmpty()) return@withContext null

                val playlistId = "local_taste_daily_mix"
                database.replaceLocalPlaylistTracks(
                    playlistId = playlistId,
                    name = "My Taste Mix",
                    description = "Personalized offline mix curated from your plays, likes & skips",
                    tracks = finalTracks
                )
                playlistId to finalTracks
            } catch (e: Exception) {
                AppLogger.w("refreshTasteMixPlaylist failed: ${e.message}")
                null
            }
        }
}
