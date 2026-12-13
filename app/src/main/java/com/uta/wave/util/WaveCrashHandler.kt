package com.uta.wave.util

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Looper
import android.os.Process
import com.uta.wave.player.AppLogger
import com.uta.wave.ui.crash.CrashActivity
import java.io.PrintWriter
import java.io.StringWriter
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Collections
import java.util.IdentityHashMap
import javax.net.ssl.SSLException
import kotlin.system.exitProcess

/**
 * Global uncaught exception handler redirecting fatal errors to the isolated `:crash` process [CrashActivity].
 */
class WaveCrashHandler private constructor(private val appContext: Context) :
    Thread.UncaughtExceptionHandler {

    private val defaultHandler: Thread.UncaughtExceptionHandler? =
        Thread.getDefaultUncaughtExceptionHandler()

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            throwable is android.app.ForegroundServiceStartNotAllowedException
        ) {
            AppLogger.e("Suppressed ForegroundServiceStartNotAllowedException", throwable)
            if (thread == Looper.getMainLooper().thread) {
                while (true) {
                    try {
                        Looper.loop()
                    } catch (e: Throwable) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            e is android.app.ForegroundServiceStartNotAllowedException
                        ) {
                            AppLogger.e("Suppressed nested FGS start exception", e)
                        } else {
                            uncaughtException(thread, e)
                            break
                        }
                    }
                }
                return
            }
            return
        }

        if (thread != Looper.getMainLooper().thread && isTransientNetworkFailure(throwable)) {
            AppLogger.w("Suppressed background network exception on ${thread.name}: ${throwable.message}")
            return
        }

        try {
            val pkgInfo = runCatching { appContext.packageManager.getPackageInfo(appContext.packageName, 0) }.getOrNull()
            val versionName = pkgInfo?.versionName ?: "unknown"
            @Suppress("DEPRECATION")
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo?.longVersionCode ?: 0L
            } else {
                (pkgInfo?.versionCode ?: 0).toLong()
            }
            val crashLog = buildCrashLog(
                throwable = throwable,
                threadName = thread.name,
                appVersionName = versionName,
                appVersionCode = versionCode,
                deviceLabel = "${Build.MANUFACTURER} ${Build.MODEL}",
                androidRelease = Build.VERSION.RELEASE,
                sdkInt = Build.VERSION.SDK_INT
            )
            AppLogger.e("Fatal crash captured -> opening CrashActivity", throwable)

            val crashIntent = Intent(appContext, CrashActivity::class.java).apply {
                putExtra(EXTRA_CRASH_LOG, crashLog)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            appContext.startActivity(crashIntent)
            Process.killProcess(Process.myPid())
            exitProcess(1)
        } catch (e: Exception) {
            AppLogger.e("CrashHandler fallback to default handler", e)
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    companion object {
        const val EXTRA_CRASH_LOG = "com.uta.wave.extra.CRASH_LOG"

        @Volatile
        private var installed = false

        fun install(context: Context) {
            if (installed) return
            synchronized(this) {
                if (installed) return
                Thread.setDefaultUncaughtExceptionHandler(WaveCrashHandler(context.applicationContext))
                installed = true
            }
        }

        fun isTransientNetworkFailure(throwable: Throwable): Boolean {
            val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
            var current: Throwable? = throwable
            while (current != null && visited.add(current)) {
                if (current is SocketException ||
                    current is SocketTimeoutException ||
                    current is UnknownHostException ||
                    current is SSLException
                ) {
                    return true
                }
                current = current.cause
            }
            return false
        }

        fun buildCrashLog(
            throwable: Throwable,
            threadName: String,
            appVersionName: String,
            appVersionCode: Long,
            deviceLabel: String,
            androidRelease: String,
            sdkInt: Int
        ): String {
            val sw = StringWriter()
            throwable.printStackTrace(PrintWriter(sw))
            return buildString {
                appendLine("=== UTA-wave Crash Report ===")
                appendLine("App Version : $appVersionName ($appVersionCode)")
                appendLine("Device      : $deviceLabel")
                appendLine("Android OS  : $androidRelease (API $sdkInt)")
                appendLine("Thread      : $threadName")
                appendLine("Exception   : ${throwable::class.java.name}: ${throwable.message.orEmpty()}")
                appendLine()
                appendLine("Stack Trace:")
                append(sw.toString())
            }
        }
    }
}
