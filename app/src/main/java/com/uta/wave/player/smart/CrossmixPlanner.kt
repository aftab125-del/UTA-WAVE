package com.uta.wave.player.smart

import com.uta.wave.data.local.BeatAnalysisRecord
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

enum class CrossmixLength(val label: String, val multiplier: Float, val defaultSeconds: Float) {
    SHORT("Short", 0.65f, 3f),
    MEDIUM("Medium", 1.0f, 5f),
    LONG("Long", 1.45f, 8f);

    companion object {
        fun fromPreference(name: String?): CrossmixLength =
            entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: MEDIUM
    }
}

enum class CrossmixStyle(
    val title: String,
    val subtitle: String,
    val category: StyleUse
) {
    AUTO("Auto (Smart)", "Adapts to track energy & tempo", StyleUse.Everyday),
    SMOOTH_BLEND("Smooth Blend", "Equal-power vocal-safe crossfade", StyleUse.Everyday),
    BASS_SWAP("Bass Swap", "Swaps low-end cleanly on the drop", StyleUse.Everyday),
    ECHO_FADE("Echo Fade", "Soft delay-like decay on outgoing track", StyleUse.Fall),
    FILTER_SWEEP("Filter Sweep", "Crisp entry with mid-bass tuck", StyleUse.Lift),
    ENERGY_LIFT("Energy Lift", "Builds tension into upbeat drops", StyleUse.Lift),
    CHILL_DROP("Chill Drop", "Gentle roll-off for calmer tracks", StyleUse.Fall),
    TAPE_STOP("Tape Stop", "Classic vinyl/tape slowdown handoff", StyleUse.Flavour);

    companion object {
        fun fromPreference(name: String?): CrossmixStyle =
            entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: AUTO
    }
}

enum class StyleUse {
    Everyday,
    Lift,
    Fall,
    Flavour
}

data class CrossmixSettings(
    val length: CrossmixLength = CrossmixLength.MEDIUM,
    val style: CrossmixStyle = CrossmixStyle.AUTO,
    val stunts: Boolean = true
)

data class CrossmixEnvelope(
    val outgoingGain: Float,
    val incomingGain: Float,
    val duckFactor: Float,
    val outgoingSpeedMultiplier: Float = 1.0f
)

data class AutomixPlan(
    val currentTrackId: String,
    val nextTrackId: String,
    val triggerTimeMs: Long,
    val incomingStartMs: Long,
    val tempoRatio: Float,
    val pitchRatio: Float,
    val overlapMs: Long,
    val style: CrossmixStyle
)

data class AutomixDebugInfo(
    val status: String,
    val outBpm: Float? = null,
    val outKey: String? = null,
    val outConfidence: Float? = null,
    val outMixOutMs: Long? = null,
    val inBpm: Float? = null,
    val inKey: String? = null,
    val inConfidence: Float? = null,
    val inMixInMs: Long? = null,
    val triggerTimeMs: Long? = null,
    val incomingStartMs: Long? = null,
    val tempoRatio: Float? = null,
    val pitchRatio: Float? = null,
    val styleTitle: String = "Equal Power",
    val compatibilityScore: Float? = null
)

object CrossmixPlanner {
    fun effectiveDurationMs(baseSeconds: Float, length: CrossmixLength): Long {
        val clamped = (baseSeconds * length.multiplier).coerceIn(1.5f, 18f)
        return (clamped * 1000f).toLong()
    }

    fun resolveStyle(
        settings: CrossmixSettings,
        outgoingBpm: Float? = null,
        incomingBpm: Float? = null,
        outgoingLoudness: Double? = null,
        incomingLoudness: Double? = null
    ): CrossmixStyle {
        if (settings.style != CrossmixStyle.AUTO) {
            if (!settings.stunts && settings.style.category == StyleUse.Flavour) {
                return CrossmixStyle.SMOOTH_BLEND
            }
            return settings.style
        }
        if (outgoingLoudness != null && incomingLoudness != null) {
            val diff = incomingLoudness - outgoingLoudness
            return when {
                diff > 0.12 -> if (settings.stunts) CrossmixStyle.ENERGY_LIFT else CrossmixStyle.FILTER_SWEEP
                diff < -0.12 -> CrossmixStyle.CHILL_DROP
                else -> CrossmixStyle.BASS_SWAP
            }
        }
        if (outgoingBpm != null && incomingBpm != null && outgoingBpm > 0f && incomingBpm > 0f) {
            val bpmDiff = incomingBpm - outgoingBpm
            return when {
                bpmDiff > 10f -> CrossmixStyle.ENERGY_LIFT
                bpmDiff < -10f -> CrossmixStyle.CHILL_DROP
                abs(bpmDiff) <= 5f -> CrossmixStyle.BASS_SWAP
                else -> CrossmixStyle.FILTER_SWEEP
            }
        }
        return CrossmixStyle.SMOOTH_BLEND
    }

