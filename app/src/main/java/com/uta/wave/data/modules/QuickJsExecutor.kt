package com.uta.wave.data.modules

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.AsyncFunctionBinding
import com.dokar.quickjs.binding.FunctionBinding
import com.dokar.quickjs.binding.define
import com.uta.wave.data.innertube.StreamNetworkConfig
import com.uta.wave.player.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Pure JS code normalization, URL safety sandbox, and escaping helpers for QuickJS plugins.
 */
object QuickJsSandboxPolicy {
    private val EXPORT_CONST_BACKTICK = Regex("""^export\s+const\s+\w+\s*=\s*`""")
    private val EXPORT_DEFAULT_DECL = Regex("""\bexport\s+default\s+(?=function|class|const|let|var|async)""")
    private val EXPORT_DECL = Regex("""\bexport\s+(const|let|var|function|class|async)\b""")
    private val EXPORT_BRACES = Regex("""\bexport\s*\{[^}]*\}\s*;?""")

    fun preprocessModuleCode(jsCode: String): String {
        val code = jsCode.trim()
        val exportMatch = EXPORT_CONST_BACKTICK.find(code)
        if (exportMatch != null) {
            val start = exportMatch.range.last + 1
            var i = start
            while (i < code.length) {
                if (code[i] == '\\' && i + 1 < code.length) {
                    i += 2
                    continue
                }
                if (code[i] == '`') {
                    return code.substring(start, i).trim()
                }
                i++
            }
        }
        return code
            .replace(EXPORT_DEFAULT_DECL, "")
            .replace(EXPORT_DECL, "$1")
            .replace(EXPORT_BRACES, "")
    }

    /**
     * Resolves relative plugin URLs against the module's fetch base while rejecting non-HTTP(S) schemes.
     */
    fun resolveSafeHttpUrl(url: String, base: String): String {
        val trimmed = url.trim()
        val resolved = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.contains("://") -> throw SecurityException("Blocked non-HTTP scheme in QuickJS fetch")
            trimmed.startsWith("file:", ignoreCase = true) ||
                trimmed.startsWith("content:", ignoreCase = true) ||
                trimmed.startsWith("javascript:", ignoreCase = true) ->
                throw SecurityException("Blocked unsafe scheme in QuickJS fetch")
            base.isBlank() -> trimmed
            trimmed.startsWith("/") -> {
                val scheme = base.substringBefore("://", "https")
                val host = base.substringAfter("://").substringBefore("/")
                "$scheme://$host$trimmed"
            }
            else -> "${base.trimEnd('/')}/$trimmed"
        }
        require(resolved.startsWith("http://", ignoreCase = true) || resolved.startsWith("https://", ignoreCase = true)) {
            "QuickJS fetch requires http(s) URL"
        }
        return resolved
    }

    fun quoteJsString(value: String): String = JSONObject.quote(value)
}

/**
 * Sandboxed QuickJS engine pool executing community JS music modules with strict timeouts and memory limits.
 */
object QuickJsExecutor {
    private const val MAX_MODULES = 12
    private const val ENGINES_PER_MODULE = 3
    internal const val DEFAULT_LOAD_TIMEOUT_MS = 6_000L
    internal const val DEFAULT_CALL_TIMEOUT_MS = 12_000L

    private class Pool(val jsCode: String, val fetchBase: String) {
        val free = Channel<QuickJs>(Channel.UNLIMITED)
        val lock = Mutex()
        var started = 0
        val made = mutableListOf<QuickJs>()
    }

    private val engineLock = Any()
    private val pools = LinkedHashMap<String, Pool>(16, 0.75f, true)

    private fun buildSyncHttpClient(): OkHttpClient {
        return StreamNetworkConfig.applyToOkHttp(
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
        ).build()
    }

    fun isLoaded(moduleId: String): Boolean = synchronized(engineLock) { pools.containsKey(moduleId) }

