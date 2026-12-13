package com.uta.wave.player.dsp

import android.content.Context
import com.uta.wave.R
import com.uta.wave.data.innertube.StreamNetworkConfig
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray

data class AutoEqEntry(
    val name: String,
    val path: String,
    val sourceLabel: String,
    val formFactorLabel: String
)

/**
 * Loads the compressed offline AutoEQ index (`res/raw/autoeq_index.gz`) and fetches
 * keyless calibrated Equalizer APO `ParametricEQ.txt` (with `GraphicEQ.txt` fallback)
 * presets directly from `jaakkopasanen/AutoEq`, caching resolved presets locally for offline reuse.
 */
object AutoEqRepository {

    private const val AUTOEQ_RAW_BASE =
        "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results"

    @Volatile
    private var cachedIndex: List<AutoEqEntry>? = null
    private val memoryProfiles = ConcurrentHashMap<String, ParametricEqProfile>()

    private val GRAPHIC_TARGET_FREQS_HZ = doubleArrayOf(
        25.0, 40.0, 63.0, 100.0, 160.0,
        250.0, 400.0, 630.0, 1000.0, 1600.0,
        2500.0, 4000.0, 6300.0, 10000.0, 16000.0
    )

    private fun buildClient(): OkHttpClient =
        StreamNetworkConfig.applyToOkHttp(
            OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
        ).build()

    fun getIndex(context: Context): List<AutoEqEntry> {
        cachedIndex?.let { return it }
        val loaded = runCatching {
            context.resources.openRawResource(R.raw.autoeq_index).use { stream ->
                parseIndexStream(stream)
            }
        }.getOrDefault(emptyList())
        if (loaded.isNotEmpty()) {
            cachedIndex = loaded
        }
        return loaded
    }

