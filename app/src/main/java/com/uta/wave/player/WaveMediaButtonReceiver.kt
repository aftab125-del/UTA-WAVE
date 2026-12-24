package com.uta.wave.player

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver

/**
 * Custom [MediaButtonReceiver] subclass that safely absorbs Android 12+
 * [ForegroundServiceStartNotAllowedException] failures during screen-off media key dispatch.
 */
@OptIn(UnstableApi::class)
class WaveMediaButtonReceiver : MediaButtonReceiver() {
    override fun onForegroundServiceStartNotAllowedException(
        intent: Intent,
        e: ForegroundServiceStartNotAllowedException
    ) {
        AppLogger.w("WaveMediaButtonReceiver: Suppressed ForegroundServiceStartNotAllowedException: ${e.message}")
    }
}
