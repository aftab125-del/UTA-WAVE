package com.uta.wave.data.spotify

import com.uta.wave.data.innertube.TrackItem
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.floor

data class SpotifyInternalToken(
    val accessToken: String,
    val expiresAtMs: Long,
    val isAnonymous: Boolean,
    val clientId: String = ""
)

data class SpotifyAccountSession(
    val spDc: String,
    val spKey: String = "",
    val accessToken: String? = null,
    val expiresAtMs: Long = 0L,
    val displayName: String? = null,
    val avatarUrl: String? = null
)

data class SpotifyPlaylistSummary(
    val id: String,
    val name: String,
    val description: String? = null,
    val ownerName: String? = null,
    val trackCount: Int = 0,
    val imageUrl: String? = null
)

data class SpotifyTrackEntry(
    val id: String,
    val title: String,
    val artists: List<String>,
    val album: String? = null,
    val durationMs: Int = 0,
    val imageUrl: String? = null,
    val uri: String? = null
)

object SpotifyHashProvider {
    private val defaults = mapOf(
        "profileAttributes" to "53bcb064f6cd18c23f752bc324a791194d20df612d8e1239c735144ab0399ced",
        "libraryV3" to "973e511ca44261fda7eebac8b653155e7caee3675abb4fb110cc1b8c78b091c3",
        "fetchPlaylist" to "346811f856fb0b7e4f6c59f8ebea78dd081c6e2fb01b77c954b26259d5fc6763",
        "fetchLibraryTracks" to "087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240",
        "searchDesktop" to "4801118d4a100f756e833d33984436a3899cff359c532f8fd3aaf174b60b3b49",
        "canvas" to "575138ab27cd5c1b3e54da54d0a7cc8d85485402de26340c2145f0f6bb5e7a9f"
    )
    private val hashes = ConcurrentHashMap<String, String>(defaults)

    fun getHash(operationName: String): String =
        hashes[operationName] ?: error("Unknown Spotify GraphQL op: $operationName")

    fun updateHash(operationName: String, hash: String) {
        if (hash.isNotBlank()) hashes[operationName] = hash
    }
}

object SpotifyTotpHelper {
    const val DEFAULT_NUANCE_SECRET =
        "GM3TMMJTGYZTQNZVGM4DINJZHA4TGOBYGMZTCMRTGEYDSMJRHE4TEOBUG4YTCMRUGQ4DQOJUGQYTAMRRGA2TCMJSHE3TCMBY"
    const val DEFAULT_NUANCE_VERSION = 61

    fun base32Decode(input: String): ByteArray {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val cleaned = input.uppercase().replace("=", "")
        val out = mutableListOf<Byte>()
        var buffer = 0
        var bitsLeft = 0
        for (c in cleaned) {
            val v = alphabet.indexOf(c)
            if (v < 0) continue
            buffer = (buffer shl 5) or v
            bitsLeft += 5
            if (bitsLeft >= 8) {
                bitsLeft -= 8
                out.add(((buffer shr bitsLeft) and 0xFF).toByte())
            }
        }
        return out.toByteArray()
    }

