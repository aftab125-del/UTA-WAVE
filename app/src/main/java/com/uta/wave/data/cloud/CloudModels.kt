package com.uta.wave.data.cloud

import com.uta.wave.data.innertube.TrackItem
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

enum class NavidromeAuthMethod {
    TOKEN,
    PASSWORD
}

data class NavidromeCredentials(
    val serverUrl: String,
    val username: String,
    val password: String,
    val authMethod: NavidromeAuthMethod = NavidromeAuthMethod.TOKEN
) {
    val isValid: Boolean
        get() = serverUrl.isNotBlank() && username.isNotBlank() && password.isNotBlank()
}

data class NavidromeSong(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationSec: Int,
    val bitRate: Int? = null,
    val mimeType: String? = null,
    val suffix: String? = null,
    val coverArt: String? = null,
    val year: Int? = null,
    val trackNumber: Int? = null
)

data class NavidromePlaylist(
    val id: String,
    val name: String,
    val songCount: Int = 0,
    val durationSec: Long = 0L,
    val coverArt: String? = null
)

data class JellyfinCredentials(
    val serverUrl: String,
    val username: String,
    val accessToken: String? = null,
    val userId: String? = null,
    val serverId: String? = null
) {
    val isValid: Boolean
        get() = serverUrl.isNotBlank() && username.isNotBlank() && !accessToken.isNullOrBlank()
}

data class JellyfinSong(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val bitRate: Int? = null,
    val container: String? = null,
    val hasCover: Boolean = false,
    val year: Int? = null
)

data class JellyfinPlaylist(
    val id: String,
    val name: String,
    val songCount: Int = 0,
    val hasCover: Boolean = false
)

class SubsonicApiException(val code: Int, val serverMessage: String) :
    Exception("Subsonic error $code: $serverMessage")

/**
 * Pure URL builders, auth token generators, JSON parsers, and TrackItem mappers for
 * Subsonic/Navidrome and Jellyfin servers (zero external API keys required).
 */
object CloudServerUtils {
    const val SUBSONIC_API_VERSION = "1.16.1"
    const val CLIENT_ID = "UTA-wave"
    const val CLIENT_VERSION = "1.0"
    const val DEVICE_NAME = "Android"
    const val DEVICE_ID = "UTA-wave-Android"

