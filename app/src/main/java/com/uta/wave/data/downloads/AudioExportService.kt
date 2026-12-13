package com.uta.wave.data.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.uta.wave.R
import com.uta.wave.data.innertube.TrackItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class AudioExportService : Service() {

    companion object {
        private const val CHANNEL_ID = "uta_wave_exports"
        private const val NOTIFICATION_ID = 3042
        private const val COMPLETION_NOTIFICATION_ID = 3043

        private const val ACTION_EXPORT_TRACK = "com.uta.wave.action.EXPORT_TRACK"
        private const val ACTION_CANCEL_EXPORT = "com.uta.wave.action.CANCEL_EXPORT"

        private const val EXTRA_ID = "extra_id"
        private const val EXTRA_VIDEO_ID = "extra_video_id"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_ARTIST = "extra_artist"
        private const val EXTRA_ALBUM = "extra_album"
        private const val EXTRA_ARTWORK = "extra_artwork"
        private const val EXTRA_DURATION = "extra_duration"

        fun startExport(context: Context, track: TrackItem) {
            val intent = Intent(context, AudioExportService::class.java).apply {
                action = ACTION_EXPORT_TRACK
                putExtra(EXTRA_ID, track.id)
                putExtra(EXTRA_VIDEO_ID, track.videoId)
                putExtra(EXTRA_TITLE, track.title)
                putExtra(EXTRA_ARTIST, track.artist)
                putExtra(EXTRA_ALBUM, track.album ?: "")
                putExtra(EXTRA_ARTWORK, track.artworkUrl)
                putExtra(EXTRA_DURATION, track.durationSeconds)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var notificationManager: NotificationManager
    private var activeExportJob: Job? = null
    @Volatile
    private var cancelled = false

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL_EXPORT -> {
                cancelled = true
                activeExportJob?.cancel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_EXPORT_TRACK -> {
                val track = TrackItem(
                    id = intent.getStringExtra(EXTRA_ID).orEmpty(),
                    videoId = intent.getStringExtra(EXTRA_VIDEO_ID).orEmpty(),
                    title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
                    artist = intent.getStringExtra(EXTRA_ARTIST).orEmpty(),
                    album = intent.getStringExtra(EXTRA_ALBUM),
                    artworkUrl = intent.getStringExtra(EXTRA_ARTWORK).orEmpty(),
                    durationSeconds = intent.getIntExtra(EXTRA_DURATION, 0)
                )
                if (track.videoId.isBlank()) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                cancelled = false
                startForegroundExport(track.title)
                activeExportJob?.cancel()
                activeExportJob = serviceScope.launch {
                    val result = AudioExportEngine.exportTrack(
                        context = applicationContext,
                        track = track,
                        isCancelled = { cancelled },
                        onProgress = { pct ->
                            notificationManager.notify(
                                NOTIFICATION_ID,
                                buildProgressNotification(track.title, "Exporting ($pct%)", pct, false)
                            )
                        }
                    )
                    if (!cancelled) {
                        val finishMsg = if (result.success) {
                            "Saved ${result.fileName ?: track.title}"
                        } else {
                            "Export failed: ${result.errorMessage ?: "Unknown error"}"
                        }
                        notificationManager.notify(
                            COMPLETION_NOTIFICATION_ID,
                            buildCompletionNotification(track.title, finishMsg)
                        )
                    }
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cancelled = true
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundExport(title: String) {
        val notification = buildProgressNotification(title, "Preparing export...", 0, true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "UTA-wave Exports",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Background audio export progress"
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun buildProgressNotification(
        title: String,
        subtitle: String,
        progress: Int,
        indeterminate: Boolean
    ): Notification {
        val cancelIntent = Intent(this, AudioExportService::class.java).apply {
            action = ACTION_CANCEL_EXPORT
        }
        val cancelPi = PendingIntent.getService(
            this,
            304,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress, indeterminate)
            .addAction(0, "Cancel", cancelPi)
            .build()
    }

    private fun buildCompletionNotification(title: String, summary: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(summary)
            .setAutoCancel(true)
            .build()
    }
}
