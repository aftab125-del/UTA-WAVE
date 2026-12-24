package com.uta.wave

import android.Manifest
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.uta.wave.data.preferences.UserPreferences
import com.uta.wave.player.AppLogger
import com.uta.wave.player.PlaybackManager
import com.uta.wave.player.WaveMediaService
import com.uta.wave.ui.WaveApp
import com.uta.wave.ui.theme.UtaWaveTheme
import com.uta.wave.util.DeepLinkRouter

class MainActivity : ComponentActivity() {

    private var requestedTab by mutableStateOf<Int?>(null)
    private var pendingDeepLink by mutableStateOf<DeepLinkRouter.DeepLinkTarget?>(null)
    private var isServiceBound = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        AppLogger.i("POST_NOTIFICATIONS permission result: $isGranted")
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            isServiceBound = true
            AppLogger.i("WaveMediaService bound successfully")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isServiceBound = false
            AppLogger.i("WaveMediaService unbound")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Request POST_NOTIFICATIONS permission on Android 13+ (API 33+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        // Pre-start WaveMediaService for immediate session warmup (1:1 with EchoMusic)
        try {
            startService(Intent(this, WaveMediaService::class.java))
        } catch (e: Exception) {
            AppLogger.e("Failed to pre-start WaveMediaService", e)
        }

        // Schedule periodic background podcast new-episode checks & scheduled local ZIP backups
        com.uta.wave.data.podcast.NewEpisodesWorker.schedule(applicationContext)
        com.uta.wave.data.backup.AutoBackupWorker.schedule(
            applicationContext,
            UserPreferences.getInstance(applicationContext).currentSettings.autoBackupSchedule
        )

        applyIncomingIntent(intent)

        setContent {
            val userPrefs = remember { UserPreferences.getInstance(applicationContext) }
            val settings by userPrefs.settingsFlow.collectAsState()
            val powerManager = remember { getSystemService(Context.POWER_SERVICE) as? PowerManager }
            var isPowerSaveMode by remember {
                mutableStateOf(powerManager?.isPowerSaveMode == true)
            }

            DisposableEffect(powerManager) {
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context?, intent: Intent?) {
                        isPowerSaveMode = powerManager?.isPowerSaveMode == true
                    }
                }
                val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                ContextCompat.registerReceiver(
                    this@MainActivity,
                    receiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                onDispose {
                    runCatching { unregisterReceiver(receiver) }
                }
            }

            val allowHighRefreshRate = settings.enableHighRefreshRate && !isPowerSaveMode

            // High Refresh Rate Display Controller (respects OS Power Save Mode)
            LaunchedEffect(allowHighRefreshRate) {
                try {
                    val window = this@MainActivity.window
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val layoutParams = window.attributes
                        if (allowHighRefreshRate) {
                            // 0 allows the window to run at peak device refresh rate (90Hz / 120Hz / 144Hz)
                            layoutParams.preferredDisplayModeId = 0
                        } else {
                            // Lock display mode to 60Hz to save battery
                            val display = this@MainActivity.display
                            val modes = display?.supportedModes ?: emptyArray()
                            val mode60 = modes.firstOrNull { kotlin.math.abs(it.refreshRate - 60f) < 1f }
                                ?: modes.minByOrNull { kotlin.math.abs(it.refreshRate - 60f) }

                            if (mode60 != null) {
                                layoutParams.preferredDisplayModeId = mode60.modeId
                            }
                        }
                        window.attributes = layoutParams
                    } else {
                        val params = window.attributes
                        if (allowHighRefreshRate) {
                            params.preferredRefreshRate = 0f
                        } else {
                            params.preferredRefreshRate = 60f
                        }
                        window.attributes = params
                    }
                } catch (e: Throwable) {
                    AppLogger.e("Failed to adjust display refresh rate", e)
                }
            }

            UtaWaveTheme(
                darkMode = settings.darkMode,
                pureBlack = settings.pureBlack,
                accentColorHex = settings.accentColorHex,
                isDynamicPalette = settings.isDynamicPalette,
                isMonochrome = settings.isMonochrome,
                selectedFont = settings.selectedFont,
                customFontPath = settings.customFontPath,
                densityScale = settings.densityScaleFactor,
                fontScale = settings.fontScale
            ) {
                WaveApp(
                    initialTab = requestedTab ?: 0,
                    deepLinkTarget = pendingDeepLink,
                    onDeepLinkConsumed = { pendingDeepLink = null }
                )
            }
        }
    }

    override fun startForegroundService(service: Intent?): ComponentName? {
        return try {
            super.startForegroundService(service)
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is android.app.ForegroundServiceStartNotAllowedException
            ) {
                AppLogger.w("Suppressed ForegroundServiceStartNotAllowedException in MainActivity")
                null
            } else {
                throw e
            }
        }
    }

    override fun onStart() {
        super.onStart()
        try {
            bindService(
                Intent(this, WaveMediaService::class.java),
                serviceConnection,
                Context.BIND_AUTO_CREATE
            )
        } catch (e: Exception) {
            AppLogger.e("Failed to bind WaveMediaService", e)
        }
    }

    override fun onStop() {
        if (isServiceBound) {
            try {
                unbindService(serviceConnection)
            } catch (e: Exception) {
                AppLogger.e("Failed to unbind WaveMediaService", e)
            }
            isServiceBound = false
        }
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIncomingIntent(intent)
    }

    private fun applyIncomingIntent(incoming: Intent?) {
        val target = DeepLinkRouter.resolveIntent(incoming) ?: return
        if (target is DeepLinkRouter.DeepLinkTarget.Tab) {
            requestedTab = target.tabIndex
        }
        pendingDeepLink = target
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val pm = PlaybackManager.getInstance(applicationContext)
        when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                pm.togglePlayPause()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                if (!pm.state.value.isPlaying) pm.togglePlayPause()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (pm.state.value.isPlaying) pm.togglePlayPause()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                pm.next()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                pm.previous()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                val cur = pm.positionFlow.value
                pm.seekTo((cur + 10_000L).coerceAtMost(pm.state.value.durationMs.coerceAtLeast(cur + 10_000L)))
                return true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                val cur = pm.positionFlow.value
                pm.seekTo((cur - 10_000L).coerceAtLeast(0L))
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    fun isTelevisionDevice(): Boolean {
        val uiMode = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        return uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }
}