    fun generateTotp(secretBase32: String, serverTimeSec: Long): String {
        val key = base32Decode(secretBase32)
        val timeStep = floor(serverTimeSec.toDouble() / 30.0).toLong()
        val timeBytes = ByteArray(8)
        var v = timeStep
        for (i in 7 downTo 0) {
            timeBytes[i] = (v and 0xFF).toByte()
            v = v ushr 8
        }
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key, "HmacSHA1"))
        val hash = mac.doFinal(timeBytes)
        val offset = hash[hash.lastIndex].toInt() and 0x0F
        val code = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)
        return (code % 1_000_000).toString().padStart(6, '0')
    }

    fun parseServerTime(json: JSONObject, fallbackEpochSec: Long = System.currentTimeMillis() / 1000L): Long =
        json.optLong("serverTime", fallbackEpochSec).takeIf { it > 0L } ?: fallbackEpochSec

    fun parseTokenResponse(json: JSONObject): SpotifyInternalToken? {
        val access = json.optString("accessToken", "").trim()
        if (access.isBlank()) return null
        return SpotifyInternalToken(
            accessToken = access,
            expiresAtMs = json.optLong("accessTokenExpirationTimestampMs", System.currentTimeMillis() + 3_000_000L),
            isAnonymous = json.optBoolean("isAnonymous", true),
            clientId = json.optString("clientId", "")
        )
    }

    fun parseNuanceGist(json: JSONObject): Pair<String, Int>? {
        val files = json.optJSONObject("files") ?: return null
        val keys = files.keys()
        if (!keys.hasNext()) return null
        val content = files.optJSONObject(keys.next())?.optString("content") ?: return null
        val arr = JSONArray(content)
        var best: Pair<String, Int>? = null
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val s = obj.optString("s", "")
            val v = obj.optInt("v", 0)
            if (s.isNotBlank() && (best == null || v > best.second)) {
                best = s to v
            }
        }
        return best
    }

    fun parseProfileAttributes(json: JSONObject): Pair<String?, String?> {
        val profile = json.optJSONObject("data")?.optJSONObject("me")?.optJSONObject("profile")
            ?: return null to null
        val name = profile.optString("name", "").takeIf { it.isNotBlank() }
        val sources = profile.optJSONObject("avatar")?.optJSONArray("sources")
        val avatar = sources?.optJSONObject(0)?.optString("url")?.takeIf { it.isNotBlank() }
        return name to avatar
    }

    fun parseLibraryPlaylists(json: JSONObject): List<SpotifyPlaylistSummary> {
        val items = json.optJSONObject("data")?.optJSONObject("me")
            ?.optJSONObject("libraryV3")?.optJSONArray("items")
            ?: return emptyList()
        val list = mutableListOf<SpotifyPlaylistSummary>()
        for (i in 0 until items.length()) {
            val wrapper = items.optJSONObject(i)?.optJSONObject("item") ?: continue
            if (wrapper.optString("__typename") != "PlaylistResponseWrapper") continue
            val data = wrapper.optJSONObject("data") ?: continue
            if (data.optString("__typename") != "Playlist") continue
            val uri = wrapper.optString("_uri", "").ifBlank { wrapper.optString("uri", "") }
            val id = uri.substringAfterLast(":").trim()
            if (id.isBlank()) continue
            val ownerName = data.optJSONObject("ownerV2")?.optJSONObject("data")
                ?.optString("name")?.takeIf { it.isNotBlank() }
            val imageUrl = data.optJSONObject("images")?.optJSONArray("items")
                ?.optJSONObject(0)?.optJSONArray("sources")?.optJSONObject(0)
                ?.optString("url")?.takeIf { it.isNotBlank() }
            val count = data.optJSONObject("content")?.optInt("totalCount", -1)?.takeIf { it >= 0 }
                ?: data.optJSONObject("tracks")?.optInt("totalCount", 0)
                ?: 0
            list.add(
                SpotifyPlaylistSummary(
                    id = id,
                    name = data.optString("name", "Spotify Playlist"),
                    description = data.optString("description", "").takeIf { it.isNotBlank() },
                    ownerName = ownerName,
                    trackCount = count,
                    imageUrl = imageUrl
                )
            )
        }
        return list
    }

    fun parsePlaylistTracks(json: JSONObject): Pair<List<SpotifyTrackEntry>, Int> {
        val content = json.optJSONObject("data")?.optJSONObject("playlistV2")?.optJSONObject("content")
            ?: return emptyList<SpotifyTrackEntry>() to 0
        val total = content.optInt("totalCount", 0)
        val items = content.optJSONArray("items") ?: return emptyList<SpotifyTrackEntry>() to total
        val list = mutableListOf<SpotifyTrackEntry>()
        for (i in 0 until items.length()) {
            val itemWrapper = items.optJSONObject(i)?.optJSONObject("itemV2") ?: continue
            val itemData = itemWrapper.optJSONObject("data") ?: continue
            val wrapperUri = itemWrapper.optString("_uri", "").ifBlank { itemWrapper.optString("uri", "") }
            parseTrackData(itemData, wrapperUri)?.let(list::add)
        }
        return list to total
    }

    fun parseLikedTracks(json: JSONObject): Pair<List<SpotifyTrackEntry>, Int> {
        val tracksObj = json.optJSONObject("data")?.optJSONObject("me")
            ?.optJSONObject("library")?.optJSONObject("tracks")
            ?: return emptyList<SpotifyTrackEntry>() to 0
        val total = tracksObj.optInt("totalCount", 0)
        val items = tracksObj.optJSONArray("items") ?: return emptyList<SpotifyTrackEntry>() to total
        val list = mutableListOf<SpotifyTrackEntry>()
        for (i in 0 until items.length()) {
            val wrapper = items.optJSONObject(i)?.optJSONObject("track") ?: continue
            val trackData = wrapper.optJSONObject("data") ?: continue
            val wrapperUri = wrapper.optString("_uri", "").ifBlank { wrapper.optString("uri", "") }
            parseTrackData(trackData, wrapperUri)?.let(list::add)
        }
        return list to total
    }

    private fun parseTrackData(data: JSONObject, uriOverride: String): SpotifyTrackEntry? {
        val uri = uriOverride.ifBlank { data.optString("uri", "").ifBlank { data.optString("_uri", "") } }
        val id = uri.substringAfterLast(":").trim()
        val title = data.optString("name", "").trim()
        if (title.isBlank() || id.isBlank()) return null

        val artistArr = data.optJSONObject("artists")?.optJSONArray("items")
        val artists = mutableListOf<String>()
        if (artistArr != null) {
            for (j in 0 until artistArr.length()) {
                val n = artistArr.optJSONObject(j)?.optJSONObject("profile")?.optString("name")?.trim()
                if (!n.isNullOrBlank()) artists.add(n)
            }
        }
        val albumObj = data.optJSONObject("albumOfTrack")
        val albumName = albumObj?.optString("name", "")?.takeIf { it.isNotBlank() }
        val imageUrl = albumObj?.optJSONObject("coverArt")?.optJSONArray("sources")
            ?.optJSONObject(0)?.optString("url")?.takeIf { it.isNotBlank() }
        val durationMs = data.optJSONObject("trackDuration")?.optInt("totalMilliseconds", 0)
            ?.takeIf { it > 0 }
            ?: data.optJSONObject("duration")?.optInt("totalMilliseconds", 0)?.takeIf { it > 0 }
            ?: data.optInt("durationMs", 0)

        return SpotifyTrackEntry(
            id = id,
            title = title,
            artists = artists.ifEmpty { listOf("Unknown Artist") },
            album = albumName,
            durationMs = durationMs,
            imageUrl = imageUrl,
            uri = uri.takeIf { it.isNotBlank() }
        )
    }

    fun parseSearchTracks(json: JSONObject): List<SpotifyTrackEntry> {
        val items = json.optJSONObject("data")
            ?.optJSONObject("searchV2")
            ?.optJSONObject("tracksV2")
            ?.optJSONArray("items")
            ?: return emptyList()
        val list = mutableListOf<SpotifyTrackEntry>()
        for (i in 0 until items.length()) {
            val wrapper = items.optJSONObject(i)?.optJSONObject("item") ?: continue
            val wrapperType = wrapper.optString("__typename", "")
            if (wrapperType.isNotBlank() && wrapperType != "TrackResponseWrapper") continue
            val trackData = wrapper.optJSONObject("data") ?: continue
            val dataType = trackData.optString("__typename", "")
            if (dataType.isNotBlank() && dataType != "Track") continue
            val wrapperUri = wrapper.optString("_uri", "").ifBlank { wrapper.optString("uri", "") }
            parseTrackData(trackData, wrapperUri)?.let(list::add)
        }
        return list
    }

    fun parseCanvasUrl(json: JSONObject): String? {
        return json.optJSONObject("data")
            ?.optJSONObject("trackUnion")
            ?.optJSONObject("canvas")
            ?.optString("url", "")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }
}

