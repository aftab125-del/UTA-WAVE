package com.uta.wave.data.lyrics

import android.content.Context
import com.uta.wave.data.innertube.LyricLine
import com.uta.wave.data.innertube.StreamNetworkConfig
import com.uta.wave.data.local.LocalDatabase
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Keyless-first song lyrics translation helper backed by in-memory + SQLite persistence cache.
 * Uses UTA-wave's keyless Pollinations AI endpoint by default (no external API keys required),
 * while respecting optional user-configured Gemini / OpenRouter keys when set.
 */
object LyricsTranslator {

    private val memoryCache = ConcurrentHashMap<String, List<String>>()
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private fun buildClient(): OkHttpClient {
        return StreamNetworkConfig.applyToOkHttp(
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
        ).build()
    }

    internal fun buildCacheKey(lines: List<String>, targetLanguage: String): String {
        val joined = lines.joinToString("\n")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(joined.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(24)
        return "${digest}_${targetLanguage.trim().lowercase(Locale.ROOT)}"
    }

    internal fun parseTranslationArray(rawContent: String, expectedCount: Int): List<String> {
        var cleaned = rawContent.trim()
        if (cleaned.startsWith("```json")) cleaned = cleaned.removePrefix("```json")
        else if (cleaned.startsWith("```")) cleaned = cleaned.removePrefix("```")
        if (cleaned.endsWith("```")) cleaned = cleaned.removeSuffix("```")
        cleaned = cleaned.trim()

        // Try direct JSON array first
        runCatching {
            val arr = JSONArray(cleaned)
            return buildList {
                for (i in 0 until arr.length()) add(arr.optString(i, ""))
            }
        }

        // Try {"translations": [...]} or {"lines": [...]} object wrapper
        runCatching {
            val obj = JSONObject(cleaned)
            val arr = obj.optJSONArray("translations")
                ?: obj.optJSONArray("lines")
                ?: obj.optJSONArray("result")
            if (arr != null) {
                return buildList {
                    for (i in 0 until arr.length()) add(arr.optString(i, ""))
                }
            }
        }

        // Resilient bracket extraction fallback
        val startIdx = cleaned.indexOf('[')
        if (startIdx < 0) return emptyList()
        val partial = mutableListOf<String>()
        var pos = startIdx + 1
        var inString = false
        var escaping = false
        val current = StringBuilder()

        while (pos < cleaned.length && partial.size < expectedCount) {
            val ch = cleaned[pos]
            when {
                escaping -> {
                    when (ch) {
                        'n' -> current.append('\n')
                        'r' -> current.append('\r')
                        't' -> current.append('\t')
                        '"' -> current.append('"')
                        '\\' -> current.append('\\')
                        '/' -> current.append('/')
                        'u' -> {
                            val code = if (pos + 4 < cleaned.length) {
                                cleaned.substring(pos + 1, pos + 5).toIntOrNull(16)
                            } else null
                            if (code != null) {
                                current.append(code.toChar())
                                pos += 4
                            } else {
                                current.append(ch)
                            }
                        }
                        else -> current.append(ch)
                    }
                    escaping = false
                }
                ch == '\\' && inString -> {
                    escaping = true
                }
                ch == '"' -> {
                    if (inString) {
                        partial += current.toString()
                        current.clear()
                        inString = false
                    } else {
                        inString = true
                    }
                }
                inString -> current.append(ch)
                ch == ']' && !inString -> break
            }
            pos++
        }
        return partial
    }

    internal fun applyTranslationsToLines(
        lines: List<LyricLine>,
        nonBlankIndices: List<Int>,
        translations: List<String>
    ): List<LyricLine> {
        if (translations.isEmpty() || nonBlankIndices.isEmpty()) return lines
        val map = HashMap<Int, String>(nonBlankIndices.size)
        nonBlankIndices.forEachIndexed { tIdx, lineIdx ->
            val translated = translations.getOrNull(tIdx)?.trim().orEmpty()
            val original = lines[lineIdx].text.trim()
            if (translated.isNotEmpty() && !translated.equals(original, ignoreCase = true)) {
                map[lineIdx] = translated
            }
        }
        if (map.isEmpty()) return lines
        return lines.mapIndexed { idx, line ->
            val tr = map[idx]
            if (tr != null) line.copy(translatedText = tr) else line
        }
    }

    suspend fun translateLines(
        context: Context,
        lines: List<LyricLine>,
        targetLanguage: String,
        aiProvider: String = "BUILTIN",
        geminiKey: String = "",
        openRouterKey: String = ""
    ): List<LyricLine> = withContext(Dispatchers.IO) {
        if (lines.isEmpty()) return@withContext lines
        val nonBlankEntries = lines.mapIndexedNotNull { idx, line ->
            if (line.text.isNotBlank()) idx to line.text else null
        }
        if (nonBlankEntries.isEmpty()) return@withContext lines

        val sourceTexts = nonBlankEntries.map { it.second }
        val nonBlankIndices = nonBlankEntries.map { it.first }
        val cacheKey = buildCacheKey(sourceTexts, targetLanguage)

        memoryCache[cacheKey]?.let { cached ->
            return@withContext applyTranslationsToLines(lines, nonBlankIndices, cached)
        }

        val db = LocalDatabase.getInstance(context)
        db.getCachedLyricsTranslation(cacheKey)?.let { dbCached ->
            if (memoryCache.size > 120) memoryCache.clear()
            memoryCache[cacheKey] = dbCached
            return@withContext applyTranslationsToLines(lines, nonBlankIndices, dbCached)
        }

        val translatedAll = mutableListOf<String>()
        val batches = sourceTexts.chunked(40)
        for (batch in batches) {
            val raw = requestTranslationBatch(
                lines = batch,
                targetLanguage = targetLanguage,
                aiProvider = aiProvider,
                geminiKey = geminiKey,
                openRouterKey = openRouterKey
            ) ?: return@withContext lines
            val parsed = parseTranslationArray(raw, batch.size)
            if (parsed.size < batch.size) {
                // Pad missing entries with empty string so line indices never drift
                translatedAll.addAll(parsed)
                repeat(batch.size - parsed.size) { translatedAll.add("") }
            } else {
                translatedAll.addAll(parsed.take(batch.size))
            }
        }

        if (translatedAll.any { it.isNotBlank() }) {
            if (memoryCache.size > 120) memoryCache.clear()
            memoryCache[cacheKey] = translatedAll
            runCatching { db.saveLyricsTranslation(cacheKey, targetLanguage, translatedAll) }
        }
        applyTranslationsToLines(lines, nonBlankIndices, translatedAll)
    }

    private fun requestTranslationBatch(
        lines: List<String>,
        targetLanguage: String,
        aiProvider: String,
        geminiKey: String,
        openRouterKey: String
    ): String? {
        val systemPrompt =
            "You translate song lyrics cleanly into $targetLanguage while preserving tone, line count, and poetic meaning. " +
                "Return ONLY a JSON object of the form {\"translations\": [...]} with exactly ${lines.size} strings in the exact input order."
        val inputArray = JSONArray(lines).toString()
        val userPrompt = "Translate each lyric line into $targetLanguage:\n$inputArray"

        if (aiProvider == "GEMINI" && geminiKey.isNotBlank()) {
            callGemini(userPrompt, systemPrompt, geminiKey.trim())?.let { return it }
        } else if (aiProvider == "OPENROUTER" && openRouterKey.isNotBlank()) {
            callOpenRouter(userPrompt, systemPrompt, openRouterKey.trim())?.let { return it }
        }

        return callPollinationsKeyless(userPrompt, systemPrompt)
    }

    private fun callPollinationsKeyless(userPrompt: String, systemPrompt: String): String? {
        return runCatching {
            val payload = JSONObject().apply {
                put("model", "openai")
                put("jsonMode", true)
                put("messages", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "system")
                        put("content", systemPrompt)
                    })
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", userPrompt)
                    })
                })
            }
            val req = Request.Builder()
                .url("https://text.pollinations.ai/openai")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            buildClient().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    AppLogger.w("Pollinations lyrics translation HTTP ${resp.code}")
                    return@runCatching null
                }
                val body = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(body) }.getOrNull() ?: return@runCatching body
                val choices = json.optJSONArray("choices")
                if (choices != null && choices.length() > 0) {
                    choices.optJSONObject(0)?.optJSONObject("message")?.optString("content")
                } else {
                    body
                }
            }
        }.onFailure {
            AppLogger.w("Pollinations lyrics translation error: ${it.message}")
        }.getOrNull()
    }

    private fun callGemini(userPrompt: String, systemPrompt: String, apiKey: String): String? {
        return runCatching {
            val payload = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().apply { put(JSONObject().apply { put("text", systemPrompt) }) })
                })
                put("contents", JSONArray().apply {
                    put(JSONObject().apply {
                        put("parts", JSONArray().apply { put(JSONObject().apply { put("text", userPrompt) }) })
                    })
                })
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.3)
                    put("responseMimeType", "application/json")
                })
            }
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=$apiKey")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            buildClient().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val json = JSONObject(resp.body?.string().orEmpty())
                json.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text")
            }
        }.getOrNull()
    }

    private fun callOpenRouter(userPrompt: String, systemPrompt: String, apiKey: String): String? {
        return runCatching {
            val payload = JSONObject().apply {
                put("model", "google/gemini-2.0-flash-lite:free")
                put("messages", JSONArray().apply {
                    put(JSONObject().apply { put("role", "system"); put("content", systemPrompt) })
                    put(JSONObject().apply { put("role", "user"); put("content", userPrompt) })
                })
            }
            val req = Request.Builder()
                .url("https://openrouter.ai/api/v1/chat/completions")
                .header("Authorization", "Bearer $apiKey")
                .header("HTTP-Referer", "https://uta-verse.web.app")
                .header("X-Title", "UTA-WAVE Music")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            buildClient().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                JSONObject(resp.body?.string().orEmpty())
                    .optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
            }
        }.getOrNull()
    }
}
