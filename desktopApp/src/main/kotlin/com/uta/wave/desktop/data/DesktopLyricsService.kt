package com.uta.wave.desktop.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Multi-provider word-synced lyrics engine for UTA-wave Desktop.
 * Cascades across BetterLyrics (TTML), YouLyPlus/KPoe, SimpMusic, LRCLIB, KuGou, and YouTube Music,
 * ranking Word-synced > Line-synced > Plain, with local disk & memory caching.
 */
class DesktopLyricsService {

    companion object {
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val LRCLIB_API_URL = "https://lrclib.net/api/get"
        private const val LRCLIB_SEARCH_URL = "https://lrclib.net/api/search"
        private const val BETTER_LYRICS_URL = "https://lyrics-api.boidu.dev/getLyrics"
        private const val SIMPMUSIC_PRIMARY = "https://api-lyrics.simpmusic.org/v1/"
        private const val KUGOU_SONG_SEARCH = "https://mobileservice.kugou.com/api/v3/search/song"
        private const val KUGOU_SEARCH = "https://lyrics.kugou.com/search"
        private const val KUGOU_DOWNLOAD = "https://lyrics.kugou.com/download"
        private val KPOE_SERVERS = listOf(
            "https://lyricsplus.prjktla.my.id",
            "https://lyricsplus.atomix.one",
            "https://lyricsplus.binimum.org",
            "https://lyricsplus-seven.vercel.app"
        )
        private val memCache = ConcurrentHashMap<String, DesktopLyricsData>()

        private fun cacheDir(): File {
            val localAppData = System.getenv("LOCALAPPDATA")
                ?: (System.getProperty("user.home") + File.separator + "AppData" + File.separator + "Local")
            val dir = File(localAppData, "UTA-wave${File.separator}lyrics_cache")
            if (!dir.exists()) dir.mkdirs()
            return dir
        }

        private fun cacheFileFor(key: String): File {
            val hash = MessageDigest.getInstance("SHA-256")
                .digest(key.toByteArray(Charsets.UTF_8))
                .take(16)
                .joinToString("") { "%02x".format(it) }
            return File(cacheDir(), "$hash.json")
        }
    }

    private val fastClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    private fun rank(data: DesktopLyricsData?): Int = when {
        data == null || data.lines.isEmpty() -> 0
        data.hasWordSync -> 3
        data.isSynced -> 2
        else -> 1
    }

    suspend fun getLyrics(
        title: String,
        artist: String,
        durationSeconds: Int = 0,
        videoId: String? = null,
        album: String? = null
    ): DesktopLyricsData = withContext(Dispatchers.IO) {
        if (title.isBlank()) return@withContext emptyLyrics()

        val (cleanTitle, cleanArtist) = DesktopLyricsTranslator.cleanQuery(title, artist)
        val cacheKey = "${cleanTitle.lowercase(Locale.ROOT)}|${cleanArtist.lowercase(Locale.ROOT)}|${videoId.orEmpty()}"
        memCache[cacheKey]?.let { return@withContext it }

        val diskFile = cacheFileFor(cacheKey)
        readDiskCache(diskFile)?.let { cached ->
            memCache[cacheKey] = cached
            return@withContext cached
        }

        var best: DesktopLyricsData? = null
        fun consider(cand: DesktopLyricsData?) {
            if (rank(cand) > rank(best)) best = cand
        }

        // Phase 1: Word-synced providers (BetterLyrics + YouLyPlus + SimpMusic)
        consider(fetchBetterLyrics(cleanTitle, cleanArtist, album, durationSeconds))
        if (rank(best) >= 3) return@withContext finishAndCache(cacheKey, diskFile, best!!)

        consider(fetchYouLyPlus(cleanTitle, cleanArtist, album, durationSeconds, videoId))
        if (rank(best) >= 3) return@withContext finishAndCache(cacheKey, diskFile, best!!)

        if (!videoId.isNullOrBlank() && !videoId.startsWith("addon_")) {
            consider(fetchSimpMusic(videoId, durationSeconds))
            if (rank(best) >= 3) return@withContext finishAndCache(cacheKey, diskFile, best!!)
        }

        // Phase 2: Fast Synced providers (LRCLIB exact + search)
        consider(fetchLrcLibExact(cleanTitle, cleanArtist, durationSeconds))
        if (rank(best) >= 2) return@withContext finishAndCache(cacheKey, diskFile, best!!)

        consider(fetchLrcLibSearch(cleanTitle, cleanArtist, durationSeconds))
        if (rank(best) >= 2) return@withContext finishAndCache(cacheKey, diskFile, best!!)

        // Phase 3: KuGou & YouTube Music Official Fallback
        consider(fetchKuGou(cleanTitle, cleanArtist, durationSeconds))
        if (rank(best) >= 2) return@withContext finishAndCache(cacheKey, diskFile, best!!)

        if (!videoId.isNullOrBlank() && !videoId.startsWith("addon_")) {
            consider(fetchYouTubeMusicLyrics(videoId))
        }

        val resolved = best ?: emptyLyrics()
        if (resolved.lines.isNotEmpty()) {
            finishAndCache(cacheKey, diskFile, resolved)
        } else {
            resolved
        }
    }

