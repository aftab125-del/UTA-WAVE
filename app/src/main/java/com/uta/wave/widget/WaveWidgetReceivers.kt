package com.uta.wave.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.uta.wave.MainActivity
import com.uta.wave.quicksettings.MusicRecognizerTileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Shared base AppWidgetProvider forwarding clicks safely without background-start crashes.
 */
abstract class BaseWaveWidgetReceiver : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        triggerRefresh(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        triggerRefresh(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        if (WidgetPolicy.isPlaybackWidgetAction(action)) {
            val pendingResult = goAsync()
            CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
                try {
                    WaveWidgetManager.getInstance(context.applicationContext).handleWidgetIntent(intent)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }

    protected open fun triggerRefresh(context: Context) {
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                WaveWidgetManager.getInstance(context.applicationContext).refreshFromCurrentState()
            } finally {
                pendingResult.finish()
            }
        }
    }
}

class MusicWidgetReceiver : BaseWaveWidgetReceiver()

class WaveAdaptiveWidgetReceiver : BaseWaveWidgetReceiver()

class WaveModernWidgetReceiver : BaseWaveWidgetReceiver()

class WaveSquareWidgetReceiver : BaseWaveWidgetReceiver()

class WaveShowcaseWidgetReceiver : BaseWaveWidgetReceiver()

class WaveSlimWidgetReceiver : BaseWaveWidgetReceiver()

class WaveVinylWidgetReceiver : BaseWaveWidgetReceiver()

class WaveTurntableWidgetReceiver : BaseWaveWidgetReceiver()

class WaveVintageWidgetReceiver : BaseWaveWidgetReceiver()

class WavePlaylistWidgetReceiver : BaseWaveWidgetReceiver()

/**
 * Dedicated 1-tap Music Recognizer widget supporting 1x1, 1x3, and 1x4 sizes.
 */
class MusicRecognizerWidgetReceiver : BaseWaveWidgetReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == WidgetPolicy.ACTION_RECOGNIZE_FROM_WIDGET) {
            val pendingResult = goAsync()
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    WaveWidgetManager.getInstance(context.applicationContext)
                        .triggerRecognitionFromWidget { openActivityFallback ->
                            if (openActivityFallback) {
                                val openIntent = Intent(context, MainActivity::class.java).apply {
                                    action = MusicRecognizerTileService.ACTION_RECOGNIZE_MUSIC
                                    putExtra(MusicRecognizerTileService.EXTRA_OPEN_RECOGNIZE, true)
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                                }
                                context.startActivity(openIntent)
                            }
                        }
                } finally {
                    pendingResult.finish()
                }
            }
            return
        }
        super.onReceive(context, intent)
    }
}
