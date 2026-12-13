package com.uta.wave.data.podcast

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.uta.wave.MainActivity
import com.uta.wave.R
import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.player.AppLogger
import java.util.concurrent.TimeUnit

object NewEpisodeSyncPolicy {
    /**
     * Returns the first unseen episode ID when [knownIds] is non-null, or `null` when
     * initializing the baseline set (so following a show doesn't notify about old episodes).
     */
    fun detectNewEpisodeId(latestEpisodeIds: List<String>, knownIds: Set<String>?): String? {
        if (latestEpisodeIds.isEmpty() || knownIds == null) return null
        return latestEpisodeIds.firstOrNull { it !in knownIds }
    }
}

class NewEpisodesWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val db = LocalDatabase.getInstance(applicationContext)
            val followed = db.queryFollowedPodcastsSync()
            if (followed.isEmpty()) return Result.success()

            val innerTube = InnerTubeClient()
            val prefs = applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

            for (show in followed) {
                val detail = innerTube.getPodcastShow(show.id) ?: continue
                val episodes = detail.episodes
                if (episodes.isEmpty()) continue
                val episodeIds = episodes.map { it.videoId }
                val known = prefs.getStringSet(show.id, null)
                if (known == null) {
                    prefs.edit { putStringSet(show.id, episodeIds.toSet()) }
                    continue
                }
                val newVideoId = NewEpisodeSyncPolicy.detectNewEpisodeId(episodeIds, known) ?: continue
                val newEp = episodes.firstOrNull { it.videoId == newVideoId } ?: continue
                if (notifyNewEpisode(show.id, show.title, newEp.title)) {
                    prefs.edit { putStringSet(show.id, known + episodeIds) }
                }
            }
            Result.success()
        } catch (e: Exception) {
            AppLogger.w("NewEpisodesWorker failed: ${e.message}")
            Result.retry()
        }
    }

    private fun notifyNewEpisode(showId: String, showTitle: String, episodeTitle: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val manager = applicationContext.getSystemService(NotificationManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "New Podcast Episodes",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            applicationContext,
            showId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        manager.notify(
            showId.hashCode(),
            NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(showTitle)
                .setContentText("New episode: $episodeTitle")
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
        )
        return true
    }

    companion object {
        private const val WORK_NAME = "UtaWaveNewEpisodesSync"
        private const val PREFS_NAME = "podcast_known_episodes"
        private const val CHANNEL_ID = "podcast_episodes"

        fun schedule(context: Context) {
            try {
                val request = PeriodicWorkRequestBuilder<NewEpisodesWorker>(6, TimeUnit.HOURS)
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .build()
                    )
                    .build()
                WorkManager.getInstance(context)
                    .enqueueUniquePeriodicWork(
                        WORK_NAME,
                        ExistingPeriodicWorkPolicy.KEEP,
                        request
                    )
            } catch (e: Exception) {
                AppLogger.w("Failed to schedule NewEpisodesWorker: ${e.message}")
            }
        }
    }
}