    fun normalizeServerUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isBlank()) return ""
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val lower = trimmed.lowercase()
        val isLocalLike = lower.startsWith("localhost") ||
            lower.startsWith("127.") ||
            lower.startsWith("10.") ||
            lower.startsWith("192.168.") ||
            lower.startsWith("172.") ||
            lower.contains(".local") ||
            Regex(""":\d+$""").containsMatchIn(lower)
        val scheme = if (isLocalLike) "http://" else "https://"
        return scheme + trimmed
    }

    fun md5Hex(input: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(StandardCharsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun encodeLegacySubsonicPassword(password: String): String {
        val hex = password.toByteArray(StandardCharsets.UTF_8).joinToString("") { "%02x".format(it) }
        return "enc:$hex"
    }

    fun subsonicAuthParams(
        password: String,
        method: NavidromeAuthMethod,
        salt: String
    ): Map<String, String> = when (method) {
        NavidromeAuthMethod.TOKEN -> mapOf(
            "t" to md5Hex(password + salt),
            "s" to salt
        )
        NavidromeAuthMethod.PASSWORD -> mapOf(
            "p" to encodeLegacySubsonicPassword(password)
        )
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    fun buildSubsonicUrl(
        creds: NavidromeCredentials,
        endpoint: String,
        salt: String,
        method: NavidromeAuthMethod = creds.authMethod,
        extraParams: Map<String, String> = emptyMap(),
        includeFormatJson: Boolean = true
    ): String {
        val base = "${normalizeServerUrl(creds.serverUrl)}/rest/$endpoint.view"
        val params = linkedMapOf(
            "u" to creds.username,
            "v" to SUBSONIC_API_VERSION,
            "c" to CLIENT_ID
        )
        if (includeFormatJson) {
            params["f"] = "json"
        }
        params.putAll(subsonicAuthParams(creds.password, method, salt))
        params.putAll(extraParams)
        val query = params.entries.joinToString("&") { (k, v) ->
            "${urlEncode(k)}=${urlEncode(v)}"
        }
        return "$base?$query"
    }

    fun buildSubsonicStreamUrl(
        creds: NavidromeCredentials,
        songId: String,
        salt: String
    ): String = buildSubsonicUrl(
        creds = creds,
        endpoint = "stream",
        salt = salt,
        extraParams = mapOf("id" to songId, "format" to "raw"),
        includeFormatJson = false
    )

    fun buildSubsonicCoverUrl(
        creds: NavidromeCredentials,
        coverArtId: String,
        salt: String
    ): String = buildSubsonicUrl(
        creds = creds,
        endpoint = "getCoverArt",
        salt = salt,
        extraParams = mapOf("id" to coverArtId, "size" to "600"),
        includeFormatJson = false
    )

    fun parseSubsonicPlaylists(json: JSONObject): List<NavidromePlaylist> {
        val arr = json.optJSONObject("subsonic-response")
            ?.optJSONObject("playlists")
            ?.optJSONArray("playlist")
            ?: return emptyList()
        val list = mutableListOf<NavidromePlaylist>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val id = item.optString("id", "").trim()
            if (id.isEmpty()) continue
            list.add(
                NavidromePlaylist(
                    id = id,
                    name = item.optString("name", "Playlist"),
                    songCount = item.optInt("songCount", 0),
                    durationSec = item.optLong("duration", 0L),
                    coverArt = item.optString("coverArt").takeIf { it.isNotBlank() }
                )
            )
        }
        return list
    }

    fun parseSubsonicSongsArray(arr: JSONArray?): List<NavidromeSong> {
        if (arr == null) return emptyList()
        val list = mutableListOf<NavidromeSong>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val id = s.optString("id", "").trim()
            if (id.isEmpty()) continue
            list.add(
                NavidromeSong(
                    id = id,
                    title = s.optString("title", "Unknown Title"),
                    artist = s.optString("artist", "Unknown Artist"),
                    album = s.optString("album", "Unknown Album"),
                    durationSec = s.optInt("duration", 0),
                    bitRate = s.optInt("bitRate", 0).takeIf { it > 0 },
                    mimeType = s.optString("contentType").takeIf { it.isNotBlank() },
                    suffix = s.optString("suffix").takeIf { it.isNotBlank() },
                    coverArt = s.optString("coverArt").takeIf { it.isNotBlank() },
                    year = s.optInt("year", 0).takeIf { it > 0 },
                    trackNumber = s.optInt("track", 0).takeIf { it > 0 }
                )
            )
        }
        return list
    }

    fun toTrackItem(
        song: NavidromeSong,
        creds: NavidromeCredentials,
        salt: String
    ): TrackItem {
        val art = song.coverArt?.let { buildSubsonicCoverUrl(creds, it, salt) }.orEmpty()
        val trackId = "subsonic_${song.id}"
        return TrackItem(
            id = trackId,
            videoId = trackId,
            title = song.title,
            artist = song.artist,
            album = song.album.takeIf { it.isNotBlank() },
            artworkUrl = art,
            durationSeconds = song.durationSec.coerceAtLeast(0)
        )
    }

    fun jellyfinAuthHeader(token: String? = null): String {
        val tokenPart = if (!token.isNullOrBlank()) ", Token=\"$token\"" else ""
        return "MediaBrowser Client=\"$CLIENT_ID\", Device=\"$DEVICE_NAME\", DeviceId=\"$DEVICE_ID\", Version=\"$CLIENT_VERSION\"$tokenPart"
    }

    fun buildJellyfinStreamUrl(creds: JellyfinCredentials, songId: String): String {
        val base = "${normalizeServerUrl(creds.serverUrl)}/Audio/${urlEncode(songId)}/stream?static=true"
        val token = creds.accessToken?.takeIf { it.isNotBlank() } ?: return base
        return "$base&api_key=${urlEncode(token)}"
    }

    fun buildJellyfinImageUrl(creds: JellyfinCredentials, itemId: String): String {
        val base = "${normalizeServerUrl(creds.serverUrl)}/Items/${urlEncode(itemId)}/Images/Primary?quality=90"
        val token = creds.accessToken?.takeIf { it.isNotBlank() } ?: return base
        return "$base&api_key=${urlEncode(token)}"
    }

    fun parseJellyfinAuth(
        serverUrl: String,
        username: String,
        json: JSONObject
    ): JellyfinCredentials? {
        val accessToken = json.optString("AccessToken", "").trim()
        val userId = json.optJSONObject("User")?.optString("Id", "")?.trim().orEmpty()
        val serverId = json.optString("ServerId", "").trim()
        if (accessToken.isBlank() || userId.isBlank()) return null
        return JellyfinCredentials(
            serverUrl = normalizeServerUrl(serverUrl),
            username = username.trim(),
            accessToken = accessToken,
            userId = userId,
            serverId = serverId.takeIf { it.isNotBlank() }
        )
    }

    fun parseJellyfinPlaylists(json: JSONObject): List<JellyfinPlaylist> {
        val arr = json.optJSONArray("Items") ?: return emptyList()
        val list = mutableListOf<JellyfinPlaylist>()
        for (i in 0 until arr.length()) {
            val it = arr.optJSONObject(i) ?: continue
            val id = it.optString("Id", "").trim()
            if (id.isEmpty()) continue
            list.add(
                JellyfinPlaylist(
                    id = id,
                    name = it.optString("Name", "Playlist"),
                    songCount = it.optInt("ChildCount", 0),
                    hasCover = it.optJSONObject("ImageTags")?.has("Primary") == true
                )
            )
        }
        return list
    }

    fun parseJellyfinSongsArray(arr: JSONArray?): List<JellyfinSong> {
        if (arr == null) return emptyList()
        val list = mutableListOf<JellyfinSong>()
        for (i in 0 until arr.length()) {
            val it = arr.optJSONObject(i) ?: continue
            val id = it.optString("Id", "").trim()
            if (id.isEmpty()) continue
            val runTimeTicks = it.optLong("RunTimeTicks", 0L)
            val durationMs = if (runTimeTicks > 0L) runTimeTicks / 10_000L else 0L
            val firstSource = it.optJSONArray("MediaSources")?.optJSONObject(0)
            val bitRate = firstSource?.optInt("Bitrate", 0)?.takeIf { it > 0 }
            val container = firstSource?.optString("Container")?.takeIf { it.isNotBlank() }
            val artistsArr = it.optJSONArray("Artists")
            val artist = artistsArr?.optString(0)?.takeIf { it.isNotBlank() }
                ?: it.optString("AlbumArtist", "Unknown Artist").ifBlank { "Unknown Artist" }
            list.add(
                JellyfinSong(
                    id = id,
                    title = it.optString("Name", "Unknown Song"),
                    artist = artist,
                    album = it.optString("Album", "Unknown Album"),
                    durationMs = durationMs,
                    bitRate = bitRate,
                    container = container,
                    hasCover = it.optJSONObject("ImageTags")?.has("Primary") == true,
                    year = it.optInt("ProductionYear", 0).takeIf { it > 0 }
                )
            )
        }
        return list
    }

    fun toTrackItem(song: JellyfinSong, creds: JellyfinCredentials): TrackItem {
        val art = if (song.hasCover) buildJellyfinImageUrl(creds, song.id) else ""
        val trackId = "jellyfin_${song.id}"
        return TrackItem(
            id = trackId,
            videoId = trackId,
            title = song.title,
            artist = song.artist,
            album = song.album.takeIf { it.isNotBlank() },
            artworkUrl = art,
            durationSeconds = (song.durationMs / 1000L).toInt().coerceAtLeast(0)
        )
    }
}
