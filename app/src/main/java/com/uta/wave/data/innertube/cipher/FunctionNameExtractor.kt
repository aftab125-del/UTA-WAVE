package com.uta.wave.data.innertube.cipher

import java.security.MessageDigest

object FunctionNameExtractor {

    data class SigFunctionInfo(
        val name: String,
        val constantArg: Int?,
        val constantArgs: List<Int>? = null,
        val preprocessFunc: String? = null,
        val preprocessArgs: List<Int>? = null,
        val jsExpression: String? = null,
        val isHardcoded: Boolean = false
    )

    data class NFunctionInfo(
        val name: String,
        val arrayIndex: Int?,
        val constantArgs: List<Int>? = null,
        val jsExpression: String? = null,
        val isHardcoded: Boolean = false
    )

    data class HardcodedPlayerConfig(
        val sigFuncName: String,
        val sigConstantArg: Int?,
        val sigConstantArgs: List<Int>? = null,
        val sigPreprocessFunc: String? = null,
        val sigPreprocessArgs: List<Int>? = null,
        val sigJsExpression: String? = null,
        val nFuncName: String,
        val nArrayIndex: Int?,
        val nConstantArgs: List<Int>?,
        val nJsExpression: String? = null,
        val signatureTimestamp: Int
    )

    data class PlayerAnalysis(
        val playerHash: String?,
        val hasQArrayObfuscation: Boolean,
        val sigInfo: SigFunctionInfo?,
        val nFuncInfo: NFunctionInfo?,
        val signatureTimestamp: Int?
    )

    private val ANCHORED_STS_PATTERN = Regex("""signatureTimestamp['":\s]+(\d+)""")
    private val LOOSE_STS_PATTERN = Regex("""sts['":\s]+(\d+)""")
    private val Q_ARRAY_PATTERN = Regex("""var\s+Q\s*=\s*"[^"]+"\s*\.\s*split\s*\(\s*"\}"\s*\)""")

    private val PLAYER_HASH_PATTERNS = listOf(
        Regex("""jsUrl['":\s]+[^"']*?/player/([a-f0-9]{8})/"""),
        Regex("""player_ias\.vflset/[^/]+/([a-f0-9]{8})/"""),
        Regex("""/s/player/([a-f0-9]{8})/""")
    )

    private val SIG_FUNCTION_PATTERNS = listOf(
        Regex("""&&\s*\(\s*[a-zA-Z0-9$]+\s*=\s*([a-zA-Z0-9$]+)\s*\(\s*(\d+)\s*,\s*decodeURIComponent\s*\(\s*[a-zA-Z0-9$]+\s*\)"""),
        Regex("""&&\s*\(\s*[a-zA-Z0-9$]+\s*=\s*([a-zA-Z0-9$]+)\s*\(\s*(\d+)\s*,\s*decodeURIComponent\s*\(\s*[a-zA-Z0-9$]+\s*\.\s*[a-z]\s*\)"""),
        Regex("""\b[cs]\s*&&\s*[adf]\.set\([^,]+\s*,\s*encodeURIComponent\(([a-zA-Z0-9$]+)\("""),
        Regex("""\b[a-zA-Z0-9]+\s*&&\s*[a-zA-Z0-9]+\.set\([^,]+\s*,\s*encodeURIComponent\(([a-zA-Z0-9$]+)\("""),
        Regex("""\bm=([a-zA-Z0-9${'$'}]{2,})\(decodeURIComponent\(h\.s\)\)"""),
        Regex("""\bc\s*&&\s*d\.set\([^,]+\s*,\s*(?:encodeURIComponent\s*\()([a-zA-Z0-9$]+)\("""),
        Regex("""\bc\s*&&\s*[a-z]\.set\([^,]+\s*,\s*encodeURIComponent\(([a-zA-Z0-9$]+)\(""")
    )

    private val N_FUNCTION_PATTERNS = listOf(
        Regex("""\.get\("n"\)\)&&\(b=([a-zA-Z0-9$]+)(?:\[(\d+)\])?\(([a-zA-Z0-9])\)"""),
        Regex("""\.get\("n"\)\)\s*&&\s*\(([a-zA-Z0-9$]+)\s*=\s*([a-zA-Z0-9$]+)(?:\[(\d+)\])?\(\1\)"""),
        Regex("""\(\s*([a-zA-Z0-9$]+)\s*=\s*String\.fromCharCode\(110\)"""),
        Regex("""([a-zA-Z0-9$]+)\s*=\s*function\([a-zA-Z0-9]\)\s*\{[^}]*?enhanced_except_""")
    )

