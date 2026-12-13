package com.uta.wave.player.smart

import com.uta.wave.data.local.BeatAnalysisRecord
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.roundToInt

/** Pure-Kotlin beat-matched loop/phrase transition planner with sung-lyric avoidance. */
object LoopMix {

    const val ENTER_BARS = 4
    const val EXIT_BARS = 2
    const val SETTLE_BARS = 2
    const val MAX_BPM_PER_BAR = 2.5
    const val MIN_RAMP_BARS = 2
    const val MAX_RAMP_BARS = 24
    const val LYRIC_LEAD_SEC = 0.15
    const val LYRIC_TAIL_SEC = 0.35
    const val LYRIC_OPEN_LINE_SEC = 10.0

    data class Span(val startSec: Double, val endSec: Double)

    data class Line(val timeMs: Long, val endMs: Long?, val blank: Boolean)

    data class Pick(
        val loopStartSec: Double,
        val loopEndSec: Double,
        val bars: Int,
        val beatSec: Double,
        val bpm: Double
    )

    data class Plan(
        val out: Pick,
        val inn: Pick,
        val fold: Double,
        val enterBars: Int,
        val rampBars: Int,
        val exitBars: Int,
        val totalBars: Int
    ) {
        val targetBpm: Double
            get() = inn.bpm / fold
    }

    fun sungSpans(lines: List<Line>): List<Span> {
        val sorted = lines.sortedBy { it.timeMs }
        val spans = ArrayList<Span>()
        for ((index, line) in sorted.withIndex()) {
            if (line.blank) continue
            val start = line.timeMs / 1000.0
            val next = sorted.subList(index + 1, sorted.size).firstOrNull { it.timeMs > line.timeMs }?.timeMs
            val stated = line.endMs != null && line.endMs > line.timeMs
            val end = if (stated) {
                line.endMs / 1000.0
            } else {
                min(start + LYRIC_OPEN_LINE_SEC, (next ?: (line.timeMs + 10_000L)) / 1000.0)
            }
            spans += Span(start - LYRIC_LEAD_SEC, end + LYRIC_TAIL_SEC)
        }
        return spans
    }

    fun plan(
        outBeat: BeatAnalysisRecord,
        outDurationSec: Double,
        inBeat: BeatAnalysisRecord,
        inDurationSec: Double,
        earliestOutSec: Double = 0.0,
        sungOut: List<Span> = emptyList(),
        sungIn: List<Span> = emptyList()
    ): Plan? {
        if (outBeat.bpm <= 0f || inBeat.bpm <= 0f) return null
        val outBar = (60.0 / outBeat.bpm) * 4.0
        val inBar = (60.0 / inBeat.bpm) * 4.0
        if (outDurationSec < outBar * 2 || inDurationSec < inBar * 2) return null

        val outPick = findCleanWindow(
            anchorSec = outBeat.firstBeatOffsetMs / 1000.0,
            barSec = outBar,
            bpm = outBeat.bpm.toDouble(),
            fromSec = maxOf(earliestOutSec, outDurationSec - 60.0),
            toSec = outDurationSec - 0.5,
            sung = sungOut,
            reverse = true
        ) ?: return null

        val inPick = findCleanWindow(
            anchorSec = inBeat.firstBeatOffsetMs / 1000.0,
            barSec = inBar,
            bpm = inBeat.bpm.toDouble(),
            fromSec = (inBeat.mixInPointMs ?: 0L) / 1000.0,
            toSec = min(45.0, inDurationSec - 10.0),
            sung = sungIn,
            reverse = false
        ) ?: return null

        val fold = doubleArrayOf(1.0, 2.0, 0.5).minBy { abs(ln(inPick.bpm / it / outPick.bpm)) }
        val target = inPick.bpm / fold
        val rampBars = ceil(abs(target - outPick.bpm) / MAX_BPM_PER_BAR)
            .toInt()
            .coerceIn(MIN_RAMP_BARS, MAX_RAMP_BARS)
        val inLoopOutBars = inPick.bars / fold
        val totalBars = (ceil((ENTER_BARS + rampBars + EXIT_BARS) / inLoopOutBars) * inLoopOutBars).roundToInt()

        return Plan(
            out = outPick,
            inn = inPick,
            fold = fold,
            enterBars = ENTER_BARS,
            rampBars = rampBars,
            exitBars = totalBars - ENTER_BARS - rampBars,
            totalBars = totalBars
        )
    }

    private fun findCleanWindow(
        anchorSec: Double,
        barSec: Double,
        bpm: Double,
        fromSec: Double,
        toSec: Double,
        sung: List<Span>,
        reverse: Boolean
    ): Pick? {
        for (bars in intArrayOf(4, 2, 1)) {
            val len = bars * barSec
            val candidates = mutableListOf<Pair<Double, Double>>()
            var t = anchorSec + ceil((fromSec - anchorSec) / barSec) * barSec
            while (t + len <= toSec) {
                candidates += t to (t + len)
                t += barSec
            }
            val ordered = if (reverse) candidates.asReversed() else candidates
            val clean = ordered.firstOrNull { (s, e) ->
                sung.none { span -> span.startSec < e && span.endSec > s }
            } ?: ordered.firstOrNull()
            if (clean != null) {
                return Pick(
                    loopStartSec = clean.first,
                    loopEndSec = clean.second,
                    bars = bars,
                    beatSec = barSec / 4.0,
                    bpm = bpm
                )
            }
        }
        return null
    }

    class Clock(val plan: Plan) {
        val beats: Int = plan.totalBars * 4
        val settleBeats: Int = (SETTLE_BARS * 4 / plan.fold).roundToInt()
        val rampFrom: Int = plan.enterBars * 4
        val rampTo: Int = (plan.enterBars + plan.rampBars) * 4

        fun tempo(k: Int): Double = when {
            k < rampFrom -> plan.out.bpm
            k >= rampTo -> plan.targetBpm
            else -> plan.out.bpm + (plan.targetBpm - plan.out.bpm) * (k - rampFrom + 0.5) / (rampTo - rampFrom)
        }

        val beatTimes: DoubleArray = DoubleArray(beats + settleBeats + 1).also { times ->
            for (k in 0 until beats + settleBeats) {
                times[k + 1] = times[k] + 60.0 / tempo(k)
            }
        }
    }
}
