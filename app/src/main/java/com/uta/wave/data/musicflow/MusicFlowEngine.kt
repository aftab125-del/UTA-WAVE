package com.uta.wave.data.musicflow

import android.content.Context
import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.data.taste.ExclusionFilter
import com.uta.wave.data.taste.LocalTasteEngine
import com.uta.wave.player.AppLogger
import com.uta.wave.player.ContentFilterPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class MusicFlowSource(val badgeLabel: String, val weight: Float) {
    NOW_PLAYING("Now Playing Radio", 0.95f),
    LIKED("From Your Likes", 0.90f),
    TASTE("Taste Match", 0.80f),
    HISTORY("Heavy Rotation", 0.60f),
    CHARTS("Discovery Charts", 0.35f),
    OFFLINE("Offline Library", 0.50f)
}

data class MusicFlowItem(
    val track: TrackItem,
    val source: MusicFlowSource
) {
    val primaryArtistKey: String
        get() = ExclusionFilter.primaryArtistToken(track.artist)
}

object MusicFlowPlanner {

    fun interleaveSources(sources: List<List<MusicFlowItem>>): List<MusicFlowItem> = buildList {
        val maxLen = sources.maxOfOrNull { it.size } ?: 0
        for (idx in 0 until maxLen) {
            sources.forEach { src -> src.getOrNull(idx)?.let(::add) }
        }
    }

    fun filterCandidates(
        candidates: List<MusicFlowItem>,
        seenTrackIds: Set<String> = emptySet(),
        seenTrackKeys: Set<String> = emptySet(),
        hiddenTrackIds: Set<String> = emptySet(),
        excludedArtists: Set<String> = emptySet(),
        skipCounts: Map<String, Int> = emptyMap(),
        recentIds: Set<String> = emptySet()
    ): List<MusicFlowItem> {
        val batchIds = HashSet<String>()
        val batchKeys = HashSet<String>()

        return candidates.filter { item ->
            val track = item.track
            val key = ExclusionFilter.normalizeTrackKey(track.title, track.artist)
            track.id.isNotBlank() &&
                track.id !in seenTrackIds &&
                key !in seenTrackKeys &&
                track.id !in recentIds &&
                !ExclusionFilter.isTrackExcluded(
                    track = track,
                    hiddenTrackIds = hiddenTrackIds,
                    excludedArtists = excludedArtists,
                    skipCounts = skipCounts
                ) &&
                batchIds.add(track.id) &&
                batchKeys.add(key)
        }
    }

    /**
     * Ranks candidate vertical feed items by source affinity + liked-artist bonus and
     * distributes items so the same primary artist does not appear within [artistSpacing]
     * consecutive swipe cards.
     */
    fun rankAndSpaceArtists(
        candidates: List<MusicFlowItem>,
        feedTailArtists: List<String> = emptyList(),
        likedArtistTokens: Set<String> = emptySet(),
        artistSpacing: Int = 2,
        positionDecay: Float = 0.015f,
        likedArtistBoost: Float = 0.85f
    ): List<MusicFlowItem> {
        if (candidates.size <= 1) return candidates

        val mutablePool = candidates
            .mapIndexed { idx, item ->
                var score = item.source.weight - idx * positionDecay
                if (item.primaryArtistKey.isNotBlank() && item.primaryArtistKey in likedArtistTokens) {
                    score += likedArtistBoost
                }
                item to score
            }
            .sortedByDescending { it.second }
            .map { it.first }
            .toMutableList()

        val recentArtists = ArrayDeque(feedTailArtists.takeLast(artistSpacing))
        val arranged = ArrayList<MusicFlowItem>(mutablePool.size)

        while (mutablePool.isNotEmpty()) {
            val pickIdx = mutablePool.indexOfFirst { item ->
                item.primaryArtistKey.isBlank() || item.primaryArtistKey !in recentArtists
            }.takeIf { it >= 0 } ?: 0

            val chosen = mutablePool.removeAt(pickIdx)
            arranged.add(chosen)
            recentArtists.addLast(chosen.primaryArtistKey)
            while (recentArtists.size > artistSpacing) {
                recentArtists.removeFirst()
            }
        }
        return arranged
    }
}