    fun sampleEnvelope(style: CrossmixStyle, t: Float): CrossmixEnvelope {
        val p = t.coerceIn(0f, 1f)
        return when (style) {
            CrossmixStyle.AUTO,
            CrossmixStyle.SMOOTH_BLEND -> {
                val out = cos(p * (PI / 2.0)).toFloat().coerceIn(0f, 1f)
                val inn = sin(p * (PI / 2.0)).toFloat().coerceIn(0f, 1f)
                CrossmixEnvelope(out, inn, duckFactor = (0.25f * sin(p * PI)).toFloat())
            }
            CrossmixStyle.BASS_SWAP -> {
                val out = (1f - p.pow(1.3f)).coerceIn(0f, 1f)
                val inn = p.pow(0.75f).coerceIn(0f, 1f)
                CrossmixEnvelope(out, inn, duckFactor = (0.85f * sin(p * PI)).toFloat())
            }
            CrossmixStyle.ECHO_FADE -> {
                val out = (1f - p).pow(1.6f).coerceIn(0f, 1f)
                val inn = sin(p * (PI / 2.0)).toFloat().coerceIn(0f, 1f)
                CrossmixEnvelope(out, inn, duckFactor = (0.35f * (1f - p)).coerceIn(0f, 1f))
            }
            CrossmixStyle.FILTER_SWEEP,
            CrossmixStyle.ENERGY_LIFT -> {
                val out = cos(p * (PI / 2.0)).toFloat().coerceIn(0f, 1f)
                val inn = p.pow(0.65f).coerceIn(0f, 1f)
                CrossmixEnvelope(out, inn, duckFactor = (0.55f * sin(p * PI)).toFloat())
            }
            CrossmixStyle.CHILL_DROP -> {
                val out = (1f - p).pow(1.2f).coerceIn(0f, 1f)
                val inn = p.pow(1.2f).coerceIn(0f, 1f)
                CrossmixEnvelope(out, inn, duckFactor = (0.45f * sin(p * PI)).toFloat())
            }
            CrossmixStyle.TAPE_STOP -> {
                val out = if (p < 0.6f) (1f - (p / 0.6f)).pow(2f).coerceIn(0f, 1f) else 0f
                val inn = if (p < 0.45f) 0f else ((p - 0.45f) / 0.55f).pow(0.8f).coerceIn(0f, 1f)
                val speed = (1f - 0.14f * p).coerceIn(0.80f, 1.0f)
                CrossmixEnvelope(out, inn, duckFactor = (0.50f * sin(p * PI)).toFloat(), outgoingSpeedMultiplier = speed)
            }
        }
    }
}

object AutomixPlanner {

    data class PlanOutcome(
        val plan: AutomixPlan?,
        val debugInfo: AutomixDebugInfo
    )

