package com.uta.wave.data.innertube.potoken

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.annotation.MainThread
import com.uta.wave.data.innertube.StreamNetworkConfig
import com.uta.wave.data.innertube.cipher.CipherDeobfuscator
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class PoTokenResult(
    val playerRequestPoToken: String,
    val streamingDataPoToken: String
)

class PoTokenException(message: String) : Exception(message)

class BadWebViewException(message: String) : Exception(message)

internal fun buildExceptionForJsError(error: String): Exception {
    return if (error.contains("SyntaxError")) BadWebViewException(error) else PoTokenException(error)
}

@SuppressLint("SetJavaScriptEnabled")
class PoTokenWebView private constructor(
    context: Context,
    private val initContinuation: Continuation<PoTokenWebView>
) {
    private val webView = WebView(context)
    private val scope = MainScope()
    private val poTokenContinuations =
        Collections.synchronizedMap(mutableMapOf<String, Continuation<String>>())
    private val exceptionHandler = CoroutineExceptionHandler { _, t ->
        onInitializationErrorCloseAndCancel(t)
    }
    private var expirationInstant: Instant = Instant.EPOCH
    @Volatile
    private var completedInit = false

    init {
        val webViewSettings = webView.settings
        webViewSettings.javaScriptEnabled = true
        webViewSettings.userAgentString = USER_AGENT
        webViewSettings.blockNetworkLoads = true

        webView.addJavascriptInterface(this, JS_INTERFACE)
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                val msg = m.message()
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    AppLogger.w("PoTokenWebView JS error: $msg")
                }
                if (msg.contains("Uncaught")) {
                    val fmt = "\"$msg\", source: ${m.sourceId()} (${m.lineNumber()})"
                    val exception = BadWebViewException(fmt)
                    onInitializationErrorCloseAndCancel(exception)
                    popAllPoTokenContinuations().forEach { (_, cont) ->
                        runCatching { cont.resumeWithException(exception) }
                    }
                }
                return super.onConsoleMessage(m)
            }
        }
    }

    private fun loadHtmlAndObtainBotguard() {
        scope.launch(exceptionHandler) {
            val html = withContext(Dispatchers.IO) {
                webView.context.assets.open("po_token.html").bufferedReader().use { it.readText() }
            }
            val data = html.replaceFirst("</script>", "\n$JS_INTERFACE.downloadAndRunBotguard()</script>")
            webView.loadDataWithBaseURL("https://www.youtube.com", data, "text/html", "utf-8", null)
        }
    }

    @JavascriptInterface
    fun downloadAndRunBotguard() {
        makeBotguardServiceRequest(
            "https://www.youtube.com/api/jnn/v1/Create",
            "[ \"$REQUEST_KEY\" ]"
        ) { responseBody ->
            val parsedChallengeData = parseChallengeData(responseBody)
            webView.post {
                webView.evaluateJavascript(
                    """try {
                        data = $parsedChallengeData;
                        runBotGuard(data).then(function (result) {
                            this.webPoSignalOutput = result.webPoSignalOutput;
                            $JS_INTERFACE.onRunBotguardResult(result.botguardResponse);
                        }, function (error) {
                            $JS_INTERFACE.onJsInitializationError(error + "\n" + (error.stack || ''));
                        });
                    } catch (error) {
                        $JS_INTERFACE.onJsInitializationError(error + "\n" + (error.stack || ''));
                    }""",
                    null
                )
            }
        }
    }

    @JavascriptInterface
    fun onJsInitializationError(error: String) {
        onInitializationErrorCloseAndCancel(buildExceptionForJsError(error))
    }

    @JavascriptInterface
    fun onRunBotguardResult(botguardResponse: String) {
        makeBotguardServiceRequest(
            "https://www.youtube.com/api/jnn/v1/GenerateIT",
            "[ \"$REQUEST_KEY\", \"$botguardResponse\" ]"
        ) { responseBody ->
            try {
                val (integrityToken, expirationTimeInSeconds) = parseIntegrityTokenData(responseBody)
                expirationInstant =
                    Instant.now().plusSeconds(expirationTimeInSeconds).minus(10, ChronoUnit.MINUTES)

                webView.post {
                    webView.evaluateJavascript(
                        """try {
                            this.integrityToken = $integrityToken;
                            createPoTokenMinter(webPoSignalOutput, integrityToken).then(function() {
                                $JS_INTERFACE.onMinterCreated();
                            }).catch(function(error) {
                                $JS_INTERFACE.onJsInitializationError(error + "\n" + (error.stack || ''));
                            });
                        } catch (error) {
                            $JS_INTERFACE.onJsInitializationError(error + "\n" + (error.stack || ''));
                        }""",
                        null
                    )
                }
            } catch (e: Exception) {
                onInitializationErrorCloseAndCancel(
                    PoTokenException("parseIntegrityTokenData failed: ${e.message}")
                )
            }
        }
    }

    @JavascriptInterface
    fun onMinterCreated() {
        if (!completedInit) {
            completedInit = true
            runCatching { initContinuation.resume(this) }
        }
    }

    suspend fun generatePoToken(identifier: String): String {
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                addPoTokenEmitter(identifier, cont)
                val safeId = identifier.replace("\\", "\\\\").replace("\"", "\\\"")
                webView.evaluateJavascript(
                    """try {
                        var identifier = "$safeId";
                        var u8Identifier = ${stringToU8(identifier)};
                        obtainPoToken(u8Identifier).then(function(poTokenU8) {
                            var poTokenU8String = poTokenU8.join(",");
                            $JS_INTERFACE.onObtainPoTokenResult(identifier, poTokenU8String);
                        }).catch(function(error) {
                            $JS_INTERFACE.onObtainPoTokenError(identifier, error + "\n" + (error.stack || ''));
                        });
                    } catch (error) {
                        $JS_INTERFACE.onObtainPoTokenError("$safeId", error + "\n" + (error.stack || ''));
                    }""",
                    null
                )
            }
        }
    }

    @JavascriptInterface
    fun onObtainPoTokenError(identifier: String, error: String) {
        popPoTokenContinuation(identifier)?.let { cont ->
            runCatching { cont.resumeWithException(buildExceptionForJsError(error)) }
        }
    }

    @JavascriptInterface
    fun onObtainPoTokenResult(identifier: String, poTokenU8: String) {
        val poToken = try {
            u8ToBase64(poTokenU8)
        } catch (t: Throwable) {
            popPoTokenContinuation(identifier)?.let { runCatching { it.resumeWithException(t) } }
            return
        }
        popPoTokenContinuation(identifier)?.let { runCatching { it.resume(poToken) } }
    }

    val isExpired: Boolean
        get() = Instant.now().isAfter(expirationInstant)

    private fun addPoTokenEmitter(identifier: String, continuation: Continuation<String>) {
        poTokenContinuations[identifier] = continuation
    }

    private fun popPoTokenContinuation(identifier: String): Continuation<String>? {
        return poTokenContinuations.remove(identifier)
    }

    private fun popAllPoTokenContinuations(): Map<String, Continuation<String>> {
        synchronized(poTokenContinuations) {
            val result = poTokenContinuations.toMap()
            poTokenContinuations.clear()
            return result
        }
    }

    private fun makeBotguardServiceRequest(
        url: String,
        data: String,
        handleResponseBody: (String) -> Unit
    ) {
        scope.launch(exceptionHandler) {
            val request = okhttp3.Request.Builder()
                .post(data.toRequestBody())
                .headers(
                    mapOf(
                        "User-Agent" to USER_AGENT,
                        "Accept" to "application/json",
                        "Content-Type" to "application/json+protobuf",
                        "x-goog-api-key" to GOOGLE_API_KEY,
                        "x-user-agent" to "grpc-web-javascript/0.1"
                    ).toHeaders()
                )
                .url(url)
                .build()

            val body = withContext(Dispatchers.IO) {
                StreamNetworkConfig.applyToOkHttp(
                    OkHttpClient.Builder()
                        .connectTimeout(10, TimeUnit.SECONDS)
                        .readTimeout(12, TimeUnit.SECONDS)
                ).build().newCall(request).execute().use { response ->
                    if (response.code != 200) {
                        throw PoTokenException("BotGuard HTTP ${response.code}")
                    }
                    response.body?.string() ?: throw PoTokenException("Empty BotGuard response")
                }
            }
            handleResponseBody(body)
        }
    }

    private fun onInitializationErrorCloseAndCancel(error: Throwable) {
        webView.post { close() }
        if (!completedInit) {
            completedInit = true
            runCatching { initContinuation.resumeWithException(error) }
        }
    }

    @MainThread
    fun close() {
        scope.cancel()
        runCatching {
            webView.clearHistory()
            webView.clearCache(true)
            webView.loadUrl("about:blank")
            webView.onPause()
            webView.removeAllViews()
            webView.destroy()
        }
    }

    companion object {
        private const val GOOGLE_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
        private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val JS_INTERFACE = "PoTokenWebView"

        suspend fun getNewPoTokenGenerator(context: Context): PoTokenWebView {
            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val potWv = PoTokenWebView(context, cont)
                    potWv.loadHtmlAndObtainBotguard()
                }
            }
        }
    }
}

