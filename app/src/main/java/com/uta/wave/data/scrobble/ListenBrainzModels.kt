package com.uta.wave.data.scrobble

import org.json.JSONArray
import org.json.JSONObject

data class PendingListen(
    val title: String,
    val artist: String,
    val release: String?,
    val durationMs: Long,
    val startedAtEpochSec: Long
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("title", title)
        put("artist", artist)
        if (!release.isNullOrBlank()) put("release", release)
        put("durationMs", durationMs)
        put("startedAtEpochSec", startedAtEpochSec)
    }

    companion object {
        fun fromJson(obj: JSONObject): PendingListen? {
            val title = obj.optString("title", "").trim()
            val artist = obj.optString("artist", "").trim()
            if (title.isBlank()) return null
            return PendingListen(
                title = title,
                artist = artist.ifBlank { "Unknown Artist" },
                release = obj.optString("release", "").takeIf { it.isNotBlank() },
                durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
                startedAtEpochSec = obj.optLong("startedAtEpochSec", 0L)
            )
        }
    }
}

object ListenBrainzPolicy {
    private const val MIN_VALID_EPOCH_SEC = 1_033_430_400L // 2002-10-01 UTC

    fun shouldScrobble(
        playedSec: Long,
        durationSec: Long,
        isPodcast: Boolean,
        minDurationSec: Int = 30,
        delayPercent: Float = 0.5f,
        maxDelaySec: Int = 60
    ): Boolean {
        if (isPodcast) return false
        if (durationSec > 0L && durationSec < minDurationSec) return false
        val effectiveDuration = if (durationSec > 0L) durationSec else 240L
        val pctTarget = (effectiveDuration * delayPercent.coerceIn(0.1f, 0.9f)).toLong().coerceAtLeast(15L)
        val threshold = minOf(pctTarget, maxDelaySec.toLong().coerceAtLeast(15L))
        return playedSec >= threshold
    }

    fun normalizeListenEpochSec(startedAtMs: Long, nowMs: Long = System.currentTimeMillis()): Long {
        val candidate = startedAtMs / 1000L
        return if (candidate >= MIN_VALID_EPOCH_SEC) candidate else (nowMs / 1000L)
    }
}

object ListenBrainzPayloadBuilder {
    fun buildPlayingNowJson(
        artist: String,
        track: String,
        release: String?,
        durationMs: Long,
        positionMs: Long,
        clientVersion: String = "1.1.11"
    ): String {
        val additional = JSONObject().apply {
            if (durationMs > 0L) put("duration_ms", durationMs)
            if (positionMs >= 0L) put("position_ms", positionMs)
            put("submission_client", "UTA-wave")
            put("submission_client_version", clientVersion)
        }
        val meta = JSONObject().apply {
            put("artist_name", artist.ifBlank { "Unknown Artist" })
            put("track_name", track)
            if (!release.isNullOrBlank()) put("release_name", release)
            put("additional_info", additional)
        }
        val payload = JSONArray().apply {
            put(JSONObject().put("track_metadata", meta))
        }
        return JSONObject()
            .put("listen_type", "playing_now")
            .put("payload", payload)
            .toString()
    }

    fun buildListensJson(
        listens: List<PendingListen>,
        clientVersion: String = "1.1.11"
    ): String {
        val payload = JSONArray()
        listens.forEach { item ->
            val additional = JSONObject().apply {
                if (item.durationMs > 0L) put("duration_ms", item.durationMs)
                put("submission_client", "UTA-wave")
                put("submission_client_version", clientVersion)
            }
            val meta = JSONObject().apply {
                put("artist_name", item.artist.ifBlank { "Unknown Artist" })
                put("track_name", item.title)
                if (!item.release.isNullOrBlank()) put("release_name", item.release)
                put("additional_info", additional)
            }
            payload.put(
                JSONObject().apply {
                    put("listened_at", ListenBrainzPolicy.normalizeListenEpochSec(item.startedAtEpochSec * 1000L))
                    put("track_metadata", meta)
                }
            )
        }
        val listenType = if (listens.size == 1) "single" else "import"
        return JSONObject()
            .put("listen_type", listenType)
            .put("payload", payload)
            .toString()
    }

    fun parseValidateTokenUsername(json: JSONObject): String? {
        if (!json.optBoolean("valid", false)) return null
        return json.optString("user_name", "").takeIf { it.isNotBlank() }
    }
}
