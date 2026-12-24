package com.uta.wave.data.account

import android.content.Context
import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

object AccountSyncPolicy {
    private val CLOUD_ID_PREFIXES = listOf("PL", "VL", "RD", "MP")
    private val LOCAL_ONLY_PLAYLIST_PREFIXES = listOf("cloud_sub_", "cloud_jf_")
    private val LOCAL_ONLY_PLAYLIST_IDS = setOf("local_taste_daily_mix")

    fun isCloudPlaylistId(playlistId: String): Boolean {
        return CLOUD_ID_PREFIXES.any { playlistId.startsWith(it) }
    }

    fun isLocalOnlySyntheticPlaylist(playlistId: String): Boolean {
        if (playlistId in LOCAL_ONLY_PLAYLIST_IDS) return true
        return LOCAL_ONLY_PLAYLIST_PREFIXES.any { playlistId.startsWith(it) }
    }

    fun shouldUploadLocalPlaylist(playlistId: String, tracks: List<TrackItem>): Boolean {
        if (isCloudPlaylistId(playlistId) || isLocalOnlySyntheticPlaylist(playlistId)) return false
        return tracks.any { InnerTubeClient.isRemoteSyncableTrack(it) }
    }

    data class PlaylistSyncPlan(
        val shouldMutateLocal: Boolean,
        val mergedTracks: List<TrackItem>,
        val cloudIdsToDelete: List<String>,
        val localIdsToUpload: List<String>
    )

    fun planPlaylistMerge(
        remoteFetchResult: Result<Pair<String, List<TrackItem>>>,
        localTracks: List<TrackItem>,
        deletedVideoIds: Set<String>
    ): PlaylistSyncPlan {
        if (remoteFetchResult.isFailure) {
            return PlaylistSyncPlan(
                shouldMutateLocal = false,
                mergedTracks = localTracks,
                cloudIdsToDelete = emptyList(),
                localIdsToUpload = emptyList()
            )
        }

        val cloudTracks = remoteFetchResult.getOrNull()?.second.orEmpty()
        val filteredCloudTracks = cloudTracks.filter { ct ->
            ct.videoId !in deletedVideoIds && ct.id.removePrefix("youtube:") !in deletedVideoIds
        }
        val cloudTracksToDelete = cloudTracks.filter { ct ->
            ct.videoId in deletedVideoIds || ct.id.removePrefix("youtube:") in deletedVideoIds
        }.mapNotNull { it.videoId.takeIf { v -> v.isNotBlank() } }

        val validLocalTracks = localTracks.filter { lt ->
            lt.videoId !in deletedVideoIds && lt.id.removePrefix("youtube:") !in deletedVideoIds
        }

        return if (filteredCloudTracks.isNotEmpty()) {
            val locallyAdded = validLocalTracks.filter { lt ->
                filteredCloudTracks.none { ct -> ct.videoId == lt.videoId } &&
                    InnerTubeClient.isRemoteSyncableTrack(lt)
            }
            val mergedTracks = filteredCloudTracks.toMutableList().apply { addAll(locallyAdded) }
            val missingVideoIds = locallyAdded.mapNotNull { it.videoId.takeIf { v -> v.isNotBlank() } }
            PlaylistSyncPlan(
                shouldMutateLocal = true,
                mergedTracks = mergedTracks,
                cloudIdsToDelete = cloudTracksToDelete,
                localIdsToUpload = missingVideoIds
            )
        } else if (validLocalTracks.isNotEmpty()) {
            // Preserve valid local tracks without blindly uploading stale local diffs when cloud returned empty.
            PlaylistSyncPlan(
                shouldMutateLocal = true,
                mergedTracks = validLocalTracks,
                cloudIdsToDelete = cloudTracksToDelete,
                localIdsToUpload = emptyList()
            )
        } else {
            PlaylistSyncPlan(
                shouldMutateLocal = true,
                mergedTracks = emptyList(),
                cloudIdsToDelete = cloudTracksToDelete,
                localIdsToUpload = emptyList()
            )
        }
    }
}

sealed class AccountSyncState {
    data object Idle : AccountSyncState()
    data class Syncing(val message: String) : AccountSyncState()
    data class Success(val playlistsSynced: Int, val likedSynced: Int, val timestamp: Long) : AccountSyncState()
    data class Error(val error: String) : AccountSyncState()
}