    suspend fun loadModule(
        moduleId: String,
        jsCode: String,
        fetchBase: String = "",
        timeoutMs: Long = DEFAULT_LOAD_TIMEOUT_MS
    ): Result<Unit> {
        val evicted = synchronized(engineLock) {
            if (pools.containsKey(moduleId)) return Result.success(Unit)
            buildList {
                while (pools.size >= MAX_MODULES) {
                    val lruId = pools.keys.firstOrNull() ?: break
                    pools.remove(lruId)?.let { addAll(it.made) }
                }
            }
        }
        evicted.forEach { runCatching { it.close() } }

        return withContext(Dispatchers.Default) {
            runCatching {
                withTimeout(timeoutMs) {
                    val qjs = newEngine(jsCode, fetchBase)
                    val pool = Pool(jsCode, fetchBase)
                    pool.started = 1
                    pool.made += qjs
                    pool.free.trySend(qjs)
                    synchronized(engineLock) { pools[moduleId] = pool }
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                AppLogger.e("QuickJsExecutor.loadModule failed for $moduleId: ${err.message}", err)
            }
        }
    }

    private suspend fun newEngine(jsCode: String, fetchBase: String): QuickJs {
        val qjs = QuickJs.create(Dispatchers.Default)
        qjs.maxStackSize = 512 * 1024L
        try {
            bindConsole(qjs)
            bindAsyncFetch(qjs, fetchBase)
            qjs.evaluate<String>(POLYFILLS)

            val cleanCode = QuickJsSandboxPolicy.preprocessModuleCode(jsCode)
            qjs.evaluate<String>(
                """
                var __spine_iife_error = null;
                var __spine_mod = (function() {
                    try {
                        var module = { exports: {} };
                        var exports = module.exports;
                        var self = {};
                        $cleanCode
                        if (module.exports && (module.exports.searchTracks || module.exports.getTrackStreamUrl)) {
                            return module.exports;
                        }
                        return {};
                    } catch(e) {
                        __spine_iife_error = e && e.message ? e.message : String(e);
                        return {};
                    }
                })();
                'ok'
                """.trimIndent()
            )
            val iifeError = qjs.evaluate<String>("__spine_iife_error || 'none'")
            if (iifeError != "none") {
                throw IllegalStateException("Module init error: $iifeError")
            }
            return qjs
        } catch (t: Throwable) {
            runCatching { qjs.close() }
            throw t
        }
    }

    private suspend fun acquire(moduleId: String, pool: Pool): QuickJs {
        pool.free.tryReceive().getOrNull()?.let { return it }

        val mine = pool.lock.withLock {
            if (pool.started >= ENGINES_PER_MODULE) return@withLock false
            pool.started++
            true
        }
        if (!mine) return pool.free.receive()

        return try {
            newEngine(pool.jsCode, pool.fetchBase).also { fresh ->
                pool.lock.withLock { pool.made += fresh }
            }
        } catch (t: Throwable) {
            pool.lock.withLock { pool.started-- }
            throw t
        }
    }

    suspend fun callExport(
        moduleId: String,
        functionName: String,
        args: List<String>,
        timeoutMs: Long = DEFAULT_CALL_TIMEOUT_MS
    ): Result<String> {
        val pool = synchronized(engineLock) { pools[moduleId] }
            ?: return Result.failure(IllegalStateException("Module $moduleId is not loaded"))

        return withContext(Dispatchers.Default) {
            val qjs = try {
                acquire(moduleId, pool)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                return@withContext Result.failure(t)
            }

            var returnToPool = true
            try {
                withTimeout(timeoutMs) {
                    callOn(qjs, moduleId, functionName, args)
                }
            } catch (t: Throwable) {
                returnToPool = false
                pool.lock.withLock {
                    pool.made.remove(qjs)
                    if (pool.started > 0) pool.started--
                }
                runCatching { qjs.close() }
                if (t is CancellationException && t !is kotlinx.coroutines.TimeoutCancellationException) {
                    throw t
                }
                Result.failure(t)
            } finally {
                if (returnToPool) {
                    pool.free.trySend(qjs)
                }
            }
        }
    }

    private suspend fun callOn(
        qjs: QuickJs,
        moduleId: String,
        functionName: String,
        args: List<String>
    ): Result<String> = runCatching {
        val fnQuoted = QuickJsSandboxPolicy.quoteJsString(functionName)
        val hasFn = qjs.evaluate<String>("typeof __spine_mod[$fnQuoted]")
        if (hasFn != "function") {
            throw IllegalStateException("$functionName is not exported by module $moduleId")
        }
        val argsStr = args.joinToString(",")
        qjs.evaluate<String>(
            """
            var __spine_resolved_json = undefined;
            (async function() {
                var __fn = __spine_mod[$fnQuoted];
                if (!__fn) {
                    __spine_resolved_json = JSON.stringify({ error: '$functionName not found' });
                    return;
                }
                try {
                    var r = await __fn($argsStr);
                    __spine_resolved_json = typeof r === 'string' ? r : JSON.stringify(r);
                } catch(e) {
                    __spine_resolved_json = JSON.stringify({ error: e && e.message ? e.message : String(e) });
                }
            })();
            """.trimIndent()
        )
        qjs.evaluate<String>("__spine_resolved_json")
    }

    fun unload(moduleId: String) {
        val closing = synchronized(engineLock) { pools.remove(moduleId) }?.made.orEmpty()
        closing.forEach { runCatching { it.close() } }
    }

    fun unloadAll() {
        val all = synchronized(engineLock) {
            val values = pools.values.flatMap { it.made }
            pools.clear()
            values
        }
        all.forEach { runCatching { it.close() } }
    }

    private fun bindConsole(qjs: QuickJs) {
        qjs.define("console") {
            function("log", object : FunctionBinding<Unit> {
                override fun invoke(args: Array<Any?>) {
                    AppLogger.d("[QuickJS] ${args.joinToString(" ") { it?.toString() ?: "null" }}")
                }
            })
            function("error", object : FunctionBinding<Unit> {
                override fun invoke(args: Array<Any?>) {
                    AppLogger.e("[QuickJS-ERR] ${args.joinToString(" ") { it?.toString() ?: "null" }}")
                }
            })
            function("warn", object : FunctionBinding<Unit> {
                override fun invoke(args: Array<Any?>) {
                    AppLogger.w("[QuickJS-WARN] ${args.joinToString(" ") { it?.toString() ?: "null" }}")
                }
            })
            function("info", object : FunctionBinding<Unit> {
                override fun invoke(args: Array<Any?>) {
                    AppLogger.i("[QuickJS-INFO] ${args.joinToString(" ") { it?.toString() ?: "null" }}")
                }
            })
        }
    }

    private suspend fun bindAsyncFetch(qjs: QuickJs, fetchBase: String) {
        qjs.define("__spine") {
            asyncFunction("fetch", object : AsyncFunctionBinding<String> {
                override suspend fun invoke(args: Array<Any?>): String {
                    val rawUrl = args.getOrNull(0)?.toString()
                        ?: throw IllegalArgumentException("fetch requires a URL")
                    val method = args.getOrNull(1)?.toString() ?: "GET"
                    val headersJson = args.getOrNull(2)?.toString() ?: "{}"
                    val body = args.getOrNull(3)?.toString()
                    val url = QuickJsSandboxPolicy.resolveSafeHttpUrl(rawUrl, fetchBase)

                    val (statusCode, responseBody) = fetchUrlSync(url, method, headersJson, body)
                    return JSONObject().apply {
                        put("status", statusCode)
                        put("ok", statusCode in 200..299)
                        put("body", responseBody)
                    }.toString()
                }
            })
            asyncFunction("setTimeout", object : AsyncFunctionBinding<String> {
                override suspend fun invoke(args: Array<Any?>): String {
                    val ms = (args.getOrNull(1)?.toString()?.toLongOrNull() ?: 0L).coerceIn(0L, 10_000L)
                    delay(ms)
                    return "0"
                }
            })
            asyncFunction("clearTimeout", object : AsyncFunctionBinding<String> {
                override suspend fun invoke(args: Array<Any?>): String = "ok"
            })
        }

        qjs.evaluate<Unit>(
            """
            var fetch = async function(url, options) {
                var method = 'GET';
                var headers = '{}';
                var body = null;
                if (options) {
                    method = options.method || 'GET';
                    if (options.headers) {
                        if (typeof options.headers === 'string') {
                            headers = options.headers;
                        } else {
                            try { headers = JSON.stringify(options.headers); } catch(e) { headers = '{}'; }
                        }
                    }
                    if (options.body !== undefined && options.body !== null) {
                        body = typeof options.body === 'string' ? options.body : JSON.stringify(options.body);
                    }
                    if (options.signal && options.signal.aborted) {
                        throw new Error('Aborted');
                    }
                }
                var raw = JSON.parse(await __spine.fetch(url, method, headers, body));
                var respBody = raw.body;
                return {
                    ok: raw.ok,
                    status: raw.status,
                    statusText: raw.ok ? 'OK' : 'Error',
                    json: function() { try { return JSON.parse(respBody); } catch(e) { throw new Error('Invalid JSON'); } },
                    text: function() { return respBody; },
                    arrayBuffer: function() { throw new Error('Not implemented'); },
                    clone: function() { return this; },
                    headers: { get: function(k) { return null; } }
                };
            };

            var setTimeout = async function(fn, ms) {
                await __spine.setTimeout(null, ms || 0);
                if (typeof fn === 'function') fn();
                return 0;
            };
            var clearTimeout = function(id) {};
            """.trimIndent()
        )
    }

    private fun fetchUrlSync(
        url: String,
        method: String,
        headersJson: String,
        body: String?
    ): Pair<Int, String> {
        val builder = Request.Builder().url(url)
        var hasUserAgent = false
        runCatching {
            val obj = JSONObject(headersJson)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.optString(key, "")
                builder.header(key, value)
                if (key.equals("user-agent", ignoreCase = true)) hasUserAgent = true
            }
        }
        if (!hasUserAgent) {
            builder.header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
            )
        }
        when (method.uppercase(Locale.ROOT)) {
            "POST" -> builder.post((body ?: "").toRequestBody("application/json; charset=utf-8".toMediaType()))
            "PUT" -> builder.put((body ?: "").toRequestBody("application/json; charset=utf-8".toMediaType()))
            "DELETE" -> builder.delete()
            "HEAD" -> builder.head()
            else -> builder.get()
        }
        buildSyncHttpClient().newCall(builder.build()).execute().use { resp ->
            return resp.code to (resp.body?.string() ?: "")
        }
    }

    private const val POLYFILLS = """
        if (typeof AbortController === 'undefined') {
            var AbortController = function() { this.signal = { aborted: false }; };
            AbortController.prototype.abort = function() { this.signal.aborted = true; };
        }
        if (typeof Object.assign !== 'function') {
            Object.assign = function(target) {
                if (target == null) throw new TypeError('Cannot convert undefined or null to object');
                var to = Object(target);
                for (var i = 1; i < arguments.length; i++) {
                    var source = arguments[i];
                    if (source != null) {
                        for (var key in source) {
                            if (Object.prototype.hasOwnProperty.call(source, key)) to[key] = source[key];
                        }
                    }
                }
                return to;
            };
        }
        if (typeof Promise.any !== 'function') {
            Promise.any = function(promises) {
                return new Promise(function(resolve, reject) {
                    var errors = [];
                    var remaining = promises.length;
                    if (remaining === 0) { reject(new AggregateError([], 'All promises rejected')); return; }
                    promises.forEach(function(p, i) {
                        Promise.resolve(p).then(resolve, function(e) {
                            errors[i] = e;
                            remaining--;
                            if (remaining === 0) reject(new AggregateError(errors, 'All promises rejected'));
                        });
                    });
                });
            };
        }
        if (typeof Promise.allSettled !== 'function') {
            Promise.allSettled = function(promises) {
                return Promise.all(promises.map(function(p) {
                    return Promise.resolve(p).then(
                        function(v) { return { status: 'fulfilled', value: v }; },
                        function(r) { return { status: 'rejected', reason: r }; }
                    );
                }));
            };
        }
        if (typeof AggregateError === 'undefined') {
            var AggregateError = function(errors, message) {
                this.errors = errors;
                this.message = message || '';
                this.name = 'AggregateError';
            };
            AggregateError.prototype = Object.create(Error.prototype);
        }
        if (typeof atob === 'undefined') {
            var atob = function(input) {
                var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=';
                var str = String(input).replace(/=+$/, '');
                var output = '';
                for (var bc = 0, bs, buffer, idx = 0; buffer = str.charAt(idx++); ~buffer && (bs = bc % 4 ? bs * 64 + buffer : buffer, bc++ % 4) ? output += String.fromCharCode(255 & bs >> (-2 * bc & 6)) : 0) {
                    buffer = chars.indexOf(buffer);
                }
                return output;
            };
        }
        if (typeof URL === 'undefined') {
            var URL = function(url, base) {
                this.href = url;
                try {
                    var a = url.replace(/^[^:]+:/, 'http:');
                    var m2 = a.match(/^https?:\/\/([^/]+)(\/.*)?$/);
                    if (m2) { this.hostname = m2[1]; this.pathname = m2[2] || '/'; }
                } catch(e) {}
            };
        }
        'polyfills-ok';
    """
}
