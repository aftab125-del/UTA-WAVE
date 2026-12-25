package com.uta.wave.desktop.account

import com.uta.wave.desktop.audio.DesktopAudioToolsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

enum class DesktopBrowserType(val label: String, val ytDlpId: String) {
    EDGE("Microsoft Edge", "edge"),
    CHROME("Google Chrome", "chrome"),
    BRAVE("Brave", "brave"),
    FIREFOX("Firefox", "firefox")
}

data class ImportedCookieSession(
    val cookieHeader: String,
    val sapisid: String?,
    val browserLabel: String
)

/**
 * 1-Click Windows browser cookie extractor (Chrome, Edge, Brave, Firefox) modeled after
 * Echo Desktop `cookies/browsers.go`. Uses managed `yt-dlp.exe --cookies-from-browser` to
 * extract fresh `.youtube.com` / `.spotify.com` Netscape cookies without manual DevTools copying.
 */
object DesktopBrowserCookieImporter {

    fun detectInstalledBrowsers(): List<DesktopBrowserType> {
        val localAppData = System.getenv("LOCALAPPDATA")
            ?: (System.getProperty("user.home") + File.separator + "AppData" + File.separator + "Local")
        val roamingAppData = System.getenv("APPDATA")
            ?: (System.getProperty("user.home") + File.separator + "AppData" + File.separator + "Roaming")

        return buildList {
            if (File(localAppData, """Microsoft\Edge\User Data""").exists()) add(DesktopBrowserType.EDGE)
            if (File(localAppData, """Google\Chrome\User Data""").exists()) add(DesktopBrowserType.CHROME)
            if (File(localAppData, """BraveSoftware\Brave-Browser\User Data""").exists()) add(DesktopBrowserType.BRAVE)
            if (File(roamingAppData, """Mozilla\Firefox\Profiles""").exists()) add(DesktopBrowserType.FIREFOX)
        }
    }

    /**
     * Pure Netscape `cookies.txt` parser extracting matching domain cookies into an HTTP `Cookie` header.
     */
    fun extractDomainCookiesFromNetscape(
        netscapeText: String,
        targetDomainSuffix: String = "youtube.com",
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): Pair<String, Map<String, String>> {
        val ordered = LinkedHashMap<String, String>()
        netscapeText.lineSequence().forEach { rawLine ->
            var line = rawLine.trim()
            if (line.startsWith("#HttpOnly_", ignoreCase = true)) {
                line = line.substringAfter("#HttpOnly_")
            } else if (line.isEmpty() || line.startsWith("#")) {
                return@forEach
            }
            val fields = line.split('\t')
            if (fields.size != 7) return@forEach
            val domain = fields[0].trimStart('.').lowercase()
            if (domain != targetDomainSuffix && !domain.endsWith(".$targetDomainSuffix")) return@forEach
            val expiry = fields[4].trim().toLongOrNull() ?: 0L
            if (expiry in 1L until nowEpochSec) return@forEach
            val name = fields[5].trim()
            val value = fields[6].trim()
            if (name.isNotEmpty() && value.isNotEmpty()) {
                ordered[name] = value
            }
        }
        val header = ordered.entries.joinToString("; ") { "${it.key}=${it.value}" }
        return header to ordered
    }

    suspend fun importYouTubeCookies(browser: DesktopBrowserType): Result<ImportedCookieSession> =
        extractCookiesInternal(browser, "https://music.youtube.com/", "youtube.com").mapCatching { (header, map) ->
            val sapisid = map["SAPISID"] ?: map["__Secure-3PAPISID"] ?: map["__Secure-1PAPISID"]
            if (sapisid.isNullOrBlank()) {
                error("${browser.label} has no active YouTube Music session. Sign in at music.youtube.com in ${browser.label} first (or close browser windows if Chromium cookie DB is locked).")
            }
            ImportedCookieSession(cookieHeader = header, sapisid = sapisid, browserLabel = browser.label)
        }

    suspend fun importSpotifySpDc(browser: DesktopBrowserType): Result<Pair<String, String>> =
        extractCookiesInternal(browser, "https://open.spotify.com/", "spotify.com").mapCatching { (_, map) ->
            val spDc = map["sp_dc"]
            if (spDc.isNullOrBlank()) {
                error("No Spotify sp_dc session found in ${browser.label}. Sign in at open.spotify.com first.")
            }
            spDc to (map["sp_key"] ?: "")
        }

    private suspend fun extractCookiesInternal(
        browser: DesktopBrowserType,
        probeUrl: String,
        domainSuffix: String
    ): Result<Pair<String, Map<String, String>>> = withContext(Dispatchers.IO) {
        val tools = DesktopAudioToolsManager.getInstance()
        val ytDlp = tools.resolveYtDlpPath()
        if (ytDlp.isNullOrBlank()) {
            return@withContext Result.failure(IllegalStateException("yt-dlp is required for 1-click browser cookie import. Install binaries in Settings -> Audio Engine first."))
        }

        val tempDir = File(DesktopAudioToolsManager.getToolsBinDir().parentFile, "cache").apply { mkdirs() }
        val tmpCookies = File(tempDir, ".tmp_cookies_${System.currentTimeMillis()}.txt")
        try {
            val args = listOf(
                ytDlp,
                "--no-warnings",
                "--skip-download",
                "--cookies-from-browser", browser.ytDlpId,
                "--cookies", tmpCookies.absolutePath,
                probeUrl
            )
            val proc = ProcessBuilder(args).redirectErrorStream(true).start()
            val output = proc.inputStream.bufferedReader().readText()
            val finished = proc.waitFor(25, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return@withContext Result.failure(IllegalStateException("Cookie extraction from ${browser.label} timed out"))
            }

            if (!tmpCookies.exists() || tmpCookies.length() == 0L) {
                val hint = if (output.contains("Could not copy", ignoreCase = true) || output.contains("permission", ignoreCase = true)) {
                    "Close ${browser.label} windows briefly so Windows releases its Cookie database lock, then retry."
                } else {
                    output.lines().lastOrNull { it.isNotBlank() } ?: "Could not read cookies from ${browser.label}"
                }
                return@withContext Result.failure(IllegalStateException(hint))
            }

            val parsed = extractDomainCookiesFromNetscape(tmpCookies.readText(Charsets.UTF_8), domainSuffix)
            Result.success(parsed)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            runCatching { tmpCookies.delete() }
        }
    }
}
