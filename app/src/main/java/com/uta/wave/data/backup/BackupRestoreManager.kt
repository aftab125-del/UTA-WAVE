package com.uta.wave.data.backup

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class BackupRestoreOutcome(
    val success: Boolean,
    val message: String,
    val restoredLibrary: Boolean = false,
    val restoredPreferences: Boolean = false
)

data class PlaylistFileImportResult(
    val playlistId: String?,
    val playlistName: String,
    val matchedCount: Int,
    val totalCount: Int
)

/**
 * Coordinates `.backup` / `.zip` SAF export & restore, scheduled local auto-backups,
 * M3U/M3U8 parsing, and interactive CSV track resolution into UTA-wave playlists.
 */
object BackupRestoreManager {

    private const val PREFS_AUTO_BACKUP = "uta_wave_autobackup_meta"
    private const val KEY_LAST_BACKUP_MS = "last_backup_ms"
    private const val KEY_LAST_BACKUP_PATH = "last_backup_path"

    suspend fun exportZipToUri(context: Context, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val db = LocalDatabase.getInstance(context)
            val prefs = UserPreferences.getInstance(context)
            val libJson = db.exportJson()
            val prefsJson = prefs.exportAllPreferencesJson()
            val version = runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
            }.getOrDefault("1.0")

            val out = context.contentResolver.openOutputStream(uri)
                ?: error("Unable to open destination file for writing")
            out.use { stream ->
                BackupCodec.writeBackupZip(
                    output = stream,
                    libraryJson = libJson,
                    preferencesJson = prefsJson,
                    appVersionName = version
                )
            }
            "ZIP backup saved successfully"
        }
    }

    suspend fun restoreFromUri(
        context: Context,
        uri: Uri,
        overwrite: Boolean
    ): BackupRestoreOutcome = withContext(Dispatchers.IO) {
        try {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return@withContext BackupRestoreOutcome(false, "Unable to read selected backup file")
            val payload = BackupCodec.readBackupArchive(bytes)
                ?: return@withContext BackupRestoreOutcome(false, "Unrecognized backup archive format")

            val db = LocalDatabase.getInstance(context)
            val prefs = UserPreferences.getInstance(context)

            var libOk = false
            var prefsOk = false
            payload.libraryJson?.takeIf { it.isNotBlank() }?.let { json ->
                libOk = db.restoreBackupJson(json, overwrite = overwrite)
            }
            payload.preferencesJson?.takeIf { it.isNotBlank() }?.let { pJson ->
                prefsOk = prefs.importAllPreferencesJson(pJson)
            }

            if (libOk || prefsOk) {
                BackupRestoreOutcome(
                    success = true,
                    message = buildString {
                        append("Restored ")
                        append(
                            listOfNotNull(
                                "library".takeIf { libOk },
                                "settings".takeIf { prefsOk }
                            ).joinToString(" + ")
                        )
                    },
                    restoredLibrary = libOk,
                    restoredPreferences = prefsOk
                )
            } else {
                BackupRestoreOutcome(false, "No restorable data found in archive")
            }
        } catch (e: Exception) {
            AppLogger.e("BackupRestoreManager.restoreFromUri failed", e)
            BackupRestoreOutcome(false, "Restore failed: ${e.message}")
        }
    }

    suspend fun createLocalAutoBackupZip(context: Context): File? = withContext(Dispatchers.IO) {
        runCatching {
            val db = LocalDatabase.getInstance(context)
            val prefs = UserPreferences.getInstance(context)
            db.saveAutoBackup()
            val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "backups").apply {
                mkdirs()
            }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val target = File(dir, "utawave_autobackup_$stamp.backup")
            val libJson = db.exportJson()
            val prefsJson = prefs.exportAllPreferencesJson()
            val version = runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
            }.getOrDefault("1.0")
            FileOutputStream(target).use { fos ->
                BackupCodec.writeBackupZip(fos, libJson, prefsJson, version)
            }
            BackupCodec.pruneOldAutoBackups(dir)
            context.getSharedPreferences(PREFS_AUTO_BACKUP, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_BACKUP_MS, System.currentTimeMillis())
                .putString(KEY_LAST_BACKUP_PATH, target.absolutePath)
                .apply()
            target
        }.onFailure {
            AppLogger.e("createLocalAutoBackupZip failed", it)
        }.getOrNull()
    }

    fun getLastAutoBackupTimestampMs(context: Context): Long =
        context.getSharedPreferences(PREFS_AUTO_BACKUP, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_BACKUP_MS, 0L)

    fun readLinesFromUri(context: Context, uri: Uri): Pair<String, List<String>> {
        val displayName = resolveDisplayName(context, uri)
            .substringBeforeLast('.')
            .ifBlank { "Imported Playlist" }
        val lines = context.contentResolver.openInputStream(uri)?.use { stream ->
            stream.bufferedReader().readLines()
        } ?: emptyList()
        return displayName to lines
    }

    suspend fun importCandidatesIntoPlaylist(
        context: Context,
        playlistName: String,
        candidates: List<ImportedSongCandidate>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): PlaylistFileImportResult = withContext(Dispatchers.IO) {
        if (candidates.isEmpty()) {
            return@withContext PlaylistFileImportResult(null, playlistName, 0, 0)
        }
        val yt = InnerTubeClient()
        val semaphore = Semaphore(4)
        val total = candidates.size
        var completed = 0
        val lock = Any()

        val resolvedTracks: List<TrackItem> = coroutineScope {
            candidates.map { cand ->
                async {
                    semaphore.withPermit {
                        val hit = resolveCandidate(yt, cand)
                        val doneNow = synchronized(lock) {
                            completed++
                            completed
                        }
                        if (doneNow % 3 == 0 || doneNow == total) {
                            withContext(Dispatchers.Main) { onProgress(doneNow, total) }
                        }
                        hit
                    }
                }
            }.awaitAll().filterNotNull().distinctBy { it.id }
        }

        if (resolvedTracks.isEmpty()) {
            return@withContext PlaylistFileImportResult(null, playlistName, 0, total)
        }

        val db = LocalDatabase.getInstance(context)
        val finalName = playlistName.trim().ifBlank { "Imported Playlist" }
        val plId = db.createPlaylist(finalName, description = "Imported from file (${resolvedTracks.size}/$total matched)")
        db.addTracksToPlaylist(plId, resolvedTracks)
        PlaylistFileImportResult(
            playlistId = plId,
            playlistName = finalName,
            matchedCount = resolvedTracks.size,
            totalCount = total
        )
    }

    private suspend fun resolveCandidate(yt: InnerTubeClient, cand: ImportedSongCandidate): TrackItem? {
        if (!cand.videoId.isNullOrBlank()) {
            val info = runCatching { yt.getSongMediaInfo(cand.videoId) }.getOrNull()
            return TrackItem(
                id = "youtube:${cand.videoId}",
                videoId = cand.videoId,
                title = info?.title ?: cand.title.ifBlank { cand.videoId },
                artist = info?.author ?: cand.artist.ifBlank { "YouTube Music" },
                artworkUrl = "https://i.ytimg.com/vi/${cand.videoId}/hqdefault.jpg",
                artistId = info?.authorId
            )
        }
        val q = listOf(cand.title, cand.artist).filter { it.isNotBlank() }.joinToString(" ").trim()
        if (q.isBlank()) return null
        val hits = runCatching { yt.search(q) }.getOrDefault(emptyList())
        return hits.firstOrNull { cand.artist.isBlank() || it.artist.contains(cand.artist, ignoreCase = true) }
            ?: hits.firstOrNull()
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx) ?: ""
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "Imported Playlist"
    }
}

class AutoBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val file = BackupRestoreManager.createLocalAutoBackupZip(applicationContext)
        return if (file != null) Result.success() else Result.retry()
    }

    companion object {
        private const val WORK_NAME = "uta_wave_scheduled_backup"

        fun schedule(context: Context, scheduleMode: String) {
            val wm = WorkManager.getInstance(context.applicationContext)
            val days = when (scheduleMode.uppercase(Locale.US)) {
                "WEEKLY" -> 7L
                "MONTHLY" -> 30L
                else -> 0L
            }
            if (days <= 0L) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(days, TimeUnit.DAYS).build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