object PoTokenGenerator {
    private const val POTOKEN_TIMEOUT_MS = 8_000L

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val webViewSupported by lazy { runCatching { CookieManager.getInstance() }.isSuccess }
    @Volatile
    private var webViewBadImpl = false

    private val webPoTokenGenLock = Mutex()
    private var webPoTokenSessionId: String? = null
    private var webPoTokenStreamingPot: String? = null
    private var webPoTokenGenerator: PoTokenWebView? = null

    fun initialize() {
        val ctx = CipherDeobfuscator.appContextOrNull ?: return
        if (!webViewSupported || webViewBadImpl) return
        bgScope.launch {
            try {
                webPoTokenGenLock.withLock {
                    if (webPoTokenGenerator == null) {
                        val session = "init-" + System.currentTimeMillis()
                        webPoTokenSessionId = session
                        val gen = withTimeout(POTOKEN_TIMEOUT_MS) {
                            PoTokenWebView.getNewPoTokenGenerator(ctx)
                        }
                        webPoTokenGenerator = gen
                        webPoTokenStreamingPot = withTimeout(POTOKEN_TIMEOUT_MS) {
                            gen.generatePoToken(session)
                        }
                    }
                }
            } catch (e: Exception) {
                AppLogger.w("PoToken pre-init skipped: ${e.message}")
            }
        }
    }