    fun parseIndexStream(inputStream: InputStream): List<AutoEqEntry> {
        val buffered = BufferedInputStream(inputStream)
        val pushback = PushbackInputStream(buffered, 2)
        val header = ByteArray(2)
        val read = pushback.read(header)
        if (read > 0) {
            pushback.unread(header, 0, read)
        }
        val isGzip = read == 2 &&
            header[0] == 0x1F.toByte() &&
            header[1] == 0x8B.toByte()

        val text = if (isGzip) {
            GZIPInputStream(pushback).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } else {
            pushback.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        return parseIndexJson(text)
    }

    fun parseIndexJson(jsonText: String): List<AutoEqEntry> {
        if (jsonText.isBlank()) return emptyList()
        val array = runCatching { JSONArray(jsonText) }.getOrNull() ?: return emptyList()
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val name = obj.optString("name").trim()
                val path = obj.optString("path").trim()
                if (name.isEmpty() || path.isEmpty()) continue
                val segments = path.split('/').filter { it.isNotBlank() }
                val source = segments.firstOrNull()?.replace("%20", " ") ?: "AutoEQ"
                val rig = segments.getOrNull(1)?.replace("%20", " ").orEmpty()
                val formFactor = when {
                    rig.contains("in-ear", ignoreCase = true) -> "In-Ear"
                    rig.contains("over-ear", ignoreCase = true) -> "Over-Ear"
                    rig.contains("earbud", ignoreCase = true) -> "Earbud"
                    else -> rig
                }
                add(
                    AutoEqEntry(
                        name = name,
                        path = path,
                        sourceLabel = source,
                        formFactorLabel = formFactor
                    )
                )
            }
        }
    }

    fun searchEntries(
        entries: List<AutoEqEntry>,
        query: String,
        sourceFilter: String? = null,
        limit: Int = 120
    ): List<AutoEqEntry> {
        val base = if (sourceFilter.isNullOrBlank() || sourceFilter == "All") {
            entries
        } else {
            entries.filter { it.sourceLabel.equals(sourceFilter, ignoreCase = true) }
        }
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return base.take(limit)

        val tokens = trimmed.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return base.take(limit)

        return base.asSequence()
            .filter { entry ->
                val haystack = "${entry.name} ${entry.sourceLabel} ${entry.formFactorLabel}"
                    .lowercase(Locale.ROOT)
                tokens.all { token -> haystack.contains(token) }
            }
            .sortedWith(
                compareBy<AutoEqEntry>(
                    { !it.name.lowercase(Locale.ROOT).startsWith(tokens.first()) },
                    { !it.sourceLabel.equals("oratory1990", ignoreCase = true) },
                    { !it.sourceLabel.equals("crinacle", ignoreCase = true) },
                    { it.name.length }
                )
            )
            .take(limit)
            .toList()
    }

    internal fun buildParametricEqUrls(entry: AutoEqEntry): List<String> {
        val leafFromPath = entry.path.substringAfterLast('/')
        val encodedName = URLEncoder.encode(entry.name, "UTF-8").replace("+", "%20")
        return listOf(
            "$AUTOEQ_RAW_BASE/${entry.path}/${leafFromPath}%20ParametricEQ.txt",
            "$AUTOEQ_RAW_BASE/${entry.path}/${encodedName}%20ParametricEQ.txt"
        ).distinct()
    }

    internal fun buildGraphicEqUrls(entry: AutoEqEntry): List<String> {
        val leafFromPath = entry.path.substringAfterLast('/')
        val encodedName = URLEncoder.encode(entry.name, "UTF-8").replace("+", "%20")
        return listOf(
            "$AUTOEQ_RAW_BASE/${entry.path}/${leafFromPath}%20GraphicEQ.txt",
            "$AUTOEQ_RAW_BASE/${entry.path}/${encodedName}%20GraphicEQ.txt"
        ).distinct()
    }

    fun parseGraphicEqToParametric(
        graphicText: String,
        profileName: String
    ): ParametricEqProfile? {
        val body = graphicText.substringAfter("GraphicEQ:", "").ifBlank {
            if (graphicText.contains(";") && graphicText.trim().firstOrNull()?.isDigit() == true) {
                graphicText
            } else {
                return null
            }
        }
        val points = body.split(';')
            .mapNotNull { token ->
                val parts = token.trim().split(Regex("\\s+"))
                val f = parts.getOrNull(0)?.toDoubleOrNull()
                val g = parts.getOrNull(1)?.toDoubleOrNull()
                if (f != null && g != null && f in 10.0..24_000.0) f to g else null
            }
        if (points.isEmpty()) return null

        val bands = GRAPHIC_TARGET_FREQS_HZ.map { targetHz ->
            val closest = points.minByOrNull { abs(it.first - targetHz) }
            ParametricEqBand(
                filterType = EqFilterType.PK,
                frequency = targetHz,
                gain = (closest?.second ?: 0.0).coerceIn(-15.0, 15.0),
                q = 1.41,
                enabled = true
            )
        }
        val maxBoost = bands.maxOfOrNull { it.gain } ?: 0.0
        val safePreamp = if (maxBoost > 0.0) (-maxBoost).coerceIn(-15.0, 0.0) else 0.0
        return ParametricEqProfile(
            id = "autoeq_${profileName.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_")}",
            name = profileName,
            preamp = safePreamp,
            bands = bands
        )
    }

    fun isProfileCached(context: Context, entry: AutoEqEntry): Boolean {
        if (memoryProfiles.containsKey(entry.path)) return true
        return cacheFileFor(context, entry).let { it.exists() && it.length() > 0L }
    }

    suspend fun fetchProfile(context: Context, entry: AutoEqEntry): ParametricEqProfile? =
        withContext(Dispatchers.IO) {
            memoryProfiles[entry.path]?.let { return@withContext it }

            val diskFile = cacheFileFor(context, entry)
            if (diskFile.exists() && diskFile.length() > 0L) {
                runCatching {
                    val saved = ParametricEqParser.fromJson(diskFile.readText(Charsets.UTF_8))
                    if (saved != null && saved.bands.isNotEmpty()) {
                        memoryProfiles[entry.path] = saved
                        return@withContext saved
                    }
                }
            }

            val client = buildClient()
            val displayName = "${entry.name} (${entry.sourceLabel})"

            // 1. Primary: Exact APO ParametricEQ.txt (Preamp + LSC/PK/HSC biquads)
            for (url in buildParametricEqUrls(entry)) {
                val text = fetchUrlText(client, url) ?: continue
                val parsed = ParametricEqParser.parseApoText(text, profileName = displayName)
                if (parsed.bands.isNotEmpty()) {
                    cacheProfile(diskFile, entry.path, parsed)
                    return@withContext parsed
                }
            }

            // 2. Fallback: GraphicEQ.txt reduced to 15-band PK curves + anti-clipping preamp
            for (url in buildGraphicEqUrls(entry)) {
                val text = fetchUrlText(client, url) ?: continue
                val parsed = parseGraphicEqToParametric(text, profileName = displayName)
                if (parsed != null && parsed.bands.isNotEmpty()) {
                    cacheProfile(diskFile, entry.path, parsed)
                    return@withContext parsed
                }
            }

            null
        }

    private fun fetchUrlText(client: OkHttpClient, url: String): String? =
        runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "UTA-wave/1.1 (Android)")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()?.takeIf { it.isNotBlank() }
            }
        }.getOrNull()

    private fun cacheProfile(diskFile: File, pathKey: String, profile: ParametricEqProfile) {
        if (memoryProfiles.size > 150) memoryProfiles.clear()
        memoryProfiles[pathKey] = profile
        runCatching {
            diskFile.parentFile?.mkdirs()
            diskFile.writeText(ParametricEqParser.toJson(profile), Charsets.UTF_8)
        }
    }

    private fun cacheFileFor(context: Context, entry: AutoEqEntry): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(entry.path.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(24)
        return File(File(context.filesDir, "autoeq_cache"), "$digest.json")
    }
}
