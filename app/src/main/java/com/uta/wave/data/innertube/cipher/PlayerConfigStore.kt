package com.uta.wave.data.innertube.cipher

import android.content.Context
import android.util.Base64
import com.uta.wave.data.innertube.StreamNetworkConfig
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

object PlayerConfigStore {
    private const val ASSET_NAME = "player_configs.json"
    private const val REFRESH_TTL_MS = 6L * 60 * 60 * 1000L
    private const val FORCE_REFRESH_COOLDOWN_MS = 5L * 60 * 1000L
    private const val CACHE_FILE = "configs_faraday.json"
    private const val META_FILE = "configs_faraday.meta"

    private val REMOTE_URL by lazy {
        val encoded =
            "aHR0cHM6Ly9yYXcuZ2l0aHVidXNlcmNvbnRlbnQuY29tL01ldHJvbGlzdEdyb3VwL2ZhcmFkYXkvbWFzdGVyL3JlZ2lzdHJ5L3BsYXllcl9jb25maWdzLmpzb24="
        String(Base64.decode(encoded, Base64.DEFAULT), StandardCharsets.UTF_8)
    }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var bundledConfigs: Map<String, FunctionNameExtractor.HardcodedPlayerConfig> = emptyMap()

    @Volatile
    private var mergedConfigs: Map<String, FunctionNameExtractor.HardcodedPlayerConfig> = emptyMap()

    @Volatile
    var configEpoch: Int = 0
        private set

    @Volatile
    private var lastForcedAttemptMs = 0L

    @Volatile
    private var lastRejectionAttemptMs = 0L

    @Volatile
    private var lastAttemptReachedServer = false

    private val refreshMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val httpClient: OkHttpClient by lazy {
        StreamNetworkConfig.applyToOkHttp(
            OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
        ).build()
    }

    internal fun withinWindow(now: Long, stampMs: Long, windowMs: Long) =
        (now - stampMs) in 0 until windowMs

    internal fun forcedCooldownActive(now: Long) =
        withinWindow(now, lastForcedAttemptMs, FORCE_REFRESH_COOLDOWN_MS)

    internal fun rejectionCooldownActive(now: Long) =
        withinWindow(now, lastRejectionAttemptMs, FORCE_REFRESH_COOLDOWN_MS)

    fun initialize(context: Context) {
        appContext = context.applicationContext
        bundledConfigs = parseSource("bundled asset") {
            context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
        } ?: emptyMap()
        applyCachedOverlay()
    }

    internal fun applyCachedOverlay() {
        val cached = parseSource("cached remote copy") {
            cacheFile()?.takeIf { it.exists() }?.readText()
        }
        mergedConfigs = if (cached != null) {
            PlayerConfigParser.merge(bundledConfigs, cached)
        } else {
            cacheFile()?.delete()
            metaFile()?.delete()
            bundledConfigs
        }
    }

    fun scheduleStartupRefresh() {
        scope.launch {
            runCatching { refreshIfStale() }
        }
    }

    fun get(hash: String): FunctionNameExtractor.HardcodedPlayerConfig? = mergedConfigs[hash]

    fun knownHashes(): Set<String> = mergedConfigs.keys

    internal fun setTableForTest(configs: Map<String, FunctionNameExtractor.HardcodedPlayerConfig>) {
        mergedConfigs = configs
    }

    suspend fun forceRefresh(missingHash: String): Boolean = withContext(Dispatchers.IO) {
        refreshMutex.withLock {
            if (mergedConfigs.containsKey(missingHash)) return@withLock true
            val now = System.currentTimeMillis()
            if (forcedCooldownActive(now)) return@withLock false
            lastForcedAttemptMs = now
            fetchAndApplyResetting { lastForcedAttemptMs = 0L }
            mergedConfigs.containsKey(missingHash)
        }
    }

