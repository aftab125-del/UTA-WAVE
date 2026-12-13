package com.uta.wave.data.lyrics.providers

import com.uta.wave.data.innertube.LyricLine
import com.uta.wave.data.innertube.LyricsResult
import com.uta.wave.data.innertube.WordTimestamp
import com.uta.wave.data.lyrics.KeylessLyricsProvider
import com.uta.wave.data.lyrics.LyricsParsers
import com.uta.wave.data.lyrics.LyricsQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * YouLyPlus / KPoe multi-mirror syllable-synced provider (no API key required).
 */
class YouLyPlusLyricsProvider(
    private val client: OkHttpClient = defaultClient(connectSec = 4L, readSec = 8L)
) : KeylessLyricsProvider {

    override val id: String = "YouLyPlus"
    override val displayName: String = "YouLyPlus"

    companion object {
        private val BASE_SERVERS = listOf(
            "https://lyricsplus.prjktla.my.id",
            "https://lyricsplus.atomix.one",
            "https://lyricsplus.binimum.org",
            "https://lyricsplus.prjktla.workers.dev",
            "https://lyricsplus-seven.vercel.app",
            "https://lyrics-plus-backend.vercel.app"
        )
        private val lastWorkingServer = AtomicReference<String?>(null)

        internal fun parseKpoeResponse(jsonBody: String): LyricsResult? {
            if (jsonBody.isBlank()) return null
            return runCatching {
                val root = JSONObject(jsonBody)
                val synced = root.optString("syncedLyrics", "").trim()
                if (synced.isNotBlank()) {
                    LyricsParsers.buildLyricsResultFromRaw(synced, "YouLyPlus")?.let { return@runCatching it }
                }

                val lyricsArr = root.optJSONArray("lyrics")
                if (lyricsArr != null && lyricsArr.length() > 0) {
                    val lines = parseKpoeLinesArray(lyricsArr)
                    if (lines.isNotEmpty()) {
                        return@runCatching LyricsResult(
                            lines = lines,
                            isSynced = true,
                            plainText = lines.joinToString("\n") { it.text },
                            provider = "YouLyPlus",
                            hasWordSync = lines.any { it.words.isNotEmpty() }
                        )
                    }
                }

                val plain = root.optString("plainLyrics", "").trim()
                if (plain.isNotBlank()) {
                    return@runCatching LyricsParsers.buildLyricsResultFromRaw(plain, "YouLyPlus")
                }
                null
            }.getOrNull()
        }

        private fun parseKpoeLinesArray(arr: JSONArray): List<LyricLine> = buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val lineTimeMs = item.optLong("time", 0L).coerceAtLeast(0L)
                val sylArr = item.optJSONArray("syllabus")
                val words = mutableListOf<WordTimestamp>()
                var isBg = false

                if (sylArr != null && sylArr.length() > 0) {
                    val wordBuf = StringBuilder()
                    var wordStartMs = lineTimeMs
                    var wordEndMs = lineTimeMs

                    fun flushWord() {
                        val t = wordBuf.toString().trim()
                        if (t.isNotEmpty()) {
                            words += WordTimestamp(
                                text = t,
                                startMs = wordStartMs,
                                endMs = maxOf(wordEndMs, wordStartMs + 50L)
                            )
                        }
                        wordBuf.clear()
                    }

                    for (sIdx in 0 until sylArr.length()) {
                        val syl = sylArr.optJSONObject(sIdx) ?: continue
                        if (syl.optBoolean("isBackground", false)) isBg = true
                        val sylText = syl.optString("text", "")
                        val sylTime = syl.optLong("time", lineTimeMs)
                        val sylDur = syl.optLong("duration", 150L).coerceAtLeast(40L)

                        if (sylText.startsWith(" ")) flushWord()
                        if (wordBuf.isBlank()) wordStartMs = sylTime
                        wordBuf.append(sylText)
                        wordEndMs = sylTime + sylDur
                        if (sylText.endsWith(" ")) flushWord()
                    }
                    flushWord()
                }

                val displayText = if (words.isNotEmpty()) {
                    words.joinToString(" ") { it.text }
                } else {
                    item.optString("text", "").trim()
                }
                if (displayText.isNotBlank()) {
                    add(
                        LyricLine(
                            timestampMs = lineTimeMs,
                            text = displayText,
                            words = words,
                            isBackground = isBg
                        )
                    )
                }
            }
        }
    }

    override suspend fun fetchLyrics(query: LyricsQuery): LyricsResult? = withContext(Dispatchers.IO) {
        val last = lastWorkingServer.get()
        val orderedServers = if (last != null) listOf(last) + BASE_SERVERS.filter { it != last } else BASE_SERVERS
        val raceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val deferreds = orderedServers.map { srv ->
            srv to raceScope.async { fetchSingleServer(srv, query) }
        }
        try {
            val pending = deferreds.toMutableList()
            while (pending.isNotEmpty()) {
                val (winSrv, hit) = select {
                    pending.forEach { (srv, def) -> def.onAwait { res -> srv to res } }
                }
                pending.removeAll { it.first == winSrv }
                if (hit != null && hit.lines.isNotEmpty()) {
                    lastWorkingServer.set(winSrv)
                    return@withContext hit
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

    private fun fetchSingleServer(baseUrl: String, query: LyricsQuery): LyricsResult? {
        val httpUrl = "$baseUrl/v2/lyrics/get".toHttpUrlOrNull()?.newBuilder()?.apply {
            addQueryParameter("title", query.title)
            addQueryParameter("artist", query.artist)
            if (query.durationSeconds > 0) addQueryParameter("duration", query.durationSeconds.toString())
            if (!query.album.isNullOrBlank()) addQueryParameter("album", query.album)
            if (!query.videoId.isNullOrBlank()) addQueryParameter("id", query.videoId)
        }?.build() ?: return null

        return runCatching {
            client.newCall(Request.Builder().url(httpUrl).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                parseKpoeResponse(resp.body?.string().orEmpty())
            }
        }.getOrNull()
    }
}

/**
 * BetterLyrics TTML word-synced provider (`https://lyrics-api.boidu.dev`, keyless).
 */
class BetterLyricsProvider(
    private val client: OkHttpClient = defaultClient(connectSec = 6L, readSec = 10L)
) : KeylessLyricsProvider {

    override val id: String = "BetterLyrics"
    override val displayName: String = "BetterLyrics"

    companion object {
        internal fun parseResponseJson(body: String): LyricsResult? {
            if (body.isBlank()) return null
            return runCatching {
                val ttml = JSONObject(body).optString("ttml", "").trim()
                if (ttml.isBlank()) return@runCatching null
                val lines = LyricsParsers.parseTtmlToLines(ttml)
                if (lines.isEmpty()) return@runCatching null
                LyricsResult(
                    lines = lines,
                    isSynced = true,
                    plainText = lines.joinToString("\n") { it.text },
                    provider = "BetterLyrics",
                    hasWordSync = lines.any { it.words.isNotEmpty() }
                )
            }.getOrNull()
        }
    }

    override suspend fun fetchLyrics(query: LyricsQuery): LyricsResult? = withContext(Dispatchers.IO) {
        val url = "https://lyrics-api.boidu.dev/getLyrics".toHttpUrlOrNull()?.newBuilder()?.apply {
            addQueryParameter("s", query.title)
            addQueryParameter("a", query.artist)
            if (query.durationSeconds > 0) addQueryParameter("d", query.durationSeconds.toString())
            if (!query.album.isNullOrBlank()) addQueryParameter("al", query.album)
        }?.build() ?: return@withContext null

        runCatching {
            client.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                parseResponseJson(resp.body?.string().orEmpty())
            }
        }.getOrNull()
    }
}

internal data class PaxsenixSearchCandidate(
    val id: String,
    val title: String,
    val artist: String,
    val durationMs: Int?
)

/**
 * PaxSenix Apple-Music TTML / syllable-synced provider (`https://lyrics.paxsenix.org`, keyless).
 */
class PaxsenixLyricsProvider(
    private val client: OkHttpClient = defaultClient(connectSec = 4L, readSec = 6L)
) : KeylessLyricsProvider {

    override val id: String = "Paxsenix"
    override val displayName: String = "PaxSenix"

    companion object {
        private val BRACKET_REGEX = Regex("\\s*\\(.*?\\)|\\s*\\[.*?\\]")

        internal fun parseSearchResults(jsonBody: String): List<PaxsenixSearchCandidate> {
            if (jsonBody.isBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(jsonBody)
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = obj.optString("id", "").trim()
                        val trackTitle = obj.optString("trackName", "").ifBlank { obj.optString("songName", "") }.trim()
                        if (id.isBlank() || trackTitle.isBlank()) continue
                        val durationVal = if (obj.has("duration") && !obj.isNull("duration")) obj.optInt("duration") else null
                        add(
                            PaxsenixSearchCandidate(
                                id = id,
                                title = trackTitle,
                                artist = obj.optString("artistName", "").trim(),
                                durationMs = durationVal
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }

        internal fun scoreCandidates(
            results: List<PaxsenixSearchCandidate>,
            title: String,
            artist: String,
            durationSeconds: Int
        ): List<PaxsenixSearchCandidate> {
            val targetDurationMs = durationSeconds * 1000
            val cleanTitle = title.replace(BRACKET_REGEX, "").lowercase(Locale.ROOT).trim()
            val cleanArtist = artist.lowercase(Locale.ROOT).trim()
            val wantMixed = title.contains("mixed", ignoreCase = true)
            val wantRemix = title.contains("remix", ignoreCase = true)

            return results.map { c ->
                var score = 0.0
                if (durationSeconds > 0 && c.durationMs != null) {
                    val diff = abs(c.durationMs - targetDurationMs)
                    score += when {
                        diff <= 2000 -> 100.0
                        diff <= 5000 -> 50.0
                        diff <= 10000 -> 10.0
                        else -> -50.0
                    }
                }
                val candTitleClean = c.title.replace(BRACKET_REGEX, "").lowercase(Locale.ROOT).trim()
                if (candTitleClean == cleanTitle) {
                    score += 80.0
                } else if (cleanTitle.isNotEmpty() && (candTitleClean.contains(cleanTitle) || cleanTitle.contains(candTitleClean))) {
                    score += 40.0
                }
                if (c.title.contains("mixed", ignoreCase = true) && !wantMixed) score -= 60.0
                if (c.title.contains("remix", ignoreCase = true) && !wantRemix) score -= 40.0

                val candArtistLower = c.artist.lowercase(Locale.ROOT)
                if (cleanArtist.isNotEmpty() && candArtistLower.contains(cleanArtist)) {
                    score += 50.0
                } else {
                    val artistWords = cleanArtist.split(Regex("\\s+")).filter { it.length > 2 }
                    if (artistWords.any { candArtistLower.contains(it) }) score += 25.0
                }
                c to score
            }
                .filter { it.second > 0.0 }
                .sortedByDescending { it.second }
                .take(5)
                .map { it.first }
        }

        internal fun parseLyricsResponse(jsonBody: String): LyricsResult? {
            if (jsonBody.isBlank()) return null
            return runCatching {
                val obj = JSONObject(jsonBody)
                val ttml = obj.optString("ttmlContent", "").trim()
                if (ttml.isNotBlank()) {
                    LyricsParsers.buildLyricsResultFromRaw(ttml, "Paxsenix")?.let { return@runCatching it }
                }
                val elrcMulti = obj.optString("elrcMultiPerson", "").trim()
                if (elrcMulti.isNotBlank()) {
                    LyricsParsers.buildLyricsResultFromRaw(elrcMulti, "Paxsenix")?.let { return@runCatching it }
                }
                val elrc = obj.optString("elrc", "").trim()
                if (elrc.isNotBlank()) {
                    LyricsParsers.buildLyricsResultFromRaw(elrc, "Paxsenix")?.let { return@runCatching it }
                }

                val contentArr = obj.optJSONArray("content")
                if (contentArr != null && contentArr.length() > 0) {
                    val isSyllable = obj.optString("type", "").equals("Syllable", ignoreCase = true)
                    val lines = buildList {
                        for (i in 0 until contentArr.length()) {
                            val row = contentArr.optJSONObject(i) ?: continue
                            val ts = row.optLong("timestamp", 0L).coerceAtLeast(0L)
                            val isBg = row.optBoolean("background", false)
                            val agent = if (row.optBoolean("oppositeTurn", false)) "v2" else "v1"
                            val wordArr = row.optJSONArray("text") ?: JSONArray()
                            val words = mutableListOf<WordTimestamp>()
                            for (w in 0 until wordArr.length()) {
                                val wObj = wordArr.optJSONObject(w) ?: continue
                                val wText = wObj.optString("text", "").trim()
                                if (wText.isEmpty()) continue
                                val wStart = wObj.optLong("timestamp", ts).coerceAtLeast(0L)
                                val wEnd = wObj.optLong("endtime", wStart + 150L).coerceAtLeast(wStart + 40L)
                                words += WordTimestamp(wText, wStart, wEnd)
                            }
                            val text = words.joinToString(" ") { it.text }
                            if (text.isNotBlank()) {
                                add(
                                    LyricLine(
                                        timestampMs = ts,
                                        text = text,
                                        words = if (isSyllable) words else emptyList(),
                                        agent = agent,
                                        isBackground = isBg
                                    )
                                )
                            }
                        }
                    }
                    if (lines.isNotEmpty()) {
                        return@runCatching LyricsResult(
                            lines = lines,
                            isSynced = isSyllable || lines.any { it.timestampMs > 0L },
                            plainText = lines.joinToString("\n") { it.text },
                            provider = "Paxsenix",
                            hasWordSync = isSyllable && lines.any { it.words.isNotEmpty() }
                        )
                    }
                }

                val plain = obj.optString("plain", "").trim()
                if (plain.isNotBlank()) {
                    return@runCatching LyricsParsers.buildLyricsResultFromRaw(plain, "Paxsenix")
                }
                null
            }.getOrNull()
        }
    }

    override suspend fun fetchLyrics(query: LyricsQuery): LyricsResult? = withContext(Dispatchers.IO) {
        val queries = listOfNotNull(
            "${query.title} ${query.artist}".trim(),
            query.title.trim(),
            query.album?.takeIf { it.isNotBlank() }?.let { "${query.title} ${query.artist} $it" }
        ).distinct()

        var topCandidates: List<PaxsenixSearchCandidate> = emptyList()
        for (q in queries) {
            val searchUrl = "https://lyrics.paxsenix.org/apple-music/search".toHttpUrlOrNull()
                ?.newBuilder()?.addQueryParameter("q", q)?.build() ?: continue
            val hits = runCatching {
                val req = Request.Builder().url(searchUrl).header("User-Agent", "uta-wave/1.1").get().build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) emptyList() else parseSearchResults(resp.body?.string().orEmpty())
                }
            }.getOrDefault(emptyList())
            val scored = scoreCandidates(hits, query.title, query.artist, query.durationSeconds)
            if (scored.isNotEmpty()) {
                topCandidates = scored
                break
            }
        }
        if (topCandidates.isEmpty()) return@withContext null

        val raceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val jobs = topCandidates.map { cand ->
            raceScope.async { fetchByTrackId(cand.id) }
        }
        var fallback: LyricsResult? = null
        try {
            val pending = jobs.toMutableList()
            while (pending.isNotEmpty()) {
                val hit = select { pending.forEach { def -> def.onAwait { def to it } } }
                pending.remove(hit.first)
                val res = hit.second
                if (res != null && res.lines.isNotEmpty()) {
                    if (res.hasWordSync) return@withContext res
                    if (fallback == null) fallback = res
                }
            }
            fallback
        } catch (e: CancellationException) {
            throw e
        } finally {
            raceScope.coroutineContext.cancelChildren()
        }
    }

    private fun fetchByTrackId(id: String): LyricsResult? {
        val url = "https://lyrics.paxsenix.org/apple-music/lyrics".toHttpUrlOrNull()
            ?.newBuilder()?.addQueryParameter("id", id)?.build() ?: return null
        return runCatching {
            val req = Request.Builder().url(url).header("User-Agent", "uta-wave/1.1").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                parseLyricsResponse(resp.body?.string().orEmpty())
            }
        }.getOrNull()
    }
}

/**
 * Unison community synced lyrics provider (`https://unison.boidu.dev`, keyless).
 */
class UnisonLyricsProvider(
    private val client: OkHttpClient = defaultClient(connectSec = 6L, readSec = 10L)
) : KeylessLyricsProvider {

    override val id: String = "Unison"
    override val displayName: String = "Unison"

    companion object {
        internal fun parseResponseJson(body: String): LyricsResult? {
            if (body.isBlank()) return null
            return runCatching {
                val root = JSONObject(body)
                if (!root.optBoolean("success", false)) return@runCatching null
                val data = root.optJSONObject("data") ?: return@runCatching null
                val rawLyrics = data.optString("lyrics", "").trim()
                if (rawLyrics.isBlank()) return@runCatching null
                LyricsParsers.buildLyricsResultFromRaw(rawLyrics, "Unison")
            }.getOrNull()
        }
    }

    override suspend fun fetchLyrics(query: LyricsQuery): LyricsResult? = withContext(Dispatchers.IO) {
        if (!query.videoId.isNullOrBlank() &&
            !query.videoId.startsWith("addon_") &&
            !query.videoId.startsWith("mod_")
        ) {
            val byIdUrl = "https://unison.boidu.dev/lyrics".toHttpUrlOrNull()
                ?.newBuilder()?.addQueryParameter("v", query.videoId)?.build()
            if (byIdUrl != null) {
                runCatching {
                    client.newCall(Request.Builder().url(byIdUrl).get().build()).execute().use { resp ->
                        if (resp.isSuccessful) parseResponseJson(resp.body?.string().orEmpty()) else null
                    }
                }.getOrNull()?.let { return@withContext it }
            }
        }

        if (query.title.isBlank() || query.artist.isBlank()) return@withContext null
        val byMetaUrl = "https://unison.boidu.dev/lyrics".toHttpUrlOrNull()?.newBuilder()?.apply {
            addQueryParameter("song", query.title)
            addQueryParameter("artist", query.artist)
            if (!query.album.isNullOrBlank()) addQueryParameter("album", query.album)
            if (query.durationSeconds > 0) addQueryParameter("duration", query.durationSeconds.toString())
        }?.build() ?: return@withContext null

        runCatching {
            client.newCall(Request.Builder().url(byMetaUrl).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                parseResponseJson(resp.body?.string().orEmpty())
            }
        }.getOrNull()
    }
}

internal fun defaultClient(connectSec: Long, readSec: Long): OkHttpClient {
    return OkHttpClient.Builder()
        .connectTimeout(connectSec, TimeUnit.SECONDS)
        .readTimeout(readSec, TimeUnit.SECONDS)
        .build()
}
