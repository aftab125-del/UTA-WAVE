package com.uta.wave.data.innertube.cipher

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.URLDecoder
import java.net.URLEncoder

object CipherDeobfuscator {
    @Volatile
    var appContextOrNull: Context? = null
        private set

    @Volatile
    private var initialized = false

    fun initialize(context: Context) {
        val app = context.applicationContext
        appContextOrNull = app
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            PlayerConfigStore.initialize(app)
            PlayerConfigStore.scheduleStartupRefresh()
            initialized = true
        }
    }

    private var cipherWebView: CipherWebView? = null
    private var builtConfigEpoch = -1

    @Volatile
    var currentPlayerHash: String? = null
        private set

    private val deobfuscateMutex = Mutex()
    private val rendererRecoveryPolicy = RendererRecoveryPolicy()

    suspend fun signatureTimestamp(): Int? {
        if (appContextOrNull == null) return null
        val (playerJs, hash) = PlayerJsFetcher.getPlayerJs(forceRefresh = false) ?: return null
        return FunctionNameExtractor.extractSignatureTimestamp(playerJs, hash)
    }

    suspend fun prewarm() {
        if (appContextOrNull == null) return
        deobfuscateMutex.withLock {
            try {
                getOrCreateWebView(forceRefresh = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: CipherRendererGoneException) {
                onRendererGone()
            } catch (_: Exception) {
            }
        }
    }

    suspend fun deobfuscateStreamUrl(signatureCipher: String, videoId: String): String? {
        if (appContextOrNull == null) return null
        return deobfuscateMutex.withLock {
            try {
                deobfuscateInternal(signatureCipher, isRetry = false)?.also {
                    rendererRecoveryPolicy.onSuccess()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: CipherRendererGoneException) {
                onRendererGone()
                null
            } catch (_: Exception) {
                try {
                    PlayerJsFetcher.invalidateCache()
                    closeWebView()
                    deobfuscateInternal(signatureCipher, isRetry = true)?.also {
                        rendererRecoveryPolicy.onSuccess()
                    }
                } catch (retryE: CancellationException) {
                    throw retryE
                } catch (_: CipherRendererGoneException) {
                    onRendererGone()
                    null
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    suspend fun transformNParamInUrl(url: String): String {
        if (appContextOrNull == null) return url
        return deobfuscateMutex.withLock {
            try {
                transformNInternal(url)
            } catch (e: CancellationException) {
                throw e
            } catch (_: CipherRendererGoneException) {
                onRendererGone()
                url
            } catch (_: Exception) {
                url
            }
        }
    }

    suspend fun onStreamRejected(): Boolean = PlayerConfigStore.refreshAfterStreamRejection()

    private suspend fun deobfuscateInternal(signatureCipher: String, isRetry: Boolean): String? {
        val params = parseQueryParamsJvm(signatureCipher)
        val obfuscatedSig = params["s"] ?: return null
        val sigParam = params["sp"] ?: "signature"
        val baseUrl = params["url"] ?: return null

        val webView = getOrCreateWebView(forceRefresh = isRetry) ?: return null
        val deobfuscatedSig = webView.deobfuscateSignature(obfuscatedSig)
        val separator = if ("?" in baseUrl) "&" else "?"
        val rawUrl = "$baseUrl$separator$sigParam=${Uri.encode(deobfuscatedSig)}"
        return if (webView.nFunctionAvailable) transformNWithWebView(rawUrl, webView) else rawUrl
    }

    private suspend fun transformNInternal(url: String): String {
        val webView = getOrCreateWebView(forceRefresh = false) ?: return url
        if (!webView.nFunctionAvailable) return url
        val transformed = transformNWithWebView(url, webView)
        rendererRecoveryPolicy.onSuccess()
        return transformed
    }

    private suspend fun transformNWithWebView(url: String, webView: CipherWebView): String {
        val nMatch = Regex("[?&]n=([^&]+)").find(url) ?: return url
        val nValue = Uri.decode(nMatch.groupValues[1])
        val transformedN = webView.transformN(nValue)
        if (transformedN.isBlank() || transformedN == nValue) return url
        return url.replaceFirst(Regex("([?&])n=[^&]+"), "$1n=${Uri.encode(transformedN)}")
    }

    private suspend fun onRendererGone() {
        rendererRecoveryPolicy.onFailure(SystemClock.elapsedRealtime())
        closeWebView()
    }

    private suspend fun getOrCreateWebView(forceRefresh: Boolean): CipherWebView? {
        val ctx = appContextOrNull ?: return null
        if (cipherWebView?.isDead == true) closeWebView()
        if (!rendererRecoveryPolicy.shouldAttempt(SystemClock.elapsedRealtime())) return null

        val epochAtStart = PlayerConfigStore.configEpoch
        if (!forceRefresh && cipherWebView != null && builtConfigEpoch == epochAtStart) {
            return cipherWebView
        }

        var builtEpoch = epochAtStart
        if (cipherWebView != null) closeWebView()

        val (playerJs, hash) = PlayerJsFetcher.getPlayerJs(forceRefresh = forceRefresh) ?: return null
        var analysis = FunctionNameExtractor.analyzePlayerJs(playerJs, knownHash = hash)

        val sigFromConfig = analysis.sigInfo?.isHardcoded == true
        val nFromConfig = analysis.nFuncInfo?.isHardcoded == true
        if (!sigFromConfig || !nFromConfig) {
            if (PlayerConfigStore.forceRefresh(missingHash = hash)) {
                analysis = FunctionNameExtractor.analyzePlayerJs(playerJs, knownHash = hash)
                builtEpoch = PlayerConfigStore.configEpoch
            }
        }

        if (analysis.sigInfo == null && analysis.nFuncInfo == null) return null

        val created = CipherWebView.create(
            context = ctx,
            playerJs = playerJs,
            sigInfo = analysis.sigInfo,
            nFuncInfo = analysis.nFuncInfo
        )
        cipherWebView = created
        currentPlayerHash = hash
        builtConfigEpoch = builtEpoch
        return created
    }

    private suspend fun closeWebView() {
        withContext(Dispatchers.Main) {
            runCatching { cipherWebView?.close() }
        }
        cipherWebView = null
        currentPlayerHash = null
    }

    internal fun parseQueryParamsJvm(query: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        for (pair in query.split("&")) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val key = URLDecoder.decode(pair.substring(0, idx), Charsets.UTF_8.name())
                val value = URLDecoder.decode(pair.substring(idx + 1), Charsets.UTF_8.name())
                result[key] = value
            }
        }
        return result
    }

    internal fun assembleCipherUrlForTest(baseUrl: String, sigParam: String, decodedSig: String): String {
        val sep = if ("?" in baseUrl) "&" else "?"
        val encoded = URLEncoder.encode(decodedSig, Charsets.UTF_8.name())
        return "$baseUrl$sep$sigParam=$encoded"
    }
}
