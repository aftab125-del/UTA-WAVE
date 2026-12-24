package com.uta.wave.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.uta.wave.MainActivity
import com.uta.wave.R
import com.uta.wave.auto.AutoArtwork
import com.uta.wave.auto.AutoArtwork.withAutomotiveArtworkUri
import com.uta.wave.auto.AutoBrowseTree
import com.uta.wave.auto.AutoBrowseTree.withContentStyleHints
import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.lyrics.LyricsClient
import com.uta.wave.data.lyrics.LyricsTranslator
import com.uta.wave.data.podcast.PodcastEpisodePolicy
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.widget.WaveWidgetManager
import com.uta.wave.widget.WidgetPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Production-grade MediaLibraryService for UTA-WAVE.
 *
 * Implements:
 * - Silent NotificationChannel (IMPORTANCE_LOW, VISIBILITY_PUBLIC) for noiseless track updates.
 * - Media3 WaveNotificationProvider with dynamic swipe-to-dismiss behavior (ongoing when playing, dismissible when paused).
 * - High-performance CoilBitmapLoader for lockscreen/notification album artwork with queue prefetching.
 * - Dynamic custom layout actions: Favorite (Heart), Repeat Mode cycle, and Shuffle toggle.
 * - Android 13+ Lockscreen & Notification wavy seekbar compatibility.
 * - Full MediaLibraryService & MediaBrowserService compatibility for SystemUI lockscreen controls & Android Auto.
 * - Warmup MediaController connection to ensure immediate OS framework MediaSessionManager registration.
 */
@OptIn(UnstableApi::class)
class WaveMediaService : MediaLibraryService() {

    companion object {
        const val CHANNEL_ID = "wave_music_playback_channel"
        const val NOTIFICATION_ID = 1001
        @Volatile
        var isRunning: Boolean = false
            private set

        fun canHandleMediaButton(context: Context): Boolean {
            return runCatching {
                val st = PlaybackManager.getInstance(context.applicationContext).state.value
                BackgroundPlaybackPolicy.canHandleExternalMediaButton(
                    hasCurrentTrack = st.currentTrack != null,
                    queueNotEmpty = st.queue.isNotEmpty()
                )
            }.getOrDefault(false)
        }
    }

    private var mediaSession: MediaLibrarySession? = null
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var playbackManager: PlaybackManager
    private lateinit var localDatabase: LocalDatabase
    private lateinit var bitmapLoader: CoilBitmapLoader
    private val sessionLyricInfo = SessionLyricInfoHolder()
    private val binder = WaveMediaBinder()
    private val browseSearchCache = ConcurrentHashMap<String, List<TrackItem>>()
    private val innerTubeClient by lazy { InnerTubeClient() }
    @Volatile
    private var cachedHomeTracks: List<TrackItem> = emptyList()
    @Volatile
    private var cachedHomeTimestampMs: Long = 0L

    inner class WaveMediaBinder : Binder() {
        val service: WaveMediaService get() = this@WaveMediaService
    }

    private fun isVerifiedAutomotiveController(controller: MediaSession.ControllerInfo): Boolean {
        val pkg = controller.packageName
        if (pkg !in PlaybackDevicePolicy.trustedAutomotivePackages) return false
        return try {
            packageManager.getPackageUid(pkg, 0) == controller.uid
        } catch (_: Exception) {
            false
        }
    }

    private val sessionCallback = object : MediaLibrarySession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val connectionResult = super.onConnect(session, controller)
            val availableSessionCommands = connectionResult.availableSessionCommands.buildUpon()
                .add(MediaSessionConstants.CommandToggleLike)
                .add(MediaSessionConstants.CommandToggleRepeatMode)
                .add(MediaSessionConstants.CommandToggleShuffle)
                .add(MediaSessionConstants.CommandCyclePodcastSpeed)
                .build()

            if (isVerifiedAutomotiveController(controller) &&
                UserPreferences.getInstance(this@WaveMediaService).settingsFlow.value.autoplayOnAutomotiveConnect
            ) {
                playbackManager.resumePlaybackFromExternalConnect()
            }