    suspend fun refreshAfterStreamRejection(): Boolean = withContext(Dispatchers.IO) {
        refreshMutex.withLock {
            val now = System.currentTimeMillis()
            if (rejectionCooldownActive(now)) return@withLock false
            lastRejectionAttemptMs = now
            fetchAndApplyResetting { lastRejectionAttemptMs = 0L }
        }
    }

    private fun fetchAndApplyResetting(resetCooldown: () -> Unit): Boolean {
        val changed = fetchAndApply()
        if (!lastAttemptReachedServer) resetCooldown()
        return changed
    }

    private suspend fun refreshIfStale() {
        val lastFetchMs = readMeta()?.second ?: 0L
        if (withinWindow(System.currentTimeMillis(), lastFetchMs, REFRESH_TTL_MS)) return
        withContext(Dispatchers.IO) {
            refreshMutex.withLock { fetchAndApply() }
        }
    }

    private fun fetchAndApply(): Boolean {
        lastAttemptReachedServer = false
        return try {
            val etag = readMeta()?.first
            val request = Request.Builder()
                .url(REMOTE_URL)
                .header("User-Agent", "Mozilla/5.0")
                .apply { if (!etag.isNullOrEmpty()) header("If-None-Match", etag) }
                .build()

            httpClient.newCall(request).execute().use { response ->
                lastAttemptReachedServer = true
                if (response.code == 304) {
                    writeMeta(etag.orEmpty(), System.currentTimeMillis())
                    return false
                }
                if (!response.isSuccessful) return false
                val body = response.body?.string() ?: return false
                if (body.isEmpty()) return false

                val remote = when (val result = PlayerConfigParser.parse(body)) {
                    is PlayerConfigParser.ParseResult.Failure -> {
                        AppLogger.w("Remote cipher configs rejected: ${result.reason}")
                        return false
                    }
                    is PlayerConfigParser.ParseResult.Success -> result.configs
                }
                applyRemote(remote, body, response.header("ETag").orEmpty())
            }
        } catch (_: Exception) {
            false
        }
    }

    internal fun applyRemote(
        remote: Map<String, FunctionNameExtractor.HardcodedPlayerConfig>,
        body: String,
        etag: String
    ): Boolean {
        val merged = PlayerConfigParser.merge(bundledConfigs, remote)
        val changed = merged != mergedConfigs
        mergedConfigs = merged
        if (changed) configEpoch++
        try {
            cacheFile()?.let { writeAtomic(it, body) }
            writeMeta(etag, System.currentTimeMillis())
        } catch (_: Exception) {
        }
        return changed
    }

    private fun parseSource(
        label: String,
        read: () -> String?
    ): Map<String, FunctionNameExtractor.HardcodedPlayerConfig>? {
        val text = runCatching { read() }.getOrNull() ?: return null
        return when (val result = PlayerConfigParser.parse(text)) {
            is PlayerConfigParser.ParseResult.Failure -> {
                AppLogger.w("Rejected cipher config $label: ${result.reason}")
                null
            }
            is PlayerConfigParser.ParseResult.Success -> result.configs
        }
    }

    private fun cacheDir(): File? {
        val context = appContext ?: return null
        return File(context.filesDir, "cipher_cache").apply { if (!exists()) mkdirs() }
    }

    private fun cacheFile(): File? = cacheDir()?.let { File(it, CACHE_FILE) }
    private fun metaFile(): File? = cacheDir()?.let { File(it, META_FILE) }

    private fun readMeta(): Pair<String, Long>? {
        return try {
            val file = metaFile()?.takeIf { it.exists() } ?: return null
            val lines = file.readText().split("\n")
            if (lines.size < 2) return null
            val lastFetchMs = lines[1].toLongOrNull() ?: return null
            lines[0] to lastFetchMs
        } catch (_: Exception) {
            null
        }
    }

    private fun writeMeta(etag: String, lastFetchMs: Long) {
        try {
            metaFile()?.let { writeAtomic(it, "$etag\n$lastFetchMs") }
        } catch (_: Exception) {
        }
    }

    internal fun writeAtomic(file: File, content: String) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(content)
                tmp.delete()
            }
        }
    }
}
