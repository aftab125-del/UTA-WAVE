package com.uta.wave.data.lyrics.providers

import com.uta.wave.data.innertube.LyricLine
import com.uta.wave.data.innertube.LyricsResult
import com.uta.wave.data.lyrics.KeylessLyricsProvider
import com.uta.wave.data.lyrics.LyricsParsers
import com.uta.wave.data.lyrics.LyricsQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import kotlin.math.abs

/**
 * SimpMusic synced & rich-synced community lyrics API (keyless, by YouTube videoId).
 */
class SimpMusicLyricsProvider(
    private val client: OkHttpClient = defaultClient(connectSec = 6L, readSec = 10L)
) : KeylessLyricsProvider {

    override val id: String = "SimpMusic"
    override val displayName: String = "SimpMusic"

    companion object {
        private const val PRIMARY_BASE = "https://api-lyrics.simpmusic.org/v1/"
        private const val FALLBACK_BASE = "https://vivi-yt-music-server.onrender.com/v1/"

        internal fun parseApiResponse(jsonBody: String, targetDurationSec: Int): LyricsResult? {
            if (jsonBody.isBlank()) return null
            return runCatching {
                val root = JSONObject(jsonBody)
                if (!root.optString("type", "").equals("success", ignoreCase = true)) return@runCatching null
                val data = root.optJSONArray("data") ?: return@runCatching null

                data class Candidate(
                    val durationSec: Int,
                    val richSync: String,
                    val synced: String,
                    val plain: String
                )

                val candidates = buildList {
                    for (i in 0 until data.length()) {
                        val obj = data.optJSONObject(i) ?: continue
                        val dur = obj.optInt("durationSeconds", 0)
                        val rich = obj.optString("richSyncLyrics", "").trim()
                        val syn = obj.optString("syncedLyrics", "").trim()
                        val pln = obj.optString("plainLyric", "").trim()
                        if (rich.isNotEmpty() || syn.isNotEmpty() || pln.isNotEmpty()) {
                            add(Candidate(dur, rich, syn, pln))
                        }
                    }
                }
                if (candidates.isEmpty()) return@runCatching null

                val filtered = if (targetDurationSec > 0) {
                    candidates.filter { it.durationSec <= 0 || abs(it.durationSec - targetDurationSec) <= 10 }
                        .ifEmpty { return@runCatching null }
                } else {
                    candidates
                }

                val best = if (targetDurationSec > 0 && filtered.size > 1) {
                    filtered.minByOrNull { abs(it.durationSec - targetDurationSec) } ?: filtered.first()
                } else {
                    filtered.first()
                }

                val chosenRaw = best.richSync.ifBlank { best.synced }.ifBlank { best.plain }
                LyricsParsers.buildLyricsResultFromRaw(chosenRaw, "SimpMusic")
            }.getOrNull()
        }
    }

    override suspend fun fetchLyrics(query: LyricsQuery): LyricsResult? = withContext(Dispatchers.IO) {
        val videoId = query.videoId?.takeIf {
            it.isNotBlank() && !it.startsWith("addon_") && !it.startsWith("mod_")
        } ?: return@withContext null

        fetchEndpoint(PRIMARY_BASE + videoId, query.durationSeconds)
            ?: fetchEndpoint(FALLBACK_BASE + videoId, query.durationSeconds)
    }

    private fun fetchEndpoint(url: String, durationSeconds: Int): LyricsResult? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", "SimpMusicLyrics/1.0")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                parseApiResponse(resp.body?.string().orEmpty(), durationSeconds)
            }
        }.getOrNull()
    }
}

/**
 * KuGou synced LRC lyrics provider (keyless, searches by hash/duration/keyword + strips credit lines).
 */
