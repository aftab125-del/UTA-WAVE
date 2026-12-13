package com.uta.wave.data.modules

import android.content.Context
import com.uta.wave.data.extensions.AddonTrack
import com.uta.wave.data.extensions.ExtensionMatcher
import com.uta.wave.data.innertube.StreamNetworkConfig
import com.uta.wave.data.innertube.TrackItem
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Manages QuickJS community audio plugin installation, priority ordering, sandboxing, search, and playback resolution.
 */
class ModuleManager private constructor(context: Context) {

    companion object {
        private const val PREFS_NAME = "uta_wave_js_modules"
        private const val KEY_INSTALLED_JSON = "installed_modules_json"
        private const val KEY_INDEX_URL = "module_index_url"
        private const val MODULES_DIR_NAME = "uta_modules"

        @Volatile
        private var INSTANCE: ModuleManager? = null

        fun getInstance(context: Context): ModuleManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: ModuleManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val modulesDir = File(context.filesDir, MODULES_DIR_NAME).apply { mkdirs() }

    private val _installedModulesFlow = MutableStateFlow(loadStoredModules())
    val installedModulesFlow: StateFlow<List<InstalledJsModule>> = _installedModulesFlow.asStateFlow()

    private val _indexUrlFlow = MutableStateFlow(prefs.getString(KEY_INDEX_URL, "") ?: "")
    val indexUrlFlow: StateFlow<String> = _indexUrlFlow.asStateFlow()

    private fun buildClient(): OkHttpClient {
        return StreamNetworkConfig.applyToOkHttp(
            OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
        ).build()
    }

    private fun loadStoredModules(): List<InstalledJsModule> {
        return ModuleIndex.decodeInstalledModules(prefs.getString(KEY_INSTALLED_JSON, "[]") ?: "[]")
            .sortedBy { it.priority }
    }

    private fun persistModules(list: List<InstalledJsModule>) {
        val reindexed = list.mapIndexed { idx, item -> item.copy(priority = idx) }
        prefs.edit().putString(KEY_INSTALLED_JSON, ModuleIndex.encodeInstalledModules(reindexed)).apply()
        _installedModulesFlow.value = reindexed
    }

    private fun moduleJsFile(moduleId: String): File {
        val safeName = moduleId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return File(modulesDir, "$safeName.js")
    }

    fun updateIndexUrl(url: String) {
        val clean = url.trim()
        prefs.edit().putString(KEY_INDEX_URL, clean).apply()
        _indexUrlFlow.value = clean
    }

    fun hasEnabledModules(): Boolean = _installedModulesFlow.value.any { it.enabled }

    fun enabledSignature(): String =
        _installedModulesFlow.value.filter { it.enabled }.joinToString(",") { "${it.module.id}:${it.priority}" }

    suspend fun fetchIndex(sourceUrl: String): Result<List<SpineModule>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = sourceUrl.trim()
            require(cleanUrl.startsWith("http://", true) || cleanUrl.startsWith("https://", true)) {
                "Index URL must start with http:// or https://"
            }
            updateIndexUrl(cleanUrl)
            buildClient().newCall(Request.Builder().url(cleanUrl).build()).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val body = resp.body?.string() ?: error("Empty index body")
                ModuleIndex.parseModules(body)
            }
        }
    }

    suspend fun installFromIndex(module: SpineModule, indexUrl: String): Result<InstalledJsModule> =
        withContext(Dispatchers.IO) {
            runCatching {
                val downloadUrl = if (module.download.startsWith("http://", true) || module.download.startsWith("https://", true)) {
                    module.download
                } else {
                    val base = indexUrl.trim().substringBeforeLast("/")
                    "$base/${module.download.trimStart('/')}"
                }
                val jsCode = buildClient().newCall(Request.Builder().url(downloadUrl).build()).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code} downloading ${module.id}")
                    resp.body?.string() ?: error("Empty module script")
                }
                val fetchBase = downloadUrl.substringBeforeLast("/")
                QuickJsExecutor.unload(module.id)
                QuickJsExecutor.loadModule(module.id, jsCode, fetchBase).getOrThrow()
                moduleJsFile(module.id).writeText(jsCode)

                val entry = InstalledJsModule(
                    module = module,
                    baseUrl = fetchBase,
                    enabled = true,
                    priority = _installedModulesFlow.value.size
                )
                val next = _installedModulesFlow.value.filterNot { it.module.id == module.id } + entry
                persistModules(next)
                entry
            }
        }

    suspend fun installLocalJs(name: String, rawJsCode: String, baseUrl: String = ""): Result<InstalledJsModule> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(rawJsCode.isNotBlank()) { "Module script is empty" }
                val id = "local_${UUID.randomUUID().toString().replace("-", "").take(10)}"
                val cleanName = name.trim().ifBlank { "Local JS Module" }
                QuickJsExecutor.loadModule(id, rawJsCode, baseUrl.trim()).getOrThrow()
                moduleJsFile(id).writeText(rawJsCode)
                val entry = InstalledJsModule(
                    module = SpineModule(
                        id = id,
                        name = cleanName,
                        author = "Local Import",
                        version = "1.0.0",
                        description = "Sandboxed local QuickJS plugin"
                    ),
                    baseUrl = baseUrl.trim(),
                    enabled = true,
                    priority = _installedModulesFlow.value.size
                )
                persistModules(_installedModulesFlow.value + entry)
                entry
            }
        }

    private suspend fun ensureLoaded(item: InstalledJsModule): Boolean {
        if (QuickJsExecutor.isLoaded(item.module.id)) return true
        val file = moduleJsFile(item.module.id)
        if (!file.exists()) return false
        val jsCode = runCatching { file.readText() }.getOrNull() ?: return false
        return QuickJsExecutor.loadModule(item.module.id, jsCode, item.baseUrl).isSuccess
    }

    fun toggleModule(id: String, enabled: Boolean) {
        if (!enabled) {
            QuickJsExecutor.unload(id)
        }
        persistModules(_installedModulesFlow.value.map { if (it.module.id == id) it.copy(enabled = enabled) else it })
    }

    fun movePriority(id: String, delta: Int) {
        val current = _installedModulesFlow.value.toMutableList()
        val idx = current.indexOfFirst { it.module.id == id }
        if (idx < 0) return
        val target = (idx + delta).coerceIn(0, current.lastIndex)
        if (target == idx) return
        val moved = current.removeAt(idx)
        current.add(target, moved)
        persistModules(current)
    }

    fun removeModule(id: String) {
        QuickJsExecutor.unload(id)
        runCatching { moduleJsFile(id).delete() }
        persistModules(_installedModulesFlow.value.filterNot { it.module.id == id })
    }

    suspend fun testModule(id: String): Result<String> = withContext(Dispatchers.IO) {
        val item = _installedModulesFlow.value.firstOrNull { it.module.id == id }
            ?: return@withContext Result.failure(IllegalArgumentException("Module not found"))
        val start = System.currentTimeMillis()
        if (!ensureLoaded(item)) {
            return@withContext Result.failure(IllegalStateException("Failed to initialize QuickJS engine"))
        }
        val res = QuickJsExecutor.callExport(
            moduleId = id,
            functionName = "searchTracks",
            args = listOf(QuickJsSandboxPolicy.quoteJsString("test"), "3", "{settings:{}}"),
            timeoutMs = 8_000L
        )
        res.map { raw ->
            val parsed = ModuleIndex.parseSearchResponse(raw)
            val elapsed = System.currentTimeMillis() - start
            "OK (${parsed.tracks.size} hits in ${elapsed}ms)"
        }
    }

    suspend fun search(query: String, limit: Int = 20): List<TrackItem> = withContext(Dispatchers.IO) {
        val enabled = _installedModulesFlow.value.filter { it.enabled }.sortedBy { it.priority }
        if (enabled.isEmpty() || query.isBlank()) return@withContext emptyList()

        coroutineScope {
            enabled.map { item ->
                async {
                    runCatching {
                        if (!ensureLoaded(item)) return@runCatching emptyList()
                        val raw = QuickJsExecutor.callExport(
                            moduleId = item.module.id,
                            functionName = "searchTracks",
                            args = listOf(QuickJsSandboxPolicy.quoteJsString(query), limit.toString(), "{settings:{}}"),
                            timeoutMs = 10_000L
                        ).getOrThrow()
                        ModuleIndex.parseSearchResponse(raw).tracks.map { hit ->
                            val fullId = "mod_${item.module.id}_${hit.id}"
                            val albumTag = hit.audioQuality.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                            TrackItem(
                                id = fullId,
                                videoId = fullId,
                                title = hit.title,
                                artist = hit.artist,
                                album = "${item.module.name}$albumTag",
                                artworkUrl = hit.albumCover.orEmpty(),
                                durationSeconds = hit.duration
                            )
                        }
                    }.getOrElse { err ->
                        AppLogger.w("Module search failed for ${item.module.name}: ${err.message}")
                        emptyList()
                    }
                }
            }.awaitAll().flatten()
        }
    }

    suspend fun resolveStream(
        title: String?,
        artist: String?,
        durationMs: Long?,
        videoId: String
    ): ModuleResolvedStream? = withContext(Dispatchers.IO) {
        val enabled = _installedModulesFlow.value.filter { it.enabled }.sortedBy { it.priority }
        if (enabled.isEmpty()) return@withContext null

        if (videoId.startsWith("mod_")) {
            val rest = videoId.removePrefix("mod_")
            val matchedMod = enabled.sortedByDescending { it.module.id.length }
                .firstOrNull { rest.startsWith("${it.module.id}_") }
            if (matchedMod != null) {
                val trackId = rest.removePrefix("${matchedMod.module.id}_")
                if (trackId.isNotBlank()) {
                    return@withContext resolveTrackFromModule(matchedMod, trackId)
                }
            }
            return@withContext null
        }

        if (title.isNullOrBlank() || artist.isNullOrBlank()) return@withContext null
        val candidates = ExtensionMatcher.buildSearchCandidates(title, artist)
        for (item in enabled) {
            if (!ensureLoaded(item)) continue
            for ((query, wantTitle, wantArtist) in candidates) {
                val searchRes = withTimeoutOrNull(8_000L) {
                    QuickJsExecutor.callExport(
                        moduleId = item.module.id,
                        functionName = "searchTracks",
                        args = listOf(QuickJsSandboxPolicy.quoteJsString(query), "8", "{settings:{}}"),
                        timeoutMs = 8_000L
                    ).getOrNull()?.let { raw ->
                        runCatching { ModuleIndex.parseSearchResponse(raw).tracks }.getOrNull()
                    }
                }.orEmpty()
                val addonTracks = searchRes.map {
                    AddonTrack(
                        id = it.id,
                        title = it.title,
                        artist = it.artist,
                        duration = it.duration.takeIf { d -> d > 0 }
                    )
                }
                val match = ExtensionMatcher.selectBestMatch(addonTracks, wantTitle, wantArtist, durationMs)
                if (match != null) {
                    resolveTrackFromModule(item, match.id)?.let { return@withContext it }
                }
            }
        }
        null
    }

    private suspend fun resolveTrackFromModule(item: InstalledJsModule, trackId: String): ModuleResolvedStream? {
        if (!ensureLoaded(item)) return null
        val raw = QuickJsExecutor.callExport(
            moduleId = item.module.id,
            functionName = "getTrackStreamUrl",
            args = listOf(
                QuickJsSandboxPolicy.quoteJsString(trackId),
                QuickJsSandboxPolicy.quoteJsString("LOSSLESS"),
                "{settings:{}}"
            ),
            timeoutMs = 10_000L
        ).getOrNull() ?: return null

        val parsed = runCatching { ModuleIndex.parseStreamResponse(raw) }.getOrNull() ?: return null
        val streamUrl = parsed.streamUrl?.takeIf {
            it.startsWith("http://", true) || it.startsWith("https://", true)
        } ?: return null
        val quality = parsed.track?.audioQuality?.takeIf { it.isNotBlank() } ?: "Module"
        return ModuleResolvedStream(url = streamUrl, moduleName = item.module.name, qualityLabel = quality)
    }
}