object SpotifyMatchScorer {
    private val FEAT_REGEX = Regex("\\((?:feat|ft)\\.?.*?\\)", RegexOption.IGNORE_CASE)
    private val REMIX_REMASTER_REGEX = Regex("\\(.*?(?:remaster|remix).*?\\)", RegexOption.IGNORE_CASE)
    private val BRACKET_REGEX = Regex("\\[.*?]")
    private val NON_ALNUM = Regex("[^a-z0-9\\s]")
    private val MULTI_SPACE = Regex("\\s+")

    fun normalize(raw: String): String = raw
        .lowercase()
        .replace(FEAT_REGEX, " ")
        .replace(REMIX_REMASTER_REGEX, " ")
        .replace(BRACKET_REGEX, " ")
        .replace(NON_ALNUM, " ")
        .replace(MULTI_SPACE, " ")
        .trim()

    private fun bigrams(s: String): Set<String> {
        if (s.length < 2) return if (s.isEmpty()) emptySet() else setOf(s)
        val out = HashSet<String>(s.length)
        for (i in 0 until s.length - 1) {
            out.add(s.substring(i, i + 2))
        }
        return out
    }

    fun diceSimilarity(a: String, b: String): Double {
        val na = normalize(a)
        val nb = normalize(b)
        if (na == nb) return 1.0
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        val ba = bigrams(na)
        val bb = bigrams(nb)
        var inter = 0
        ba.forEach { if (it in bb) inter++ }
        return (2.0 * inter) / (ba.size + bb.size).coerceAtLeast(1)
    }

