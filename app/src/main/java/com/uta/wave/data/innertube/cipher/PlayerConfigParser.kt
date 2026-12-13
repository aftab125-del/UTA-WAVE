package com.uta.wave.data.innertube.cipher

import org.json.JSONArray
import org.json.JSONObject

object PlayerConfigParser {
    const val SUPPORTED_SCHEMA_VERSION = 1

    private val SIG_RE = Regex("""^[A-Za-z0-9${'$'}_]{1,8}\(\d+,\d+,INPUT\)$""")
    private val NCLASS_RE = Regex("""^[A-Za-z0-9${'$'}_]{1,8}$""")
    private val HASH_RE = Regex("""^[a-f0-9]{8}$""")

    sealed class ParseResult {
        data class Success(
            val configs: Map<String, FunctionNameExtractor.HardcodedPlayerConfig>,
            val skippedEntries: List<String>
        ) : ParseResult()

        data class Failure(val reason: String) : ParseResult()
    }

    fun buildNJsExpression(nClass: String): String =
        "(function(n){try{var u=new g.$nClass('https://x.googlevideo.com/videoplayback?n='+n,true);" +
            "var t=u.get('n');return(t&&t!==n)?t:n;}catch(e){return n;}})(INPUT)"

    fun parse(jsonText: String): ParseResult {
        val root = try {
            JSONObject(jsonText)
        } catch (e: Exception) {
            return ParseResult.Failure("malformed JSON: ${e.message}")
        }

        val rawSchema = root.opt("schemaVersion")
        if (rawSchema !is Number || rawSchema is Double || rawSchema is Float) {
            return ParseResult.Failure("schemaVersion missing or not an int")
        }
        val schemaVersion = rawSchema.toInt()
        if (schemaVersion <= 0) return ParseResult.Failure("schemaVersion must be positive")
        if (schemaVersion > SUPPORTED_SCHEMA_VERSION) {
            return ParseResult.Failure(
                "unsupported schemaVersion $schemaVersion (supported: $SUPPORTED_SCHEMA_VERSION)"
            )
        }

        val players = root.optJSONObject("players")
            ?: return ParseResult.Failure("players missing or not an object")

        val configs = mutableMapOf<String, FunctionNameExtractor.HardcodedPlayerConfig>()
        val skipped = mutableListOf<String>()

        val hashes = players.keys()
        while (hashes.hasNext()) {
            val hash = hashes.next()
            val entry = parseEntry(hash, players.optJSONObject(hash))
            if (entry == null) {
                skipped += hash
                continue
            }
            val (config, aliases) = entry
            val keys = listOf(hash) + aliases
            val duplicate = keys.firstOrNull { it in configs }
                ?: keys.groupingBy { it }.eachCount().entries.firstOrNull { it.value > 1 }?.key
            if (duplicate != null) {
                return ParseResult.Failure("duplicate hash/alias '$duplicate' (entry $hash)")
            }
            configs[hash] = config
            for (alias in aliases) {
                configs[alias] = config
            }
        }

        return ParseResult.Success(configs, skipped)
    }

    private fun parseEntry(
        hash: String,
        obj: JSONObject?
    ): Pair<FunctionNameExtractor.HardcodedPlayerConfig, List<String>>? {
        if (obj == null || !HASH_RE.matches(hash)) return null

        val sig = obj.opt("sig") as? String ?: return null
        if (!SIG_RE.matches(sig)) return null

        val nClass = obj.opt("nClass") as? String ?: return null
        if (!NCLASS_RE.matches(nClass)) return null

        val rawSts = obj.opt("sts")
        if (rawSts !is Number || rawSts is Double || rawSts is Float) return null
        val sts = rawSts.toInt()
        if (sts <= 0) return null

        val aliases = when (val aliasesObj = obj.opt("aliases")) {
            null, JSONObject.NULL -> emptyList()
            is JSONArray -> buildList<String> {
                for (i in 0 until aliasesObj.length()) {
                    val alias = aliasesObj.opt(i) as? String ?: return null
                    if (!HASH_RE.matches(alias)) return null
                    add(alias)
                }
            }
            else -> return null
        }

        val config = FunctionNameExtractor.HardcodedPlayerConfig(
            sigFuncName = "_expr_sig",
            sigConstantArg = null,
            sigJsExpression = sig,
            nFuncName = "_expr_n",
            nArrayIndex = null,
            nConstantArgs = null,
            nJsExpression = buildNJsExpression(nClass),
            signatureTimestamp = sts
        )
        return config to aliases
    }

    fun merge(
        bundled: Map<String, FunctionNameExtractor.HardcodedPlayerConfig>,
        remote: Map<String, FunctionNameExtractor.HardcodedPlayerConfig>
    ): Map<String, FunctionNameExtractor.HardcodedPlayerConfig> = bundled + remote
}