    fun hasQArrayObfuscation(playerJs: String): Boolean = Q_ARRAY_PATTERN.containsMatchIn(playerJs)

    fun extractPlayerHash(playerJs: String): String {
        for (pattern in PLAYER_HASH_PATTERNS) {
            val match = pattern.find(playerJs)
            if (match != null) return match.groupValues[1]
        }
        val contentToHash = playerJs.take(10_000)
        val digest = MessageDigest.getInstance("MD5").digest(contentToHash.toByteArray(Charsets.UTF_8))
        return digest.take(4).joinToString("") { "%02x".format(it) }
    }

    fun getHardcodedConfig(playerHash: String): HardcodedPlayerConfig? = PlayerConfigStore.get(playerHash)

    fun extractSigFunctionInfo(playerJs: String, knownHash: String? = null): SigFunctionInfo? {
        val hashToUse = knownHash ?: extractPlayerHash(playerJs)
        val config = getHardcodedConfig(hashToUse)
        if (config != null) {
            return SigFunctionInfo(
                name = config.sigFuncName,
                constantArg = config.sigConstantArg,
                constantArgs = config.sigConstantArgs,
                preprocessFunc = config.sigPreprocessFunc,
                preprocessArgs = config.sigPreprocessArgs,
                jsExpression = config.sigJsExpression,
                isHardcoded = true
            )
        }

        for (pattern in SIG_FUNCTION_PATTERNS) {
            val match = pattern.find(playerJs) ?: continue
            val name = match.groupValues[1]
            val constArg = if (match.groupValues.size > 2) match.groupValues[2].toIntOrNull() else null
            return SigFunctionInfo(name = name, constantArg = constArg, isHardcoded = false)
        }
        return null
    }

    fun extractNFunctionInfo(playerJs: String, knownHash: String? = null): NFunctionInfo? {
        val hashToUse = knownHash ?: extractPlayerHash(playerJs)
        val config = getHardcodedConfig(hashToUse)
        if (config != null) {
            return NFunctionInfo(
                name = config.nFuncName,
                arrayIndex = config.nArrayIndex,
                constantArgs = config.nConstantArgs,
                jsExpression = config.nJsExpression,
                isHardcoded = true
            )
        }

        for ((index, pattern) in N_FUNCTION_PATTERNS.withIndex()) {
            val match = pattern.find(playerJs) ?: continue
            return when (index) {
                0 -> NFunctionInfo(
                    name = match.groupValues[1],
                    arrayIndex = match.groupValues[2].toIntOrNull(),
                    isHardcoded = false
                )
                1 -> NFunctionInfo(
                    name = match.groupValues[2],
                    arrayIndex = match.groupValues[3].toIntOrNull(),
                    isHardcoded = false
                )
                else -> NFunctionInfo(
                    name = match.groupValues[1],
                    arrayIndex = null,
                    isHardcoded = false
                )
            }
        }
        return null
    }

    fun extractSignatureTimestamp(playerJs: String, knownHash: String? = null): Int? {
        val anchored = ANCHORED_STS_PATTERN.find(playerJs)?.groupValues?.get(1)?.toIntOrNull()
        if (anchored != null) return anchored

        val hashToUse = knownHash ?: extractPlayerHash(playerJs)
        getHardcodedConfig(hashToUse)?.let { return it.signatureTimestamp }

        return LOOSE_STS_PATTERN.find(playerJs)?.groupValues?.get(1)?.toIntOrNull()
    }

    fun analyzePlayerJs(playerJs: String, knownHash: String? = null): PlayerAnalysis {
        val playerHash = knownHash ?: extractPlayerHash(playerJs)
        return PlayerAnalysis(
            playerHash = playerHash,
            hasQArrayObfuscation = hasQArrayObfuscation(playerJs),
            sigInfo = extractSigFunctionInfo(playerJs, playerHash),
            nFuncInfo = extractNFunctionInfo(playerJs, playerHash),
            signatureTimestamp = extractSignatureTimestamp(playerJs, playerHash)
        )
    }
}