/**
 * Enterprise Account Cloud Sync Engine for UTA-WAVE.
 * Synchronizes playlists and Liked Music ("LM") between YouTube Music / Google Account and LocalDatabase.
 * Automatically restores user data upon Gmail sign-in or APK re-installation.
 */
class AccountSyncManager private constructor(private val appContext: Context) {

    companion object {
        private const val PREFS_SYNC = "uta_wave_sync_prefs"
        private const val KEY_LAST_SYNC = "last_sync_timestamp"
        private const val KEY_FOLLOWED_ARTISTS = "followed_artist_ids"

        @Volatile
        private var INSTANCE: AccountSyncManager? = null

        fun getInstance(context: Context): AccountSyncManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AccountSyncManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val prefs = appContext.getSharedPreferences(PREFS_SYNC, Context.MODE_PRIVATE)
    private val syncMutex = Mutex()

    private val _syncState = MutableStateFlow<AccountSyncState>(AccountSyncState.Idle)
    val syncState: StateFlow<AccountSyncState> = _syncState.asStateFlow()

    val lastSyncTime: Long
        get() = prefs.getLong(KEY_LAST_SYNC, 0L)

    /**
     * Performs a full bi-directional sync:
     * 1. Fetches Liked Music ("LM") from YouTube Music -> inserts into LocalDatabase favorites.
     * 2. Fetches user playlists ("FEmusic_liked_playlists") -> inserts into LocalDatabase playlists with tracks.
     */
    suspend fun syncAll(): Result<Pair<Int, Int>> = withContext(Dispatchers.IO) {
        val accountManager = AccountManager.getInstance(appContext)
        val profile = accountManager.currentProfile

        if (!profile.isLoggedIn || profile.cookie.isNullOrBlank()) {
            AppLogger.w("AccountSyncManager: Skipped sync - user not signed in")
            _syncState.value = AccountSyncState.Error("Sign in with Google to sync library")
            return@withContext Result.failure(IllegalStateException("User not signed in"))
        }

        if (!syncMutex.tryLock()) {
            AppLogger.i("AccountSyncManager: syncAll already in progress, skipping duplicate invocation")
            return@withContext Result.failure(IllegalStateException("Sync already in progress"))
        }

        try {
            // Ensure InnerTubeClient has active auth headers
            InnerTubeClient.authCookie = profile.cookie
            InnerTubeClient.authSapisid = profile.sapisid

            _syncState.value = AccountSyncState.Syncing("Connecting to Google Account...")
            val localDatabase = LocalDatabase.getInstance(appContext)
            val innerTube = InnerTubeClient()

            var likedCount = 0
            var playlistsCount = 0

            // Purge any unwanted YouTube system playlists (Shorts, Episodes, Liked Songs)
            localDatabase.purgeSystemPlaylists()

            // 1. Fetch & bi-directionally merge Liked Music ("LM" / "FEmusic_liked_videos")
            _syncState.value = AccountSyncState.Syncing("Syncing Liked Music from Google Account...")
            try {
                val remoteLiked = innerTube.fetchLikedMusicTracks()
                val (addedLocally, localOnlyToPush) = localDatabase.mergeSyncedFavorites(remoteLiked)
                likedCount = remoteLiked.size
                if (localOnlyToPush.isNotEmpty()) {
                    AppLogger.i("AccountSyncManager: Pushing ${localOnlyToPush.size} local likes to YouTube Music...")
                    for (localFav in localOnlyToPush.take(50)) {
                        try {
                            innerTube.setTrackLikeStatus(localFav.videoId, true)
                        } catch (_: Exception) {}
                    }
                }
                AppLogger.i("AccountSyncManager: Liked Music synced (remote=${remoteLiked.size}, newLocal=$addedLocally)")
            } catch (e: Exception) {
                AppLogger.w("AccountSyncManager: Liked Music sync error: ${e.message}")
            }

            // 1b. Fetch remote playlists FIRST to know existing cloud playlists
            _syncState.value = AccountSyncState.Syncing("Fetching remote playlists from Google Account...")
            val remotePlaylists = try {
                innerTube.fetchUserPlaylists()
            } catch (e: Exception) {
                AppLogger.w("AccountSyncManager: Failed to fetch remote playlists: ${e.message}")
                emptyList()
            }

            // 2. Upload Phase: Scan for local & imported playlists that are not yet on YouTube Music
            _syncState.value = AccountSyncState.Syncing("Uploading imported & local playlists to account...")
            val localPlaylists = localDatabase.getPlaylists()
            for (localPlaylist in localPlaylists) {
                if (isIgnoredSystemPlaylist(localPlaylist.id, localPlaylist.name)) {
                    continue
                }
                if (AccountSyncPolicy.isLocalOnlySyntheticPlaylist(localPlaylist.id)) {
                    continue
                }
                if (!AccountSyncPolicy.isCloudPlaylistId(localPlaylist.id)) {
                    try {
                        val tracks = localDatabase.getPlaylistTracks(localPlaylist.id)
                        if (AccountSyncPolicy.shouldUploadLocalPlaylist(localPlaylist.id, tracks)) {
                            // Check if a playlist with this title already exists on YouTube Music
                            val existingRemote = remotePlaylists.find {
                                it.title.trim().equals(localPlaylist.name.trim(), ignoreCase = true)
                            }

                            if (existingRemote != null) {
                                AppLogger.i("AccountSyncManager: Local playlist '${localPlaylist.name}' matches existing remote ${existingRemote.id}, linking instead of creating")
                                localDatabase.updatePlaylistId(localPlaylist.id, existingRemote.id)
                            } else {
                                AppLogger.i("AccountSyncManager: Uploading new playlist '${localPlaylist.name}' to Google Account...")
                                val videoIds = tracks
                                    .filter { InnerTubeClient.isRemoteSyncableTrack(it) }
                                    .mapNotNull { it.videoId.takeIf { vid -> vid.isNotBlank() } }
                                val remoteId = innerTube.createRemotePlaylist(localPlaylist.name, "PRIVATE", videoIds)
                                if (!remoteId.isNullOrBlank()) {
                                    if (videoIds.size > 50) {
                                        val remaining = videoIds.drop(50)
                                        innerTube.addTracksToRemotePlaylist(remoteId, remaining)
                                    }
                                    localDatabase.updatePlaylistId(localPlaylist.id, remoteId)
                                    AppLogger.i("AccountSyncManager: Successfully uploaded '${localPlaylist.name}' -> $remoteId with ${videoIds.size} tracks")
                                }
                            }
                        }
                    } catch (e: Exception) {
                        AppLogger.w("AccountSyncManager: Failed to upload local playlist ${localPlaylist.name}: ${e.message}")
                    }
                }
            }

            // 3. Download Phase: Sync Google Account Playlists ("FEmusic_liked_playlists")
            _syncState.value = AccountSyncState.Syncing("Syncing Playlists from Google Account...")
            val deletedPlaylistIds = localDatabase.getDeletedPlaylistIds()
            for (remotePlaylist in remotePlaylists) {
                if (isIgnoredSystemPlaylist(remotePlaylist.id, remotePlaylist.title)) {
                    AppLogger.i("AccountSyncManager: Skipping YouTube system playlist: ${remotePlaylist.title}")
                    continue
                }
                if (remotePlaylist.id in deletedPlaylistIds ||
                    "VL${remotePlaylist.id}" in deletedPlaylistIds ||
                    remotePlaylist.id.removePrefix("VL") in deletedPlaylistIds
                ) {
                    AppLogger.i("AccountSyncManager: Skipping tombstoned deleted playlist: ${remotePlaylist.title} (${remotePlaylist.id})")
                    // Dispatch remote purge so YouTube Music removes it as well
                    scope.launch {
                        try {
                            innerTube.deleteRemotePlaylist(remotePlaylist.id)
                        } catch (e: Exception) {
                            AppLogger.w("Failed to purge remote deleted playlist ${remotePlaylist.id}: ${e.message}")
                        }
                    }
                    continue
                }
                try {
                    // Create/update playlist metadata in local database (automatically deduplicates and merges)
                    localDatabase.createPlaylist(
                        name = remotePlaylist.title,
                        description = remotePlaylist.description ?: "Synced from YouTube Music",
                        customId = remotePlaylist.id
                    )

                    // Fetch tracks for this playlist with strict scoped pagination (never falls back to search/recommendations)
                    val remoteResult = innerTube.getPlaylistResult(remotePlaylist.id)
                    if (remoteResult.isFailure) {
                        AppLogger.w("AccountSyncManager: Skipping track merge for '${remotePlaylist.title}' (${remotePlaylist.id}) because remote fetch failed: ${remoteResult.exceptionOrNull()?.message}")
                        continue
                    }

                    val localTracks = localDatabase.getPlaylistTracks(remotePlaylist.id)
                    val deletedVideoIds = localDatabase.getDeletedVideoIdsForPlaylist(remotePlaylist.id)
                    val plan = AccountSyncPolicy.planPlaylistMerge(remoteResult, localTracks, deletedVideoIds)

                    if (plan.cloudIdsToDelete.isNotEmpty()) {
                        AppLogger.i("AccountSyncManager: Purging ${plan.cloudIdsToDelete.size} locally deleted tracks from remote playlist ${remotePlaylist.id}")
                        for (delVideoId in plan.cloudIdsToDelete) {
                            try {
                                innerTube.removeTrackFromRemotePlaylist(remotePlaylist.id, delVideoId)
                            } catch (e: Exception) {
                                AppLogger.w("Failed to purge remote track $delVideoId: ${e.message}")
                            }
                        }
                    }

                    if (plan.shouldMutateLocal) {
                        localDatabase.replacePlaylistTracks(remotePlaylist.id, plan.mergedTracks)
                    }
                    if (plan.localIdsToUpload.isNotEmpty()) {
                        innerTube.addTracksToRemotePlaylist(remotePlaylist.id, plan.localIdsToUpload)
                    }
                    playlistsCount++
                } catch (e: Exception) {
                    AppLogger.w("AccountSyncManager: Failed to sync playlist ${remotePlaylist.title}: ${e.message}")
                }
            }

            // 4. Run automated deduplication cleanup pass
            localDatabase.cleanupDuplicatePlaylists()
            localDatabase.refreshAllFlows()

            // Automatically persist auto-backup snapshot
            localDatabase.saveAutoBackup()

            val now = System.currentTimeMillis()
            prefs.edit().putLong(KEY_LAST_SYNC, now).apply()

            _syncState.value = AccountSyncState.Success(
                playlistsSynced = playlistsCount,
                likedSynced = likedCount,
                timestamp = now
            )
            AppLogger.i("AccountSyncManager: Full sync completed. Playlists: $playlistsCount, Liked: $likedCount")
            Result.success(Pair(playlistsCount, likedCount))
        } catch (e: Exception) {
            AppLogger.e("AccountSyncManager: Full sync error", e)
            _syncState.value = AccountSyncState.Error(e.message ?: "Failed to sync with account")
            Result.failure(e)
        } finally {
            syncMutex.unlock()
        }
    }

    private fun isIgnoredSystemPlaylist(id: String, title: String): Boolean {
        val lowerId = id.uppercase()
        val lowerTitle = title.lowercase().trim()
        val ignoredIds = setOf("LM", "VLLM", "LL", "VLLL", "SE", "VLSE", "WL", "VLWL", "RDPN")
        if (ignoredIds.contains(lowerId)) return true

        val ignoredKeywords = listOf(
            "liked songs",
            "liked music",
            "liked videos",
            "your likes",
            "sounds from shorts",
            "sound from shorts",
            "sounds from short",
            "episode for later",
            "episodes for later",
            "episodes",
            "watch later"
        )
        return ignoredKeywords.any { lowerTitle.contains(it) }
    }

    /**
     * Trigger asynchronous sync in background (non-blocking).
     */
    fun triggerSync() {
        scope.launch {
            syncAll()
        }
    }

    /** Pushes a single favorite/like toggle asynchronously when authenticated. */
    fun pushFavoriteToggle(track: TrackItem, isLiked: Boolean) {
        if (!InnerTubeClient.isRemoteSyncableTrack(track)) return
        val accountManager = AccountManager.getInstance(appContext)
        val profile = accountManager.currentProfile
        if (!profile.isLoggedIn || profile.cookie.isNullOrBlank()) return
        scope.launch {
            try {
                InnerTubeClient.authCookie = profile.cookie
                InnerTubeClient.authSapisid = profile.sapisid
                InnerTubeClient().setTrackLikeStatus(track.videoId, isLiked)
            } catch (e: Exception) {
                AppLogger.d("AccountSyncManager.pushFavoriteToggle ignored: ${e.message}")
            }
        }
    }

    fun isArtistSubscribed(channelId: String): Boolean {
        if (channelId.isBlank()) return false
        val set = prefs.getStringSet(KEY_FOLLOWED_ARTISTS, emptySet()) ?: emptySet()
        return channelId in set
    }

    suspend fun toggleArtistSubscription(channelId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        if (channelId.isBlank()) return@withContext Result.failure(IllegalArgumentException("Missing channel ID"))
        val currentSet = (prefs.getStringSet(KEY_FOLLOWED_ARTISTS, emptySet()) ?: emptySet()).toMutableSet()
        val nextSubscribed = channelId !in currentSet
        if (nextSubscribed) currentSet.add(channelId) else currentSet.remove(channelId)
        prefs.edit().putStringSet(KEY_FOLLOWED_ARTISTS, currentSet).apply()

        val accountManager = AccountManager.getInstance(appContext)
        val profile = accountManager.currentProfile
        if (profile.isLoggedIn && !profile.cookie.isNullOrBlank()) {
            InnerTubeClient.authCookie = profile.cookie
            InnerTubeClient.authSapisid = profile.sapisid
            InnerTubeClient().setChannelSubscription(channelId, nextSubscribed)
        }
        Result.success(nextSubscribed)
    }

    /**
     * Creates a playlist. If the user is logged in with Gmail, creates it on their YouTube Music
     * Google account first and mirrors it locally so it permanently persists across reinstalls.
     */
    suspend fun createPlaylist(name: String, description: String? = null): String = withContext(Dispatchers.IO) {
        val cleanName = name.trim()
        val accountManager = AccountManager.getInstance(appContext)
        val profile = accountManager.currentProfile
        val localDatabase = LocalDatabase.getInstance(appContext)

        // Check if playlist already exists locally
        val existingLocal = localDatabase.getPlaylistByNameSync(cleanName)
        if (existingLocal != null) {
            AppLogger.i("AccountSyncManager.createPlaylist: Playlist '$cleanName' already exists locally (${existingLocal.id}), returning existing")
            return@withContext existingLocal.id
        }

        if (profile.isLoggedIn && !profile.cookie.isNullOrBlank()) {
            try {
                InnerTubeClient.authCookie = profile.cookie
                InnerTubeClient.authSapisid = profile.sapisid

                val innerTube = InnerTubeClient()
                // Check if already exists on YouTube Music
                val remotePlaylists = innerTube.fetchUserPlaylists()
                val existingRemote = remotePlaylists.find {
                    it.title.trim().equals(cleanName, ignoreCase = true)
                }

                val remoteId = existingRemote?.id ?: innerTube.createRemotePlaylist(cleanName)
                if (!remoteId.isNullOrBlank()) {
                    AppLogger.i("Created/linked cloud playlist linked to Google account: $remoteId")
                    val id = localDatabase.createPlaylist(
                        name = cleanName,
                        description = description,
                        customId = remoteId
                    )
                    localDatabase.saveAutoBackup()
                    return@withContext id
                }
            } catch (e: Exception) {
                AppLogger.w("Could not create remote playlist, creating locally: ${e.message}")
            }
        }

        // Local creation fallback
        val finalId = localDatabase.createPlaylist(cleanName, description)
        localDatabase.saveAutoBackup()
        finalId
    }

    /**
     * Deletes a playlist locally with tombstone recording and purges it remotely on YouTube Music if cloud-backed.
     */
    suspend fun deletePlaylist(playlistId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val localDatabase = com.uta.wave.data.local.LocalDatabase.getInstance(appContext)
            // 1. Delete locally & record tombstone + refresh backup
            localDatabase.deletePlaylist(playlistId)

            // 2. If authenticated and this is a cloud playlist, purge remotely
            val accountManager = AccountManager.getInstance(appContext)
            val isCloud = playlistId.startsWith("PL") || playlistId.startsWith("VL") || playlistId.startsWith("RD") || playlistId.startsWith("MP")
            if (accountManager.currentProfile.isLoggedIn && isCloud) {
                scope.launch {
                    try {
                        val innerTube = InnerTubeClient()
                        innerTube.deleteRemotePlaylist(playlistId)
                    } catch (e: Exception) {
                        AppLogger.w("AccountSyncManager.deletePlaylist remote purge error: ${e.message}")
                    }
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            AppLogger.e("AccountSyncManager.deletePlaylist failed", e)
            Result.failure(e)
        }
    }
}