    fun buildPlan(
        currentTrackId: String,
        nextTrackId: String,
        outBeat: BeatAnalysisRecord?,
        inBeat: BeatAnalysisRecord?,
        currentPositionMs: Long,
        trackDurationMs: Long,
        settings: CrossmixSettings,
        baseSeconds: Float = 5f
    ): PlanOutcome {
        val resolvedStyle = CrossmixPlanner.resolveStyle(
            settings = settings,
            outgoingBpm = outBeat?.bpm,
            incomingBpm = inBeat?.bpm
        )
        val outKey = BeatAnalyzer.formatKeyLabel(outBeat?.keyPitchClass, outBeat?.keyIsMinor)
        val inKey = BeatAnalyzer.formatKeyLabel(inBeat?.keyPitchClass, inBeat?.keyIsMinor)
        val compat = BeatAnalyzer.harmonicCompatibility(
            outBeat?.keyPitchClass,
            outBeat?.keyIsMinor,
            inBeat?.keyPitchClass,
            inBeat?.keyIsMinor
        )

        val partial = AutomixDebugInfo(
            status = "",
            outBpm = outBeat?.bpm,
            outKey = outKey,
            outConfidence = outBeat?.confidence,
            outMixOutMs = outBeat?.mixOutPointMs,
            inBpm = inBeat?.bpm,
            inKey = inKey,
            inConfidence = inBeat?.confidence,
            inMixInMs = inBeat?.mixInPointMs,
            styleTitle = resolvedStyle.title,
            compatibilityScore = if (outBeat != null && inBeat != null) compat else null
        )

        if (outBeat == null || inBeat == null) {
            val missing = buildList {
                if (outBeat == null) add("current")
                if (inBeat == null) add("next")
            }.joinToString("+")
            return PlanOutcome(null, partial.copy(status = "analysis pending ($missing)"))
        }

        if (outBeat.confidence < 0.25f || inBeat.confidence < 0.25f || outBeat.bpm <= 0f || inBeat.bpm <= 0f) {
            return PlanOutcome(null, partial.copy(status = "fallback: low beat confidence"))
        }

        val periodMs = 60_000.0 / outBeat.bpm
        val baseOverlapMs = CrossmixPlanner.effectiveDurationMs(baseSeconds, settings.length)
        val beatOverlapMs = (16.0 * periodMs).toLong().coerceIn(4_500L, 16_000L)
        val overlapMs = ((beatOverlapMs + baseOverlapMs) / 2L).coerceIn(3_000L, 16_000L)

        val latestTrigger = (trackDurationMs - overlapMs).coerceAtLeast(0L)
        val mixOut = outBeat.mixOutPointMs?.takeIf { it > 0L }
        val effectiveTrigger = mixOut?.coerceAtMost(latestTrigger) ?: latestTrigger

        val phraseMs = periodMs * 8.0
        val anchor = max(effectiveTrigger, currentPositionMs + 500L).toDouble()
        val k = ((anchor - outBeat.firstBeatOffsetMs) / phraseMs).toLong()
        var triggerTime = (outBeat.firstBeatOffsetMs + k * phraseMs).toLong()
        if (triggerTime < anchor) {
            triggerTime = (outBeat.firstBeatOffsetMs + (k + 1L) * phraseMs).toLong()
        }

        val roomMs = trackDurationMs - 500L - triggerTime
        val effectiveOverlapMs = overlapMs.coerceAtMost(roomMs)
        if (effectiveOverlapMs < 3_000L || triggerTime >= trackDurationMs - 3_000L) {
            return PlanOutcome(null, partial.copy(status = "fallback: end-of-track overlap"))
        }

        var tempoRatio = outBeat.bpm / inBeat.bpm
        while (tempoRatio > 1.5f) tempoRatio /= 2f
        while (tempoRatio < 0.667f) tempoRatio *= 2f
        if (tempoRatio !in 0.92f..1.08f) tempoRatio = 1.0f

        var pitchRatio = 1.0f
        val outKeyClass = outBeat.keyPitchClass
        val inKeyClass = inBeat.keyPitchClass
        if (outKeyClass != null && inKeyClass != null) {
            val outRel = if (outBeat.keyIsMinor == true) (outKeyClass + 3) % 12 else outKeyClass
            val inRel = if (inBeat.keyIsMinor == true) (inKeyClass + 3) % 12 else inKeyClass
            var semitoneShift = (outRel - inRel) % 12
            if (semitoneShift > 6) semitoneShift -= 12
            if (semitoneShift < -6) semitoneShift += 12
            if (semitoneShift != 0 && abs(semitoneShift) <= 2) {
                pitchRatio = 2.0.pow(semitoneShift / 12.0).toFloat()
            }
        }

        val inPeriodMs = 60_000.0 / inBeat.bpm
        val rawStart = inBeat.mixInPointMs?.takeIf { it > 0L } ?: inBeat.firstBeatOffsetMs
        val inPhraseMs = inPeriodMs * 8.0
        val inK = ceil((rawStart - inBeat.firstBeatOffsetMs) / inPhraseMs).toLong().coerceAtLeast(0L)
        val incomingStart = (inBeat.firstBeatOffsetMs + inK * inPhraseMs).toLong()

        val plan = AutomixPlan(
            currentTrackId = currentTrackId,
            nextTrackId = nextTrackId,
            triggerTimeMs = triggerTime,
            incomingStartMs = incomingStart,
            tempoRatio = tempoRatio,
            pitchRatio = pitchRatio,
            overlapMs = effectiveOverlapMs,
            style = resolvedStyle
        )
        return PlanOutcome(
            plan = plan,
            debugInfo = partial.copy(
                status = "plan ready",
                triggerTimeMs = plan.triggerTimeMs,
                incomingStartMs = plan.incomingStartMs,
                tempoRatio = plan.tempoRatio,
                pitchRatio = plan.pitchRatio
            )
        )
    }
}