            return MediaSession.ConnectionResult.accept(
                availableSessionCommands,
                connectionResult.availablePlayerCommands
            )
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val autoplay = isVerifiedAutomotiveController(controller) &&
                UserPreferences.getInstance(this@WaveMediaService).settingsFlow.value.autoplayOnAutomotiveConnect
            if (!autoplay) {
                return SettableFuture.create()
            }
            val currentState = playbackManager.state.value
            val queue = currentState.queue
            if (queue.isEmpty()) {
                return Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(emptyList(), 0, C.TIME_UNSET)
                )
            }
            val items = queue.map { track ->
                val meta = MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artist)
                    .setAlbumTitle(track.album ?: "")
                    .setArtworkUri(Uri.parse(track.artworkUrl))
                    .setIsPlayable(true)
                    .build()
                MediaItem.Builder()
                    .setMediaId(track.id)
                    .setMediaMetadata(meta)
                    .build()
            }
            val startIndex = currentState.queueIndex.coerceIn(0, items.lastIndex)
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(items, startIndex, currentState.positionMs)
            )
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val isAutomotive = AutoArtwork.isAutomotivePackage(browser.packageName)
            val rootExtras = Bundle().apply {
                putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true)
                putBoolean("android.media.browse.SEARCH_SUPPORTED", true)
                if (isAutomotive) {
                    params?.extras?.let { extras ->
                        if (extras.containsKey(MediaConstants.EXTRAS_KEY_MEDIA_ART_SIZE_PIXELS)) {
                            putInt(
                                MediaConstants.EXTRAS_KEY_MEDIA_ART_SIZE_PIXELS,
                                extras.getInt(MediaConstants.EXTRAS_KEY_MEDIA_ART_SIZE_PIXELS)
                            )
                        }
                    }
                }
            }
            val rootItem = AutoBrowseTree.browsableFolderItem(
                id = AutoBrowseTree.ROOT,
                title = getString(R.string.app_name),
                mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED
            )
            val libraryParams = LibraryParams.Builder()
                .setOffline(params?.isOffline ?: false)
                .setRecent(params?.isRecent ?: false)
                .setSuggested(params?.isSuggested ?: false)
                .setExtras(rootExtras)
                .build()
                .withContentStyleHints(isAutomotive)
            return Futures.immediateFuture(LibraryResult.ofItem(rootItem, libraryParams))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val isAutomotive = AutoArtwork.isAutomotivePackage(browser.packageName)
            return launchFuture {
                if (parentId == AutoBrowseTree.ROOT && params?.isSuggested == true) {
                    val suggested = homeBrowseTracks().map { track ->
                        AutoBrowseTree.playableTrackItem(
                            mediaId = AutoBrowseTree.encodeTrackId(AutoBrowseTree.HOME, track.id),
                            track = track
                        )
                    }
                    val paged = withAutomotiveArtworkIfNeeded(
                        isAutomotive,
                        AutoBrowseTree.paginate(suggested, page, pageSize)
                    )
                    return@launchFuture LibraryResult.ofItemList(
                        paged,
                        params.withContentStyleHints(isAutomotive)
                    )
                }

                if (parentId == AutoBrowseTree.ROOT && params?.isRecent == true) {
                    val recent = applyUserFilters(localDatabase.getHistorySync()).take(40).map { track ->
                        AutoBrowseTree.playableTrackItem(
                            mediaId = AutoBrowseTree.encodeTrackId(AutoBrowseTree.HISTORY, track.id),
                            track = track
                        )
                    }
                    val paged = withAutomotiveArtworkIfNeeded(
                        isAutomotive,
                        AutoBrowseTree.paginate(recent, page, pageSize)
                    )
                    return@launchFuture LibraryResult.ofItemList(
                        paged,
                        params.withContentStyleHints(isAutomotive)
                    )
                }

                val children: List<MediaItem> = when {
                    parentId == AutoBrowseTree.ROOT -> listOf(
                        AutoBrowseTree.browsableFolderItem(
                            id = AutoBrowseTree.HOME,
                            title = "Home",
                            subtitle = "Trending & quick picks",
                            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
                            gridStyle = true
                        ),
                        AutoBrowseTree.browsableFolderItem(
                            id = AutoBrowseTree.LIBRARY,
                            title = "Library",
                            subtitle = "Liked songs, playlists & history",
                            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED
                        ),
                        AutoBrowseTree.browsableFolderItem(
                            id = AutoBrowseTree.PODCASTS,
                            title = "Podcasts",
                            subtitle = "Episodes & followed shows",
                            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS
                        ),
                        AutoBrowseTree.browsableFolderItem(
                            id = AutoBrowseTree.DOWNLOADS,
                            title = "Downloads",
                            subtitle = "${localDatabase.getDownloadsSync().size} tracks",
                            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS
                        )
                    )

                    parentId == AutoBrowseTree.HOME -> {
                        val homeTracks = homeBrowseTracks()
                        if (homeTracks.isEmpty()) {
                            emptyList()
                        } else {
                            listOf(AutoBrowseTree.shuffleActionItem(AutoBrowseTree.HOME, "Shuffle Home Mix")) +
                                homeTracks.map { track ->
                                    AutoBrowseTree.playableTrackItem(
                                        mediaId = AutoBrowseTree.encodeTrackId(AutoBrowseTree.HOME, track.id),
                                        track = track
                                    )
                                }
                        }
                    }

                    parentId == AutoBrowseTree.LIBRARY -> {
                        val favCount = localDatabase.getFavoritesSync().size
                        val plCount = localDatabase.getPlaylists().size
                        val dlCount = localDatabase.getDownloadsSync().size
                        val histCount = localDatabase.getHistorySync().size
                        listOf(
                            AutoBrowseTree.browsableFolderItem(
                                id = AutoBrowseTree.LIKED,
                                title = "Liked Songs",
                                subtitle = "$favCount songs",
                                mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST
                            ),
                            AutoBrowseTree.browsableFolderItem(
                                id = AutoBrowseTree.PLAYLISTS,
                                title = "Playlists",
                                subtitle = "$plCount playlists",
                                mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS
                            ),
                            AutoBrowseTree.browsableFolderItem(
                                id = AutoBrowseTree.HISTORY,
                                title = "Recently Played",
                                subtitle = "$histCount tracks",
                                mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST
                            ),
                            AutoBrowseTree.browsableFolderItem(
                                id = AutoBrowseTree.DOWNLOADS,
                                title = "Downloaded",
                                subtitle = "$dlCount songs",
                                mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST
                            )
                        )
                    }

                    parentId == AutoBrowseTree.LIKED -> {
                        val favs = applyUserFilters(localDatabase.getFavoritesSync())
                        if (favs.isEmpty()) emptyList()
                        else listOf(AutoBrowseTree.shuffleActionItem(AutoBrowseTree.LIKED, "Shuffle Liked")) +
                            favs.map { track ->
                                AutoBrowseTree.playableTrackItem(
                                    mediaId = AutoBrowseTree.encodeTrackId(AutoBrowseTree.LIKED, track.id),
                                    track = track
                                )
                            }
                    }

                    parentId == AutoBrowseTree.PLAYLISTS -> {
                        localDatabase.getPlaylists().map { pl ->
                            val firstCover = localDatabase.getPlaylistTracks(pl.id).firstOrNull()?.artworkUrl
                                ?.takeIf { it.isNotBlank() }?.let(Uri::parse)
                            AutoBrowseTree.browsableFolderItem(
                                id = AutoBrowseTree.encodePlaylistNodeId(pl.id),
                                title = pl.name,
                                subtitle = "${pl.trackCount} songs",
                                artworkUri = firstCover,
                                mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
                                gridStyle = true
                            )
                        }
                    }

                    parentId == AutoBrowseTree.HISTORY -> {
                        val hist = applyUserFilters(localDatabase.getHistorySync()).take(80)
                        if (hist.isEmpty()) emptyList()
                        else listOf(AutoBrowseTree.shuffleActionItem(AutoBrowseTree.HISTORY)) +
                            hist.map { track ->
                                AutoBrowseTree.playableTrackItem(
                                    mediaId = AutoBrowseTree.encodeTrackId(AutoBrowseTree.HISTORY, track.id),
                                    track = track
                                )
                            }
                    }

                    parentId == AutoBrowseTree.DOWNLOADS -> {
                        val dls = applyUserFilters(localDatabase.getDownloadsSync())
                        if (dls.isEmpty()) emptyList()
                        else listOf(AutoBrowseTree.shuffleActionItem(AutoBrowseTree.DOWNLOADS, "Shuffle Downloads")) +
                            dls.map { track ->
                                AutoBrowseTree.playableTrackItem(
                                    mediaId = AutoBrowseTree.encodeTrackId(AutoBrowseTree.DOWNLOADS, track.id),
                                    track = track
                                )
                            }
                    }

                    parentId == AutoBrowseTree.PODCASTS -> {
                        val inProgress = localDatabase.queryInProgressEpisodesSync(15).map { rec ->
                            val track = TrackItem(
                                id = rec.episodeId,
                                videoId = rec.videoId,
                                title = rec.title,
                                artist = rec.showName ?: "Podcast",
                                album = rec.showName,
                                artworkUrl = rec.artworkUrl.orEmpty(),
                                durationSeconds = (rec.durationMs / 1000L).toInt().coerceAtLeast(0),
                                isSynced = false
                            )
                            AutoBrowseTree.playableTrackItem(
                                mediaId = AutoBrowseTree.encodeTrackId(AutoBrowseTree.PODCASTS, track.id),
                                track = track,
                                groupTitle = "Continue Listening",
                                mediaType = MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE
                            )
                        }
                        val shows = localDatabase.queryFollowedPodcastsSync().map { show ->
                            AutoBrowseTree.browsableFolderItem(
                                id = AutoBrowseTree.encodePodcastShowNodeId(show.id),
                                title = show.title,
                                subtitle = show.author ?: show.subtitle,
                                artworkUri = show.artworkUrl?.takeIf { it.isNotBlank() }?.let(Uri::parse),
                                mediaType = MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE,
                                gridStyle = true
                            )
                        }
                        inProgress + shows
                    }

                    parentId.startsWith(AutoBrowseTree.PLAYLIST_PREFIX) -> {
                        val tracks = loadTracksForScope(parentId)
                        if (tracks.isEmpty()) emptyList()
                        else listOf(AutoBrowseTree.shuffleActionItem(parentId)) +
                            tracks.map { track ->
                                AutoBrowseTree.playableTrackItem(
                                    mediaId = AutoBrowseTree.encodeTrackId(parentId, track.id),
                                    track = track
                                )
                            }
                    }

                    parentId.startsWith(AutoBrowseTree.PODCAST_SHOW_PREFIX) -> {
                        val episodes = loadTracksForScope(parentId)
                        episodes.map { ep ->
                            AutoBrowseTree.playableTrackItem(
                                mediaId = AutoBrowseTree.encodeTrackId(parentId, ep.id),
                                track = ep,
                                mediaType = MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE
                            )
                        }
                    }

                    else -> emptyList()
                }

                val paged = withAutomotiveArtworkIfNeeded(
                    isAutomotive,
                    AutoBrowseTree.paginate(children, page, pageSize)
                )
                LibraryResult.ofItemList(paged, params.withContentStyleHints(isAutomotive))
            }
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val isAutomotive = AutoArtwork.isAutomotivePackage(browser.packageName)
            return launchFuture {
                val item: MediaItem? = when (val target = AutoBrowseTree.parsePlayTarget(mediaId, null)) {
                    is AutoBrowseTree.AutoPlayTarget.ScopedTrack -> {
                        loadTracksForScope(target.scope).firstOrNull {
                            it.id == target.trackId || it.videoId == target.trackId
                        }?.let { AutoBrowseTree.playableTrackItem(mediaId, it) }
                    }
                    is AutoBrowseTree.AutoPlayTarget.SearchTrack -> {
                        resolveSearchTracks(target.query).firstOrNull {
                            it.id == target.trackId || it.videoId == target.trackId
                        }?.let { AutoBrowseTree.playableTrackItem(mediaId, it) }
                    }
                    is AutoBrowseTree.AutoPlayTarget.RawTrack -> {
                        findTrackInLocalDb(target.trackId)?.let {
                            AutoBrowseTree.playableTrackItem(it.id, it)
                        }
                    }
                    else -> null
                }
                val finalItem = item?.let { if (isAutomotive) it.withAutomotiveArtworkUri(this@WaveMediaService) else it }
                if (finalItem != null) {
                    LibraryResult.ofItem(finalItem, null)
                } else {
                    LibraryResult.ofError(SessionError.ERROR_UNKNOWN)
                }
            }
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> {
            session.notifySearchResultChanged(browser, query, 1, params)
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val isAutomotive = AutoArtwork.isAutomotivePackage(browser.packageName)
            return launchFuture {
                val tracks = resolveSearchTracks(query)
                val items = tracks.map { track ->
                    AutoBrowseTree.playableTrackItem(
                        mediaId = AutoBrowseTree.encodeSearchTrackId(query, track.id),
                        track = track
                    )
                }
                val paged = withAutomotiveArtworkIfNeeded(
                    isAutomotive,
                    AutoBrowseTree.paginate(items, page, pageSize)
                )
                LibraryResult.ofItemList(paged, params.withContentStyleHints(isAutomotive))
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<List<MediaItem>> {
            return launchFuture {
                mediaItems.map { item ->
                    val target = AutoBrowseTree.parsePlayTarget(item.mediaId, item.requestMetadata.searchQuery)
                    when (target) {
                        is AutoBrowseTree.AutoPlayTarget.ScopedTrack -> {
                            loadTracksForScope(target.scope).firstOrNull {
                                it.id == target.trackId || it.videoId == target.trackId
                            }?.let { trackToSessionMediaItem(it, item.mediaId) } ?: item
                        }
                        is AutoBrowseTree.AutoPlayTarget.SearchTrack -> {
                            resolveSearchTracks(target.query).firstOrNull {
                                it.id == target.trackId || it.videoId == target.trackId
                            }?.let { trackToSessionMediaItem(it, item.mediaId) } ?: item
                        }
                        is AutoBrowseTree.AutoPlayTarget.RawTrack -> {
                            findTrackInLocalDb(target.trackId)?.let {
                                trackToSessionMediaItem(it, it.id)
                            } ?: item
                        }
                        else -> item
                    }
                }
            }
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            return launchFuture {
                val requested = mediaItems.firstOrNull()
                    ?: return@launchFuture MediaSession.MediaItemsWithStartPosition(emptyList(), 0, C.TIME_UNSET)

                val target = AutoBrowseTree.parsePlayTarget(
                    mediaId = requested.mediaId,
                    searchQuery = requested.requestMetadata.searchQuery
                ) ?: return@launchFuture MediaSession.MediaItemsWithStartPosition(emptyList(), 0, C.TIME_UNSET)

                when (target) {
                    is AutoBrowseTree.AutoPlayTarget.VoiceQuery -> {
                        val matches = resolveSearchTracks(target.query)
                        if (matches.isEmpty()) {
                            return@launchFuture MediaSession.MediaItemsWithStartPosition(emptyList(), 0, C.TIME_UNSET)
                        }
                        withContext(Dispatchers.Main) {
                            playbackManager.playTrack(matches.first(), matches)
                        }
                        MediaSession.MediaItemsWithStartPosition(
                            matches.map { trackToSessionMediaItem(it) },
                            0,
                            0L
                        )
                    }

                    is AutoBrowseTree.AutoPlayTarget.ShuffleScope -> {
                        val scopeTracks = loadTracksForScope(target.scope)
                        if (scopeTracks.isEmpty()) {
                            return@launchFuture MediaSession.MediaItemsWithStartPosition(emptyList(), 0, C.TIME_UNSET)
                        }
                        withContext(Dispatchers.Main) {
                            playbackManager.playShuffled(scopeTracks, playlistTitle = "Auto Shuffle")
                        }
                        MediaSession.MediaItemsWithStartPosition(
                            scopeTracks.map { trackToSessionMediaItem(it) },
                            0,
                            0L
                        )
                    }

                    is AutoBrowseTree.AutoPlayTarget.ScopedTrack -> {
                        val scopeTracks = loadTracksForScope(target.scope)
                        val idx = scopeTracks.indexOfFirst {
                            it.id == target.trackId || it.videoId == target.trackId
                        }.takeIf { it >= 0 } ?: 0
                        val selected = scopeTracks.getOrNull(idx)
                            ?: return@launchFuture MediaSession.MediaItemsWithStartPosition(emptyList(), 0, C.TIME_UNSET)
                        val resumePos = if (target.scope == AutoBrowseTree.PODCASTS || target.scope.startsWith(AutoBrowseTree.PODCAST_SHOW_PREFIX)) {
                            val epProgress = localDatabase.getEpisodeProgressSync(selected.id)
                            if (epProgress != null && !epProgress.finished && epProgress.positionMs > 5_000L) {
                                epProgress.positionMs
                            } else 0L
                        } else {
                            startPositionMs.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
                        }
                        withContext(Dispatchers.Main) {
                            playbackManager.playTrack(
                                track = selected,
                                queue = scopeTracks,
                                initialPositionMs = resumePos
                            )
                        }
                        MediaSession.MediaItemsWithStartPosition(
                            scopeTracks.map { trackToSessionMediaItem(it) },
                            idx,
                            resumePos
                        )
                    }

                    is AutoBrowseTree.AutoPlayTarget.SearchTrack -> {
                        val results = resolveSearchTracks(target.query)
                        val idx = results.indexOfFirst {
                            it.id == target.trackId || it.videoId == target.trackId
                        }.takeIf { it >= 0 } ?: 0
                        val selected = results.getOrNull(idx)
                            ?: return@launchFuture MediaSession.MediaItemsWithStartPosition(emptyList(), 0, C.TIME_UNSET)
                        withContext(Dispatchers.Main) {
                            playbackManager.playTrack(selected, results)
                        }
                        MediaSession.MediaItemsWithStartPosition(
                            results.map { trackToSessionMediaItem(it) },
                            idx,
                            0L
                        )
                    }

                    is AutoBrowseTree.AutoPlayTarget.RawTrack -> {
                        val found = findTrackInLocalDb(target.trackId)
                        if (found == null) {
                            return@launchFuture MediaSession.MediaItemsWithStartPosition(emptyList(), 0, C.TIME_UNSET)
                        }
                        withContext(Dispatchers.Main) {
                            playbackManager.playTrack(found, listOf(found))
                        }
                        MediaSession.MediaItemsWithStartPosition(
                            listOf(trackToSessionMediaItem(found)),
                            0,
                            0L
                        )
                    }
                }
            }
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                MediaSessionConstants.ACTION_TOGGLE_LIKE -> {
                    playbackManager.toggleFavoriteCurrent()
                    updateNotification()
                }
                MediaSessionConstants.ACTION_TOGGLE_REPEAT_MODE -> {
                    playbackManager.toggleRepeat()
                    updateNotification()
                }
                MediaSessionConstants.ACTION_TOGGLE_SHUFFLE -> {
                    playbackManager.toggleShuffle()
                    updateNotification()
                }
                MediaSessionConstants.ACTION_CYCLE_PODCAST_SPEED -> {
                    playbackManager.cyclePodcastPlaybackSpeed()
                    updateNotification()
                }
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    private fun <T> launchFuture(block: suspend () -> T): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        serviceScope.launch(Dispatchers.IO) {
            try {
                future.set(block())
            } catch (t: Throwable) {
                future.setException(t)
            }
        }
        return future
    }

    private fun applyUserFilters(tracks: List<TrackItem>): List<TrackItem> {
        val settings = UserPreferences.getInstance(this).settingsFlow.value
        return ContentFilterPolicy.filterTracks(
            tracks = tracks,
            filterExplicit = settings.filterExplicit,
            hideVideoSongs = settings.hideVideoSongs,
            hideYoutubeShorts = settings.hideYoutubeShorts
        )
    }

    private suspend fun homeBrowseTracks(): List<TrackItem> {
        val now = System.currentTimeMillis()
        if (cachedHomeTracks.isNotEmpty() && now - cachedHomeTimestampMs < 60_000L) {
            return applyUserFilters(cachedHomeTracks)
        }
        val combined = LinkedHashMap<String, TrackItem>()
        localDatabase.querySpeedDialTracksSync().forEach { combined[it.id] = it }
        runCatching { innerTubeClient.getTrending() }.getOrDefault(emptyList()).forEach {
            combined.putIfAbsent(it.id, it)
        }
        if (combined.size < 8) {
            localDatabase.getFavoritesSync().take(12).forEach { combined.putIfAbsent(it.id, it) }
        }
        val list = combined.values.take(40)
        if (list.isNotEmpty()) {
            cachedHomeTracks = list
            cachedHomeTimestampMs = now
        }
        return applyUserFilters(list)
    }

    private suspend fun loadTracksForScope(scope: String): List<TrackItem> {
        val raw = when {
            scope == AutoBrowseTree.HOME -> homeBrowseTracks()
            scope == AutoBrowseTree.LIKED -> localDatabase.getFavoritesSync()
            scope == AutoBrowseTree.HISTORY -> localDatabase.getHistorySync()
            scope == AutoBrowseTree.DOWNLOADS -> localDatabase.getDownloadsSync()
            scope == AutoBrowseTree.PODCASTS -> localDatabase.queryInProgressEpisodesSync(15).map { rec ->
                TrackItem(
                    id = rec.episodeId,
                    videoId = rec.videoId,
                    title = rec.title,
                    artist = rec.showName ?: "Podcast",
                    album = rec.showName,
                    artworkUrl = rec.artworkUrl.orEmpty(),
                    durationSeconds = (rec.durationMs / 1000L).toInt().coerceAtLeast(0),
                    isSynced = false
                )
            }
            scope.startsWith(AutoBrowseTree.PLAYLIST_PREFIX) -> {
                val plId = AutoBrowseTree.decodePlaylistId(scope) ?: return emptyList()
                localDatabase.getPlaylistTracks(plId)
            }
            scope.startsWith(AutoBrowseTree.PODCAST_SHOW_PREFIX) -> {
                val showId = AutoBrowseTree.decodePodcastShowId(scope) ?: return emptyList()
                runCatching { innerTubeClient.getPodcastShow(showId)?.episodes.orEmpty() }
                    .getOrDefault(emptyList())
            }
            else -> emptyList()
        }
        return applyUserFilters(raw)
    }

    private suspend fun resolveSearchTracks(query: String): List<TrackItem> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        browseSearchCache[clean]?.let { return applyUserFilters(it) }
        val localPool = (localDatabase.getFavoritesSync() +
            localDatabase.getDownloadsSync() +
            localDatabase.getHistorySync() +
            localDatabase.getAllTracks()).distinctBy { it.id }
        val online = runCatching { innerTubeClient.search(clean) }.getOrDefault(emptyList())
        val merged = applyUserFilters(
            AutoBrowseTree.mergeAndRankSearchTracks(
                query = clean,
                localTracks = localPool,
                onlineTracks = online,
                limit = 25
            )
        )
        if (merged.isNotEmpty()) {
            browseSearchCache[clean] = merged
        }
        return merged
    }

    private suspend fun findTrackInLocalDb(trackId: String): TrackItem? {
        val pools = localDatabase.getFavoritesSync() +
            localDatabase.getDownloadsSync() +
            localDatabase.getHistorySync() +
            localDatabase.getAllTracks()
        return pools.firstOrNull { it.id == trackId || it.videoId == trackId }
    }

    private fun trackToSessionMediaItem(track: TrackItem, overrideId: String = track.id): MediaItem {
        val artUri = track.artworkUrl.takeIf { it.isNotBlank() }?.let(Uri::parse)
        val meta = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist)
            .setAlbumTitle(track.album ?: "")
            .setArtworkUri(artUri)
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .build()
        return MediaItem.Builder()
            .setMediaId(overrideId)
            .setMediaMetadata(meta)
            .build()
    }

    private fun withAutomotiveArtworkIfNeeded(
        isAutomotive: Boolean,
        items: List<MediaItem>
    ): List<MediaItem> = if (!isAutomotive) items else items.map { it.withAutomotiveArtworkUri(this) }

    override fun onCreate() {
        super.onCreate()
        isRunning = true

        // Guard against ForegroundServiceStartNotAllowedException on Android 12+
        setListener(
            object : Listener {
                override fun onForegroundServiceStartNotAllowedException() {
                    AppLogger.e("ForegroundServiceStartNotAllowedException caught by WaveMediaService listener")
                }
            }
        )

        playbackManager = PlaybackManager.getInstance(this)
        localDatabase = LocalDatabase.getInstance(this)
        bitmapLoader = CoilBitmapLoader(this, serviceScope)

        createNotificationChannel()

        val sessionActivityPendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE
        )

        setMediaNotificationProvider(
            WaveNotificationProvider(
                context = this,
                notificationIdProvider = { NOTIFICATION_ID },
                channelId = CHANNEL_ID,
                channelNameResourceId = R.string.music_player,
                transitionStateProvider = {
                    val s = playbackManager.state.value
                    s.isResolving to s.isBuffering
                }
            ).apply {
                setSmallIcon(R.drawable.ic_wave_notification)
            }
        )

        val sessionPlayer = WaveSessionPlayer(playbackManager.player, playbackManager, sessionLyricInfo)
        mediaSession = MediaLibrarySession.Builder(this, sessionPlayer, sessionCallback)
            .setSessionActivity(sessionActivityPendingIntent)
            .setBitmapLoader(bitmapLoader)
            .build()

        // Publish session immediately to Android framework MediaSessionManager (1:1 with EchoMusic)
        val sessionToken = SessionToken(this, ComponentName(this, WaveMediaService::class.java))
        val controllerFuture = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture.addListener({
            try {
                controllerFuture.get()
                AppLogger.i("Internal MediaController connected successfully")
            } catch (e: Exception) {
                AppLogger.e("Failed to connect internal MediaController", e)
            }
        }, ContextCompat.getMainExecutor(this))

        playbackManager.onPlayerSwapped = { newPlayer ->
            try {
                mediaSession?.player = WaveSessionPlayer(newPlayer, playbackManager, sessionLyricInfo)
                updateNotification()
            } catch (e: Exception) {
                AppLogger.e("Failed to swap player in MediaSession", e)
            }
        }

        // Observe only meaningful notification/control fields (never 10Hz positionMs ticks)
        serviceScope.launch {
            combine(
                playbackManager.state,
                localDatabase.favoritesFlow
            ) { state, favs ->
                val track = state.currentTrack
                val isPodcast = track != null && PodcastEpisodePolicy.isPodcastEpisode(track, state.durationMs)
                val isLiked = track != null && favs.any { it.id == track.id || it.videoId == track.videoId }
                BackgroundPlaybackPolicy.NotificationStateKey(
                    trackId = track?.id,
                    isPlaying = state.isPlaying,
                    isResolving = state.isResolving,
                    isLiked = isLiked,
                    isShuffle = state.isShuffle,
                    repeatMode = state.repeatMode,
                    isPodcast = isPodcast,
                    speedLabel = if (isPodcast) PodcastEpisodePolicy.formatSpeedLabel(state.playbackSpeed) else ""
                )
            }
                .distinctUntilChanged()
                .collect {
                    updateNotification()
                }
        }

        // Prefetch upcoming song's artwork only when next track changes
        serviceScope.launch {
            playbackManager.state
                .map { state -> state.queue.getOrNull(state.queueIndex + 1)?.artworkUrl }
                .distinctUntilChanged()
                .collect { nextArtworkUrl ->
                    if (!nextArtworkUrl.isNullOrBlank()) {
                        bitmapLoader.prefetch(Uri.parse(nextArtworkUrl))
                    }
                }
        }

        registerScreenStateReceiver()

        // Keep home-screen widgets synced cleanly on metadata, queue, favorite, or playback changes
        serviceScope.launch(Dispatchers.IO) {
            val widgetManager = WaveWidgetManager.getInstance(this@WaveMediaService)
            playbackManager.state
                .map { st ->
                    Triple(
                        st.currentTrack?.id,
                        Triple(st.isPlaying, st.queueIndex, st.repeatMode),
                        Pair(st.isShuffle, st.queue.size)
                    )
                }
                .distinctUntilChanged()
                .collect {
                    if (widgetManager.hasAnyActiveWidgets()) {
                        widgetManager.refreshFromCurrentState()
                    }
                }
        }

        // Smooth lightweight widget progress & vinyl rotation tick only while screen is on + playing + widget exists
        serviceScope.launch(Dispatchers.IO) {
            val widgetManager = WaveWidgetManager.getInstance(this@WaveMediaService)
            val powerManager = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            while (isActive) {
                delay(1500L)
                val isScreenOn = powerManager?.isInteractive != false
                if (isScreenOn && playbackManager.state.value.isPlaying && widgetManager.hasAnyActiveWidgets()) {
                    widgetManager.refreshFromCurrentState()
                }
            }
        }

        // Reactively observe favorites to refresh widgets (notification updates handled via distinctUntilChanged combine)
        serviceScope.launch {
            localDatabase.favoritesFlow.collect {
                val wm = WaveWidgetManager.getInstance(this@WaveMediaService)
                if (wm.hasAnyActiveWidgets()) {
                    serviceScope.launch(Dispatchers.IO) { wm.refreshFromCurrentState() }
                }
            }
        }

        // ColorOS / OxygenOS (Oplus) lock-screen & AOD live lyrics bridge
        serviceScope.launch {
            val lyricsClient = LyricsClient()
            val userPrefs = UserPreferences.getInstance(this@WaveMediaService)
            combine(
                playbackManager.state.map { it.currentTrack }.distinctUntilChanged(),
                localDatabase.customEditsVersionFlow
            ) { track, _ -> track }
                .collectLatest { track ->
                    if (track == null) {
                        if (sessionLyricInfo.set("", null)) {
                            (mediaSession?.player as? WaveSessionPlayer)?.notifyLyricInfoChanged()
                        }
                        return@collectLatest
                    }
                    val generation = sessionLyricInfo.generationFor(track.id)
                    val json = withContext(Dispatchers.IO) {
                        val settings = userPrefs.currentSettings
                        val fetched = runCatching {
                            lyricsClient.getLyrics(
                                title = track.title,
                                artist = track.artist,
                                durationSeconds = track.durationSeconds,
                                videoId = track.videoId,
                                album = track.album,
                                context = this@WaveMediaService,
                                trackId = track.id
                            )
                        }.getOrNull() ?: return@withContext null

                        if (!fetched.isSynced || fetched.lines.isEmpty()) return@withContext null
                        val finalResult = if (settings.aiTranslationEnabled) {
                            val translatedLines = runCatching {
                                LyricsTranslator.translateLines(
                                    context = this@WaveMediaService,
                                    lines = fetched.lines,
                                    targetLanguage = settings.aiTargetLanguage,
                                    aiProvider = settings.aiProvider,
                                    geminiKey = settings.geminiApiKey,
                                    openRouterKey = settings.aiApiKey
                                )
                            }.getOrDefault(fetched.lines)
                            fetched.copy(lines = translatedLines)
                        } else {
                            fetched
                        }
                        val customEdit = localDatabase.getSongCustomEditSync(track.id, track.videoId)
                        OplusLyricBridge.buildPayloadJson(
                            packageName = packageName,
                            songId = track.id,
                            title = track.title,
                            artist = track.artist,
                            durationSeconds = track.durationSeconds,
                            lyricsResult = finalResult,
                            offsetMs = customEdit?.lyricsOffsetMs ?: 0L,
                            generation = generation
                        )
                    }
                    if (sessionLyricInfo.set(track.id, json)) {
                        (mediaSession?.player as? WaveSessionPlayer)?.notifyLyricInfoChanged()
                    }
                }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.music_player),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.music_player_channel_desc)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            notificationManager?.createNotificationChannel(channel)
        }
    }

    private fun updateNotification() {
        val session = mediaSession ?: return
        val playbackState = playbackManager.state.value
        val isLiked = playbackManager.isCurrentTrackFavorite()
        val isShuffle = playbackState.isShuffle
        val repeatMode = playbackState.repeatMode

        val likeButton = CommandButton.Builder()
            .setDisplayName(getString(if (isLiked) R.string.action_remove_like else R.string.action_like))
            .setIconResId(if (isLiked) R.drawable.ic_heart else R.drawable.ic_heart_outline)
            .setSessionCommand(MediaSessionConstants.CommandToggleLike)
            .setEnabled(playbackState.currentTrack != null)
            .build()

        val repeatButton = CommandButton.Builder()
            .setDisplayName(
                getString(
                    when (repeatMode) {
                        RepeatMode.OFF -> R.string.repeat_mode_off
                        RepeatMode.ONE -> R.string.repeat_mode_one
                        RepeatMode.ALL -> R.string.repeat_mode_all
                    }
                )
            )
            .setIconResId(
                when (repeatMode) {
                    RepeatMode.OFF -> R.drawable.repeat
                    RepeatMode.ONE -> R.drawable.repeat_one_on
                    RepeatMode.ALL -> R.drawable.repeat_on
                }
            )
            .setSessionCommand(MediaSessionConstants.CommandToggleRepeatMode)
            .build()

        val shuffleButton = CommandButton.Builder()
            .setDisplayName(getString(if (isShuffle) R.string.action_shuffle_off else R.string.action_shuffle_on))
            .setIconResId(if (isShuffle) R.drawable.shuffle_on else R.drawable.shuffle)
            .setSessionCommand(MediaSessionConstants.CommandToggleShuffle)
            .build()

        val buttons = mutableListOf(likeButton, repeatButton, shuffleButton)
        val currentTrack = playbackState.currentTrack
        if (currentTrack != null && PodcastEpisodePolicy.isPodcastEpisode(currentTrack, playbackState.durationMs)) {
            val speedLabel = PodcastEpisodePolicy.formatSpeedLabel(playbackState.playbackSpeed)
            buttons.add(
                CommandButton.Builder()
                    .setDisplayName("Speed $speedLabel")
                    .setIconResId(R.drawable.ic_podcast_speed)
                    .setSessionCommand(MediaSessionConstants.CommandCyclePodcastSpeed)
                    .build()
            )
        }
        session.setCustomLayout(buttons)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        return mediaSession
    }

    override fun onBind(intent: Intent?): IBinder? {
        return super.onBind(intent) ?: binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent != null && WidgetPolicy.isPlaybackWidgetAction(intent.action)) {
            serviceScope.launch {
                WaveWidgetManager.getInstance(this@WaveMediaService).handleWidgetIntent(intent)
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val userPrefs = UserPreferences.getInstance(this)
        val stopOnTaskClear = userPrefs.settingsFlow.value.stopMusicOnTaskClear
        if (stopOnTaskClear) {
            playbackManager.player.pause()
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> playbackManager.onScreenInteractiveStateChanged(screenOn = false)
                Intent.ACTION_SCREEN_ON -> {
                    playbackManager.onScreenInteractiveStateChanged(screenOn = true)
                    serviceScope.launch(Dispatchers.IO) {
                        val widgetManager = WaveWidgetManager.getInstance(this@WaveMediaService)
                        if (widgetManager.hasAnyActiveWidgets()) {
                            widgetManager.refreshFromCurrentState()
                        }
                    }
                }
            }
        }
    }

    @Volatile
    private var isScreenStateReceiverRegistered = false

    private fun registerScreenStateReceiver() {
        if (isScreenStateReceiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            registerReceiver(screenStateReceiver, filter)
            isScreenStateReceiverRegistered = true
        } catch (e: Exception) {
            AppLogger.w("Failed to register screen state receiver: ${e.message}")
        }
    }

    override fun startForegroundService(service: Intent?): ComponentName? {
        return try {
            super.startForegroundService(service)
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is android.app.ForegroundServiceStartNotAllowedException
            ) {
                AppLogger.w("Suppressed ForegroundServiceStartNotAllowedException in WaveMediaService")
                null
            } else {
                throw e
            }
        }
    }

    override fun onDestroy() {
        isRunning = false
        if (isScreenStateReceiverRegistered) {
            runCatching { unregisterReceiver(screenStateReceiver) }
            isScreenStateReceiverRegistered = false
        }
        serviceScope.cancel()
        if (::playbackManager.isInitialized) {
            playbackManager.wakeLockHelper.releaseAll()
        }
        mediaSession?.run {
            release()
            mediaSession = null
        }
        super.onDestroy()
    }
}