class KuGouLyricsProvider(
    private val client: OkHttpClient = defaultClient(connectSec = 6L, readSec = 10L)
) : KeylessLyricsProvider {

    override val id: String = "KuGou"
    override val displayName: String = "KuGou"

    companion object {
        private const val HEAD_CUT_LIMIT = 30
        private const val DURATION_TOLERANCE_SEC = 8
        private val ACCEPTED_REGEX = Regex("^\\[\\d{2}:\\d{2}\\.\\d{2,3}].*")
        private val CREDIT_REGEX = Regex(".+].+[:：].+")
        private val PARENS_STRIP = Regex("\\(.*?\\)|（.*?）|「.*?」|『.*?』|<.*?>|《.*?》|〈.*?〉|＜.*?＞")

        internal fun buildKeywordQuery(title: String, artist: String, album: String?): String {
            val cleanTitle = title.replace(PARENS_STRIP, "").trim()
            val cleanArtist = artist
                .replace(", ", "、")
                .replace(" & ", "、")
                .replace(".", "")
                .replace("和", "、")
                .replace(PARENS_STRIP, "")
                .trim()
            return buildString {
                append(cleanTitle)
                if (cleanArtist.isNotBlank()) {
                    append(" - ")
                    append(cleanArtist)
                }
                if (!album.isNullOrBlank()) {
                    append(" ")
                    append(album.trim())
                }
            }.trim()
        }

        internal fun decodeAndNormalizeLrc(base64Content: String): String {
            if (base64Content.isBlank()) return ""
            val decoded = runCatching {
                String(Base64.getDecoder().decode(base64Content.trim()), Charsets.UTF_8)
            }.getOrDefault("")
            if (decoded.isBlank()) return ""
            return normalizeKuGouLrc(decoded)
        }

        internal fun normalizeKuGouLrc(rawLrc: String): String {
            val accepted = rawLrc.lines()
                .map { it.trim() }
                .filter { ACCEPTED_REGEX.matches(it) }
            if (accepted.isEmpty()) return ""

            var headCut = 0
            var nonCreditStreak = 0
            val headLimit = minOf(HEAD_CUT_LIMIT, accepted.size / 2)
            for (i in 0 until headLimit) {
                if (CREDIT_REGEX.matches(accepted[i])) {
                    headCut = i + 1
                    nonCreditStreak = 0
                } else {
                    nonCreditStreak++
                    if (nonCreditStreak >= 2) break
                }
            }
            val afterHead = accepted.drop(headCut)
            if (afterHead.isEmpty()) return ""

            var tailCut = 0
            var tailNonCreditStreak = 0
            val tailLimit = minOf(HEAD_CUT_LIMIT, afterHead.size / 2)
            for (i in 0 until tailLimit) {
                if (CREDIT_REGEX.matches(afterHead[afterHead.lastIndex - i])) {
                    tailCut = i + 1
                    tailNonCreditStreak = 0
                } else {
                    tailNonCreditStreak++
                    if (tailNonCreditStreak >= 2) break
                }
            }
            return afterHead.dropLast(tailCut).joinToString("\n")
        }
    }

    override suspend fun fetchLyrics(query: LyricsQuery): LyricsResult? = withContext(Dispatchers.IO) {
        if (query.title.isBlank()) return@withContext null
        val keyword = buildKeywordQuery(query.title, query.artist, query.album)
        if (keyword.isBlank()) return@withContext null

        val candidate = findCandidate(keyword, query.durationSeconds) ?: return@withContext null
        val base64Content = downloadCandidateContent(candidate.first, candidate.second) ?: return@withContext null
        val normalizedLrc = decodeAndNormalizeLrc(base64Content)
        if (normalizedLrc.isBlank()) return@withContext null
        LyricsParsers.buildLyricsResultFromRaw(normalizedLrc, "KuGou")
    }

    private fun findCandidate(keyword: String, durationSeconds: Int): Pair<Long, String>? {
        val songSearchUrl = "https://mobileservice.kugou.com/api/v3/search/song".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("version", "9108")
            ?.addQueryParameter("plat", "0")
            ?.addQueryParameter("pagesize", "8")
            ?.addQueryParameter("showtype", "0")
            ?.addQueryParameter("keyword", keyword)
            ?.build()

        if (songSearchUrl != null) {
            val songHashes = runCatching {
                client.newCall(Request.Builder().url(songSearchUrl).get().build()).execute().use { resp ->
                    if (!resp.isSuccessful) emptyList()
                    else {
                        val info = JSONObject(resp.body?.string().orEmpty())
                            .optJSONObject("data")?.optJSONArray("info") ?: JSONArray()
                        buildList {
                            for (i in 0 until info.length()) {
                                val obj = info.optJSONObject(i) ?: continue
                                val dur = obj.optInt("duration", 0)
                                val hash = obj.optString("hash", "").trim()
                                if (hash.isNotBlank() && (durationSeconds <= 0 || abs(dur - durationSeconds) <= DURATION_TOLERANCE_SEC)) {
                                    add(hash)
                                }
                            }
                        }
                    }
                }
            }.getOrDefault(emptyList())

            for (hash in songHashes) {
                searchCandidates("hash", hash, null)?.let { return it }
            }
        }

        return searchCandidates("keyword", keyword, durationSeconds.takeIf { it > 0 }?.times(1000))
    }

    private fun searchCandidates(paramName: String, paramValue: String, durationMs: Int?): Pair<Long, String>? {
        val url = "https://lyrics.kugou.com/search".toHttpUrlOrNull()?.newBuilder()?.apply {
            addQueryParameter("ver", "1")
            addQueryParameter("man", "yes")
            addQueryParameter("client", "pc")
            if (durationMs != null) addQueryParameter("duration", durationMs.toString())
            addQueryParameter(paramName, paramValue)
        }?.build() ?: return null

        return runCatching {
            client.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val candidates = JSONObject(resp.body?.string().orEmpty()).optJSONArray("candidates") ?: return@runCatching null
                val first = candidates.optJSONObject(0) ?: return@runCatching null
                val id = first.optLong("id", 0L)
                val accessKey = first.optString("accesskey", "").trim()
                if (id > 0L && accessKey.isNotBlank()) id to accessKey else null
            }
        }.getOrNull()
    }

    private fun downloadCandidateContent(id: Long, accessKey: String): String? {
        val url = "https://lyrics.kugou.com/download".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("fmt", "lrc")
            ?.addQueryParameter("charset", "utf8")
            ?.addQueryParameter("client", "pc")
            ?.addQueryParameter("ver", "1")
            ?.addQueryParameter("id", id.toString())
            ?.addQueryParameter("accesskey", accessKey)
            ?.build() ?: return null

        return runCatching {
            client.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                JSONObject(resp.body?.string().orEmpty()).optString("content", "").ifBlank { null }
            }
        }.getOrNull()
    }
}

