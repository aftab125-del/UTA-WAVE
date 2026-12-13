package com.uta.wave

import android.app.Application
import android.content.Context
import com.uta.wave.ui.theme.DensityScalerHelper
import com.uta.wave.util.WaveCrashHandler

class UtaWaveApp : Application() {
    override fun onCreate() {
        super.onCreate()
        WaveCrashHandler.install(this)
        val prefs = getSharedPreferences("uta_wave_preferences", Context.MODE_PRIVATE)
        val dpiScale = prefs.getFloat("density_scale_factor", 1.0f)
        DensityScalerHelper.applyResourceDensityScaling(this, dpiScale)
    }
}
