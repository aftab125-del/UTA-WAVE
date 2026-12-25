package com.uta.wave.desktop

import com.sun.net.httpserver.HttpServer
import com.uta.wave.audio.RepeatMode
import com.uta.wave.audio.UnifiedPlaybackState
import com.uta.wave.core.model.TrackItem
import com.uta.wave.desktop.data.DesktopMusicService
import com.uta.wave.desktop.data.DesktopPreferences
import com.uta.wave.desktop.data.DesktopStatsAndHistory
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors

data class McpControllerCallbacks(
    val getPlaybackState: () -> UnifiedPlaybackState,
    val getQueue: () -> List<TrackItem>,
    val getCurrentQueueIndex: () -> Int,
    val isShuffle: () -> Boolean,
    val getRepeatMode: () -> RepeatMode,
    val onPlay: () -> Unit,
    val onPause: () -> Unit,
    val onTogglePlayPause: () -> Unit,
    val onNext: () -> Unit,
    val onPrevious: () -> Unit,
    val onPlayTrack: (TrackItem) -> Unit,
    val onPlayNext: (TrackItem) -> Unit,
    val onAddToQueue: (TrackItem) -> Unit,
    val onRemoveFromQueue: (Int) -> Unit,
    val onClearUpcomingQueue: () -> Unit,
    val onSeekTo: (Long) -> Unit,
    val onSetVolume: (Float) -> Unit,
    val onSetShuffle: (Boolean) -> Unit,
    val onSetRepeatMode: (RepeatMode) -> Unit,
    val musicService: DesktopMusicService
)

/**
 * Local loopback-only (`127.0.0.1`) Model Context Protocol (MCP) JSON-RPC 2.0 server
 * enabling AI assistants (Claude Desktop, Cursor, Antigravity) to control UTA-WAVE playback,
 * search music, manage queues, and read telemetry/listening stats safely.
 */
