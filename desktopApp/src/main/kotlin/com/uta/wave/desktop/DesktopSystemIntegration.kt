package com.uta.wave.desktop

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.SystemTray
import java.awt.Toolkit
import java.awt.TrayIcon
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.File
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/**
 * Prevents Windows sleep during active audio playback via Win32 `SetThreadExecutionState`.
 */
object DesktopKeepAwake {
    @Volatile
    private var currentlyActive = false

    fun update(shouldKeepAwake: Boolean) {
        if (shouldKeepAwake == currentlyActive) return
        currentlyActive = shouldKeepAwake
        runCatching {
            val flags = if (shouldKeepAwake) {
                WinBase.ES_CONTINUOUS or WinBase.ES_SYSTEM_REQUIRED
            } else {
                WinBase.ES_CONTINUOUS
            }
            Kernel32.INSTANCE.SetThreadExecutionState(flags)
        }
    }

    fun release() {
        update(false)
    }
}

/**
 * Manages Windows "Start with Windows" Registry entry (`HKCU\Software\Microsoft\Windows\CurrentVersion\Run`)
 * when running as a packaged Windows `.exe`.
 */
object DesktopStartupManager {
    private const val REG_KEY = """HKCU\Software\Microsoft\Windows\CurrentVersion\Run"""
    private const val VALUE_NAME = "UTA-wave"

    fun currentExecutablePath(): String? {
        val cmd = ProcessHandle.current().info().command().orElse(null) ?: return null
        val file = File(cmd)
        val name = file.name.lowercase()
        if (!file.exists() || !name.endsWith(".exe")) return null
        // Skip development JVM runner so `gradlew run` never adds jdk\bin\java.exe to startup
        if (name == "java.exe" || name == "javaw.exe") return null
        return file.absolutePath
    }

    fun isSupported(): Boolean = currentExecutablePath() != null

    fun setOpenAtLogin(enabled: Boolean): Boolean {
        val exe = currentExecutablePath()
        if (enabled && exe == null) return false
        return runCatching {
            val cmd = if (enabled) {
                listOf("reg.exe", "add", REG_KEY, "/v", VALUE_NAME, "/t", "REG_SZ", "/d", "\"$exe\"", "/f")
            } else {
                listOf("reg.exe", "delete", REG_KEY, "/v", VALUE_NAME, "/f")
            }
            val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
            proc.waitFor(4, TimeUnit.SECONDS)
            if (!enabled) true else proc.exitValue() == 0
        }.getOrDefault(!enabled)
    }
}

/**
 * Manages the Windows Notification Area System Tray icon and context menu cleanly via AWT `SystemTray`.
 */
class DesktopTrayController(
    private val onShowMainWindow: () -> Unit,
    private val onToggleMiniPlayer: () -> Unit,
    private val onPlayPause: () -> Unit,
    private val onNext: () -> Unit,
    private val onPrevious: () -> Unit,
    private val onQuit: () -> Unit
) {
    private var trayIcon: TrayIcon? = null
    private var playPauseItem: MenuItem? = null
    private var trackLabelItem: MenuItem? = null

    fun setEnabled(enabled: Boolean) {
        if (!SystemTray.isSupported()) return
        if (enabled && trayIcon == null) {
            runCatching { installIcon() }
        } else if (!enabled && trayIcon != null) {
            dispose()
        }
    }

    fun updatePlayback(title: String, artist: String, isPlaying: Boolean) {
        val icon = trayIcon ?: return
        val tip = when {
            title.isBlank() -> "UTA-WAVE — Ready"
            artist.isNotBlank() -> "$title — $artist (${if (isPlaying) "Playing" else "Paused"})"
            else -> "$title (${if (isPlaying) "Playing" else "Paused"})"
        }.take(120)
        runCatching {
            icon.toolTip = tip
            playPauseItem?.label = if (isPlaying) "Pause" else "Play"
            trackLabelItem?.label = if (title.isBlank()) "Nothing playing" else "$title"
        }
    }

    private fun installIcon() {
        val tray = SystemTray.getSystemTray()
        val imgStream = DesktopTrayController::class.java.classLoader.getResourceAsStream("icon.png")
        val image = if (imgStream != null) {
            imgStream.use { ImageIO.read(it) }
        } else {
            Toolkit.getDefaultToolkit().createImage(ByteArray(0))
        }

        val trackItem = MenuItem("Nothing playing").apply { isEnabled = false }
        val playItem = MenuItem("Play / Pause").apply { addActionListener { onPlayPause() } }
        val nextItem = MenuItem("Next Track").apply { addActionListener { onNext() } }
        val prevItem = MenuItem("Previous Track").apply { addActionListener { onPrevious() } }
        val miniItem = MenuItem("Toggle MiniPlayer").apply { addActionListener { onToggleMiniPlayer() } }
        val showItem = MenuItem("Open UTA-WAVE").apply { addActionListener { onShowMainWindow() } }
        val quitItem = MenuItem("Quit UTA-WAVE").apply { addActionListener { onQuit() } }

        val menu = PopupMenu().apply {
            add(trackItem)
            addSeparator()
            add(playItem)
            add(nextItem)
            add(prevItem)
            addSeparator()
            add(miniItem)
            add(showItem)
            addSeparator()
            add(quitItem)
        }

        val created = TrayIcon(image, "UTA-WAVE — A Universe of Music", menu).apply {
            isImageAutoSize = true
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    if (e.button == MouseEvent.BUTTON1) {
                        if (e.clickCount >= 2) {
                            onShowMainWindow()
                        } else {
                            onToggleMiniPlayer()
                        }
                    }
                }
            })
        }
        tray.add(created)
        trayIcon = created
        playPauseItem = playItem
        trackLabelItem = trackItem
    }

    fun dispose() {
        val existing = trayIcon ?: return
        trayIcon = null
        playPauseItem = null
        trackLabelItem = null
        if (SystemTray.isSupported()) {
            runCatching { SystemTray.getSystemTray().remove(existing) }
        }
    }
}
