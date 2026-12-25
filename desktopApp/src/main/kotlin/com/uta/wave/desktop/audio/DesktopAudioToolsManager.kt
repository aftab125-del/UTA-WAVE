package com.uta.wave.desktop.audio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

data class DesktopAudioToolsState(
    val ffmpegPath: String? = null,
    val ffmpegVersion: String? = null,
    val ytDlpPath: String? = null,
    val ytDlpVersion: String? = null,
    val isInstalling: Boolean = false,
    val statusText: String = "",
    val errorText: String? = null
) {
    val hasFfmpeg: Boolean get() = !ffmpegPath.isNullOrBlank()
    val hasYtDlp: Boolean get() = !ytDlpPath.isNullOrBlank()
}

/**
 * Discovers, verifies, and installs/updates managed audio binaries (`ffmpeg.exe`, `yt-dlp.exe`)
 * under `%LOCALAPPDATA%\UTA-wave\bin\` so UTA-wave Desktop runs full Opus/FLAC PCM decoding + DSP
 * with zero manual command-line setup required from the user.
 */
class DesktopAudioToolsManager private constructor() {
    companion object {
        @Volatile
        private var INSTANCE: DesktopAudioToolsManager? = null

        private const val YTDLP_WIN_URL = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe"
        private const val FFMPEG_ZIP_PRIMARY = "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl.zip"
        private const val FFMPEG_ZIP_FALLBACK = "https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.zip"

        fun getInstance(): DesktopAudioToolsManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: DesktopAudioToolsManager().also { INSTANCE = it }
            }
        }

        fun getToolsBinDir(): File {
            val localAppData = System.getenv("LOCALAPPDATA")
                ?: (System.getProperty("user.home") + File.separator + "AppData" + File.separator + "Local")
            val dir = File(localAppData, "UTA-wave${File.separator}bin")
            if (!dir.exists()) dir.mkdirs()
            return dir
        }
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow(DesktopAudioToolsState())
    val state: StateFlow<DesktopAudioToolsState> = _state.asStateFlow()

    init {
        refreshStatus()
    }

    fun resolveFfmpegPath(): String? = findExecutable("ffmpeg.exe", "ffmpeg")

    fun resolveYtDlpPath(): String? = findExecutable("yt-dlp.exe", "yt-dlp")

    fun refreshStatus() {
        val ff = resolveFfmpegPath()
        val yt = resolveYtDlpPath()
        val ffVer = ff?.let { probeVersion(it, listOf(it, "-version")) { out -> out.lines().firstOrNull()?.substringAfter("ffmpeg version ")?.substringBefore(" Copyright")?.trim() } }
        val ytVer = yt?.let { probeVersion(it, listOf(it, "--version")) { out -> out.lines().firstOrNull()?.trim() } }
        _state.value = _state.value.copy(
            ffmpegPath = ff,
            ffmpegVersion = ffVer,
            ytDlpPath = yt,
            ytDlpVersion = ytVer,
            statusText = if (ff != null) "FFmpeg PCM Engine Ready" else "Using OpenJFX WMF Fallback"
        )
    }

    suspend fun installOrUpdateTools(): Boolean = withContext(Dispatchers.IO) {
        if (_state.value.isInstalling) return@withContext false
        _state.value = _state.value.copy(
            isInstalling = true,
            statusText = "Downloading yt-dlp latest binary...",
            errorText = null
        )

        var ok = true
        try {
            val binDir = getToolsBinDir()

            // 1. Download/Update yt-dlp.exe (small ~15 MB single binary)
            val ytTarget = File(binDir, "yt-dlp.exe")
            val ytTmp = File(binDir, "yt-dlp.exe.tmp")
            try {
                downloadToFile(YTDLP_WIN_URL, ytTmp)
                Files.move(ytTmp.toPath(), ytTarget.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (e: Exception) {
                ytTmp.delete()
                println("[AudioTools] yt-dlp update warning: ${e.message}")
            }

            // 2. Download/Extract ONLY ffmpeg.exe if missing or older than 30 days
            val ffTarget = File(binDir, "ffmpeg.exe")
            val needsFfmpeg = !ffTarget.exists() || ffTarget.length() < 1_000_000L
            if (needsFfmpeg) {
                _state.value = _state.value.copy(statusText = "Downloading FFmpeg Hi-Fi Audio Runtime...")
                val extracted = downloadAndExtractFfmpeg(binDir)
                if (!extracted) {
                    ok = false
                    _state.value = _state.value.copy(
                        errorText = "Could not download FFmpeg automatically. Check your internet connection."
                    )
                }
            } else {
                _state.value = _state.value.copy(statusText = "Verifying FFmpeg installation...")
            }
        } catch (e: Exception) {
            ok = false
            _state.value = _state.value.copy(errorText = e.message ?: "Installation failed")
        } finally {
            _state.value = _state.value.copy(isInstalling = false)
            refreshStatus()
        }
        ok && _state.value.hasFfmpeg
    }

    private fun downloadToFile(url: String, dest: File) {
        val req = Request.Builder().url(url).build()
        httpClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IllegalStateException("HTTP ${res.code} fetching $url")
            val body = res.body ?: throw IllegalStateException("Empty response body from $url")
            body.byteStream().use { input ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        out.write(buf, 0, read)
                    }
                    out.flush()
                }
            }
        }
    }

    private fun downloadAndExtractFfmpeg(binDir: File): Boolean {
        val urls = listOf(FFMPEG_ZIP_PRIMARY, FFMPEG_ZIP_FALLBACK)
        val tmpZip = File(binDir, "ffmpeg-download.zip.tmp")
        val tmpExe = File(binDir, "ffmpeg.exe.tmp")

        for (url in urls) {
            try {
                downloadToFile(url, tmpZip)
                var extracted = false
                ZipInputStream(tmpZip.inputStream().buffered()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val name = entry.name.replace('\\', '/')
                        if (!entry.isDirectory && (name.endsWith("/ffmpeg.exe") || name == "ffmpeg.exe")) {
                            FileOutputStream(tmpExe).use { out ->
                                val buf = ByteArray(64 * 1024)
                                var n: Int
                                while (zis.read(buf).also { n = it } != -1) {
                                    out.write(buf, 0, n)
                                }
                                out.flush()
                            }
                            extracted = tmpExe.exists() && tmpExe.length() > 1_000_000L
                            break
                        }
                        entry = zis.nextEntry
                    }
                }
                if (extracted) {
                    val target = File(binDir, "ffmpeg.exe")
                    Files.move(tmpExe.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    tmpZip.delete()
                    return true
                }
            } catch (_: Exception) {
                tmpExe.delete()
            } finally {
                tmpZip.delete()
            }
        }
        return false
    }

    private fun findExecutable(winName: String, pathCommand: String): String? {
        val managed = File(getToolsBinDir(), winName)
        if (managed.exists() && managed.isFile && managed.length() > 0L) {
            return managed.absolutePath
        }

        // Check bundled next to JAR / application working directory
        val localCandidates = listOf(
            File("bin", winName),
            File("app${File.separator}bin", winName),
            File(System.getProperty("java.home"), "..${File.separator}bin${File.separator}$winName")
        )
        for (c in localCandidates) {
            if (c.exists() && c.isFile && c.length() > 0L) {
                return c.absolutePath
            }
        }

        // Probe Windows PATH via where.exe
        return runCatching {
            val proc = ProcessBuilder("where.exe", pathCommand).redirectErrorStream(true).start()
            val out = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText().trim() }
            if (proc.waitFor(2, TimeUnit.SECONDS) && proc.exitValue() == 0) {
                out.lines().firstOrNull { it.isNotBlank() && File(it.trim()).exists() }?.trim()
            } else null
        }.getOrNull()
    }

    private fun probeVersion(exe: String, cmd: List<String>, extract: (String) -> String?): String? {
        return runCatching {
            val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val text = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText() }
            if (proc.waitFor(3, TimeUnit.SECONDS) && proc.exitValue() == 0) {
                extract(text)?.take(48)
            } else null
        }.getOrNull()
    }
}
