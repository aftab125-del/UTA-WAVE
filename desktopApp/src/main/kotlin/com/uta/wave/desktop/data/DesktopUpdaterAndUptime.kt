package com.uta.wave.desktop.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class DesktopServiceHealthItem(
    val category: String,
    val name: String,
    val endpoint: String,
    val isOnline: Boolean = false,
    val latencyMs: Long = 0L,
    val detail: String = "Checking..."
)

data class DesktopReleaseUpdateInfo(
    val currentVersion: String,
    val latestVersion: String,
    val releaseNotes: String,
    val downloadUrl: String,
    val isUpdateAvailable: Boolean
)

/**
 * Checks real-time HTTP latency/status across UTA-wave backend services (catalog,
 * lyrics providers, ListenBrainz, Extra Sources, Releases) and compares GitHub Releases.
 */
object DesktopUpdaterAndUptime {
    const val CURRENT_DESKTOP_VERSION = "1.2.5"
    private const val GITHUB_RELEASES_API = "https://api.github.com/repos/aftab125-del/UTA-WAVE/releases/latest"
    private const val VERSION_JSON_FALLBACK = "https://raw.githubusercontent.com/aftab125-del/UTA-WAVE/main/version.json"

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val monitoredEndpoints = listOf(
        Triple("Streaming Catalog", "YouTube Music", "https://music.youtube.com"),
        Triple("Streaming Catalog", "YouTube InnerTube Player", "https://www.youtube.com/generate_204"),
        Triple("Audio Sources", "Monochrome Lossless FLAC", "https://tracks.monochrome.st/search/tracks?q=test&limit=1"),
        Triple("Audio Sources", "JioSaavn 320k AAC", "https://www.jiosaavn.com/api.php?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=android&p=1&n=1&q=test"),
        Triple("Synchronized Lyrics", "LRCLIB", "https://lrclib.net/api/search?q=test"),
        Triple("Synchronized Lyrics", "BetterLyrics", "https://lyrics-api.boidu.dev"),
        Triple("Synchronized Lyrics", "SimpMusic Lyrics", "https://api-lyrics.simpmusic.org"),
        Triple("Synchronized Lyrics", "KuGou Lyrics", "https://lyrics.kugou.com"),
        Triple("Scrobbling & Discovery", "ListenBrainz API", "https://api.listenbrainz.org/1/validate-token"),
        Triple("Releases", "GitHub Releases API", GITHUB_RELEASES_API)
    )

    suspend fun probeAllServices(): List<DesktopServiceHealthItem> = withContext(Dispatchers.IO) {
        coroutineScope {
            monitoredEndpoints.map { (cat, name, url) ->
                async {
                    val start = System.currentTimeMillis()
                    val (ok, msg) = probeSingle(url)
                    val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                    DesktopServiceHealthItem(
                        category = cat,
                        name = name,
                        endpoint = url,
                        isOnline = ok,
                        latencyMs = elapsed,
                        detail = "$msg · ${elapsed} ms"
                    )
                }
            }.awaitAll()
        }
    }

    private fun probeSingle(url: String): Pair<Boolean, String> {
        return try {
            val headReq = Request.Builder().url(url).head().header("User-Agent", "UTA-WAVE-Desktop").build()
            client.newCall(headReq).execute().use { resp ->
                if (resp.code == 405 || resp.code == 501) {
                    val getReq = Request.Builder().url(url).get().header("Range", "bytes=0-0").header("User-Agent", "UTA-WAVE-Desktop").build()
                    client.newCall(getReq).execute().use { getResp ->
                        (getResp.code in 200..499 && getResp.code != 404) to "HTTP ${getResp.code}"
                    }
                } else {
                    (resp.code in 200..499 && resp.code != 404) to "HTTP ${resp.code}"
                }
            }
        } catch (_: Exception) {
            false to "Unreachable"
        }
    }

    fun isNewerVersion(remote: String, current: String): Boolean {
        val rParts = remote.trim().removePrefix("v").split("-", "+")[0].split(".").map { it.toIntOrNull() ?: 0 }
        val cParts = current.trim().removePrefix("v").split("-", "+")[0].split(".").map { it.toIntOrNull() ?: 0 }
        val len = maxOf(rParts.size, cParts.size)
        for (i in 0 until len) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        return false
    }

    suspend fun checkForUpdates(currentVersion: String = CURRENT_DESKTOP_VERSION): Result<DesktopReleaseUpdateInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val ghReq = Request.Builder()
                    .url(GITHUB_RELEASES_API)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "UTA-WAVE-Desktop")
                    .get()
                    .build()
                client.newCall(ghReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val json = JSONObject(resp.body?.string().orEmpty())
                        val tag = json.optString("tag_name", "").trim().removePrefix("v")
                        if (tag.isNotBlank()) {
                            return@runCatching DesktopReleaseUpdateInfo(
                                currentVersion = currentVersion,
                                latestVersion = tag,
                                releaseNotes = json.optString("body", "").take(500),
                                downloadUrl = json.optString("html_url", "https://github.com/aftab125-del/UTA-WAVE/releases"),
                                isUpdateAvailable = isNewerVersion(tag, currentVersion)
                            )
                        }
                    }
                }

                // Fallback to version.json manifest
                val manifestReq = Request.Builder().url(VERSION_JSON_FALLBACK).get().build()
                client.newCall(manifestReq).execute().use { resp ->
                    if (!resp.isSuccessful) error("Update check HTTP ${resp.code}")
                    val json = JSONObject(resp.body?.string().orEmpty())
                    val ver = json.optString("desktopVersion", json.optString("versionName", currentVersion)).removePrefix("v")
                    DesktopReleaseUpdateInfo(
                        currentVersion = currentVersion,
                        latestVersion = ver,
                        releaseNotes = json.optString("changelog", json.optString("notes", "")),
                        downloadUrl = json.optString("desktopUrl", json.optString("downloadUrl", "https://github.com/aftab125-del/UTA-WAVE/releases")),
                        isUpdateAvailable = isNewerVersion(ver, currentVersion)
                    )
                }
            }
        }
}
