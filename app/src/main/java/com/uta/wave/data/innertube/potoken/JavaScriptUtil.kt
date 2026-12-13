package com.uta.wave.data.innertube.potoken

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

internal fun parseChallengeData(rawChallengeData: String): String {
    val scrambled = JSONArray(rawChallengeData)
    val challengeData = if (scrambled.length() > 1 && scrambled.opt(1) is String) {
        val descrambled = descramble(scrambled.getString(1))
        JSONArray(descrambled)
    } else {
        scrambled.getJSONArray(0)
    }

    val messageId = challengeData.getString(0)
    val interpreterHash = challengeData.getString(3)
    val program = challengeData.getString(4)
    val globalName = challengeData.getString(5)
    val clientExperimentsStateBlob = challengeData.getString(7)

    val safeScriptWrapped = findFirstStringInArray(challengeData.opt(1))
    val trustedResourceWrapped = findFirstStringInArray(challengeData.opt(2))

    val interpreterJs = JSONObject().apply {
        put("privateDoNotAccessOrElseSafeScriptWrappedValue", safeScriptWrapped ?: JSONObject.NULL)
        put("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue", trustedResourceWrapped ?: JSONObject.NULL)
    }

    return JSONObject().apply {
        put("messageId", messageId)
        put("interpreterJavascript", interpreterJs)
        put("interpreterHash", interpreterHash)
        put("program", program)
        put("globalName", globalName)
        put("clientExperimentsStateBlob", clientExperimentsStateBlob)
    }.toString()
}

private fun findFirstStringInArray(raw: Any?): String? {
    val array = raw as? JSONArray ?: return null
    for (i in 0 until array.length()) {
        val element = array.opt(i)
        if (element is String) return element
    }
    return null
}

internal fun parseIntegrityTokenData(rawIntegrityTokenData: String): Pair<String, Long> {
    val integrityTokenData = JSONArray(rawIntegrityTokenData)
    return base64ToU8(integrityTokenData.getString(0)) to integrityTokenData.getLong(1)
}

internal fun stringToU8(identifier: String): String {
    return newUint8Array(identifier.toByteArray(Charsets.UTF_8))
}

internal fun u8ToBase64(poToken: String): String {
    val bytes = poToken
        .split(",")
        .filter { it.isNotBlank() }
        .map { it.trim().toInt().coerceIn(0, 255).toByte() }
        .toByteArray()
    return Base64.getEncoder()
        .encodeToString(bytes)
        .replace("+", "-")
        .replace("/", "_")
}

internal fun descramble(scrambledChallenge: String): String {
    val decoded = base64ToByteString(scrambledChallenge)
    val descrambled = ByteArray(decoded.size) { index ->
        (decoded[index] + 97).toByte()
    }
    return String(descrambled, Charsets.UTF_8)
}

private fun base64ToU8(base64: String): String {
    return newUint8Array(base64ToByteString(base64))
}

private fun newUint8Array(contents: ByteArray): String {
    return "new Uint8Array([" +
        contents.joinToString(separator = ",") { (it.toInt() and 0xFF).toString() } +
        "])"
}

private fun base64ToByteString(base64: String): ByteArray {
    var normalized = base64
        .trim()
        .replace('-', '+')
        .replace('_', '/')
        .replace('.', '=')
    val rem = normalized.length % 4
    if (rem != 0) {
        normalized += "=".repeat(4 - rem)
    }
    return runCatching { Base64.getDecoder().decode(normalized) }
        .getOrElse { throw PoTokenException("Cannot base64 decode: ${it.message}") }
}