class DesktopMcpServer(
    private val callbacks: McpControllerCallbacks
) {
    companion object {
        const val DEFAULT_PORT = 45890
        const val PROTOCOL_VERSION = "2024-11-05"
    }

    private var server: HttpServer? = null
    @Volatile
    var activePort: Int = DEFAULT_PORT
        private set

    fun isRunning(): Boolean = server != null

    fun start(port: Int = DEFAULT_PORT): Result<Int> = runCatching {
        stop()
        val bindAddr = InetSocketAddress(InetAddress.getByName("127.0.0.1"), port)
        val created = HttpServer.create(bindAddr, 16)
        created.executor = Executors.newCachedThreadPool()

        created.createContext("/health") { exchange ->
            val payload = JSONObject().apply {
                put("status", "ok")
                put("server", "UTA-WAVE-Desktop-MCP")
                put("port", port)
            }.toString().toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }

        created.createContext("/mcp") { exchange ->
            if (exchange.requestMethod.equals("GET", ignoreCase = true)) {
                val info = JSONObject().put("name", "UTA-WAVE Desktop MCP").put("protocolVersion", PROTOCOL_VERSION).toString().toByteArray()
                exchange.responseHeaders.set("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, info.size.toLong())
                exchange.responseBody.use { it.write(info) }
                return@createContext
            }
            if (!exchange.requestMethod.equals("POST", ignoreCase = true)) {
                exchange.sendResponseHeaders(405, -1)
                exchange.close()
                return@createContext
            }
            val bodyText = exchange.requestBody.bufferedReader(Charsets.UTF_8).readText()
            val reply = handleJsonRpc(bodyText)
            if (reply == null) {
                exchange.sendResponseHeaders(202, -1)
                exchange.close()
            } else {
                val bytes = reply.toByteArray(Charsets.UTF_8)
                exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }

        created.start()
        server = created
        activePort = port
        port
    }

    fun stop() {
        server?.let { runCatching { it.stop(0) } }
        server = null
    }

    fun handleJsonRpc(rawJson: String): String? {
        val req = runCatching { JSONObject(rawJson) }.getOrNull()
            ?: return errorJson(JSONObject.NULL, -32700, "Parse error")
        val id = if (req.has("id")) req.get("id") else null
        val method = req.optString("method", "")

        if (id == null) return null // Notification
        val params = req.optJSONObject("params") ?: JSONObject()

        return when (method) {
            "initialize" -> successJson(
                id,
                JSONObject().apply {
                    put("protocolVersion", PROTOCOL_VERSION)
                    put("capabilities", JSONObject().put("tools", JSONObject()))
                    put("serverInfo", JSONObject().put("name", "uta-wave-desktop").put("version", "1.2.5"))
                    put("instructions", "Control UTA-WAVE Windows Desktop playback, search YouTube Music, inspect queue/stats, and toggle Equalizer.")
                }
            )
            "ping" -> successJson(id, JSONObject())
            "tools/list" -> successJson(id, JSONObject().put("tools", buildToolsArray()))
            "tools/call" -> {
                val name = params.optString("name", "")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                val res = dispatchToolCall(name, args)
                successJson(
                    id,
                    JSONObject().apply {
                        put("content", JSONArray().put(JSONObject().put("type", "text").put("text", res.toString())))
                        put("structuredContent", res)
                    }
                )
            }
            else -> errorJson(id, -32601, "Method not found: $method")
        }
    }

    private fun dispatchToolCall(toolName: String, args: JSONObject): JSONObject {
        return runCatching {
            when (toolName) {
                "now_playing" -> stateToJson()
                "queue_list" -> {
                    val q = callbacks.getQueue()
                    val offset = args.optInt("offset", 0).coerceAtLeast(0)
                    val limit = args.optInt("limit", 25).coerceIn(1, 50)
                    val slice = q.drop(offset).take(limit)
                    JSONObject().apply {
                        put("current_index", callbacks.getCurrentQueueIndex())
                        put("total", q.size)
                        put("offset", offset)
                        put("items", JSONArray().apply { slice.forEach { put(trackToJson(it)) } })
                    }
                }
                "search" -> {
                    val query = args.optString("query", "").trim()
                    val results = runBlocking { callbacks.musicService.searchSongs(query) }.take(10)
                    JSONObject().apply {
                        put("items", JSONArray().apply { results.forEach { put(trackToJson(it)) } })
                    }
                }
                "playback" -> {
                    when (args.optString("action", "toggle").lowercase()) {
                        "play" -> callbacks.onPlay()
                        "pause" -> callbacks.onPause()
                        "toggle" -> callbacks.onTogglePlayPause()
                        "next" -> callbacks.onNext()
                        "previous" -> callbacks.onPrevious()
                    }
                    stateToJson()
                }
                "play_now" -> {
                    val vid = args.optString("video_id", "").trim()
                    if (vid.isNotBlank()) {
                        val existing = callbacks.getQueue().firstOrNull { it.videoId == vid }
                            ?: TrackItem(id = vid, videoId = vid, title = args.optString("title", "Track"), artist = args.optString("artist", "YouTube Music"), artworkUrl = "")
                        callbacks.onPlayTrack(existing)
                    }
                    stateToJson()
                }
                "queue_add" -> {
                    val vids = args.optJSONArray("video_ids") ?: JSONArray()
                    val pos = args.optString("position", "end")
                    for (i in 0 until vids.length()) {
                        val vid = vids.optString(i, "").trim()
                        if (vid.isNotBlank()) {
                            val item = TrackItem(id = vid, videoId = vid, title = "Queued Track ($vid)", artist = "YouTube Music", artworkUrl = "")
                            if (pos == "next") callbacks.onPlayNext(item) else callbacks.onAddToQueue(item)
                        }
                    }
                    stateToJson()
                }
                "queue_remove" -> {
                    val idx = args.optInt("index", -1)
                    if (idx >= 0 && idx != callbacks.getCurrentQueueIndex()) {
                        callbacks.onRemoveFromQueue(idx)
                    }
                    stateToJson()
                }
                "queue_clear" -> {
                    if (args.optBoolean("confirm", false)) {
                        callbacks.onClearUpcomingQueue()
                    }
                    stateToJson()
                }
                "seek" -> {
                    val sec = args.optDouble("seconds", 0.0).coerceAtLeast(0.0)
                    callbacks.onSeekTo((sec * 1000.0).toLong())
                    stateToJson()
                }
                "set_volume" -> {
                    val vol = (args.optDouble("volume", 80.0).toFloat() / 100f).coerceIn(0f, 1f)
                    callbacks.onSetVolume(vol)
                    stateToJson()
                }
                "set_shuffle" -> {
                    callbacks.onSetShuffle(args.optBoolean("enabled", false))
                    stateToJson()
                }
                "set_repeat" -> {
                    val mode = when (args.optInt("mode", 0)) {
                        1 -> RepeatMode.ALL
                        2 -> RepeatMode.ONE
                        else -> RepeatMode.OFF
                    }
                    callbacks.onSetRepeatMode(mode)
                    stateToJson()
                }
                "toggle_eq" -> {
                    val prefs = DesktopPreferences.getInstance()
                    val cur = prefs.settings.value
                    val next = if (args.has("enabled")) args.optBoolean("enabled") else !cur.eqEnabled
                    prefs.updateSettings(cur.copy(eqEnabled = next))
                    JSONObject().put("eq_enabled", next).put("preset", cur.eqPresetName)
                }
                "get_listening_stats" -> {
                    val stats = DesktopStatsAndHistory.getInstance().stats.value
                    JSONObject().apply {
                        put("total_minutes", stats.totalMinutes)
                        put("total_plays", stats.totalPlays)
                        put("unique_tracks", stats.uniqueTracks)
                        put("peak_hour", stats.peakHourLabel)
                        put("top_tracks", JSONArray().apply {
                            stats.topTracks.take(5).forEach {
                                put(JSONObject().put("title", it.label).put("artist", it.subtitle).put("plays", it.playCount))
                            }
                        })
                    }
                }
                else -> JSONObject().put("error", "Unknown tool: $toolName")
            }
        }.getOrElse { e ->
            JSONObject().put("error", e.message ?: "MCP tool failure")
        }
    }

    private fun stateToJson(): JSONObject {
        val st = callbacks.getPlaybackState()
        return JSONObject().apply {
            put("video_id", st.videoId ?: "")
            put("title", st.title)
            put("artist", st.artist)
            put("status", if (st.isPlaying) "playing" else if (st.isLoading) "loading" else "paused")
            put("position_seconds", st.positionMs / 1000.0)
            put("duration_seconds", st.durationMs / 1000.0)
            put("volume", (st.volume * 100).toInt())
            put("shuffle", callbacks.isShuffle())
            put("repeat", callbacks.getRepeatMode().name)
            put("current_index", callbacks.getCurrentQueueIndex())
            put("queue_total", callbacks.getQueue().size)
            put("quality", st.audioQualityLabel)
        }
    }

    private fun trackToJson(t: TrackItem): JSONObject = JSONObject().apply {
        put("video_id", t.videoId)
        put("title", t.title)
        put("artist", t.artist)
        put("album", t.album ?: "")
        put("duration_seconds", t.durationSeconds)
    }

    private fun buildToolsArray(): JSONArray = JSONArray().apply {
        val specs = listOf(
            Triple("now_playing", "Read currently playing track and playback state.", JSONObject().put("type", "object").put("properties", JSONObject())),
            Triple("queue_list", "List active queue items with index and total.", JSONObject().put("type", "object").put("properties", JSONObject().put("offset", JSONObject().put("type", "integer")).put("limit", JSONObject().put("type", "integer")))),
            Triple("search", "Search tracks via YouTube Music & Add-ons.", JSONObject().put("type", "object").put("properties", JSONObject().put("query", JSONObject().put("type", "string"))).put("required", JSONArray().put("query"))),
            Triple("playback", "Control playback: play, pause, toggle, next, previous.", JSONObject().put("type", "object").put("properties", JSONObject().put("action", JSONObject().put("type", "string")))),
            Triple("play_now", "Start playing a specific YouTube video_id.", JSONObject().put("type", "object").put("properties", JSONObject().put("video_id", JSONObject().put("type", "string")))),
            Triple("queue_add", "Append or insert video_ids to the queue.", JSONObject().put("type", "object").put("properties", JSONObject().put("video_ids", JSONObject().put("type", "array")).put("position", JSONObject().put("type", "string")))),
            Triple("seek", "Seek playback to position in seconds.", JSONObject().put("type", "object").put("properties", JSONObject().put("seconds", JSONObject().put("type", "number")))),
            Triple("set_volume", "Set volume percentage (0..100).", JSONObject().put("type", "object").put("properties", JSONObject().put("volume", JSONObject().put("type", "number")))),
            Triple("set_shuffle", "Enable or disable shuffle.", JSONObject().put("type", "object").put("properties", JSONObject().put("enabled", JSONObject().put("type", "boolean")))),
            Triple("set_repeat", "Set repeat mode: 0 (off), 1 (all), 2 (one).", JSONObject().put("type", "object").put("properties", JSONObject().put("mode", JSONObject().put("type", "integer")))),
            Triple("toggle_eq", "Enable/disable 10-band Audio Lab Equalizer.", JSONObject().put("type", "object").put("properties", JSONObject().put("enabled", JSONObject().put("type", "boolean")))),
            Triple("get_listening_stats", "Read Wrapped stats, top tracks, and listening minutes.", JSONObject().put("type", "object").put("properties", JSONObject()))
        )
        specs.forEach { (name, desc, schema) ->
            put(JSONObject().apply {
                put("name", name)
                put("description", desc)
                put("inputSchema", schema)
            })
        }
    }

    private fun successJson(id: Any?, result: Any): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL).put("result", result).toString()

    private fun errorJson(id: Any?, code: Int, message: String): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL)
            .put("error", JSONObject().put("code", code).put("message", message)).toString()
}