/**
 * YouTube Timed-Text / Transcript subtitle lyrics provider (keyless via InnerTube WEB get_transcript).
 */
class YouTubeSubtitleLyricsProvider(
    private val client: OkHttpClient = defaultClient(connectSec = 6L, readSec = 10L)
) : KeylessLyricsProvider {

    override val id: String = "YouTubeSubtitle"
    override val displayName: String = "YouTube Subtitles"

    companion object {
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val TRANSCRIPT_URL = "https://music.youtube.com/youtubei/v1/get_transcript"

        internal fun encodeTranscriptParams(videoId: String): String {
            val raw = "\n${11.toChar()}$videoId".toByteArray(Charsets.UTF_8)
            return Base64.getEncoder().encodeToString(raw)
        }

        internal fun parseTranscriptJson(jsonBody: String): LyricsResult? {
            if (jsonBody.isBlank()) return null
            return runCatching {
                val root = JSONObject(jsonBody)
                val actions = root.optJSONArray("actions") ?: return@runCatching null
                val action0 = actions.optJSONObject(0) ?: return@runCatching null
                val cueGroups = action0.optJSONObject("updateEngagementPanelAction")
                    ?.optJSONObject("content")
                    ?.optJSONObject("transcriptRenderer")
                    ?.optJSONObject("body")
                    ?.optJSONObject("transcriptBodyRenderer")
                    ?.optJSONArray("cueGroups") ?: return@runCatching null

                val lines = buildList {
                    for (i in 0 until cueGroups.length()) {
                        val cues = cueGroups.optJSONObject(i)
                            ?.optJSONObject("transcriptCueGroupRenderer")
                            ?.optJSONArray("cues") ?: continue
                        val cueRenderer = cues.optJSONObject(0)?.optJSONObject("transcriptCueRenderer") ?: continue
                        val startMs = cueRenderer.optString("startOffsetMs", "0").toLongOrNull() ?: continue
                        val simpleText = cueRenderer.optJSONObject("cue")?.optString("simpleText", "")
                            ?.trim('♪', ' ')
                            .orEmpty()
                        if (simpleText.isNotBlank()) {
                            add(LyricLine(timestampMs = startMs.coerceAtLeast(0L), text = simpleText))
                        }
                    }
                }.sortedBy { it.timestampMs }

                if (lines.isEmpty()) return@runCatching null
                LyricsResult(
                    lines = lines,
                    isSynced = true,
                    plainText = lines.joinToString("\n") { it.text },
                    provider = "YouTubeSubtitle",
                    hasWordSync = false
                )
            }.getOrNull()
        }
    }

    override suspend fun fetchLyrics(query: LyricsQuery): LyricsResult? = withContext(Dispatchers.IO) {
        val videoId = query.videoId?.takeIf {
            it.isNotBlank() && !it.startsWith("addon_") && !it.startsWith("mod_")
        } ?: return@withContext null

        val payload = JSONObject().apply {
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "WEB")
                    put("clientVersion", "2.20250312.04.00")
                    put("hl", "en")
                    put("gl", "US")
                })
            })
            put("params", encodeTranscriptParams(videoId))
        }.toString()

        runCatching {
            val req = Request.Builder()
                .url(TRANSCRIPT_URL)
                .header("Content-Type", "application/json")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36")
                .post(payload.toRequestBody(JSON_TYPE))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                parseTranscriptJson(resp.body?.string().orEmpty())
            }
        }.getOrNull()
    }
}

