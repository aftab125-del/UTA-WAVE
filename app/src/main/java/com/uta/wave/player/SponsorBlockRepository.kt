package com.uta.wave.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class SponsorBlockSegment(
    val uuid: String,
    val startSec: Double,
    val endSec: Double,
    val category: String,
    val actionType: String = "skip",
    val votes: Int = 0
) {
    val startMs: Long get() = (startSec * 1000.0).toLong().coerceAtLeast(0L)
    val endMs: Long get() = (endSec * 1000.0).toLong().coerceAtLeast(startMs)
}

object SponsorBlockCategories {
    const val CATEGORY_SPONSOR = "sponsor"
    const val CATEGORY_INTRO = "intro"
    const val CATEGORY_OUTRO = "outro"
    const val CATEGORY_INTERACTION = "interaction"
    const val CATEGORY_SELF_PROMO = "selfpromo"
    const val CATEGORY_MUSIC_OFFTOPIC = "music_offtopic"

    val ALL: List<String> = listOf(
        CATEGORY_SPONSOR,
        CATEGORY_INTRO,
        CATEGORY_OUTRO,
        CATEGORY_INTERACTION,
        CATEGORY_SELF_PROMO,
        CATEGORY_MUSIC_OFFTOPIC
    )

    val DEFAULT_ENABLED: Set<String> = ALL.toSet()

    val LABELS: Map<String, String> = mapOf(
        CATEGORY_SPONSOR to "Sponsor",
        CATEGORY_INTRO to "Intro",
        CATEGORY_OUTRO to "Outro",
        CATEGORY_INTERACTION to "Interaction",
        CATEGORY_SELF_PROMO to "Self-Promo",
        CATEGORY_MUSIC_OFFTOPIC to "Off-Topic"
    )

    fun parseCategoriesString(raw: String?): Set<String> {
        if (raw == null) return DEFAULT_ENABLED
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptySet()
        return trimmed.split(',')
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it in ALL }
            .toSet()
    }

    fun serializeCategories(categories: Set<String>): String {
        return ALL.filter { it in categories }.joinToString(",")
    }

    fun toggleCategory(currentRaw: String?, category: String): String {
        val current = parseCategoriesString(currentRaw).toMutableSet()
        val norm = category.trim().lowercase(Locale.ROOT)
        if (norm in ALL) {
            if (norm in current) current.remove(norm) else current.add(norm)
        }
        return serializeCategories(current)
    }
}

data class SponsorSkipDecision(
    val targetMs: Long,
    val consumedUuids: List<String>,
    val primaryCategory: String
)

class SponsorBlockRepository {

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    private val cache = ConcurrentHashMap<String, List<SponsorBlockSegment>>()

    suspend fun getSkipSegments(videoId: String): List<SponsorBlockSegment> = withContext(Dispatchers.IO) {
        if (!isEligibleYouTubeVideoId(videoId)) return@withContext emptyList()
        cache[videoId]?.let { return@withContext it }

        val categoriesParam = SponsorBlockCategories.ALL
            .joinToString(separator = "%22,%22", prefix = "[%22", postfix = "%22]")
        val url = "https://sponsor.ajay.app/api/skipSegments?videoID=$videoId&categories=$categoriesParam"
        val request = Request.Builder().url(url).build()

        try {
            client.newCall(request).execute().use { response ->
                if (response.code == 404) {
                    putBoundedCache(videoId, emptyList())
                    return@withContext emptyList()
                }
                if (!response.isSuccessful) {
                    return@withContext emptyList()
                }
                val body = response.body?.string() ?: return@withContext emptyList()
                val segments = parseSegmentsJson(body)
                putBoundedCache(videoId, segments)
                segments
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun putBoundedCache(videoId: String, segments: List<SponsorBlockSegment>) {
        if (cache.size >= 200) {
            cache.clear()
        }
        cache[videoId] = segments
    }

    companion object {
        fun isEligibleYouTubeVideoId(videoId: String): Boolean {
            val trimmed = videoId.trim()
            if (trimmed.length < 6) return false
            if (trimmed.startsWith("local", ignoreCase = true) || trimmed.contains(':')) return false
            return trimmed.all { it.isLetterOrDigit() || it == '-' || it == '_' }
        }

        fun parseSegmentsJson(jsonStr: String): List<SponsorBlockSegment> {
            if (jsonStr.isBlank()) return emptyList()
            return runCatching {
                val jsonArray = JSONArray(jsonStr)
                buildList {
                    for (i in 0 until jsonArray.length()) {
                        val obj = jsonArray.optJSONObject(i) ?: continue
                        val action = obj.optString("actionType", "skip").lowercase(Locale.ROOT)
                        if (action.isNotBlank() && action != "skip") continue

                        val segmentArray = obj.optJSONArray("segment") ?: continue
                        if (segmentArray.length() != 2) continue
                        val start = segmentArray.optDouble(0, -1.0)
                        val end = segmentArray.optDouble(1, -1.0)
                        if (start < 0.0 || end <= start) continue

                        val category = obj.optString("category", "").lowercase(Locale.ROOT)
                        val uuid = obj.optString("UUID", "").ifBlank { "$category:$start-$end" }
                        add(
                            SponsorBlockSegment(
                                uuid = uuid,
                                startSec = start,
                                endSec = end,
                                category = category,
                                actionType = action.ifBlank { "skip" },
                                votes = obj.optInt("votes", 0)
                            )
                        )
                    }
                }.sortedBy { it.startMs }
            }.getOrDefault(emptyList())
        }

        fun resolveSkipDecision(
            segments: List<SponsorBlockSegment>,
            positionMs: Long,
            durationMs: Long,
            enabledCategories: Set<String>,
            skippedUuids: Set<String>
        ): SponsorSkipDecision? {
            if (segments.isEmpty() || enabledCategories.isEmpty() || positionMs < 0L) return null

            val trigger = segments.firstOrNull { seg ->
                seg.category in enabledCategories &&
                    seg.uuid !in skippedUuids &&
                    positionMs >= seg.startMs &&
                    positionMs < (seg.endMs - 250L)
            } ?: return null

            val consumed = mutableListOf(trigger.uuid)
            var endTargetMs = trigger.endMs

            // Merge directly touching or overlapping subsequent enabled segments into one seek.
            for (seg in segments) {
                if (seg.uuid in consumed || seg.uuid in skippedUuids) continue
                if (seg.category !in enabledCategories) continue
                if (seg.startMs <= endTargetMs + 300L && seg.endMs > endTargetMs) {
                    endTargetMs = seg.endMs
                    consumed.add(seg.uuid)
                }
            }

            val clampedTargetMs = if (durationMs > 500L && endTargetMs >= durationMs - 150L) {
                (durationMs - 150L).coerceAtLeast(positionMs)
            } else {
                endTargetMs
            }
            if (clampedTargetMs <= positionMs) return null

            return SponsorSkipDecision(
                targetMs = clampedTargetMs,
                consumedUuids = consumed,
                primaryCategory = trigger.category
            )
        }
    }
}