class MusicFlowRepository(
    private val context: Context,
    private val database: LocalDatabase = LocalDatabase.getInstance(context),
    private val userPrefs: UserPreferences = UserPreferences.getInstance(context),
    private val innerTubeClient: InnerTubeClient = InnerTubeClient(),
    private val tasteEngine: LocalTasteEngine = LocalTasteEngine(context)
) {

    suspend fun loadNextBatch(
        seedTrack: TrackItem?,
        alreadySeenIds: Set<String>,
        alreadySeenKeys: Set<String>,
        feedTailArtists: List<String>,
        isOnline: Boolean
    ): List<MusicFlowItem> = withContext(Dispatchers.IO) {
        val settings = userPrefs.settingsFlow.value
        val hiddenIds = database.queryHiddenTrackIdsSync()
        val excludedArtists = ExclusionFilter.deserializeStringSet(settings.excludedArtistsRaw)
        val skipCounts = ExclusionFilter.deserializeIntMap(settings.trackSkipCountsRaw)
        val favorites = database.getFavoritesSync()
        val likedArtistTokens = favorites
            .map { ExclusionFilter.primaryArtistToken(it.artist) }
            .filter { it.isNotBlank() }
            .toSet()

        if (!isOnline) {
            val offlinePool = database.getDownloadsSync()
                .shuffled()
                .map { MusicFlowItem(it, MusicFlowSource.OFFLINE) }
            val filtered = MusicFlowPlanner.filterCandidates(
                candidates = offlinePool,
                seenTrackIds = alreadySeenIds,
                seenTrackKeys = alreadySeenKeys,
                hiddenTrackIds = hiddenIds,
                excludedArtists = excludedArtists,
                skipCounts = skipCounts
            )
            return@withContext MusicFlowPlanner.rankAndSpaceArtists(
                candidates = filtered,
                feedTailArtists = feedTailArtists,
                likedArtistTokens = likedArtistTokens
            )
        }

        val trending = runCatching { innerTubeClient.getTrending(settings.contentCountry) }.getOrDefault(emptyList())
        val tasteProfile = runCatching { tasteEngine.computeHomePersonalization(trending) }.getOrNull()

        val radioSeeds = buildList {
            if (seedTrack != null && seedTrack.videoId.length == 11) add(seedTrack to MusicFlowSource.NOW_PLAYING)
            tasteProfile?.quickPicks?.take(2)?.forEach { add(it to MusicFlowSource.TASTE) }
            favorites.shuffled().take(2).forEach { add(it to MusicFlowSource.LIKED) }
            trending.shuffled().take(2).forEach { add(it to MusicFlowSource.CHARTS) }
        }.distinctBy { it.first.videoId }.take(3)

        val buckets = mutableListOf<List<MusicFlowItem>>()
        for ((seed, source) in radioSeeds) {
            val radioTracks = runCatching {
                innerTubeClient.getNext(videoId = seed.videoId)?.items.orEmpty()
            }.getOrDefault(emptyList())
            val policyTracks = ContentFilterPolicy.filterTracks(
                tracks = radioTracks,
                filterExplicit = settings.filterExplicit,
                hideVideoSongs = settings.hideVideoSongs,
                hideYoutubeShorts = settings.hideYoutubeShorts
            )
            if (policyTracks.isNotEmpty()) {
                buckets.add(policyTracks.map { MusicFlowItem(it, source) })
            }
        }

        if (tasteProfile != null && tasteProfile.dailyMixTracks.isNotEmpty()) {
            buckets.add(tasteProfile.dailyMixTracks.map { MusicFlowItem(it, MusicFlowSource.TASTE) })
        }
        if (trending.isNotEmpty()) {
            buckets.add(trending.map { MusicFlowItem(it, MusicFlowSource.CHARTS) })
        }

        val combined = MusicFlowPlanner.interleaveSources(buckets)
        val filtered = MusicFlowPlanner.filterCandidates(
            candidates = combined,
            seenTrackIds = alreadySeenIds,
            seenTrackKeys = alreadySeenKeys,
            hiddenTrackIds = hiddenIds,
            excludedArtists = excludedArtists,
            skipCounts = skipCounts
        )

        val ranked = MusicFlowPlanner.rankAndSpaceArtists(
            candidates = filtered,
            feedTailArtists = feedTailArtists,
            likedArtistTokens = likedArtistTokens
        ).take(20)

        if (ranked.isEmpty()) {
            AppLogger.w("MusicFlowRepository: radio pool exhausted, falling back to offline downloads")
            val offlineFallback = database.getDownloadsSync()
                .map { MusicFlowItem(it, MusicFlowSource.OFFLINE) }
            return@withContext MusicFlowPlanner.filterCandidates(
                candidates = offlineFallback,
                seenTrackIds = alreadySeenIds,
                seenTrackKeys = alreadySeenKeys,
                hiddenTrackIds = hiddenIds,
                excludedArtists = excludedArtists,
                skipCounts = skipCounts
            )
        }

        ranked
    }
}