    suspend fun getWebClientPoToken(videoId: String, sessionId: String): PoTokenResult? {
        val ctx = CipherDeobfuscator.appContextOrNull ?: return null
        if (!webViewSupported || webViewBadImpl || sessionId.isBlank()) return null

        return try {
            withTimeout(POTOKEN_TIMEOUT_MS) {
                getWebClientPoTokenInternal(ctx, videoId, sessionId, forceRecreate = false)
            }
        } catch (_: TimeoutCancellationException) {
            webPoTokenGenLock.withLock {
                runCatching {
                    withContext(Dispatchers.Main) { webPoTokenGenerator?.close() }
                }
                webPoTokenGenerator = null
                webPoTokenStreamingPot = null
                webPoTokenSessionId = null
            }
            null
        } catch (e: Exception) {
            if (e is BadWebViewException) {
                webViewBadImpl = true
            }
            null
        }
    }

    fun getWebClientPoTokenBlocking(videoId: String, sessionId: String): PoTokenResult? {
        return runBlocking { getWebClientPoToken(videoId, sessionId) }
    }

    private suspend fun getWebClientPoTokenInternal(
        ctx: Context,
        videoId: String,
        sessionId: String,
        forceRecreate: Boolean
    ): PoTokenResult {
        val (poTokenGenerator, streamingPot, hasBeenRecreated) = webPoTokenGenLock.withLock {
            val shouldRecreate = forceRecreate ||
                webPoTokenGenerator == null ||
                webPoTokenGenerator?.isExpired == true ||
                webPoTokenSessionId != sessionId

            if (shouldRecreate) {
                webPoTokenSessionId = sessionId
                withContext(Dispatchers.Main) { webPoTokenGenerator?.close() }
                val gen = PoTokenWebView.getNewPoTokenGenerator(ctx)
                webPoTokenGenerator = gen
                webPoTokenStreamingPot = gen.generatePoToken(sessionId)
            }
            Triple(webPoTokenGenerator!!, webPoTokenStreamingPot!!, shouldRecreate)
        }

        val playerPot = try {
            poTokenGenerator.generatePoToken(videoId)
        } catch (t: Throwable) {
            if (hasBeenRecreated) {
                return PoTokenResult(playerRequestPoToken = streamingPot, streamingDataPoToken = streamingPot)
            }
            return getWebClientPoTokenInternal(ctx, videoId, sessionId, forceRecreate = true)
        }

        return PoTokenResult(
            playerRequestPoToken = playerPot.ifBlank { streamingPot },
            streamingDataPoToken = streamingPot
        )
    }
}