    private fun finishAndCache(key: String, diskFile: File, data: DesktopLyricsData): DesktopLyricsData {
        memCache[key] = data
        writeDiskCache(diskFile, data)
        return data
    }

    private fun fetchBetterLyrics(title: String, artist: String, album: String?, durationSec: Int): DesktopLyricsData? {
        val url = BETTER_LYRICS_URL.toHttpUrlOrNull()?.newBuilder()?.apply {
            addQueryParameter("s", title)
            addQueryParameter("a", artist)
            if (durationSec > 0) addQueryParameter("d", durationSec.toString())
            if (!album.isNullOrBlank()) addQueryParameter("al", album)
        }?.build() ?: return null

        return runCatching {
            fastClient.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val ttml = JSONObject(resp.body?.string().orEmpty()).optString("ttml", "").trim()
                if (ttml.isBlank()) return@runCatching null
                DesktopLyricsParsers.buildLyricsResultFromRaw(ttml, "BetterLyrics")
            }
        }.getOrNull()
    }

    private suspend fun fetchYouLyPlus(
        title: String,
        artist: String,
        album: String?,
        durationSec: Int,
        videoId: String?
    ): DesktopLyricsData? {
        val raceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val deferreds = KPOE_SERVERS.map { srv ->
            raceScope.async {
                val url = "$srv/v2/lyrics/get".toHttpUrlOrNull()?.newBuilder()?.apply {
                    addQueryParameter("title", title)
                    addQueryParameter("artist", artist)
                    if (durationSec > 0) addQueryParameter("duration", durationSec.toString())
                    if (!album.isNullOrBlank()) addQueryParameter("album", album)
                    if (!videoId.isNullOrBlank() && !videoId.startsWith("addon_")) addQueryParameter("id", videoId)
                }?.build() ?: return@async null

                runCatching {
                    fastClient.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                        if (!resp.isSuccessful) return@runCatching null
                        parseYouLyPlusResponse(resp.body?.string().orEmpty())
                    }
                }.getOrNull()
            }
        }
        return try {
            val pending = deferreds.toMutableList()
            while (pending.isNotEmpty()) {
                val hit = select { pending.forEach { d -> d.onAwait { d to it } } }
                pending.remove(hit.first)
                if (hit.second != null && hit.second!!.lines.isNotEmpty()) {
                    return hit.second
                }
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            raceScope.coroutineContext.cancelChildren()
        }
    }

    private fun parseYouLyPlusResponse(jsonBody: String): DesktopLyricsData? {
        if (jsonBody.isBlank()) return null
        return runCatching {
            val root = JSONObject(jsonBody)
            val synced = root.optString("syncedLyrics", "").trim()
            if (synced.isNotBlank()) {
                DesktopLyricsParsers.buildLyricsResultFromRaw(synced, "YouLyPlus")?.let { return@runCatching it }
            }
            val arr = root.optJSONArray("lyrics")
            if (arr != null && arr.length() > 0) {
                val lines = buildList {
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val lineTimeMs = item.optLong("time", 0L).coerceAtLeast(0L)
                        val sylArr = item.optJSONArray("syllabus")
                        val words = mutableListOf<DesktopWordTimestamp>()
                        var isBg = false
                        if (sylArr != null && sylArr.length() > 0) {
                            val buf = StringBuilder()
                            var wStart = lineTimeMs
                            var wEnd = lineTimeMs
                            fun flush() {
                                val t = buf.toString().trim()
                                if (t.isNotEmpty()) words += DesktopWordTimestamp(t, wStart, maxOf(wEnd, wStart + 50L))
                                buf.clear()
                            }
                            for (s in 0 until sylArr.length()) {
                                val syl = sylArr.optJSONObject(s) ?: continue
                                if (syl.optBoolean("isBackground", false)) isBg = true
                                val txt = syl.optString("text", "")
                                val st = syl.optLong("time", lineTimeMs)
                                val dur = syl.optLong("duration", 150L).coerceAtLeast(40L)
                                if (txt.startsWith(" ")) flush()
                                if (buf.isEmpty()) wStart = st
                                buf.append(txt)
                                wEnd = st + dur
                                if (txt.endsWith(" ")) flush()
                            }
                            flush()
                        }
                        val display = if (words.isNotEmpty()) words.joinToString(" ") { it.text } else item.optString("text", "").trim()
                        if (display.isNotBlank()) {
                            add(DesktopLyricLine(timestampMs = lineTimeMs, text = display, words = words, isBackground = isBg))
                        }
                    }
                }
                if (lines.isNotEmpty()) {
                    return@runCatching DesktopLyricsData(
                        lines = lines,
                        isSynced = true,
                        plainText = lines.joinToString("\n") { it.text },
                        sourceProvider = "YouLyPlus",
                        hasWordSync = lines.any { it.words.isNotEmpty() }
                    )
                }
            }
            val plain = root.optString("plainLyrics", "").trim()
            if (plain.isNotBlank()) DesktopLyricsParsers.buildLyricsResultFromRaw(plain, "YouLyPlus") else null
        }.getOrNull()
    }

    private fun fetchSimpMusic(videoId: String, targetDurationSec: Int): DesktopLyricsData? {
        return runCatching {
            val req = Request.Builder()
                .url("$SIMPMUSIC_PRIMARY$videoId")
                .header("Accept", "application/json")
                .header("User-Agent", "SimpMusicLyrics/1.0")
                .get()
                .build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val root = JSONObject(resp.body?.string().orEmpty())
                if (!root.optString("type", "").equals("success", ignoreCase = true)) return@runCatching null
                val data = root.optJSONArray("data") ?: return@runCatching null
                data class Cand(val dur: Int, val raw: String)
                val list = buildList {
                    for (i in 0 until data.length()) {
                        val obj = data.optJSONObject(i) ?: continue
                        val raw = obj.optString("richSyncLyrics", "").trim()
                            .ifBlank { obj.optString("syncedLyrics", "").trim() }
                            .ifBlank { obj.optString("plainLyric", "").trim() }
                        if (raw.isNotEmpty()) add(Cand(obj.optInt("durationSeconds", 0), raw))
                    }
                }
                val filtered = if (targetDurationSec > 0) {
                    list.filter { it.dur <= 0 || abs(it.dur - targetDurationSec) <= 12 }
                } else list
                val best = filtered.minByOrNull { abs(it.dur - targetDurationSec) } ?: return@runCatching null
                DesktopLyricsParsers.buildLyricsResultFromRaw(best.raw, "SimpMusic")
            }
        }.getOrNull()
    }

    private fun fetchLrcLibExact(title: String, artist: String, durationSeconds: Int): DesktopLyricsData? {
        return runCatching {
            val encodedTrack = URLEncoder.encode(title, "UTF-8")
            val encodedArtist = URLEncoder.encode(artist, "UTF-8")
            val url = buildString {
                append("$LRCLIB_API_URL?track_name=$encodedTrack&artist_name=$encodedArtist")
                if (durationSeconds > 0) append("&duration=$durationSeconds")
            }
            fastClient.newCall(Request.Builder().url(url).header("User-Agent", "UTA-WAVE-Desktop/1.0").build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                parseLrcLibObject(JSONObject(resp.body?.string().orEmpty()))
            }
        }.getOrNull()
    }

    private fun fetchLrcLibSearch(title: String, artist: String, durationSeconds: Int): DesktopLyricsData? {
        return runCatching {
            val query = URLEncoder.encode("$title $artist".trim(), "UTF-8")
            fastClient.newCall(Request.Builder().url("$LRCLIB_SEARCH_URL?q=$query").header("User-Agent", "UTA-WAVE-Desktop/1.0").build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val arr = JSONArray(resp.body?.string().orEmpty())
                val bestObj = (0 until arr.length())
                    .mapNotNull { arr.optJSONObject(it) }
                    .filter { it.optString("syncedLyrics").isNotBlank() || it.optString("plainLyrics").isNotBlank() }
                    .sortedWith(
                        compareByDescending<JSONObject> { it.optString("syncedLyrics").isNotBlank() }
                            .thenBy { obj ->
                                val d = obj.optInt("duration", 0)
                                if (durationSeconds > 0 && d > 0) abs(d - durationSeconds) else 0
                            }
                    )
                    .firstOrNull() ?: return@runCatching null
                parseLrcLibObject(bestObj)
            }
        }.getOrNull()
    }

    private fun parseLrcLibObject(json: JSONObject): DesktopLyricsData? {
        val synced = json.optString("syncedLyrics", "").trim()
        val plain = json.optString("plainLyrics", "").trim()
        if (synced.isNotBlank()) {
            DesktopLyricsParsers.buildLyricsResultFromRaw(synced, "LRCLIB")?.let { return it }
        }
        if (plain.isNotBlank()) {
            return DesktopLyricsParsers.buildLyricsResultFromRaw(plain, "LRCLIB")
        }
        return null
    }

    private fun fetchKuGou(title: String, artist: String, durationSeconds: Int): DesktopLyricsData? {
        return runCatching {
            val kw = "$title $artist".trim()
            val songUrl = KUGOU_SONG_SEARCH.toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("version", "9108")
                ?.addQueryParameter("plat", "0")
                ?.addQueryParameter("pagesize", "6")
                ?.addQueryParameter("showtype", "0")
                ?.addQueryParameter("keyword", kw)
                ?.build() ?: return@runCatching null

            val hashes = fastClient.newCall(Request.Builder().url(songUrl).build()).execute().use { resp ->
                if (!resp.isSuccessful) emptyList() else {
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONObject("data")?.optJSONArray("info") ?: JSONArray()
                    (0 until arr.length()).mapNotNull { i ->
                        val o = arr.optJSONObject(i) ?: return@mapNotNull null
                        val d = o.optInt("duration", 0)
                        val h = o.optString("hash", "").trim()
                        if (h.isNotBlank() && (durationSeconds <= 0 || abs(d - durationSeconds) <= 12)) h else null
                    }
                }
            }

            var cand: Pair<Long, String>? = null
            for (h in hashes) {
                cand = kugouSearchCand("hash", h, null)
                if (cand != null) break
            }
            if (cand == null) {
                cand = kugouSearchCand("keyword", kw, durationSeconds.takeIf { it > 0 }?.times(1000))
            }
            val (id, key) = cand ?: return@runCatching null

            val dlUrl = KUGOU_DOWNLOAD.toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("fmt", "lrc")
                ?.addQueryParameter("charset", "utf8")
                ?.addQueryParameter("client", "pc")
                ?.addQueryParameter("ver", "1")
                ?.addQueryParameter("id", id.toString())
                ?.addQueryParameter("accesskey", key)
                ?.build() ?: return@runCatching null

            val contentB64 = fastClient.newCall(Request.Builder().url(dlUrl).build()).execute().use { resp ->
                if (!resp.isSuccessful) null else JSONObject(resp.body?.string().orEmpty()).optString("content", "").ifBlank { null }
            } ?: return@runCatching null

            val decoded = String(Base64.getDecoder().decode(contentB64), Charsets.UTF_8)
            DesktopLyricsParsers.buildLyricsResultFromRaw(decoded, "KuGou")
        }.getOrNull()
    }

    private fun kugouSearchCand(param: String, value: String, durMs: Int?): Pair<Long, String>? {
        val url = KUGOU_SEARCH.toHttpUrlOrNull()?.newBuilder()?.apply {
            addQueryParameter("ver", "1")
            addQueryParameter("man", "yes")
            addQueryParameter("client", "pc")
            if (durMs != null) addQueryParameter("duration", durMs.toString())
            addQueryParameter(param, value)
        }?.build() ?: return null
        return runCatching {
            fastClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val first = JSONObject(resp.body?.string().orEmpty()).optJSONArray("candidates")?.optJSONObject(0) ?: return@runCatching null
                val id = first.optLong("id", 0L)
                val key = first.optString("accesskey", "").trim()
                if (id > 0L && key.isNotBlank()) id to key else null
            }
        }.getOrNull()
    }

    private fun fetchYouTubeMusicLyrics(videoId: String): DesktopLyricsData? {
        return runCatching {
            val ctx = JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "WEB_REMIX")
                    put("clientVersion", "1.20260213.01.00")
                    put("hl", "en")
                    put("gl", "US")
                })
            }
            val nextReq = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/next")
                .header("Content-Type", "application/json")
                .header("Origin", "https://music.youtube.com")
                .post(JSONObject().apply { put("context", ctx); put("videoId", videoId) }.toString().toRequestBody(JSON_TYPE))
                .build()
            val nextBody = fastClient.newCall(nextReq).execute().use { if (it.isSuccessful) it.body?.string().orEmpty() else "" }
            val tabs = JSONObject(nextBody).optJSONObject("contents")
                ?.optJSONObject("singleColumnMusicWatchNextResultsRenderer")
                ?.optJSONObject("tabbedRenderer")
                ?.optJSONObject("watchNextTabbedResultsRenderer")
                ?.optJSONArray("tabs") ?: return@runCatching null
            var browseId: String? = null
            for (i in 0 until tabs.length()) {
                val tr = tabs.optJSONObject(i)?.optJSONObject("tabRenderer") ?: continue
                val bid = tr.optJSONObject("endpoint")?.optJSONObject("browseEndpoint")?.optString("browseId", "").orEmpty()
                if (bid.startsWith("MPLYt")) { browseId = bid; break }
            }
            if (browseId.isNullOrBlank()) return@runCatching null
            val browseReq = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/browse")
                .header("Content-Type", "application/json")
                .header("Origin", "https://music.youtube.com")
                .post(JSONObject().apply { put("context", ctx); put("browseId", browseId) }.toString().toRequestBody(JSON_TYPE))
                .build()
            val browseBody = fastClient.newCall(browseReq).execute().use { if (it.isSuccessful) it.body?.string().orEmpty() else "" }
            val contents = JSONObject(browseBody).optJSONObject("contents")?.optJSONObject("sectionListRenderer")?.optJSONArray("contents") ?: return@runCatching null
            for (i in 0 until contents.length()) {
                val runs = contents.optJSONObject(i)?.optJSONObject("musicDescriptionShelfRenderer")?.optJSONObject("description")?.optJSONArray("runs") ?: continue
                val raw = (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text", "").orEmpty() }.trim()
                if (raw.isNotBlank()) return@runCatching DesktopLyricsParsers.buildLyricsResultFromRaw(raw, "YouTube Music")
            }
            null
        }.getOrNull()
    }

    private fun readDiskCache(file: File): DesktopLyricsData? {
        if (!file.exists() || file.length() < 16L) return null
        return runCatching {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            val isSynced = obj.optBoolean("isSynced", false)
            val hasWordSync = obj.optBoolean("hasWordSync", false)
            val provider = obj.optString("sourceProvider", "Cache")
            val plain = obj.optString("plainText", "")
            val arr = obj.optJSONArray("lines") ?: JSONArray()
            val lines = buildList {
                for (i in 0 until arr.length()) {
                    val l = arr.optJSONObject(i) ?: continue
                    val wArr = l.optJSONArray("words")
                    val words = if (wArr != null) {
                        (0 until wArr.length()).mapNotNull { w ->
                            val wo = wArr.optJSONObject(w) ?: return@mapNotNull null
                            DesktopWordTimestamp(wo.optString("t"), wo.optLong("s"), wo.optLong("e"))
                        }
                    } else emptyList()
                    add(
                        DesktopLyricLine(
                            timestampMs = l.optLong("ts"),
                            text = l.optString("text"),
                            words = words,
                            agent = l.optString("agent", "").ifBlank { null },
                            isBackground = l.optBoolean("bg", false)
                        )
                    )
                }
            }
            if (lines.isEmpty()) null else DesktopLyricsData(lines, isSynced, plain, provider, hasWordSync)
        }.getOrNull()
    }

    private fun writeDiskCache(file: File, data: DesktopLyricsData) {
        runCatching {
            val obj = JSONObject().apply {
                put("isSynced", data.isSynced)
                put("hasWordSync", data.hasWordSync)
                put("sourceProvider", data.sourceProvider)
                put("plainText", data.plainText)
                put("lines", JSONArray().apply {
                    data.lines.forEach { l ->
                        put(JSONObject().apply {
                            put("ts", l.timestampMs)
                            put("text", l.text)
                            if (!l.agent.isNullOrBlank()) put("agent", l.agent)
                            if (l.isBackground) put("bg", true)
                            if (l.words.isNotEmpty()) {
                                put("words", JSONArray().apply {
                                    l.words.forEach { w ->
                                        put(JSONObject().apply { put("t", w.text); put("s", w.startMs); put("e", w.endMs) })
                                    }
                                })
                            }
                        })
                    }
                })
            }
            file.writeText(obj.toString(), Charsets.UTF_8)
        }
    }

    private fun emptyLyrics() = DesktopLyricsData(
        lines = emptyList(),
        isSynced = false,
        plainText = "No lyrics found for this track.",
        sourceProvider = "None",
        hasWordSync = false
    )
}
