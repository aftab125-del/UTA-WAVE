package com.uta.wave.desktop

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

enum class DesktopShortcutAction(
    val id: String,
    val title: String,
    val group: String,
    val defaultBinding: String,
    val badgeHint: String = ""
) {
    PLAY_PAUSE("playPause", "Play / Pause", "Playback", "Space", "Space"),
    PREVIOUS("previous", "Previous Track", "Playback", "Ctrl+Shift+J", "J"),
    NEXT("next", "Next Track", "Playback", "Ctrl+Shift+L", "L"),
    VOLUME_UP("volumeUp", "Volume Up", "Playback", "Ctrl+Shift+I"),
    VOLUME_DOWN("volumeDown", "Volume Down", "Playback", "Ctrl+Shift+O"),
    MUTE("mute", "Mute / Unmute", "Playback", "Ctrl+Shift+M"),
    SHUFFLE("shuffle", "Toggle Shuffle", "Playback", "Ctrl+Shift+S"),
    REPEAT("repeat", "Cycle Repeat Mode", "Playback", "Ctrl+Shift+R"),
    HOME("home", "Home", "Navigation", "Ctrl+1", "1"),
    EXPLORE("explore", "Explore", "Navigation", "Ctrl+2", "2"),
    LIBRARY("library", "Library", "Navigation", "Ctrl+3", "3"),
    DOWNLOADS("downloads", "Downloads", "Navigation", "Ctrl+4", "4"),
    SEARCH("search", "Search", "Navigation", "Ctrl+K", "K"),
    SETTINGS("settings", "Settings", "Navigation", "Ctrl+,", ","),
    EQUALIZER("equalizer", "Open Audio Lab / EQ", "Tools", "Ctrl+E", "E"),
    STATS_NERDS("statsNerds", "Stats for Nerds", "Tools", "Ctrl+I", "I"),
    CLOSE_PLAYER("closePlayer", "Close Player / Modal", "Window", "Esc", "Esc"),
    ZOOM_IN("zoomIn", "Zoom In", "Window", "Ctrl+="),
    ZOOM_OUT("zoomOut", "Zoom Out", "Window", "Ctrl+-"),
    RESET_ZOOM("resetZoom", "Reset Zoom (100%)", "Window", "Ctrl+0")
}

data class ShortcutBinding(
    val ctrl: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
    val keyToken: String
) {
    fun format(): String = buildList {
        if (ctrl) add("Ctrl")
        if (shift) add("Shift")
        if (alt) add("Alt")
        add(keyToken)
    }.joinToString("+")

    companion object {
        fun parse(raw: String): ShortcutBinding? {
            val cleaned = raw.trim()
            if (cleaned.isEmpty()) return null
            val parts = cleaned.split("+").map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.isEmpty()) return null
            var ctrl = false
            var shift = false
            var alt = false
            var keyToken: String? = null
            parts.forEachIndexed { idx, part ->
                val isLast = idx == parts.lastIndex
                when {
                    !isLast && part.equals("Ctrl", ignoreCase = true) -> ctrl = true
                    !isLast && (part.equals("Shift", ignoreCase = true)) -> shift = true
                    !isLast && (part.equals("Alt", ignoreCase = true)) -> alt = true
                    isLast -> keyToken = normalizeToken(part)
                }
            }
            val token = keyToken ?: return null
            return ShortcutBinding(ctrl = ctrl, shift = shift, alt = alt, keyToken = token)
        }

        fun fromKeyEvent(event: KeyEvent): ShortcutBinding? {
            val token = keyToToken(event.key) ?: return null
            return ShortcutBinding(
                ctrl = event.isCtrlPressed,
                shift = event.isShiftPressed,
                alt = event.isAltPressed,
                keyToken = token
            )
        }

        fun normalizeToken(raw: String): String = when (raw.trim().lowercase()) {
            "space", "spacebar", " " -> "Space"
            "esc", "escape" -> "Esc"
            "comma", "," -> ","
            "equals", "equal", "=", "plus", "+" -> "="
            "minus", "-" -> "-"
            else -> raw.trim().uppercase()
        }

        fun keyToToken(key: Key): String? = when (key) {
            Key.Spacebar -> "Space"
            Key.Escape -> "Esc"
            Key.Comma -> ","
            Key.Equals -> "="
            Key.Plus -> "="
            Key.Minus -> "-"
            Key.NumPadAdd -> "="
            Key.NumPadSubtract -> "-"
            Key.Zero, Key.NumPad0 -> "0"
            Key.One, Key.NumPad1 -> "1"
            Key.Two, Key.NumPad2 -> "2"
            Key.Three, Key.NumPad3 -> "3"
            Key.Four, Key.NumPad4 -> "4"
            Key.Five, Key.NumPad5 -> "5"
            Key.Six, Key.NumPad6 -> "6"
            Key.Seven, Key.NumPad7 -> "7"
            Key.Eight, Key.NumPad8 -> "8"
            Key.Nine, Key.NumPad9 -> "9"
            Key.A -> "A"
            Key.B -> "B"
            Key.C -> "C"
            Key.D -> "D"
            Key.E -> "E"
            Key.F -> "F"
            Key.G -> "G"
            Key.H -> "H"
            Key.I -> "I"
            Key.J -> "J"
            Key.K -> "K"
            Key.L -> "L"
            Key.M -> "M"
            Key.N -> "N"
            Key.O -> "O"
            Key.P -> "P"
            Key.Q -> "Q"
            Key.R -> "R"
            Key.S -> "S"
            Key.T -> "T"
            Key.U -> "U"
            Key.V -> "V"
            Key.W -> "W"
            Key.X -> "X"
            Key.Y -> "Y"
            Key.Z -> "Z"
            else -> null
        }
    }
}

/**
 * Resolves customized shortcuts, detects conflicts, and dispatches keyboard events.
 */
object DesktopShortcuts {
    fun bindingStringFor(action: DesktopShortcutAction, customMap: Map<String, String>): String {
        val raw = customMap[action.id]?.takeIf { it.isNotBlank() } ?: action.defaultBinding
        return ShortcutBinding.parse(raw)?.format() ?: action.defaultBinding
    }

    fun badgeFor(action: DesktopShortcutAction, customMap: Map<String, String>): String {
        val raw = bindingStringFor(action, customMap)
        return ShortcutBinding.parse(raw)?.keyToken ?: action.badgeHint
    }

    fun matchAction(event: KeyEvent, customMap: Map<String, String>): DesktopShortcutAction? {
        if (event.type != KeyEventType.KeyDown) return null
        val pressed = ShortcutBinding.fromKeyEvent(event) ?: return null
        return DesktopShortcutAction.entries.firstOrNull { action ->
            val target = ShortcutBinding.parse(bindingStringFor(action, customMap))
            target == pressed
        }
    }

    fun findConflict(
        candidateBinding: ShortcutBinding,
        excludingAction: DesktopShortcutAction,
        customMap: Map<String, String>
    ): DesktopShortcutAction? {
        val candidateNorm = candidateBinding.format()
        return DesktopShortcutAction.entries.firstOrNull { other ->
            other != excludingAction && bindingStringFor(other, customMap).equals(candidateNorm, ignoreCase = true)
        }
    }
}