/**
 * YouTube Music official Lyrics tab provider (keyless via InnerTube WEB_REMIX next -> browse).
 */
class YouTubeMusicLyricsProvider(
    private val client: OkHttpClient = defaultClient(connectSec = 6L, readSec = 10L)
) : KeylessLyricsProvider {

    override val id: String = "YouTubeMusic"
    override val displayName: String = "YouTube Music"

    companion object {
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val NEXT_URL = "https://music.youtube.com/youtubei/v1/next"
        private const val BROWSE_URL = "https://music.youtube.com/youtubei/v1/browse"

        internal fun extractLyricsBrowseId(nextJson: String): String? {
            if (nextJson.isBlank()) return null
            return runCatching {
                val root = JSONObject(nextJson)
                val tabs = root.optJSONObject("contents")
                    ?.optJSONObject("singleColumnMusicWatchNextResultsRenderer")
                    ?.optJSONObject("tabbedRenderer")
                    ?.optJSONObject("watchNextTabbedResultsRenderer")
                    ?.optJSONArray("tabs") ?: return@runCatching null

                for (i in 0 until tabs.length()) {
                    val tabRenderer = tabs.optJSONObject(i)?.optJSONObject("tabRenderer") ?: continue
                    val browseId = tabRenderer.optJSONObject("endpoint")
                        ?.optJSONObject("browseEndpoint")
                        ?.optString("browseId", "")
                        .orEmpty()
                    val title = tabRenderer.optString("title", "")
                    if (browseId.startsWith("MPLYt") || (title.equals("Lyrics", ignoreCase = true) && browseId.isNotBlank())) {
                        return@runCatching browseId
                    }
                }
                null
            }.getOrNull()
        }

        internal fun parseBrowseLyricsJson(browseJson: String): LyricsResult? {
            if (browseJson.isBlank()) return null
            return runCatching {
                val root = JSONObject(browseJson)
                val contents = root.optJSONObject("contents")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents") ?: return@runCatching null

                for (i in 0 until contents.length()) {
                    val shelf = contents.optJSONObject(i)?.optJSONObject("musicDescriptionShelfRenderer") ?: continue
                    val runs = shelf.optJSONObject("description")?.optJSONArray("runs") ?: continue
                    val raw = buildString {
                        for (r in 0 until runs.length()) {
                            append(runs.optJSONObject(r)?.optString("text", "").orEmpty())
                        }
                    }.trim()
                    if (raw.isNotBlank()) {
                        return@runCatching LyricsParsers.buildLyricsResultFromRaw(raw, "YouTubeMusic")
                    }
                }
                null
            }.getOrNull()
        }
    }

    override suspend fun fetchLyrics(query: LyricsQuery): LyricsResult? = withContext(Dispatchers.IO) {
        val videoId = query.videoId?.takeIf {
            it.isNotBlank() && !it.startsWith("addon_") && !it.startsWith("mod_")
        } ?: return@withContext null

        val webRemixContext = JSONObject().apply {
            put("client", JSONObject().apply {
                put("clientName", "WEB_REMIX")
                put("clientVersion", "1.20260213.01.00")
                put("hl", "en")
                put("gl", "US")
            })
        }

        val nextPayload = JSONObject().apply {
            put("context", webRemixContext)
            put("videoId", videoId)
        }.toString()

        val browseId = runCatching {
            val req = Request.Builder()
                .url(NEXT_URL)
                .header("Content-Type", "application/json")
                .header("Origin", "https://music.youtube.com")
                .header("Referer", "https://music.youtube.com/")
                .post(nextPayload.toRequestBody(JSON_TYPE))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else extractLyricsBrowseId(resp.body?.string().orEmpty())
            }
        }.getOrNull() ?: return@withContext null

        val browsePayload = JSONObject().apply {
            put("context", webRemixContext)
            put("browseId", browseId)
        }.toString()

        runCatching {
            val req = Request.Builder()
                .url(BROWSE_URL)
                .header("Content-Type", "application/json")
                .header("Origin", "https://music.youtube.com")
                .header("Referer", "https://music.youtube.com/")
                .post(browsePayload.toRequestBody(JSON_TYPE))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else parseBrowseLyricsJson(resp.body?.string().orEmpty())
            }
        }.getOrNull()
    }
}