    fun matchScore(spotify: SpotifyTrackEntry, candidate: TrackItem): Double {
        val titleSim = diceSimilarity(spotify.title, candidate.title)
        if (titleSim < 0.25) return 0.0
        val spArtist = spotify.artists.joinToString(" ")
        val artistSim = diceSimilarity(spArtist, candidate.artist)
        val durationScore = if (spotify.durationMs <= 0 || candidate.durationSeconds <= 0) {
            0.5
        } else {
            val diff = abs(spotify.durationMs / 1000 - candidate.durationSeconds)
            when {
                diff <= 2 -> 1.0
                diff <= 5 -> 0.8
                diff <= 10 -> 0.5
                diff <= 30 -> 0.2
                else -> 0.0
            }
        }
        return titleSim * 0.45 + artistSim * 0.35 + durationScore * 0.20
    }

    fun scoreTitleArtist(
        requestedTitle: String,
        requestedArtist: String,
        entry: SpotifyTrackEntry
    ): Double {
        val titleSim = diceSimilarity(requestedTitle, entry.title)
        if (titleSim < 0.40) return 0.0
        val cleanArtist = requestedArtist.trim()
        if (cleanArtist.isBlank()) return titleSim
        val artistSim = diceSimilarity(cleanArtist, entry.artists.joinToString(" "))
        return titleSim * 0.60 + artistSim * 0.40
    }
}

object SpotifyQueuePlanner {
    const val WINDOW_BEFORE = 10
    const val WINDOW_AFTER = 20
    const val PAGE_SIZE = 25

    data class QueueSlice(
        val initialWindow: List<SpotifyTrackEntry>,
        val startOffsetInWindow: Int,
        val remainingTracks: List<SpotifyTrackEntry>
    )

    fun sliceInitialWindow(
        tracks: List<SpotifyTrackEntry>,
        startIndex: Int,
        windowBefore: Int = WINDOW_BEFORE,
        windowAfter: Int = WINDOW_AFTER
    ): QueueSlice {
        if (tracks.isEmpty()) return QueueSlice(emptyList(), 0, emptyList())
        val safeStart = startIndex.coerceIn(0, tracks.lastIndex)
        val from = (safeStart - windowBefore).coerceAtLeast(0)
        val to = (safeStart + windowAfter).coerceAtMost(tracks.size)
        return QueueSlice(
            initialWindow = tracks.subList(from, to),
            startOffsetInWindow = safeStart - from,
            remainingTracks = tracks.subList(to, tracks.size)
        )
    }
}
