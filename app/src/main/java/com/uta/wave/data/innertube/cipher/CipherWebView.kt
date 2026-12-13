package com.uta.wave.data.innertube.cipher

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class CipherException(message: String) : Exception(message)
class CipherRendererGoneException(message: String) : Exception(message)

@SuppressLint("SetJavaScriptEnabled")
class CipherWebView private constructor(
    context: Context,
    private val sigInfo: FunctionNameExtractor.SigFunctionInfo?,
    private val nFuncInfo: FunctionNameExtractor.NFunctionInfo?,
    initCont: Continuation<CipherWebView>
) {
    private val webView = WebView(context)
    private var initContinuation: Continuation<CipherWebView>? = initCont
    private val sigSlot = RequestSlot<String>()
    private val nSlot = RequestSlot<String>()

    private class RequestSlot<T> {
        private var continuation: Continuation<T>? = null
        private var requestId = 0

        @Synchronized
        fun arm(cont: Continuation<T>): Int {
            continuation = cont
            return ++requestId
        }

        @Synchronized
        fun takeIfCurrent(id: Int): Continuation<T>? =
            if (id == requestId) continuation.also { continuation = null } else null

        @Synchronized
        fun takeAny(): Continuation<T>? = continuation.also { continuation = null }
    }

    @Volatile
    var isDead: Boolean = false
        private set

    @Volatile
    private var destroyed = false

    @Volatile
    var nFunctionAvailable: Boolean = false
        private set

    @Volatile
    var sigFunctionAvailable: Boolean = false
        private set

    @Volatile
    var discoveredNFuncName: String? = null
        private set

    init {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.allowFileAccess = true
        @Suppress("DEPRECATION")
        settings.allowFileAccessFromFileURLs = true
        settings.blockNetworkLoads = true

        webView.addJavascriptInterface(this, JS_INTERFACE)
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                val msg = m.message()
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR && !msg.contains("is not defined")) {
                    AppLogger.w("CipherWebView JS error: $msg")
                }
                return super.onConsoleMessage(m)
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                val didCrash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) detail.didCrash() else true
                onRendererGone("WebView render process gone (didCrash=$didCrash)")
                return true
            }
        }
    }

    private fun onRendererGone(reason: String) {
        isDead = true
        val e = CipherRendererGoneException(reason)
        takeInitContinuation()?.resumeSafely { it.resumeWithException(e) }
        sigSlot.takeAny()?.resumeSafely { it.resumeWithException(e) }
        nSlot.takeAny()?.resumeSafely { it.resumeWithException(e) }
        destroyWebView()
    }

    @Synchronized
    private fun takeInitContinuation(): Continuation<CipherWebView>? =
        initContinuation.also { initContinuation = null }

    private inline fun <T> T.resumeSafely(block: (T) -> Unit) {
        runCatching { block(this) }
    }

    private fun loadPreparedPlayerJs(cacheDir: File) {
        webView.loadDataWithBaseURL(
            "file://${cacheDir.absolutePath}/",
            buildDiscoveryHtml(),
            "text/html",
            "utf-8",
            null
        )
    }

    private fun buildDiscoveryHtml(): String = """<!DOCTYPE html>
<html><head><script>
function deobfuscateSig(funcName, constantArg, obfuscatedSig, reqId) {
    try {
        var func = window._cipherSigFunc;
        if (typeof func !== 'function') {
            $JS_INTERFACE.onSigError(reqId, "Sig func not found");
            return;
        }
        var result;
        if (func.length === 1) {
            result = func(obfuscatedSig);
        } else if (constantArg !== null && constantArg !== undefined) {
            result = func(constantArg, obfuscatedSig);
        } else {
            result = func(obfuscatedSig);
        }
        if (result === undefined || result === null) {
            $JS_INTERFACE.onSigError(reqId, "Sig function returned null");
            return;
        }
        $JS_INTERFACE.onSigResult(reqId, String(result));
    } catch (error) {
        $JS_INTERFACE.onSigError(reqId, error + "\n" + (error.stack || ""));
    }
}
function transformN(nValue, reqId) {
    try {
        var func = window._nTransformFunc;
        if (typeof func !== 'function') {
            $JS_INTERFACE.onNError(reqId, "N-transform func not available");
            return;
        }
        var result = func(nValue);
        if (result === undefined || result === null) {
            $JS_INTERFACE.onNError(reqId, "N-transform returned null");
            return;
        }
        $JS_INTERFACE.onNResult(reqId, String(result));
    } catch (error) {
        $JS_INTERFACE.onNError(reqId, error + "\n" + (error.stack || ""));
    }
}
function discoverAndInit() {
    var sigFuncName = typeof window._cipherSigFunc === 'function' ? "exported_sig_func" : "";
    var nFuncName = "";
    if (typeof window._nTransformFunc === 'function') {
        try {
            var testInput = "KdrqFlzJXl9EcCwlmEy";
            var testResult = window._nTransformFunc(testInput);
            if (typeof testResult === 'string' && testResult !== testInput && testResult.length >= 5 && /^[a-zA-Z0-9_-]+$/.test(testResult)) {
                nFuncName = "exported_n_func";
            } else {
                window._nTransformFunc = null;
            }
        } catch (e) {
            window._nTransformFunc = null;
        }
    }
    if (!nFuncName) {
        try {
            var testInput2 = "T2Xw3pWQ_Wk0xbOg";
            var keys = Object.getOwnPropertyNames(window);
            for (var i = 0; i < keys.length; i++) {
                try {
                    var key = keys[i];
                    if (key.startsWith("webkit") || key.startsWith("on") || key === "$JS_INTERFACE" ||
                        key === "_cipherSigFunc" || key === "_nTransformFunc" || key === "window" || key === "self") {
                        continue;
                    }
                    var fn = window[key];
                    if (typeof fn !== 'function' || fn.length !== 1) continue;
                    var res = fn(testInput2);
                    if (typeof res === 'string' && res !== testInput2 && res.length >= 5 && /^[a-zA-Z0-9_-]+$/.test(res)) {
                        window._nTransformFunc = fn;
                        nFuncName = key;
                        break;
                    }
                } catch (ignored) {}
            }
        } catch (ignored2) {}
    }
    $JS_INTERFACE.onDiscoveryDone(sigFuncName, nFuncName);
    $JS_INTERFACE.onPlayerJsLoaded();
}
</script>
<script src="player.js" onload="discoverAndInit()" onerror="$JS_INTERFACE.onPlayerJsError('Failed to load player.js')"></script>
</head><body></body></html>"""

    @JavascriptInterface
    fun onDiscoveryDone(sigFuncName: String, nFuncName: String) {
        sigFunctionAvailable = sigFuncName.isNotEmpty()
        if (nFuncName.isNotEmpty()) {
            discoveredNFuncName = nFuncName
            nFunctionAvailable = true
        } else {
            nFunctionAvailable = false
        }
    }

    @JavascriptInterface
    fun onPlayerJsLoaded() {
        takeInitContinuation()?.resumeSafely { it.resume(this) }
    }

    @JavascriptInterface
    fun onPlayerJsError(error: String) {
        takeInitContinuation()?.resumeSafely { it.resumeWithException(CipherException(error)) }
    }

    suspend fun deobfuscateSignature(obfuscatedSig: String): String {
        if (sigInfo == null) throw CipherException("Signature function info unavailable")
        throwIfDead()
        return try {
            withTimeout(EVAL_TIMEOUT_MS) {
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine { cont ->
                        val reqId = sigSlot.arm(cont)
                        val constArgJs = sigInfo.constantArg?.toString() ?: "null"
                        webView.evaluateJavascript(
                            "deobfuscateSig('${sigInfo.name}', $constArgJs, '${escapeJsString(obfuscatedSig)}', $reqId)",
                            null
                        )
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            failAsRendererGone("Sig deobfuscation timed out")
        }
    }

    @JavascriptInterface
    fun onSigResult(requestId: Int, result: String) {
        sigSlot.takeIfCurrent(requestId)?.resumeSafely { it.resume(result) }
    }

    @JavascriptInterface
    fun onSigError(requestId: Int, error: String) {
        sigSlot.takeIfCurrent(requestId)?.resumeSafely { it.resumeWithException(CipherException(error)) }
    }

    suspend fun transformN(nValue: String): String {
        if (!nFunctionAvailable) throw CipherException("N-transform function unavailable")
        throwIfDead()
        return try {
            withTimeout(EVAL_TIMEOUT_MS) {
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine { cont ->
                        val reqId = nSlot.arm(cont)
                        webView.evaluateJavascript("transformN('${escapeJsString(nValue)}', $reqId)", null)
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            failAsRendererGone("N-transform timed out")
        }
    }

    @JavascriptInterface
    fun onNResult(requestId: Int, result: String) {
        nSlot.takeIfCurrent(requestId)?.resumeSafely { it.resume(result) }
    }

    @JavascriptInterface
    fun onNError(requestId: Int, error: String) {
        nSlot.takeIfCurrent(requestId)?.resumeSafely { it.resumeWithException(CipherException(error)) }
    }

    private fun throwIfDead() {
        if (isDead) throw CipherRendererGoneException("CipherWebView renderer is gone")
    }

    private fun failAsRendererGone(reason: String): Nothing {
        isDead = true
        sigSlot.takeAny()
        nSlot.takeAny()
        throw CipherRendererGoneException(reason)
    }

    fun close() = destroyWebView()

    private fun destroyWebView() {
        if (destroyed) return
        destroyed = true
        runCatching {
            webView.clearHistory()
            webView.clearCache(true)
            webView.loadUrl("about:blank")
            webView.onPause()
            webView.removeAllViews()
            webView.destroy()
        }
    }

    private fun escapeJsString(s: String): String = s
        .replace("\\", "\\\\")
        .replace("'", "\\'")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t")

    companion object {
        private const val JS_INTERFACE = "CipherBridge"
        private const val CREATE_TIMEOUT_MS = 30_000L
        private const val EVAL_TIMEOUT_MS = 15_000L

        internal fun buildModifiedPlayerJsImpl(
            playerJs: String,
            sigInfo: FunctionNameExtractor.SigFunctionInfo?,
            nFuncInfo: FunctionNameExtractor.NFunctionInfo?
        ): String {
            val exports = buildList {
                val sigJsExpr = sigInfo?.jsExpression
                if (sigJsExpr != null) {
                    val expr = sigJsExpr.replace("INPUT", "sig")
                    add("window._cipherSigFunc = function(sig) { try { return $expr; } catch(e) { return null; } };")
                } else if (sigInfo != null) {
                    val sigConstArgs = sigInfo.constantArgs
                    val prepFunc = sigInfo.preprocessFunc
                    val prepArgs = sigInfo.preprocessArgs
                    when {
                        !sigConstArgs.isNullOrEmpty() && prepFunc != null && !prepArgs.isNullOrEmpty() ->
                            add("window._cipherSigFunc = function(sig) { return ${sigInfo.name}(${sigConstArgs.joinToString(", ")}, $prepFunc(${prepArgs.joinToString(", ")}, sig)); };")
                        !sigConstArgs.isNullOrEmpty() ->
                            add("window._cipherSigFunc = function(sig) { return ${sigInfo.name}(${sigConstArgs.joinToString(", ")}, sig); };")
                        else ->
                            add("window._cipherSigFunc = typeof ${sigInfo.name} !== 'undefined' ? ${sigInfo.name} : null;")
                    }
                }

                val nJsExpr = nFuncInfo?.jsExpression
                if (nJsExpr != null) {
                    val expr = nJsExpr.replace("INPUT", "n")
                    add("window._nTransformFunc = function(n) { try { return $expr; } catch(e) { return n; } };")
                } else if (nFuncInfo != null) {
                    val nConstArgs = nFuncInfo.constantArgs
                    if (!nConstArgs.isNullOrEmpty()) {
                        add("window._nTransformFunc = function(n) { return ${nFuncInfo.name}(${nConstArgs.joinToString(", ")}, n); };")
                    } else {
                        val nExpr = if (nFuncInfo.arrayIndex != null) "${nFuncInfo.name}[${nFuncInfo.arrayIndex}]" else nFuncInfo.name
                        add("window._nTransformFunc = typeof ${nFuncInfo.name} !== 'undefined' ? $nExpr : null;")
                    }
                }
            }

            if (exports.isEmpty()) return playerJs
            val exportCode = "; " + exports.joinToString(" ")
            val modified = playerJs.replace("})(_yt_player);", "$exportCode })(_yt_player);")
            return if (modified != playerJs) modified else playerJs + "\n" + exportCode
        }

        suspend fun create(
            context: Context,
            playerJs: String,
            sigInfo: FunctionNameExtractor.SigFunctionInfo?,
            nFuncInfo: FunctionNameExtractor.NFunctionInfo? = null
        ): CipherWebView {
            val cacheDir = withContext(Dispatchers.IO) {
                val modifiedJs = buildModifiedPlayerJsImpl(playerJs, sigInfo, nFuncInfo)
                val dir = File(context.cacheDir, "cipher")
                dir.mkdirs()
                File(dir, "player.js").writeText(modifiedJs)
                dir
            }

            var created: CipherWebView? = null
            return try {
                withTimeout(CREATE_TIMEOUT_MS) {
                    withContext(Dispatchers.Main) {
                        suspendCancellableCoroutine { cont ->
                            val wv = CipherWebView(context, sigInfo, nFuncInfo, cont)
                            created = wv
                            wv.loadPreparedPlayerJs(cacheDir)
                        }
                    }
                }
            } catch (_: TimeoutCancellationException) {
                destroyQuietly(created)
                throw CipherRendererGoneException("CipherWebView init timed out")
            } catch (e: Exception) {
                destroyQuietly(created)
                throw e
            }
        }

        private suspend fun destroyQuietly(wv: CipherWebView?) {
            if (wv == null) return
            withContext(NonCancellable + Dispatchers.Main) {
                wv.isDead = true
                wv.takeInitContinuation()
                wv.destroyWebView()
            }
        }
    }
}
