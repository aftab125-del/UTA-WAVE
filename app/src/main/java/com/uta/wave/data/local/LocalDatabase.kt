package com.uta.wave.data.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class PlaylistRecord(
    val id: String,
    val name: String,
    val description: String?,
    val trackCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)

class LocalDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION) {

    private val appContext: Context = context.applicationContext

    companion object {
        private const val DATABASE_NAME = "utaverse_wave.db"
        private const val DATABASE_VERSION = LocalDatabaseMigrations.CURRENT_VERSION

        @Volatile
        private var INSTANCE: LocalDatabase? = null

        fun getInstance(context: Context): LocalDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: LocalDatabase(context).also { INSTANCE = it }
            }
        }
    }

    private val _favoritesFlow = MutableStateFlow<List<TrackItem>>(emptyList())
    val favoritesFlow: Flow<List<TrackItem>> = _favoritesFlow.asStateFlow()

    private val _playlistsFlow = MutableStateFlow<List<PlaylistRecord>>(emptyList())
    val playlistsFlow: Flow<List<PlaylistRecord>> = _playlistsFlow.asStateFlow()

    private val _historyFlow = MutableStateFlow<List<TrackItem>>(emptyList())
    val historyFlow: Flow<List<TrackItem>> = _historyFlow.asStateFlow()

    private val _recognizedFlow = MutableStateFlow<List<TrackItem>>(emptyList())
    val recognizedFlow: Flow<List<TrackItem>> = _recognizedFlow.asStateFlow()

    private val _downloadsFlow = MutableStateFlow<List<TrackItem>>(emptyList())
    val downloadsFlow: Flow<List<TrackItem>> = _downloadsFlow.asStateFlow()

    private val _weeklySummaryFlow = MutableStateFlow<WeeklyListeningSummary?>(null)
    val weeklySummaryFlow: StateFlow<WeeklyListeningSummary?> = _weeklySummaryFlow.asStateFlow()

    private val _hiddenTrackIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    val hiddenTrackIdsFlow: StateFlow<Set<String>> = _hiddenTrackIdsFlow.asStateFlow()

    private val _speedDialFlow = MutableStateFlow<List<TrackItem>>(emptyList())
    val speedDialFlow: StateFlow<List<TrackItem>> = _speedDialFlow.asStateFlow()

    private val _customEditsVersionFlow = MutableStateFlow(0)
    val customEditsVersionFlow: StateFlow<Int> = _customEditsVersionFlow.asStateFlow()

    private val _inProgressEpisodesFlow = MutableStateFlow<List<com.uta.wave.data.podcast.EpisodeProgressRecord>>(emptyList())
    val inProgressEpisodesFlow: StateFlow<List<com.uta.wave.data.podcast.EpisodeProgressRecord>> = _inProgressEpisodesFlow.asStateFlow()

    private val _followedPodcastsFlow = MutableStateFlow<List<com.uta.wave.data.innertube.PodcastShowItem>>(emptyList())
    val followedPodcastsFlow: StateFlow<List<com.uta.wave.data.innertube.PodcastShowItem>> = _followedPodcastsFlow.asStateFlow()

    init {
        ensureBaselineSchemaIntegrity()
        refreshAllFlows()
        CoroutineScope(Dispatchers.IO).launch {
            if (restoreAutoBackupIfEmpty()) {
                refreshAllFlows()
            }
            purgeSystemPlaylists()
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        LocalDatabaseMigrations.createBaselineSchema(AndroidSqliteSchemaExecutor(db))
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        AppLogger.i("Upgrading LocalDatabase from v$oldVersion to v$newVersion")
        LocalDatabaseMigrations.runMigrations(
            exec = AndroidSqliteSchemaExecutor(db),
            oldVersion = oldVersion,
            newVersion = newVersion
        )
    }

    private fun ensureBaselineSchemaIntegrity() {
        try {
            LocalDatabaseMigrations.ensureBaselineIntegrity(AndroidSqliteSchemaExecutor(writableDatabase))
        } catch (e: Exception) {
            AppLogger.w("ensureBaselineSchemaIntegrity error: ${e.message}")
        }
    }

    fun refreshAllFlows() {
        try {
            _favoritesFlow.value = queryFavoritesSync()
            _playlistsFlow.value = queryPlaylistsSync()
            _historyFlow.value = queryHistorySync()
            _recognizedFlow.value = queryRecognizedSync()
            _downloadsFlow.value = queryDownloadsSync()
            _weeklySummaryFlow.value = queryWeeklyListeningSummarySync()
            _hiddenTrackIdsFlow.value = queryHiddenTrackIdsSync()
            _speedDialFlow.value = querySpeedDialTracksSync()
            _inProgressEpisodesFlow.value = queryInProgressEpisodesSync()
            _followedPodcastsFlow.value = queryFollowedPodcastsSync()
        } catch (e: Exception) {
            // ignore
        }
    }

    suspend fun insertDownload(
        track: TrackItem,
        filePath: String,
        fileSizeBytes: Long,
        quality: String = "LOSSLESS"
    ) = withContext(Dispatchers.IO) {
        insertTrack(track)
        val db = writableDatabase
        val values = ContentValues().apply {
            put("track_id", track.id)
            put("file_path", filePath)
            put("downloaded_at", System.currentTimeMillis())
            put("file_size_bytes", fileSizeBytes)
            put("quality", quality)
        }
        db.insertWithOnConflict("downloads", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        refreshAllFlows()
    }

    suspend fun deleteDownload(trackId: String) = withContext(Dispatchers.IO) {
        val cleanId = trackId.removePrefix("youtube:")
        val altId = if (trackId.startsWith("youtube:")) cleanId else "youtube:$trackId"
        val db = writableDatabase
        db.delete("downloads", "track_id = ? OR track_id = ? OR track_id = ?", arrayOf(trackId, cleanId, altId))
        refreshAllFlows()
    }

    fun isDownloadedSync(trackId: String): Boolean {
        val path = getDownloadPathSync(trackId)
        return !path.isNullOrBlank()
    }

    fun getDownloadPathSync(trackId: String): String? {
        val cleanId = trackId.removePrefix("youtube:")
        val altId = if (trackId.startsWith("youtube:")) cleanId else "youtube:$trackId"
        val db = readableDatabase
        try {
            db.rawQuery(
                "SELECT file_path FROM downloads WHERE track_id = ? OR track_id = ? OR track_id = ?",
                arrayOf(trackId, cleanId, altId)
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val path = cursor.getString(0)
                    if (!path.isNullOrBlank() && File(path).let { it.exists() && it.length() > 0L }) {
                        return path
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.e("getDownloadPathSync error: ${e.message}")
        }
        return null
    }

    private fun queryDownloadsSync(): List<TrackItem> {
        val tracks = mutableListOf<TrackItem>()
        val db = readableDatabase
        val sql = """
            SELECT 
                COALESCE(t.id, d.track_id),
                COALESCE(t.video_id, REPLACE(d.track_id, 'youtube:', '')),
                COALESCE(t.title, 'Downloaded Song'),
                COALESCE(t.artist, 'Unknown Artist'),
                t.album,
                t.artwork_url,
                COALESCE(t.duration_seconds, 0),
                COALESCE(t.is_synced_lyrics, 0),
                d.file_path,
                d.track_id
            FROM downloads d
            LEFT JOIN tracks t ON (
                t.id = d.track_id OR 
                t.video_id = d.track_id OR 
                d.track_id = 'youtube:' || t.id OR 
                d.track_id = 'youtube:' || t.video_id
            )
            ORDER BY d.downloaded_at DESC
        """.trimIndent()
        val missingFiles = mutableListOf<String>()
        try {
            db.rawQuery(sql, null).use { cursor ->
                while (cursor.moveToNext()) {
                    val filePath = cursor.getString(8)
                    val downloadTrackId = cursor.getString(9)
                    if (!filePath.isNullOrBlank() && File(filePath).let { it.exists() && it.length() > 0L }) {
                        tracks.add(
                            TrackItem(
                                id = cursor.getString(0) ?: downloadTrackId,
                                videoId = cursor.getString(1) ?: downloadTrackId.removePrefix("youtube:"),
                                title = cursor.getString(2) ?: "Downloaded Song",
                                artist = cursor.getString(3) ?: "Unknown Artist",
                                album = cursor.getString(4),
                                artworkUrl = cursor.getString(5) ?: "",
                                durationSeconds = cursor.getInt(6),
                                isSynced = cursor.getInt(7) == 1
                            )
                        )
                    } else if (!downloadTrackId.isNullOrBlank()) {
                        missingFiles.add(downloadTrackId)
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.e("queryDownloadsSync error: ${e.message}")
        }
        if (missingFiles.isNotEmpty()) {
            try {
                val writeDb = writableDatabase
                for (id in missingFiles) {
                    writeDb.delete("downloads", "track_id = ?", arrayOf(id))
                }
            } catch (e: Exception) { /* ignore */ }
        }
        return tracks
    }

    suspend fun getTop50(): List<TrackItem> = withContext(Dispatchers.IO) {
        val tracks = mutableListOf<TrackItem>()
        val db = readableDatabase
        val sql = """
            SELECT t.id, t.video_id, t.title, t.artist, t.album, t.artwork_url, t.duration_seconds, t.is_synced_lyrics
            FROM tracks t
            INNER JOIN history h ON t.id = h.track_id
            ORDER BY h.play_count DESC, h.last_played_at DESC
            LIMIT 50
        """.trimIndent()
        try {
            db.rawQuery(sql, null).use { cursor ->
                while (cursor.moveToNext()) {
                    tracks.add(
                        TrackItem(
                            id = cursor.getString(0),
                            videoId = cursor.getString(1),
                            title = cursor.getString(2),
                            artist = cursor.getString(3),
                            album = cursor.getString(4),
                            artworkUrl = cursor.getString(5),
                            durationSeconds = cursor.getInt(6),
                            isSynced = cursor.getInt(7) == 1
                        )
                    )
                }
            }
        } catch (e: Exception) {
            // ignore
        }
        tracks
    }

    suspend fun getBottom50(): List<TrackItem> = withContext(Dispatchers.IO) {
        val tracks = mutableListOf<TrackItem>()
        val db = readableDatabase
        val sql = """
            SELECT t.id, t.video_id, t.title, t.artist, t.album, t.artwork_url, t.duration_seconds, t.is_synced_lyrics
            FROM tracks t
            INNER JOIN history h ON t.id = h.track_id
            ORDER BY h.play_count ASC, h.last_played_at ASC
            LIMIT 50
        """.trimIndent()
        try {
            db.rawQuery(sql, null).use { cursor ->
                while (cursor.moveToNext()) {
                    tracks.add(
                        TrackItem(
                            id = cursor.getString(0),
                            videoId = cursor.getString(1),
                            title = cursor.getString(2),
                            artist = cursor.getString(3),
                            album = cursor.getString(4),
                            artworkUrl = cursor.getString(5),
                            durationSeconds = cursor.getInt(6),
                            isSynced = cursor.getInt(7) == 1
                        )
                    )
                }
            }
        } catch (e: Exception) {
            // ignore
        }
        tracks
    }

    suspend fun getAllTracks(): List<TrackItem> = withContext(Dispatchers.IO) {
        val tracks = mutableListOf<TrackItem>()
        val db = readableDatabase
        val sql = "SELECT id, video_id, title, artist, album, artwork_url, duration_seconds, is_synced_lyrics FROM tracks ORDER BY cached_at DESC LIMIT 100"
        try {
            db.rawQuery(sql, null).use { cursor ->
                while (cursor.moveToNext()) {
                    tracks.add(
                        TrackItem(
                            id = cursor.getString(0),
                            videoId = cursor.getString(1),
                            title = cursor.getString(2),
                            artist = cursor.getString(3),
                            album = cursor.getString(4),
                            artworkUrl = cursor.getString(5),
                            durationSeconds = cursor.getInt(6),
                            isSynced = cursor.getInt(7) == 1
                        )
                    )
                }
            }
        } catch (e: Exception) {
            // ignore
        }
        tracks
    }

    suspend fun insertRecognizedTrack(track: TrackItem) = withContext(Dispatchers.IO) {
        insertTrack(track)
        val db = writableDatabase
        val values = ContentValues().apply {
            put("track_id", track.id)
            put("recognized_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict("recognized", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        refreshAllFlows()
    }

    suspend fun clearRecognizedHistory() = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.delete("recognized", null, null)
        refreshAllFlows()
    }

    suspend fun deleteRecognizedTrack(trackId: String) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.delete("recognized", "track_id = ?", arrayOf(trackId))
        refreshAllFlows()
    }

    private fun queryRecognizedSync(): List<TrackItem> {
        val tracks = mutableListOf<TrackItem>()
        val db = readableDatabase
        val sql = """
            SELECT t.id, t.video_id, t.title, t.artist, t.album, t.artwork_url, t.duration_seconds, t.is_synced_lyrics
            FROM tracks t
            INNER JOIN recognized r ON t.id = r.track_id
            ORDER BY r.recognized_at DESC
            LIMIT 50
        """.trimIndent()
        try {
            db.rawQuery(sql, null).use { cursor ->
                while (cursor.moveToNext()) {
                    tracks.add(
                        TrackItem(
                            id = cursor.getString(0),
                            videoId = cursor.getString(1),
                            title = cursor.getString(2),
                            artist = cursor.getString(3),
                            album = cursor.getString(4),
                            artworkUrl = cursor.getString(5),
                            durationSeconds = cursor.getInt(6),
                            isSynced = cursor.getInt(7) == 1
                        )
                    )
                }
            }
        } catch (e: Exception) {
            // ignore
        }
        return tracks
    }

    suspend fun insertTrack(track: TrackItem) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("id", track.id)
            put("video_id", track.videoId)
            put("title", track.title)
            put("artist", track.artist)
            put("album", track.album)
            put("artwork_url", track.artworkUrl)
            put("duration_seconds", track.durationSeconds)
            put("is_synced_lyrics", if (track.isSynced) 1 else 0)
            put("cached_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict(
            "tracks",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    suspend fun updateTrackMetadata(
        trackId: String,
        title: String,
        artist: String,
        album: String?
    ) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("title", title.trim())
            put("artist", artist.trim())
            put("album", album?.trim()?.ifEmpty { null })
        }
        db.update("tracks", values, "id = ?", arrayOf(trackId))
        refreshAllFlows()
    }

    fun getSongCustomEditSync(trackId: String, videoId: String? = null): SongCustomEdit? {
        if (trackId.isBlank() && videoId.isNullOrBlank()) return null
        val db = readableDatabase
        return try {
            val cleanVid = videoId?.takeIf { it.isNotBlank() }
            val query = if (cleanVid != null) {
                db.rawQuery(
                    """
                    SELECT track_id, video_id, custom_lrc, lyrics_offset_ms,
                           custom_title, custom_artist, custom_album, custom_artwork_uri, updated_at
                    FROM song_custom_edits
                    WHERE track_id = ? OR video_id = ?
                    ORDER BY CASE WHEN track_id = ? THEN 0 ELSE 1 END, updated_at DESC
                    LIMIT 1
                    """.trimIndent(),
                    arrayOf(trackId, cleanVid, trackId)
                )
            } else {
                db.rawQuery(
                    """
                    SELECT track_id, video_id, custom_lrc, lyrics_offset_ms,
                           custom_title, custom_artist, custom_album, custom_artwork_uri, updated_at
                    FROM song_custom_edits
                    WHERE track_id = ?
                    LIMIT 1
                    """.trimIndent(),
                    arrayOf(trackId)
                )
            }
            query.use { cursor ->
                if (cursor.moveToFirst()) {
                    SongCustomEdit(
                        trackId = cursor.getString(0),
                        videoId = if (cursor.isNull(1)) null else cursor.getString(1),
                        customLrc = if (cursor.isNull(2)) null else cursor.getString(2),
                        lyricsOffsetMs = cursor.getLong(3),
                        customTitle = if (cursor.isNull(4)) null else cursor.getString(4),
                        customArtist = if (cursor.isNull(5)) null else cursor.getString(5),
                        customAlbum = if (cursor.isNull(6)) null else cursor.getString(6),
                        customArtworkUri = if (cursor.isNull(7)) null else cursor.getString(7),
                        updatedAt = cursor.getLong(8)
                    )
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getSongCustomEdit(trackId: String, videoId: String? = null): SongCustomEdit? =
        withContext(Dispatchers.IO) { getSongCustomEditSync(trackId, videoId) }

    suspend fun saveSongCustomEdit(edit: SongCustomEdit) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        val normalizedOffset = edit.lyricsOffsetMs.coerceIn(-10_000L, 10_000L)
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("track_id", edit.trackId)
            put("video_id", edit.videoId?.takeIf { it.isNotBlank() })
            put("custom_lrc", edit.customLrc?.takeIf { it.isNotBlank() })
            put("lyrics_offset_ms", normalizedOffset)
            put("custom_title", edit.customTitle?.trim()?.takeIf { it.isNotBlank() })
            put("custom_artist", edit.customArtist?.trim()?.takeIf { it.isNotBlank() })
            put("custom_album", edit.customAlbum?.trim()?.takeIf { it.isNotBlank() })
            put("custom_artwork_uri", edit.customArtworkUri?.trim()?.takeIf { it.isNotBlank() })
            put("updated_at", now)
        }
        db.insertWithOnConflict("song_custom_edits", null, values, SQLiteDatabase.CONFLICT_REPLACE)

        val trackValues = ContentValues().apply {
            edit.customTitle?.trim()?.takeIf { it.isNotBlank() }?.let { put("title", it) }
            edit.customArtist?.trim()?.takeIf { it.isNotBlank() }?.let { put("artist", it) }
            if (edit.customAlbum != null) {
                put("album", edit.customAlbum.trim().ifBlank { null })
            }
            edit.customArtworkUri?.trim()?.takeIf { it.isNotBlank() }?.let { put("artwork_url", it) }
        }
        if (trackValues.size() > 0) {
            db.update("tracks", trackValues, "id = ?", arrayOf(edit.trackId))
        }
        _customEditsVersionFlow.value += 1
        refreshAllFlows()
    }

    suspend fun updateLyricsOffset(trackId: String, videoId: String?, offsetMs: Long) =
        withContext(Dispatchers.IO) {
            val existing = getSongCustomEditSync(trackId, videoId)
            val updated = (existing ?: SongCustomEdit(trackId = trackId, videoId = videoId))
                .copy(
                    videoId = videoId?.takeIf { it.isNotBlank() } ?: existing?.videoId,
                    lyricsOffsetMs = offsetMs.coerceIn(-10_000L, 10_000L)
                )
            saveSongCustomEdit(updated)
        }

    suspend fun clearCustomLyrics(trackId: String, videoId: String?) =
        withContext(Dispatchers.IO) {
            val existing = getSongCustomEditSync(trackId, videoId) ?: return@withContext
            saveSongCustomEdit(existing.copy(customLrc = null))
        }

    fun applyCustomEditToTrack(track: TrackItem): TrackItem {
        val edit = getSongCustomEditSync(track.id, track.videoId) ?: return track
        return track.copy(
            title = edit.customTitle?.takeIf { it.isNotBlank() } ?: track.title,
            artist = edit.customArtist?.takeIf { it.isNotBlank() } ?: track.artist,
            album = edit.customAlbum?.takeIf { it.isNotBlank() } ?: track.album,
            artworkUrl = edit.customArtworkUri?.takeIf { it.isNotBlank() } ?: track.artworkUrl
        )
    }

    fun getBeatAnalysisSync(trackId: String): BeatAnalysisRecord? {
        val cleanId = trackId.trim()
        if (cleanId.isBlank()) return null
        return try {
            readableDatabase.rawQuery(
                """
                SELECT track_id, bpm, first_beat_offset_ms, confidence,
                       mix_in_point_ms, mix_out_point_ms, key_pitch_class, key_is_minor, analyzed_at
                FROM beat_analysis
                WHERE track_id = ?
                LIMIT 1
                """.trimIndent(),
                arrayOf(cleanId)
            ).use { c ->
                if (!c.moveToFirst()) return null
                BeatAnalysisRecord(
                    trackId = c.getString(0),
                    bpm = c.getFloat(1),
                    firstBeatOffsetMs = c.getLong(2),
                    confidence = c.getFloat(3),
                    mixInPointMs = if (c.isNull(4)) null else c.getLong(4),
                    mixOutPointMs = if (c.isNull(5)) null else c.getLong(5),
                    keyPitchClass = if (c.isNull(6)) null else c.getInt(6),
                    keyIsMinor = if (c.isNull(7)) null else c.getInt(7) != 0,
                    analyzedAt = c.getLong(8)
                )
            }
        } catch (e: Exception) {
            AppLogger.e("getBeatAnalysisSync error for $cleanId", e)
            null
        }
    }

    suspend fun saveBeatAnalysis(record: BeatAnalysisRecord) = withContext(Dispatchers.IO) {
        try {
            val values = ContentValues().apply {
                put("track_id", record.trackId)
                put("bpm", record.bpm)
                put("first_beat_offset_ms", record.firstBeatOffsetMs)
                put("confidence", record.confidence)
                if (record.mixInPointMs != null) put("mix_in_point_ms", record.mixInPointMs) else putNull("mix_in_point_ms")
                if (record.mixOutPointMs != null) put("mix_out_point_ms", record.mixOutPointMs) else putNull("mix_out_point_ms")
                if (record.keyPitchClass != null) put("key_pitch_class", record.keyPitchClass) else putNull("key_pitch_class")
                if (record.keyIsMinor != null) put("key_is_minor", if (record.keyIsMinor) 1 else 0) else putNull("key_is_minor")
                put("analyzed_at", record.analyzedAt)
            }
            writableDatabase.insertWithOnConflict("beat_analysis", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        } catch (e: Exception) {
            AppLogger.e("saveBeatAnalysis error for ${record.trackId}", e)
        }
    }

    fun queryHiddenTrackIdsSync(): Set<String> {
        val set = mutableSetOf<String>()
        val db = readableDatabase
        try {
            db.rawQuery("SELECT track_id FROM hidden_songs", null).use { cursor ->
                while (cursor.moveToNext()) {
                    set.add(cursor.getString(0))
                }
            }
        } catch (e: Exception) {
            // ignore
        }
        return set
    }

    suspend fun hideSongFromHome(trackId: String) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("track_id", trackId)
            put("hidden_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict("hidden_songs", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        _hiddenTrackIdsFlow.value = queryHiddenTrackIdsSync()
    }

    suspend fun unhideSongFromHome(trackId: String) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.delete("hidden_songs", "track_id = ?", arrayOf(trackId))
        _hiddenTrackIdsFlow.value = queryHiddenTrackIdsSync()
    }

    fun isSongHiddenSync(trackId: String): Boolean {
        val db = readableDatabase
        try {
            db.rawQuery("SELECT 1 FROM hidden_songs WHERE track_id = ?", arrayOf(trackId)).use { cursor ->
                return cursor.moveToFirst()
            }
        } catch (e: Exception) {
            return false
        }
    }

    fun querySpeedDialTracksSync(): List<TrackItem> {
        val tracks = mutableListOf<TrackItem>()
        val db = readableDatabase
        val sql = """
            SELECT t.id, t.video_id, t.title, t.artist, t.album, t.artwork_url, t.duration_seconds, t.is_synced_lyrics
            FROM tracks t
            INNER JOIN speed_dial s ON t.id = s.track_id
            ORDER BY s.pinned_at DESC
        """.trimIndent()
        try {
            db.rawQuery(sql, null).use { cursor ->
                while (cursor.moveToNext()) {
                    tracks.add(
                        TrackItem(
                            id = cursor.getString(0),
                            videoId = cursor.getString(1),
                            title = cursor.getString(2),
                            artist = cursor.getString(3),
                            album = cursor.getString(4),
                            artworkUrl = cursor.getString(5),
                            durationSeconds = cursor.getInt(6),
                            isSynced = cursor.getInt(7) == 1
                        )
                    )
                }
            }
        } catch (e: Exception) {
            // ignore
        }
        return tracks
    }

    suspend fun pinToSpeedDial(track: TrackItem) = withContext(Dispatchers.IO) {
        insertTrack(track)
        val db = writableDatabase
        val values = ContentValues().apply {
            put("track_id", track.id)
            put("pinned_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict("speed_dial", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        _speedDialFlow.value = querySpeedDialTracksSync()
    }

    suspend fun unpinFromSpeedDial(trackId: String) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.delete("speed_dial", "track_id = ?", arrayOf(trackId))
        _speedDialFlow.value = querySpeedDialTracksSync()
    }

    fun isPinnedToSpeedDialSync(trackId: String): Boolean {
        val db = readableDatabase
        try {
            db.rawQuery("SELECT 1 FROM speed_dial WHERE track_id = ?", arrayOf(trackId)).use { cursor ->
                return cursor.moveToFirst()
            }
        } catch (e: Exception) {
            return false
        }
    }

    suspend fun toggleFavorite(track: TrackItem): Boolean = withContext(Dispatchers.IO) {
        insertTrack(track)
        val db = writableDatabase
        val isFav = isFavoriteSync(track.id)
        if (isFav) {
            db.delete("favorites", "track_id = ?", arrayOf(track.id))
        } else {
            val values = ContentValues().apply {
                put("track_id", track.id)
                put("liked_at", System.currentTimeMillis())
            }
            db.insert("favorites", null, values)
        }
        _favoritesFlow.value = queryFavoritesSync()
        if (!isFav) {
            com.uta.wave.data.downloads.AudioDownloadManager.getInstance(appContext).onTrackFavorited(track)
        }
        com.uta.wave.data.account.AccountSyncManager.getInstance(appContext).pushFavoriteToggle(track, !isFav)
        !isFav
    }

    fun isFavoriteSync(trackId: String): Boolean {
        val db = readableDatabase
        db.rawQuery("SELECT 1 FROM favorites WHERE track_id = ?", arrayOf(trackId)).use { cursor ->
            return cursor.moveToFirst()
        }
    }

    suspend fun addFavorites(tracks: List<TrackItem>) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val now = System.currentTimeMillis()
            tracks.forEachIndexed { idx, track ->
                insertTrack(track)
                val values = ContentValues().apply {
                    put("track_id", track.id)
                    put("liked_at", now - (idx * 1000L))
                }
                db.insertWithOnConflict("favorites", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _favoritesFlow.value = queryFavoritesSync()
    }

    /**
     * Merges remote YouTube Music Liked tracks into local favorites without removing local-only likes,
     * returning `(newlyAddedCount, localFavoritesMissingFromCloud)`.
     */
    suspend fun mergeSyncedFavorites(cloudTracks: List<TrackItem>): Pair<Int, List<TrackItem>> = withContext(Dispatchers.IO) {
        val currentLocal = queryFavoritesSync()
        val existingByVideoId = currentLocal.map { it.videoId }.toSet()
        val existingById = currentLocal.map { it.id }.toSet()
        var newlyAdded = 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            val baseTime = System.currentTimeMillis()
            cloudTracks.forEachIndexed { idx, track ->
                insertTrack(track)
                if (track.id !in existingById && track.videoId !in existingByVideoId) {
                    val values = ContentValues().apply {
                        put("track_id", track.id)
                        put("liked_at", baseTime - idx * 1000L)
                    }
                    val rowId = db.insertWithOnConflict("favorites", null, values, SQLiteDatabase.CONFLICT_IGNORE)
                    if (rowId != -1L) newlyAdded++
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _favoritesFlow.value = queryFavoritesSync()
        val cloudVideoIds = cloudTracks.map { it.videoId }.toSet()
        val localOnlyToPush = currentLocal.filter { t ->
            com.uta.wave.data.innertube.InnerTubeClient.isRemoteSyncableTrack(t) &&
                t.videoId !in cloudVideoIds
        }
        newlyAdded to localOnlyToPush
    }

    suspend fun createPlaylist(name: String, description: String? = null, customId: String? = null): String = withContext(Dispatchers.IO) {
        val cleanName = name.trim()
        val db = writableDatabase

        // If explicitly creating/restoring with customId, clear any existing tombstone
        if (customId != null) {
            clearPlaylistTombstone(customId)
        }

        // If customId is null (local creation), check if playlist with same title already exists
        if (customId == null) {
            val existingId = db.rawQuery(
                "SELECT id FROM playlists WHERE LOWER(TRIM(name)) = LOWER(TRIM(?)) LIMIT 1",
                arrayOf(cleanName)
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
            if (existingId != null) {
                com.uta.wave.player.AppLogger.i("LocalDatabase: Playlist '$cleanName' already exists with ID $existingId, reusing existing")
                return@withContext existingId
            }
        } else {
            // customId is provided (e.g. from remote sync).
            // Check if a local playlist with the same name already exists with a different ID (e.g. local UUID).
            val existingLocalId = db.rawQuery(
                "SELECT id FROM playlists WHERE LOWER(TRIM(name)) = LOWER(TRIM(?)) AND id != ? LIMIT 1",
                arrayOf(cleanName, customId)
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
            if (existingLocalId != null) {
                com.uta.wave.player.AppLogger.i("LocalDatabase: Found existing local playlist '$cleanName' ($existingLocalId) for incoming ID $customId. Migrating...")
                updatePlaylistId(existingLocalId, customId)
                return@withContext customId
            }
        }

        val id = customId ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("id", id)
            put("name", cleanName)
            put("description", description?.trim())
            put("created_at", now)
            put("updated_at", now)
        }
        db.insertWithOnConflict("playlists", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        _playlistsFlow.value = queryPlaylistsSync()
        id
    }

    suspend fun addTrackToPlaylist(playlistId: String, track: TrackItem) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        // Clear any previous deletion tombstone so track can be properly re-synced if re-added
        db.delete(
            "playlist_deleted_tracks",
            "playlist_id = ? AND (track_id = ? OR video_id = ?)",
            arrayOf(playlistId, track.id, track.videoId)
        )
        insertTrack(track)
        val count = db.rawQuery("SELECT COUNT(*) FROM playlist_tracks WHERE playlist_id = ?", arrayOf(playlistId)).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }
        val values = ContentValues().apply {
            put("playlist_id", playlistId)
            put("track_id", track.id)
            put("position", count)
            put("added_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict("playlist_tracks", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        _playlistsFlow.value = queryPlaylistsSync()
    }

    fun getPlaylists(): List<PlaylistRecord> = queryPlaylistsSync()

    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        val cleanVideoId = trackId.removePrefix("youtube:")
        var resolvedVideoId = cleanVideoId
        db.rawQuery(
            "SELECT video_id FROM tracks WHERE id = ? OR video_id = ?",
            arrayOf(trackId, cleanVideoId)
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                val vid = cursor.getString(0)
                if (!vid.isNullOrBlank()) resolvedVideoId = vid
            }
        }

        // 1. Delete from playlist_tracks (matching trackId or youtube:videoId)
        db.delete(
            "playlist_tracks",
            "playlist_id = ? AND (track_id = ? OR track_id = ? OR track_id LIKE ?)",
            arrayOf(playlistId, trackId, "youtube:$resolvedVideoId", "%$resolvedVideoId%")
        )

        // 2. Persist tombstone into playlist_deleted_tracks so sync will never restore it
        val values = ContentValues().apply {
            put("playlist_id", playlistId)
            put("track_id", trackId)
            put("video_id", resolvedVideoId)
            put("deleted_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict("playlist_deleted_tracks", null, values, SQLiteDatabase.CONFLICT_REPLACE)

        _playlistsFlow.value = queryPlaylistsSync()

        // 3. If this is a cloud playlist, trigger remote deletion asynchronously
        val isCloud = playlistId.startsWith("PL") || playlistId.startsWith("VL")
        if (isCloud && resolvedVideoId.isNotBlank()) {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val innerTube = com.uta.wave.data.innertube.InnerTubeClient()
                    innerTube.removeTrackFromRemotePlaylist(playlistId, resolvedVideoId)
                } catch (e: Exception) {
                    AppLogger.w("removeTrackFromPlaylist remote sync error: ${e.message}")
                }
            }
        }
    }

    suspend fun deletePlaylist(playlistId: String) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val now = System.currentTimeMillis()
            val altId = if (playlistId.startsWith("VL")) playlistId.removePrefix("VL") else "VL$playlistId"

            // 1. Record persistent tombstones so sync & backups never resurrect it
            val values = ContentValues().apply {
                put("playlist_id", playlistId)
                put("deleted_at", now)
            }
            db.insertWithOnConflict("deleted_playlists", null, values, SQLiteDatabase.CONFLICT_REPLACE)

            val altValues = ContentValues().apply {
                put("playlist_id", altId)
                put("deleted_at", now)
            }
            db.insertWithOnConflict("deleted_playlists", null, altValues, SQLiteDatabase.CONFLICT_REPLACE)

            // 2. Delete playlist tracks & deleted track records
            db.delete("playlist_tracks", "playlist_id = ? OR playlist_id = ?", arrayOf(playlistId, altId))
            db.delete("playlist_deleted_tracks", "playlist_id = ? OR playlist_id = ?", arrayOf(playlistId, altId))

            // 3. Delete playlist entity
            db.delete("playlists", "id = ? OR id = ?", arrayOf(playlistId, altId))

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _playlistsFlow.value = queryPlaylistsSync()

        // 4. Immediately update auto-backup JSON so it never holds deleted playlists
        try {
            saveAutoBackup()
        } catch (e: Exception) {
            AppLogger.w("deletePlaylist saveAutoBackup error: ${e.message}")
        }
    }

    fun getDeletedPlaylistIds(): Set<String> {
        val set = mutableSetOf<String>()
        try {
            val db = readableDatabase
            db.rawQuery("SELECT playlist_id FROM deleted_playlists", null).use { cursor ->
                while (cursor.moveToNext()) {
                    set.add(cursor.getString(0))
                }
            }
        } catch (e: Exception) {
            AppLogger.w("getDeletedPlaylistIds error: ${e.message}")
        }
        return set
    }

    fun clearPlaylistTombstone(playlistId: String) {
        try {
            val db = writableDatabase
            val altId = if (playlistId.startsWith("VL")) playlistId.removePrefix("VL") else "VL$playlistId"
            db.delete("deleted_playlists", "playlist_id = ? OR playlist_id = ?", arrayOf(playlistId, altId))
        } catch (e: Exception) {
            AppLogger.w("clearPlaylistTombstone error: ${e.message}")
        }
    }

    suspend fun purgeSystemPlaylists() = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cursor = db.rawQuery(
                """
                SELECT id FROM playlists
                WHERE id IN ('LM', 'VLLM', 'LL', 'VLLL', 'SE', 'VLSE', 'WL', 'VLWL', 'RDPN')
                   OR LOWER(name) LIKE '%liked songs%'
                   OR LOWER(name) LIKE '%liked music%'
                   OR LOWER(name) LIKE '%liked videos%'
                   OR LOWER(name) LIKE '%sounds from short%'
                   OR LOWER(name) LIKE '%episode for later%'
                   OR LOWER(name) LIKE '%episodes for later%'
                   OR LOWER(name) = 'episodes'
                   OR LOWER(name) LIKE '%watch later%'
                """.trimIndent(),
                null
            )
            val idsToDelete = mutableListOf<String>()
            cursor.use {
                while (it.moveToNext()) {
                    idsToDelete.add(it.getString(0))
                }
            }
            for (pid in idsToDelete) {
                db.delete("playlist_tracks", "playlist_id = ?", arrayOf(pid))
                db.delete("playlists", "id = ?", arrayOf(pid))
            }
            db.setTransactionSuccessful()
            if (idsToDelete.isNotEmpty()) {
                com.uta.wave.player.AppLogger.i("Purged ${idsToDelete.size} unwanted system playlists from database")
            }
        } catch (e: Exception) {
            com.uta.wave.player.AppLogger.w("purgeSystemPlaylists error: ${e.message}")
        } finally {
            db.endTransaction()
        }
        cleanupDuplicatePlaylistsSync()
        _playlistsFlow.value = queryPlaylistsSync()
    }

    suspend fun updatePlaylistId(oldId: String, newId: String) = withContext(Dispatchers.IO) {
        if (oldId == newId) return@withContext
        val db = writableDatabase
        db.beginTransaction()
        try {
            val now = System.currentTimeMillis()
            var name = ""
            var desc: String? = null
            var createdAt = now
            db.rawQuery("SELECT name, description, created_at FROM playlists WHERE id = ?", arrayOf(oldId)).use { cursor ->
                if (cursor.moveToFirst()) {
                    name = cursor.getString(0)
                    desc = cursor.getString(1)
                    createdAt = cursor.getLong(2)
                }
            }

            if (name.isNotBlank()) {
                val values = ContentValues().apply {
                    put("id", newId)
                    put("name", name)
                    put("description", desc)
                    put("created_at", createdAt)
                    put("updated_at", now)
                }
                db.insertWithOnConflict("playlists", null, values, SQLiteDatabase.CONFLICT_REPLACE)

                // 1. Delete duplicate tracks in oldId that are already in newId to prevent PRIMARY KEY collision
                db.execSQL(
                    """
                    DELETE FROM playlist_tracks 
                    WHERE playlist_id = ? 
                      AND track_id IN (SELECT track_id FROM playlist_tracks WHERE playlist_id = ?)
                    """.trimIndent(),
                    arrayOf(oldId, newId)
                )

                // 2. Safely reassign remaining unique tracks from oldId to newId
                db.execSQL("UPDATE playlist_tracks SET playlist_id = ? WHERE playlist_id = ?", arrayOf(newId, oldId))

                // 3. Delete the old playlist row
                db.delete("playlists", "id = ?", arrayOf(oldId))
            }

            db.setTransactionSuccessful()
        } catch (e: Exception) {
            com.uta.wave.player.AppLogger.e("Failed to update playlist ID from $oldId to $newId", e)
        } finally {
            db.endTransaction()
        }
        _playlistsFlow.value = queryPlaylistsSync()
    }

    fun getPlaylistByNameSync(name: String): PlaylistRecord? {
        val trimmed = name.trim().lowercase()
        return queryPlaylistsSync().find { it.name.trim().lowercase() == trimmed }
    }

    private data class PlaylistCandidate(
        val id: String,
        val name: String,
        val createdAt: Long,
        val trackCount: Int,
        val isCloud: Boolean
    )

    /**
     * Automated Playlist Deduplication Routine (EchoMusic-style).
     * Normalizes playlist titles, groups them, picks the winner (Cloud ID > Track Count > Created At),
     * merges unique tracks into the winner, and purges duplicate rows from the database atomically.
     */
    fun cleanupDuplicatePlaylistsSync() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val playlists = mutableListOf<Triple<String, String, Long>>()
            val sql = "SELECT id, name, created_at FROM playlists"
            db.rawQuery(sql, null).use { cursor ->
                while (cursor.moveToNext()) {
                    playlists.add(Triple(cursor.getString(0), cursor.getString(1), cursor.getLong(2)))
                }
            }

            val groupedByName = playlists.groupBy { it.second.trim().lowercase() }

            for ((normName, group) in groupedByName) {
                if (normName.isBlank() || group.size <= 1) continue

                val candidates = group.map { triple ->
                    val id = triple.first
                    val name = triple.second
                    val createdAt = triple.third
                    val trackCount = db.rawQuery(
                        "SELECT COUNT(*) FROM playlist_tracks WHERE playlist_id = ?",
                        arrayOf(id)
                    ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

                    val isCloud = id.startsWith("PL") || id.startsWith("VL") || id.startsWith("MP") || id.startsWith("RD")
                    PlaylistCandidate(id, name, createdAt, trackCount, isCloud)
                }

                // Pick the best candidate:
                // 1) Cloud ID preferred over local UUID
                // 2) Largest track count
                // 3) Oldest created_at
                val winner = candidates.sortedWith(
                    compareByDescending<PlaylistCandidate> { it.isCloud }
                        .thenByDescending { it.trackCount }
                        .thenBy { it.createdAt }
                ).first()

                val duplicates = candidates.filter { it.id != winner.id }
                com.uta.wave.player.AppLogger.i("cleanupDuplicatePlaylists: Found ${duplicates.size} duplicate(s) for '$normName'. Winner: ${winner.id} (cloud=${winner.isCloud}, tracks=${winner.trackCount})")

                for (dup in duplicates) {
                    if (dup.trackCount == 0) {
                        // Empty shell duplicate, safely remove
                        db.delete("playlist_tracks", "playlist_id = ?", arrayOf(dup.id))
                        db.delete("playlists", "id = ?", arrayOf(dup.id))
                        com.uta.wave.player.AppLogger.i("cleanupDuplicatePlaylists: Removed empty duplicate '${dup.name}' (${dup.id})")
                        continue
                    }

                    // If dup is a local unsynced playlist and winner is cloud playlist:
                    // Only remove if all of dup's tracks already exist in winner.
                    // NEVER arbitrarily reassign tracks into winner to prevent cross-playlist contamination!
                    if (!dup.isCloud && winner.isCloud) {
                        val uncontainedCount = db.rawQuery(
                            """
                            SELECT COUNT(*) FROM playlist_tracks 
                            WHERE playlist_id = ? 
                              AND track_id NOT IN (SELECT track_id FROM playlist_tracks WHERE playlist_id = ?)
                            """.trimIndent(),
                            arrayOf(dup.id, winner.id)
                        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

                        if (uncontainedCount == 0) {
                            db.delete("playlist_tracks", "playlist_id = ?", arrayOf(dup.id))
                            db.delete("playlists", "id = ?", arrayOf(dup.id))
                            com.uta.wave.player.AppLogger.i("cleanupDuplicatePlaylists: Removed redundant duplicate '${dup.name}' (${dup.id})")
                        } else {
                            com.uta.wave.player.AppLogger.i("cleanupDuplicatePlaylists: Preserving duplicate '${dup.name}' (${dup.id}) because it has $uncontainedCount distinct tracks")
                        }
                    }
                }
            }

            db.setTransactionSuccessful()
        } catch (e: Exception) {
            com.uta.wave.player.AppLogger.e("cleanupDuplicatePlaylistsSync error", e)
        } finally {
            db.endTransaction()
        }
        _playlistsFlow.value = queryPlaylistsSync()
    }

    suspend fun cleanupDuplicatePlaylists() = withContext(Dispatchers.IO) {
        cleanupDuplicatePlaylistsSync()
    }

    fun getDeletedVideoIdsForPlaylist(playlistId: String): Set<String> {
        val set = mutableSetOf<String>()
        val db = readableDatabase
        db.rawQuery(
            "SELECT video_id, track_id FROM playlist_deleted_tracks WHERE playlist_id = ?",
            arrayOf(playlistId)
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val vid = cursor.getString(0)
                val tid = cursor.getString(1)
                if (!vid.isNullOrBlank()) set.add(vid)
                if (!tid.isNullOrBlank()) set.add(tid.removePrefix("youtube:"))
            }
        }
        return set
    }

    fun isSongInPlaylist(playlistId: String, trackId: String): Boolean {
        val db = readableDatabase
        db.rawQuery("SELECT 1 FROM playlist_tracks WHERE playlist_id = ? AND track_id = ?", arrayOf(playlistId, trackId)).use { cursor ->
            return cursor.moveToFirst()
        }
    }

    suspend fun reorderPlaylistTracks(playlistId: String, fromPos: Int, toPos: Int) = withContext(Dispatchers.IO) {
        if (fromPos == toPos) return@withContext
        val db = writableDatabase
        db.beginTransaction()
        try {
            val trackIds = mutableListOf<String>()
            db.rawQuery("SELECT track_id FROM playlist_tracks WHERE playlist_id = ? ORDER BY position ASC", arrayOf(playlistId)).use { cursor ->
                while (cursor.moveToNext()) {
                    trackIds.add(cursor.getString(0))
                }
            }
            if (fromPos in trackIds.indices && toPos in trackIds.indices) {
                val moved = trackIds.removeAt(fromPos)
                trackIds.add(toPos, moved)
                trackIds.forEachIndexed { index, trackId ->
                    val values = ContentValues().apply { put("position", index) }
                    db.update("playlist_tracks", values, "playlist_id = ? AND track_id = ?", arrayOf(playlistId, trackId))
                }
                val updateTime = ContentValues().apply { put("updated_at", System.currentTimeMillis()) }
                db.update("playlists", updateTime, "id = ?", arrayOf(playlistId))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _playlistsFlow.value = queryPlaylistsSync()
    }

    /**
     * Atomically replaces all tracks in a playlist with a fresh, ordered set of tracks.
     * Prevents stale, duplicate, or ghost tracks from persisting across cloud sync.
     */
    suspend fun replacePlaylistTracks(playlistId: String, tracks: List<TrackItem>) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("playlist_tracks", "playlist_id = ?", arrayOf(playlistId))
            var pos = 0
            for (track in tracks) {
                insertTrack(track)
                val values = ContentValues().apply {
                    put("playlist_id", playlistId)
                    put("track_id", track.id)
                    put("position", pos++)
                    put("added_at", System.currentTimeMillis())
                }
                db.insertWithOnConflict("playlist_tracks", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            val updateTime = ContentValues().apply { put("updated_at", System.currentTimeMillis()) }
            db.update("playlists", updateTime, "id = ?", arrayOf(playlistId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _playlistsFlow.value = queryPlaylistsSync()
    }

    suspend fun renamePlaylist(playlistId: String, newName: String, newDescription: String? = null) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("name", newName.trim())
            if (newDescription != null) {
                put("description", newDescription.trim())
            }
            put("updated_at", System.currentTimeMillis())
        }
        db.update("playlists", values, "id = ?", arrayOf(playlistId))
        _playlistsFlow.value = queryPlaylistsSync()
    }

    suspend fun addTracksToPlaylist(playlistId: String, tracks: List<TrackItem>) = withContext(Dispatchers.IO) {
        if (tracks.isEmpty()) return@withContext
        val db = writableDatabase
        db.beginTransaction()
        try {
            var count = db.rawQuery("SELECT COUNT(*) FROM playlist_tracks WHERE playlist_id = ?", arrayOf(playlistId)).use {
                if (it.moveToFirst()) it.getInt(0) else 0
            }
            for (track in tracks) {
                // Clear any previous deletion tombstone so re-added tracks sync properly
                db.delete(
                    "playlist_deleted_tracks",
                    "playlist_id = ? AND (track_id = ? OR video_id = ?)",
                    arrayOf(playlistId, track.id, track.videoId)
                )
                insertTrack(track)
                val values = ContentValues().apply {
                    put("playlist_id", playlistId)
                    put("track_id", track.id)
                    put("position", count++)
                    put("added_at", System.currentTimeMillis())
                }
                db.insertWithOnConflict("playlist_tracks", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            }
            val updateTime = ContentValues().apply { put("updated_at", System.currentTimeMillis()) }
            db.update("playlists", updateTime, "id = ?", arrayOf(playlistId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _playlistsFlow.value = queryPlaylistsSync()
    }

    suspend fun getPlaylistTracks(playlistId: String): List<TrackItem> = withContext(Dispatchers.IO) {
        val tracks = mutableListOf<TrackItem>()
        val db = readableDatabase
        val sql = """
            SELECT t.id, t.video_id, t.title, t.artist, t.album, t.artwork_url, t.duration_seconds, t.is_synced_lyrics
            FROM tracks t
            INNER JOIN playlist_tracks pt ON t.id = pt.track_id
            WHERE pt.playlist_id = ?
            ORDER BY pt.position ASC
        """.trimIndent()

        db.rawQuery(sql, arrayOf(playlistId)).use { cursor ->
            while (cursor.moveToNext()) {
                tracks.add(
                    TrackItem(
                        id = cursor.getString(0),
                        videoId = cursor.getString(1),
                        title = cursor.getString(2),
                        artist = cursor.getString(3),
                        album = cursor.getString(4),
                        artworkUrl = cursor.getString(5),
                        durationSeconds = cursor.getInt(6),
                        isSynced = cursor.getInt(7) == 1
                    )
                )
            }
        }
        tracks
    }

    suspend fun recordHistory(track: TrackItem) = withContext(Dispatchers.IO) {
        val prefs = com.uta.wave.data.preferences.UserPreferences.getInstance(appContext)
        if (prefs.currentSettings.pauseHistory) {
            return@withContext
        }

        insertTrack(track)
        val db = writableDatabase
        val existingCount = db.rawQuery("SELECT play_count FROM history WHERE track_id = ?", arrayOf(track.id)).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }
        val values = ContentValues().apply {
            put("track_id", track.id)
            put("last_played_at", System.currentTimeMillis())
            put("play_count", existingCount + 1)
        }
        db.insertWithOnConflict("history", null, values, SQLiteDatabase.CONFLICT_REPLACE)

        // Record in listening_logs for accurate weekly summary
        val logValues = ContentValues().apply {
            put("track_id", track.id)
            put("timestamp", System.currentTimeMillis())
            put("duration_seconds", if (track.durationSeconds > 0) track.durationSeconds else 180)
        }
        db.insert("listening_logs", null, logValues)

        _historyFlow.value = queryHistorySync()
        _weeklySummaryFlow.value = queryWeeklyListeningSummarySync()
    }

    suspend fun recordListeningTime(track: TrackItem, secondsListened: Int) = withContext(Dispatchers.IO) {
        if (secondsListened <= 0) return@withContext
        val prefs = com.uta.wave.data.preferences.UserPreferences.getInstance(appContext)
        if (prefs.currentSettings.pauseHistory) return@withContext
        insertTrack(track)
        val db = writableDatabase
        val logValues = ContentValues().apply {
            put("track_id", track.id)
            put("timestamp", System.currentTimeMillis())
            put("duration_seconds", secondsListened)
        }
        db.insert("listening_logs", null, logValues)
        _weeklySummaryFlow.value = queryWeeklyListeningSummarySync()
    }

    fun getDownloadsSync(): List<TrackItem> = queryDownloadsSync()

    fun queryInProgressEpisodesSync(limit: Int = 15): List<com.uta.wave.data.podcast.EpisodeProgressRecord> {
        val list = mutableListOf<com.uta.wave.data.podcast.EpisodeProgressRecord>()
        val db = readableDatabase
        try {
            db.rawQuery(
                """
                SELECT episode_id, video_id, title, show_name, show_browse_id, artwork_url,
                       position_ms, duration_ms, finished, dismissed, updated_at
                FROM podcast_progress
                WHERE finished = 0 AND dismissed = 0 AND position_ms > 0
                ORDER BY updated_at DESC
                LIMIT ?
                """.trimIndent(),
                arrayOf(limit.toString())
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    list.add(
                        com.uta.wave.data.podcast.EpisodeProgressRecord(
                            episodeId = cursor.getString(0),
                            videoId = cursor.getString(1),
                            title = cursor.getString(2),
                            showName = cursor.getString(3),
                            showBrowseId = cursor.getString(4),
                            artworkUrl = cursor.getString(5),
                            positionMs = cursor.getLong(6),
                            durationMs = cursor.getLong(7),
                            finished = cursor.getInt(8) == 1,
                            dismissed = cursor.getInt(9) == 1,
                            updatedAt = cursor.getLong(10)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun getEpisodeProgressSync(episodeId: String): com.uta.wave.data.podcast.EpisodeProgressRecord? {
        if (episodeId.isBlank()) return null
        val db = readableDatabase
        try {
            db.rawQuery(
                """
                SELECT episode_id, video_id, title, show_name, show_browse_id, artwork_url,
                       position_ms, duration_ms, finished, dismissed, updated_at
                FROM podcast_progress
                WHERE episode_id = ? OR video_id = ?
                LIMIT 1
                """.trimIndent(),
                arrayOf(episodeId, episodeId.removePrefix("youtube:"))
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    return com.uta.wave.data.podcast.EpisodeProgressRecord(
                        episodeId = cursor.getString(0),
                        videoId = cursor.getString(1),
                        title = cursor.getString(2),
                        showName = cursor.getString(3),
                        showBrowseId = cursor.getString(4),
                        artworkUrl = cursor.getString(5),
                        positionMs = cursor.getLong(6),
                        durationMs = cursor.getLong(7),
                        finished = cursor.getInt(8) == 1,
                        dismissed = cursor.getInt(9) == 1,
                        updatedAt = cursor.getLong(10)
                    )
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    fun getAllEpisodeProgressMapSync(): Map<String, com.uta.wave.data.podcast.EpisodeProgressRecord> {
        val map = HashMap<String, com.uta.wave.data.podcast.EpisodeProgressRecord>()
        val db = readableDatabase
        try {
            db.rawQuery(
                """
                SELECT episode_id, video_id, title, show_name, show_browse_id, artwork_url,
                       position_ms, duration_ms, finished, dismissed, updated_at
                FROM podcast_progress
                """.trimIndent(),
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val rec = com.uta.wave.data.podcast.EpisodeProgressRecord(
                        episodeId = cursor.getString(0),
                        videoId = cursor.getString(1),
                        title = cursor.getString(2),
                        showName = cursor.getString(3),
                        showBrowseId = cursor.getString(4),
                        artworkUrl = cursor.getString(5),
                        positionMs = cursor.getLong(6),
                        durationMs = cursor.getLong(7),
                        finished = cursor.getInt(8) == 1,
                        dismissed = cursor.getInt(9) == 1,
                        updatedAt = cursor.getLong(10)
                    )
                    map[rec.episodeId] = rec
                    map[rec.videoId] = rec
                }
            }
        } catch (_: Exception) {
        }
        return map
    }

    fun upsertEpisodeProgressSync(record: com.uta.wave.data.podcast.EpisodeProgressRecord) {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("episode_id", record.episodeId)
            put("video_id", record.videoId)
            put("title", record.title)
            put("show_name", record.showName)
            put("show_browse_id", record.showBrowseId)
            put("artwork_url", record.artworkUrl)
            put("position_ms", record.positionMs)
            put("duration_ms", record.durationMs)
            put("finished", if (record.finished) 1 else 0)
            put("dismissed", if (record.dismissed) 1 else 0)
            put("updated_at", record.updatedAt)
        }
        db.insertWithOnConflict("podcast_progress", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        _inProgressEpisodesFlow.value = queryInProgressEpisodesSync()
    }

    suspend fun markEpisodeFinished(episodeId: String) = withContext(Dispatchers.IO) {
        val existing = getEpisodeProgressSync(episodeId) ?: return@withContext
        upsertEpisodeProgressSync(
            existing.copy(
                positionMs = 0L,
                finished = true,
                dismissed = false,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun dismissEpisodeFromContinueListening(episodeId: String) = withContext(Dispatchers.IO) {
        val existing = getEpisodeProgressSync(episodeId) ?: return@withContext
        upsertEpisodeProgressSync(existing.copy(dismissed = true))
    }

    fun queryFollowedPodcastsSync(): List<com.uta.wave.data.innertube.PodcastShowItem> {
        val list = mutableListOf<com.uta.wave.data.innertube.PodcastShowItem>()
        val db = readableDatabase
        try {
            db.rawQuery(
                "SELECT show_id, title, author, artwork_url FROM followed_podcasts ORDER BY followed_at DESC",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    list.add(
                        com.uta.wave.data.innertube.PodcastShowItem(
                            id = cursor.getString(0),
                            title = cursor.getString(1),
                            author = cursor.getString(2),
                            artworkUrl = cursor.getString(3)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    suspend fun followPodcast(show: com.uta.wave.data.innertube.PodcastShowItem) = withContext(Dispatchers.IO) {
        val normalizedId = com.uta.wave.data.podcast.PodcastEpisodePolicy.normalizeShowBrowseId(show.id)
        val db = writableDatabase
        val values = ContentValues().apply {
            put("show_id", normalizedId)
            put("title", show.title)
            put("author", show.author)
            put("artwork_url", show.artworkUrl)
            put("followed_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict("followed_podcasts", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        _followedPodcastsFlow.value = queryFollowedPodcastsSync()
    }

    suspend fun unfollowPodcast(showId: String) = withContext(Dispatchers.IO) {
        val normalizedId = com.uta.wave.data.podcast.PodcastEpisodePolicy.normalizeShowBrowseId(showId)
        writableDatabase.delete(
            "followed_podcasts",
            "show_id = ? OR show_id = ?",
            arrayOf(showId, normalizedId)
        )
        _followedPodcastsFlow.value = queryFollowedPodcastsSync()
    }

    fun getFavoritesSync(): List<TrackItem> = queryFavoritesSync()

    fun getHistorySync(): List<TrackItem> = queryHistorySync()

    fun queryTasteStatsSync(
        skipCounts: Map<String, Int> = emptyMap(),
        favorites: List<TrackItem> = queryFavoritesSync()
    ): List<com.uta.wave.data.taste.TasteTrackStat> {
        val favIds = favorites.map { it.id }.toSet()
        val durationByTrack = HashMap<String, Long>()
        val db = readableDatabase
        try {
            db.rawQuery(
                "SELECT track_id, COALESCE(SUM(duration_seconds), 0) FROM listening_logs GROUP BY track_id",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    durationByTrack[cursor.getString(0)] = cursor.getLong(1).coerceAtLeast(0L)
                }
            }
        } catch (_: Exception) {
        }

        val stats = mutableListOf<com.uta.wave.data.taste.TasteTrackStat>()
        val seenIds = HashSet<String>()
        val sql = """
            SELECT t.id, t.video_id, t.title, t.artist, t.album, t.artwork_url, t.duration_seconds, t.is_synced_lyrics,
                   h.play_count, h.last_played_at
            FROM tracks t
            INNER JOIN history h ON t.id = h.track_id
            ORDER BY h.last_played_at DESC
            LIMIT 200
        """.trimIndent()
        try {
            db.rawQuery(sql, null).use { cursor ->
                while (cursor.moveToNext()) {
                    val track = TrackItem(
                        id = cursor.getString(0),
                        videoId = cursor.getString(1),
                        title = cursor.getString(2),
                        artist = cursor.getString(3),
                        album = cursor.getString(4),
                        artworkUrl = cursor.getString(5),
                        durationSeconds = cursor.getInt(6),
                        isSynced = cursor.getInt(7) == 1
                    )
                    seenIds.add(track.id)
                    val playCount = cursor.getInt(8).coerceAtLeast(0)
                    val lastPlayed = cursor.getLong(9).coerceAtLeast(0L)
                    val loggedSec = durationByTrack[track.id] ?: (playCount.toLong() * track.durationSeconds.coerceAtLeast(90))
                    stats.add(
                        com.uta.wave.data.taste.TasteTrackStat(
                            track = track,
                            playCount = playCount,
                            lastPlayedAtMs = lastPlayed,
                            totalPlaySeconds = loggedSec,
                            skipCount = skipCounts[track.id] ?: skipCounts[track.videoId] ?: 0,
                            isLiked = track.id in favIds
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }

        for (fav in favorites) {
            if (seenIds.add(fav.id)) {
                stats.add(
                    com.uta.wave.data.taste.TasteTrackStat(
                        track = fav,
                        playCount = 0,
                        lastPlayedAtMs = 0L,
                        totalPlaySeconds = durationByTrack[fav.id] ?: 0L,
                        skipCount = skipCounts[fav.id] ?: skipCounts[fav.videoId] ?: 0,
                        isLiked = true
                    )
                )
            }
        }
        return stats
    }

    suspend fun replaceLocalPlaylistTracks(
        playlistId: String,
        name: String,
        description: String,
        tracks: List<TrackItem>
    ) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            val pValues = ContentValues().apply {
                put("id", playlistId)
                put("name", name.trim())
                put("description", description.trim())
                put("created_at", now)
                put("updated_at", now)
            }
            db.insertWithOnConflict("playlists", null, pValues, SQLiteDatabase.CONFLICT_REPLACE)
            db.delete("playlist_tracks", "playlist_id = ?", arrayOf(playlistId))
            tracks.forEachIndexed { idx, track ->
                val tValues = ContentValues().apply {
                    put("id", track.id)
                    put("video_id", track.videoId)
                    put("title", track.title)
                    put("artist", track.artist)
                    put("album", track.album)
                    put("artwork_url", track.artworkUrl)
                    put("duration_seconds", track.durationSeconds)
                    put("is_synced_lyrics", if (track.isSynced) 1 else 0)
                    put("cached_at", now)
                }
                db.insertWithOnConflict("tracks", null, tValues, SQLiteDatabase.CONFLICT_REPLACE)

                val ptValues = ContentValues().apply {
                    put("playlist_id", playlistId)
                    put("track_id", track.id)
                    put("position", idx)
                    put("added_at", now)
                }
                db.insertWithOnConflict("playlist_tracks", null, ptValues, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _playlistsFlow.value = queryPlaylistsSync()
    }

    private fun queryFavoritesSync(): List<TrackItem> {
        val tracks = mutableListOf<TrackItem>()
        val db = readableDatabase
        val sql = """
            SELECT t.id, t.video_id, t.title, t.artist, t.album, t.artwork_url, t.duration_seconds, t.is_synced_lyrics
            FROM tracks t
            INNER JOIN favorites f ON t.id = f.track_id
            ORDER BY f.liked_at DESC
        """.trimIndent()
        db.rawQuery(sql, null).use { cursor ->
            while (cursor.moveToNext()) {
                tracks.add(
                    TrackItem(
                        id = cursor.getString(0),
                        videoId = cursor.getString(1),
                        title = cursor.getString(2),
                        artist = cursor.getString(3),
                        album = cursor.getString(4),
                        artworkUrl = cursor.getString(5),
                        durationSeconds = cursor.getInt(6),
                        isSynced = cursor.getInt(7) == 1
                    )
                )
            }
        }
        return tracks
    }

    private fun queryPlaylistsSync(): List<PlaylistRecord> {
        val list = mutableListOf<PlaylistRecord>()
        val db = readableDatabase
        val sql = """
            SELECT p.id, p.name, p.description, p.created_at, COUNT(pt.track_id)
            FROM playlists p
            LEFT JOIN playlist_tracks pt ON p.id = pt.playlist_id
            GROUP BY p.id
            ORDER BY p.updated_at DESC
        """.trimIndent()
        db.rawQuery(sql, null).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    PlaylistRecord(
                        id = cursor.getString(0),
                        name = cursor.getString(1),
                        description = cursor.getString(2),
                        createdAt = cursor.getLong(3),
                        trackCount = cursor.getInt(4)
                    )
                )
            }
        }
        return list.distinctBy { it.name.trim().lowercase() }
    }

    private fun queryHistorySync(): List<TrackItem> {
        val tracks = mutableListOf<TrackItem>()
        val db = readableDatabase
        val sql = """
            SELECT t.id, t.video_id, t.title, t.artist, t.album, t.artwork_url, t.duration_seconds, t.is_synced_lyrics
            FROM tracks t
            INNER JOIN history h ON t.id = h.track_id
            ORDER BY h.last_played_at DESC
            LIMIT 50
        """.trimIndent()
        db.rawQuery(sql, null).use { cursor ->
            while (cursor.moveToNext()) {
                tracks.add(
                    TrackItem(
                        id = cursor.getString(0),
                        videoId = cursor.getString(1),
                        title = cursor.getString(2),
                        artist = cursor.getString(3),
                        album = cursor.getString(4),
                        artworkUrl = cursor.getString(5),
                        durationSeconds = cursor.getInt(6),
                        isSynced = cursor.getInt(7) == 1
                    )
                )
            }
        }
        return tracks
    }

    suspend fun exportJson(): String = withContext(Dispatchers.IO) {
        val root = JSONObject()
        root.put("version", 1)
        root.put("exportedAt", System.currentTimeMillis())

        val favs = JSONArray()
        queryFavoritesSync().forEach { t ->
            favs.put(JSONObject().apply {
                put("id", t.id)
                put("videoId", t.videoId)
                put("title", t.title)
                put("artist", t.artist)
                put("artworkUrl", t.artworkUrl)
                put("durationSeconds", t.durationSeconds)
            })
        }
        root.put("favorites", favs)

        val playlistsArr = JSONArray()
        queryPlaylistsSync().forEach { p ->
            val pObj = JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("description", p.description)
                put("createdAt", p.createdAt)
            }
            val pTracks = JSONArray()
            getPlaylistTracks(p.id).forEach { t ->
                pTracks.put(JSONObject().apply {
                    put("id", t.id)
                    put("videoId", t.videoId)
                    put("title", t.title)
                    put("artist", t.artist)
                    put("artworkUrl", t.artworkUrl)
                    put("durationSeconds", t.durationSeconds)
                })
            }
            pObj.put("tracks", pTracks)
            playlistsArr.put(pObj)
        }
        root.put("playlists", playlistsArr)

        root.toString(2)
    }

    suspend fun clearListeningHistory() = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.delete("history", null, null)
        db.delete("listening_logs", null, null)
        _historyFlow.value = emptyList()
        _weeklySummaryFlow.value = queryWeeklyListeningSummarySync()
    }

    suspend fun restoreBackupJson(jsonString: String, overwrite: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        try {
            val root = JSONObject(jsonString)
            val db = writableDatabase
            if (overwrite) {
                db.delete("favorites", null, null)
                db.delete("playlist_tracks", null, null)
                db.delete("playlists", null, null)
            }

            val favs = root.optJSONArray("favorites")
            if (favs != null) {
                for (i in 0 until favs.length()) {
                    val tObj = favs.optJSONObject(i) ?: continue
                    val track = TrackItem(
                        id = tObj.optString("id"),
                        videoId = tObj.optString("videoId"),
                        title = tObj.optString("title"),
                        artist = tObj.optString("artist"),
                        artworkUrl = tObj.optString("artworkUrl"),
                        durationSeconds = tObj.optInt("durationSeconds", 180)
                    )
                    insertTrack(track)
                    val values = ContentValues().apply {
                        put("track_id", track.id)
                        put("liked_at", System.currentTimeMillis())
                    }
                    db.insertWithOnConflict("favorites", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }

            val deletedPlaylistIds = getDeletedPlaylistIds()
            val playlists = root.optJSONArray("playlists")
            if (playlists != null) {
                for (i in 0 until playlists.length()) {
                    val pObj = playlists.optJSONObject(i) ?: continue
                    val pId = pObj.optString("id", UUID.randomUUID().toString())
                    if (pId in deletedPlaylistIds || "VL$pId" in deletedPlaylistIds || pId.removePrefix("VL") in deletedPlaylistIds) {
                        com.uta.wave.player.AppLogger.i("restoreBackupJson: Skipping tombstoned deleted playlist $pId")
                        continue
                    }
                    val pName = pObj.optString("name", "Restored Playlist")
                    val pDesc = pObj.optString("description", "")
                    val pValues = ContentValues().apply {
                        put("id", pId)
                        put("name", pName)
                        put("description", pDesc)
                        put("created_at", pObj.optLong("createdAt", System.currentTimeMillis()))
                    }
                    db.insertWithOnConflict("playlists", null, pValues, SQLiteDatabase.CONFLICT_REPLACE)

                    val pTracks = pObj.optJSONArray("tracks")
                    if (pTracks != null) {
                        for (j in 0 until pTracks.length()) {
                            val trackObj = pTracks.optJSONObject(j) ?: continue
                            val track = TrackItem(
                                id = trackObj.optString("id"),
                                videoId = trackObj.optString("videoId"),
                                title = trackObj.optString("title"),
                                artist = trackObj.optString("artist"),
                                artworkUrl = trackObj.optString("artworkUrl"),
                                durationSeconds = trackObj.optInt("durationSeconds", 180)
                            )
                            insertTrack(track)
                            val ptValues = ContentValues().apply {
                                put("playlist_id", pId)
                                put("track_id", track.id)
                                put("added_at", System.currentTimeMillis())
                            }
                            db.insertWithOnConflict("playlist_tracks", null, ptValues, SQLiteDatabase.CONFLICT_IGNORE)
                        }
                    }
                }
            }

            refreshAllFlows()
            true
        } catch (e: Exception) {
            false
        }
    }

    suspend fun saveAutoBackup() = withContext(Dispatchers.IO) {
        try {
            val json = exportJson()
            val backupFile = File(appContext.filesDir, "uta_wave_library_backup.json")
            backupFile.writeText(json)
            appContext.getExternalFilesDir(null)?.let { extDir ->
                File(extDir, "uta_wave_library_backup.json").writeText(json)
            }
        } catch (e: Exception) {
            com.uta.wave.player.AppLogger.e("saveAutoBackup failed", e)
        }
    }

    suspend fun restoreAutoBackupIfEmpty(): Boolean = withContext(Dispatchers.IO) {
        try {
            val currentPlaylists = queryPlaylistsSync()
            val currentFavorites = queryFavoritesSync()
            if (currentPlaylists.isNotEmpty() || currentFavorites.isNotEmpty()) {
                return@withContext false
            }

            val extFile = appContext.getExternalFilesDir(null)?.let { File(it, "uta_wave_library_backup.json") }
            val internalFile = File(appContext.filesDir, "uta_wave_library_backup.json")
            val targetFile = when {
                extFile != null && extFile.exists() && extFile.length() > 0 -> extFile
                internalFile.exists() && internalFile.length() > 0 -> internalFile
                else -> null
            }

            if (targetFile != null) {
                val json = targetFile.readText()
                if (json.isNotBlank()) {
                    val restored = restoreBackupJson(json, overwrite = false)
                    if (restored) {
                        com.uta.wave.player.AppLogger.i("Auto-restored library backup from ${targetFile.absolutePath}")
                        return@withContext true
                    }
                }
            }
        } catch (e: Exception) {
            com.uta.wave.player.AppLogger.e("restoreAutoBackupIfEmpty failed", e)
        }
        false
    }

    fun queryListeningSummarySync(slot: ListeningTimeSlot = ListeningTimeSlot.LAST_7_DAYS): ListeningSummaryStats {
        val db = readableDatabase
        val now = System.currentTimeMillis()

        // 1. Calculate Today's Minutes
        val todayCal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val todayStartMs = todayCal.timeInMillis
        var todaySec = 0
        try {
            val cursor = db.rawQuery(
                "SELECT SUM(duration_seconds) FROM listening_logs WHERE timestamp >= ?",
                arrayOf(todayStartMs.toString())
            )
            cursor.use {
                if (it.moveToFirst() && !it.isNull(0)) {
                    todaySec = it.getInt(0)
                }
            }
        } catch (e: Exception) {}

        val historyTracks = queryHistorySync()
        var todayMinutes = todaySec / 60
        if (todayMinutes == 0 && historyTracks.isNotEmpty()) {
            todayMinutes = historyTracks.take(4).sumOf { if (it.durationSeconds > 0) it.durationSeconds else 180 } / 60
        }

        // 2. Slot Time Boundary
        val slotStartMs = when (slot) {
            ListeningTimeSlot.LAST_7_DAYS -> now - (7L * 24 * 3600 * 1000)
            ListeningTimeSlot.LAST_15_DAYS -> now - (15L * 24 * 3600 * 1000)
            ListeningTimeSlot.LAST_30_DAYS -> now - (30L * 24 * 3600 * 1000)
            ListeningTimeSlot.ALL_TIME -> 0L
        }

        var totalSec = 0
        try {
            val cursor = db.rawQuery(
                "SELECT SUM(duration_seconds) FROM listening_logs WHERE timestamp >= ?",
                arrayOf(slotStartMs.toString())
            )
            cursor.use {
                if (it.moveToFirst() && !it.isNull(0)) {
                    totalSec = it.getInt(0)
                }
            }
        } catch (e: Exception) {}

        var totalMinutes = totalSec / 60
        if (totalMinutes == 0 && historyTracks.isNotEmpty()) {
            totalMinutes = historyTracks.sumOf { if (it.durationSeconds > 0) it.durationSeconds else 180 } / 60
        }

        val totalHours = totalMinutes / 60
        val remainingMins = totalMinutes % 60
        val formattedTotalTime = if (totalHours > 0) "${totalHours}h ${remainingMins}m" else "${remainingMins}m"

        // 3. Daily Bars for Chart (7 bars)
        val dayLabels = listOf("M", "T", "W", "T", "F", "S", "S")
        val dayFullNames = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        val dailyMinutes = IntArray(7)
        val oneDayMs = 24L * 3600 * 1000

        when (slot) {
            ListeningTimeSlot.LAST_7_DAYS -> {
                for (i in 0..6) {
                    val dayStart = todayStartMs - ((6 - i) * oneDayMs)
                    val dayEnd = dayStart + oneDayMs
                    var sec = 0
                    try {
                        db.rawQuery(
                            "SELECT SUM(duration_seconds) FROM listening_logs WHERE timestamp >= ? AND timestamp < ?",
                            arrayOf(dayStart.toString(), dayEnd.toString())
                        ).use { c ->
                            if (c.moveToFirst() && !c.isNull(0)) sec = c.getInt(0)
                        }
                    } catch (e: Exception) {}
                    dailyMinutes[i] = sec / 60
                }
            }
            ListeningTimeSlot.LAST_15_DAYS -> {
                for (i in 0..6) {
                    val bucketStart = now - ((7 - i) * 2L * oneDayMs)
                    val bucketEnd = bucketStart + (2L * oneDayMs)
                    var sec = 0
                    try {
                        db.rawQuery(
                            "SELECT SUM(duration_seconds) FROM listening_logs WHERE timestamp >= ? AND timestamp < ?",
                            arrayOf(bucketStart.toString(), bucketEnd.toString())
                        ).use { c ->
                            if (c.moveToFirst() && !c.isNull(0)) sec = c.getInt(0)
                        }
                    } catch (e: Exception) {}
                    dailyMinutes[i] = sec / 60
                }
            }
            ListeningTimeSlot.LAST_30_DAYS -> {
                for (i in 0..6) {
                    val bucketStart = now - ((7 - i) * 4L * oneDayMs)
                    val bucketEnd = bucketStart + (4L * oneDayMs)
                    var sec = 0
                    try {
                        db.rawQuery(
                            "SELECT SUM(duration_seconds) FROM listening_logs WHERE timestamp >= ? AND timestamp < ?",
                            arrayOf(bucketStart.toString(), bucketEnd.toString())
                        ).use { c ->
                            if (c.moveToFirst() && !c.isNull(0)) sec = c.getInt(0)
                        }
                    } catch (e: Exception) {}
                    dailyMinutes[i] = sec / 60
                }
            }
            ListeningTimeSlot.ALL_TIME -> {
                val stepMs = (now - slotStartMs.coerceAtLeast(now - 60L * oneDayMs)) / 7
                for (i in 0..6) {
                    val bucketStart = (now - 60L * oneDayMs) + (i * stepMs)
                    val bucketEnd = bucketStart + stepMs
                    var sec = 0
                    try {
                        db.rawQuery(
                            "SELECT SUM(duration_seconds) FROM listening_logs WHERE timestamp >= ? AND timestamp < ?",
                            arrayOf(bucketStart.toString(), bucketEnd.toString())
                        ).use { c ->
                            if (c.moveToFirst() && !c.isNull(0)) sec = c.getInt(0)
                        }
                    } catch (e: Exception) {}
                    dailyMinutes[i] = sec / 60
                }
            }
        }

        var peakIndex = 4
        var maxM = dailyMinutes[0]
        for (i in 0..6) {
            if (dailyMinutes[i] >= maxM) {
                maxM = dailyMinutes[i]
                peakIndex = i
            }
        }

        val currentDayOfWeek = (todayCal.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7 // Mon=0 .. Sun=6

        val dayStats = (0..6).map { idx ->
            DayListeningStat(
                dayLabel = dayLabels[idx],
                dayFullName = dayFullNames[idx],
                dayIndex = idx,
                minutesListened = dailyMinutes[idx],
                isPeakDay = (idx == peakIndex),
                isToday = (idx == 6 || idx == currentDayOfWeek)
            )
        }

        // 4. Most Played Songs & Leaderboard (Top 5)
        val topSongs = mutableListOf<Pair<TrackItem, Int>>()
        try {
            val sql = """
                SELECT t.id, t.video_id, t.title, t.artist, t.album, t.artwork_url, t.duration_seconds, t.is_synced_lyrics, COUNT(*) as play_count
                FROM listening_logs l
                INNER JOIN tracks t ON l.track_id = t.id
                WHERE l.timestamp >= ?
                GROUP BY l.track_id
                ORDER BY play_count DESC
                LIMIT 5
            """.trimIndent()
            db.rawQuery(sql, arrayOf(slotStartMs.toString())).use { cursor ->
                while (cursor.moveToNext()) {
                    val track = TrackItem(
                        id = cursor.getString(0),
                        videoId = cursor.getString(1),
                        title = cursor.getString(2),
                        artist = cursor.getString(3),
                        album = cursor.getString(4),
                        artworkUrl = cursor.getString(5),
                        durationSeconds = cursor.getInt(6),
                        isSynced = cursor.getInt(7) == 1
                    )
                    val count = cursor.getInt(8)
                    topSongs.add(Pair(track, count))
                }
            }
        } catch (e: Exception) {}

        if (topSongs.isEmpty() && historyTracks.isNotEmpty()) {
            historyTracks.take(5).forEachIndexed { idx, trk ->
                topSongs.add(Pair(trk, (historyTracks.size - idx).coerceAtLeast(1)))
            }
        }

        val mostPlayedSong = topSongs.firstOrNull()?.first
        val mostPlayedSongPlays = topSongs.firstOrNull()?.second ?: 0

        // 5. Most Played Artists & Leaderboard (Top 5)
        val topArtists = mutableListOf<Pair<String, Int>>()
        try {
            val sql = """
                SELECT t.artist, COUNT(*) as artist_plays
                FROM listening_logs l
                INNER JOIN tracks t ON l.track_id = t.id
                WHERE l.timestamp >= ? AND t.artist != ''
                GROUP BY t.artist
                ORDER BY artist_plays DESC
                LIMIT 5
            """.trimIndent()
            db.rawQuery(sql, arrayOf(slotStartMs.toString())).use { cursor ->
                while (cursor.moveToNext()) {
                    val artist = cursor.getString(0)
                    val count = cursor.getInt(1)
                    topArtists.add(Pair(artist, count))
                }
            }
        } catch (e: Exception) {}

        if (topArtists.isEmpty() && historyTracks.isNotEmpty()) {
            val groups = historyTracks.groupBy { it.artist }.mapValues { it.value.size }
            groups.entries.sortedByDescending { it.value }.take(5).forEach {
                topArtists.add(Pair(it.key, it.value))
            }
        }

        val mostPlayedArtist = topArtists.firstOrNull()?.first
        val mostPlayedArtistPlays = topArtists.firstOrNull()?.second ?: 0

        // 6. Most Played Album
        var mostPlayedAlbum: String? = null
        var mostPlayedAlbumTracks = 0
        try {
            val sql = """
                SELECT t.album, COUNT(*) as album_plays
                FROM listening_logs l
                INNER JOIN tracks t ON l.track_id = t.id
                WHERE l.timestamp >= ? AND t.album IS NOT NULL AND t.album != ''
                GROUP BY t.album
                ORDER BY album_plays DESC
                LIMIT 1
            """.trimIndent()
            db.rawQuery(sql, arrayOf(slotStartMs.toString())).use { cursor ->
                if (cursor.moveToFirst()) {
                    mostPlayedAlbum = cursor.getString(0)
                    mostPlayedAlbumTracks = cursor.getInt(1)
                }
            }
        } catch (e: Exception) {}

        if (mostPlayedAlbum == null && historyTracks.any { !it.album.isNullOrBlank() }) {
            val albumGroups = historyTracks.filter { !it.album.isNullOrBlank() }.groupBy { it.album!! }
            val topAlbum = albumGroups.maxByOrNull { it.value.size }
            mostPlayedAlbum = topAlbum?.key
            mostPlayedAlbumTracks = topAlbum?.value?.size ?: 0
        }

        // 7. Top Styles & Vibe (Derived from actual listening logs & beat tempo telemetry)
        val currentEventSamples = mutableListOf<com.uta.wave.data.wrapped.ListeningEventSample>()
        try {
            val logsSql = """
                SELECT t.id, t.video_id, t.title, t.artist, t.album, t.artwork_url, t.duration_seconds,
                       t.is_synced_lyrics, l.timestamp, l.duration_seconds, b.bpm
                FROM listening_logs l
                INNER JOIN tracks t ON l.track_id = t.id
                LEFT JOIN beat_analysis b ON t.id = b.track_id
                WHERE l.timestamp >= ?
                ORDER BY l.timestamp DESC
                LIMIT 2000
            """.trimIndent()
            db.rawQuery(logsSql, arrayOf(slotStartMs.toString())).use { cursor ->
                while (cursor.moveToNext()) {
                    val tr = TrackItem(
                        id = cursor.getString(0),
                        videoId = cursor.getString(1),
                        title = cursor.getString(2),
                        artist = cursor.getString(3),
                        album = cursor.getString(4),
                        artworkUrl = cursor.getString(5),
                        durationSeconds = cursor.getInt(6),
                        isSynced = cursor.getInt(7) == 1
                    )
                    val ts = cursor.getLong(8)
                    val sec = cursor.getInt(9)
                    val bpm = if (cursor.isNull(10)) null else cursor.getFloat(10)
                    currentEventSamples.add(com.uta.wave.data.wrapped.ListeningEventSample(tr, ts, sec, bpm))
                }
            }
        } catch (_: Exception) {
        }

        if (currentEventSamples.isEmpty() && historyTracks.isNotEmpty()) {
            historyTracks.forEach { t ->
                currentEventSamples.add(
                    com.uta.wave.data.wrapped.ListeningEventSample(
                        track = t,
                        timestampMs = now,
                        durationSeconds = t.durationSeconds.coerceAtLeast(150)
                    )
                )
            }
        }

        val windowLenMs = (now - slotStartMs).coerceAtLeast(86_400_000L)
        val prevStartMs = (slotStartMs - windowLenMs).coerceAtLeast(0L)
        val prevEventSamples = mutableListOf<com.uta.wave.data.wrapped.ListeningEventSample>()
        if (slotStartMs > 0L) {
            try {
                db.rawQuery(
                    "SELECT track_id, timestamp, duration_seconds FROM listening_logs WHERE timestamp >= ? AND timestamp < ? LIMIT 2000",
                    arrayOf(prevStartMs.toString(), slotStartMs.toString())
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val tid = cursor.getString(0)
                        val placeholder = TrackItem(id = tid, videoId = tid, title = "", artist = "", artworkUrl = "")
                        prevEventSamples.add(
                            com.uta.wave.data.wrapped.ListeningEventSample(
                                track = placeholder,
                                timestampMs = cursor.getLong(1),
                                durationSeconds = cursor.getInt(2)
                            )
                        )
                    }
                }
            } catch (_: Exception) {
            }
        }

        val topStyles = com.uta.wave.data.wrapped.WrappedAnalyticsEngine.inferGenreBuckets(currentEventSamples)
        val dominantStyle = topStyles.firstOrNull()?.first ?: "Start listening to reveal"
        val styleGrowth = com.uta.wave.data.wrapped.WrappedAnalyticsEngine.computeStyleGrowthPercent(
            currentEvents = currentEventSamples,
            previousEvents = prevEventSamples
        )

        return ListeningSummaryStats(
            slot = slot,
            todayMinutes = todayMinutes,
            totalMinutes = totalMinutes,
            formattedTotalTime = formattedTotalTime,
            days = dayStats,
            peakDayIndex = peakIndex,
            mostPlayedSong = mostPlayedSong,
            mostPlayedSongPlays = mostPlayedSongPlays,
            mostPlayedArtist = mostPlayedArtist,
            mostPlayedArtistPlays = mostPlayedArtistPlays,
            mostPlayedAlbum = mostPlayedAlbum,
            mostPlayedAlbumTracks = mostPlayedAlbumTracks,
            topSongs = topSongs,
            topArtists = topArtists,
            topStyles = topStyles,
            totalTracksPlayed = topSongs.sumOf { it.second }.coerceAtLeast(historyTracks.size),
            dominantStyle = dominantStyle,
            stylePercentageGrowth = styleGrowth
        )
    }

    fun queryWrappedReportSync(
        range: com.uta.wave.data.wrapped.WrappedTimeRange,
        skipCounts: Map<String, Int> = emptyMap()
    ): com.uta.wave.data.wrapped.WrappedReport {
        val cal = java.util.Calendar.getInstance()
        val yearInt = cal.get(java.util.Calendar.YEAR)
        val minTs = when (range) {
            com.uta.wave.data.wrapped.WrappedTimeRange.LAST_30_DAYS -> System.currentTimeMillis() - 30L * 86_400_000L
            com.uta.wave.data.wrapped.WrappedTimeRange.THIS_YEAR -> {
                cal.set(java.util.Calendar.MONTH, java.util.Calendar.JANUARY)
                cal.set(java.util.Calendar.DAY_OF_MONTH, 1)
                cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
                cal.set(java.util.Calendar.MINUTE, 0)
                cal.set(java.util.Calendar.SECOND, 0)
                cal.timeInMillis
            }
            com.uta.wave.data.wrapped.WrappedTimeRange.ALL_TIME -> 0L
        }
        val yearLabel = when (range) {
            com.uta.wave.data.wrapped.WrappedTimeRange.LAST_30_DAYS -> "30 Days"
            com.uta.wave.data.wrapped.WrappedTimeRange.THIS_YEAR -> yearInt.toString()
            com.uta.wave.data.wrapped.WrappedTimeRange.ALL_TIME -> "All Time"
        }

        val samples = mutableListOf<com.uta.wave.data.wrapped.ListeningEventSample>()
        val db = readableDatabase
        try {
            val sql = """
                SELECT t.id, t.video_id, t.title, t.artist, t.album, t.artwork_url, t.duration_seconds,
                       t.is_synced_lyrics, l.timestamp, l.duration_seconds, b.bpm
                FROM listening_logs l
                INNER JOIN tracks t ON l.track_id = t.id
                LEFT JOIN beat_analysis b ON t.id = b.track_id
                WHERE l.timestamp >= ?
                ORDER BY l.timestamp ASC
            """.trimIndent()
            db.rawQuery(sql, arrayOf(minTs.toString())).use { cursor ->
                while (cursor.moveToNext()) {
                    val tr = TrackItem(
                        id = cursor.getString(0),
                        videoId = cursor.getString(1),
                        title = cursor.getString(2),
                        artist = cursor.getString(3),
                        album = cursor.getString(4),
                        artworkUrl = cursor.getString(5),
                        durationSeconds = cursor.getInt(6),
                        isSynced = cursor.getInt(7) == 1
                    )
                    samples.add(
                        com.uta.wave.data.wrapped.ListeningEventSample(
                            track = tr,
                            timestampMs = cursor.getLong(8),
                            durationSeconds = cursor.getInt(9),
                            bpm = if (cursor.isNull(10)) null else cursor.getFloat(10)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }

        var podcastMs = 0L
        try {
            db.rawQuery(
                "SELECT COALESCE(SUM(CASE WHEN finished = 1 THEN duration_ms ELSE position_ms END), 0) FROM podcast_progress WHERE updated_at >= ?",
                arrayOf(minTs.toString())
            ).use { cursor ->
                if (cursor.moveToFirst()) podcastMs = cursor.getLong(0).coerceAtLeast(0L)
            }
        } catch (_: Exception) {
        }

        return com.uta.wave.data.wrapped.WrappedAnalyticsEngine.buildWrappedReport(
            range = range,
            yearLabel = yearLabel,
            events = samples,
            skipCounts = skipCounts,
            podcastMinutes = podcastMs / 60_000L
        )
    }

    fun queryWeeklyListeningSummarySync(): WeeklyListeningSummary {
        val stats = queryListeningSummarySync(ListeningTimeSlot.LAST_7_DAYS)
        return WeeklyListeningSummary(
            totalMinutesListened = stats.totalMinutes,
            formattedTotalTime = stats.formattedTotalTime,
            days = stats.days,
            peakDayIndex = stats.peakDayIndex,
            dominantStyle = stats.dominantStyle,
            stylePercentageGrowth = stats.stylePercentageGrowth,
            topArtists = stats.topArtists.map { Pair(it.first, it.second) },
            topStyles = stats.topStyles
        )
    }

    fun getCachedLyricsTranslation(cacheKey: String): List<String>? {
        return try {
            readableDatabase.rawQuery(
                "SELECT translated_lines_json FROM lyrics_translations WHERE cache_key = ? LIMIT 1",
                arrayOf(cacheKey)
            ).use { cursor ->
                if (!cursor.moveToFirst()) return null
                val rawJson = cursor.getString(0) ?: return null
                val arr = JSONArray(rawJson)
                buildList {
                    for (i in 0 until arr.length()) add(arr.optString(i, ""))
                }
            }
        } catch (e: Exception) {
            AppLogger.w("getCachedLyricsTranslation failed: ${e.message}")
            null
        }
    }

    fun saveLyricsTranslation(cacheKey: String, targetLanguage: String, translations: List<String>) {
        try {
            val values = ContentValues().apply {
                put("cache_key", cacheKey)
                put("translated_lines_json", JSONArray(translations).toString())
                put("target_language", targetLanguage)
                put("updated_at", System.currentTimeMillis())
            }
            writableDatabase.insertWithOnConflict(
                "lyrics_translations",
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE
            )
        } catch (e: Exception) {
            AppLogger.w("saveLyricsTranslation failed: ${e.message}")
        }
    }
}

enum class ListeningTimeSlot(val label: String, val days: Int) {
    LAST_7_DAYS("7 Days", 7),
    LAST_15_DAYS("15 Days", 15),
    LAST_30_DAYS("30 Days", 30),
    ALL_TIME("All Time", -1)
}

data class DayListeningStat(
    val dayLabel: String,
    val dayFullName: String,
    val dayIndex: Int,
    val minutesListened: Int,
    val isPeakDay: Boolean = false,
    val isToday: Boolean = false
)

data class WeeklyListeningSummary(
    val totalMinutesListened: Int,
    val formattedTotalTime: String,
    val days: List<DayListeningStat>,
    val peakDayIndex: Int,
    val dominantStyle: String,
    val stylePercentageGrowth: Int,
    val topArtists: List<Pair<String, Int>>,
    val topStyles: List<Pair<String, Int>>
)

data class ListeningSummaryStats(
    val slot: ListeningTimeSlot,
    val todayMinutes: Int,
    val totalMinutes: Int,
    val formattedTotalTime: String,
    val days: List<DayListeningStat>,
    val peakDayIndex: Int,
    val mostPlayedSong: TrackItem?,
    val mostPlayedSongPlays: Int,
    val mostPlayedArtist: String?,
    val mostPlayedArtistPlays: Int,
    val mostPlayedAlbum: String?,
    val mostPlayedAlbumTracks: Int,
    val topSongs: List<Pair<TrackItem, Int>>,
    val topArtists: List<Pair<String, Int>>,
    val topStyles: List<Pair<String, Int>>,
    val totalTracksPlayed: Int,
    val dominantStyle: String,
    val stylePercentageGrowth: Int
)

data class SongCustomEdit(
    val trackId: String,
    val videoId: String? = null,
    val customLrc: String? = null,
    val lyricsOffsetMs: Long = 0L,
    val customTitle: String? = null,
    val customArtist: String? = null,
    val customAlbum: String? = null,
    val customArtworkUri: String? = null,
    val updatedAt: Long = 0L
)

data class BeatAnalysisRecord(
    val trackId: String,
    val bpm: Float,
    val firstBeatOffsetMs: Long,
    val confidence: Float,
    val mixInPointMs: Long? = null,
    val mixOutPointMs: Long? = null,
    val keyPitchClass: Int? = null,
    val keyIsMinor: Boolean? = null,
    val analyzedAt: Long = System.currentTimeMillis()
)
