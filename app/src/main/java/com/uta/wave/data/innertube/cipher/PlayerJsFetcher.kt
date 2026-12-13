package com.uta.wave.data.innertube.cipher

import com.uta.wave.data.innertube.StreamNetworkConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

object PlayerJsFetcher {
    private const val IFRAME_API_URL = "https://www.youtube.com/iframe_api"
    private const val PLAYER_JS_URL_TEMPLATE =
        "https://www.youtube.com/s/player/%s/player_ias.vflset/en_GB/base.js"
    private const val CACHE_TTL_MS = 6L * 60 * 60 * 1000L

    private val PLAYER_HASH_REGEX = Regex("""\\?/s\\?/player\\?/([a-zA-Z0-9_-]+)\\?/""")
    private val cacheWriteLock = Any()

    private val httpClient: OkHttpClient by lazy {
        StreamNetworkConfig.applyToOkHttp(
            OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
        ).build()
    }

    private fun getCacheDir(): File? {
        val ctx = CipherDeobfuscator.appContextOrNull ?: return null
        return File(ctx.filesDir, "cipher_cache")
    }

    private fun getCacheFile(dir: File, hash: String): File = File(dir, "player_$hash.js")
    private fun getHashFile(dir: File): File = File(dir, "current_hash.txt")

    suspend fun getPlayerJs(forceRefresh: Boolean = false): Pair<String, String>? = withContext(Dispatchers.IO) {
        val cacheDir = getCacheDir() ?: return@withContext null
        try {
            if (!cacheDir.exists()) cacheDir.mkdirs()

            if (!forceRefresh) {
                readFromCache(cacheDir)?.let { return@withContext it }
            }

            val hash = fetchPlayerHash() ?: return@withContext null
            val playerJs = downloadPlayerJs(hash) ?: return@withContext null
            writeToCache(cacheDir, hash, playerJs)
            hash.let { playerJs to it }
        } catch (_: Exception) {
            null
        }
    }

    fun invalidateCache() {
        val cacheDir = getCacheDir() ?: return
        synchronized(cacheWriteLock) {
            runCatching {
                if (cacheDir.exists()) {
                    cacheDir.listFiles()
                        ?.filter { it.name.startsWith("player_") || it.name == "current_hash.txt" }
                        ?.forEach { it.delete() }
                }
            }
        }
    }

    private fun readFromCache(cacheDir: File): Pair<String, String>? {
        return try {
            val hashFile = getHashFile(cacheDir)
            if (!hashFile.exists()) return null
            val lines = hashFile.readText().split("\n")
            if (lines.size < 2) return null
            val hash = lines[0]
            val timestamp = lines[1].toLongOrNull() ?: return null
            if (!PlayerConfigStore.withinWindow(System.currentTimeMillis(), timestamp, CACHE_TTL_MS)) {
                return null
            }
            val file = getCacheFile(cacheDir, hash)
            if (!file.exists()) return null
            val js = file.readText()
            if (js.isEmpty()) return null
            js to hash
        } catch (_: Exception) {
            null
        }
    }

    private fun writeToCache(cacheDir: File, hash: String, playerJs: String) {
        synchronized(cacheWriteLock) {
            runCatching {
                cacheDir.listFiles()
                    ?.filter { it.name.startsWith("player_") }
                    ?.forEach { it.delete() }
                PlayerConfigStore.writeAtomic(getCacheFile(cacheDir, hash), playerJs)
                PlayerConfigStore.writeAtomic(getHashFile(cacheDir), "$hash\n${System.currentTimeMillis()}")
            }
        }
    }

    private fun fetchPlayerHash(): String? {
        val request = Request.Builder()
            .url(IFRAME_API_URL)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
            .build()
        val body = httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            response.body?.string()
        } ?: return null
        return PLAYER_HASH_REGEX.find(body)?.groupValues?.get(1)
    }

    private fun downloadPlayerJs(hash: String): String? {
        val request = Request.Builder()
            .url(PLAYER_JS_URL_TEMPLATE.format(hash))
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
            .build()
        return httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            response.body?.string()?.takeIf { it.isNotEmpty() }
        }
    }
}
