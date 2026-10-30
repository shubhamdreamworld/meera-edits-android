package com.meera.edits.domain.speech

import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.TimeRange

/**
 * Both edges of a clip land in a pause, not mid-word (speech-cuts.js without word timings).
 * Boundaries are the starts and ends of speech ranges; a gap of at least [sentenceGapSeconds]
 * between two ranges counts as a sentence boundary, a shorter gap as a clause boundary. A
 * stronger boundary is always worth a longer move; within a tier the smallest move wins.
 */
object SpeechSnap {
    data class Options(
        val sentenceGapSeconds: Double = 0.6,
        val maxHeadPullSeconds: Double = 1.2,
        val maxHeadPushSeconds: Double = 1.2,
        val maxTailExtendSeconds: Double = 2.5,
        val maxTailTrimSeconds: Double = 2.5,
        val minSegmentSeconds: Double = 1.2,
        val edgeToleranceSeconds: Double = 0.06,
    )

    enum class Kind(val rank: Int) { SENTENCE(4), CLAUSE(3), PAUSE(2) }

    data class Boundary(val time: Double, val side: String, val kind: Kind)

    data class Move(val time: Double, val shift: Double, val kind: Kind)

    data class Plan(
        val start: Double,
        val duration: Double,
        val headKind: Kind?,
        val tailKind: Kind?,
    ) {
        val changed: Boolean get() = headKind != null || tailKind != null
    }

    fun insideSpeech(ranges: List<TimeRange>, time: Double): Boolean = ranges.any { it.start <= time && time < it.end }

    /** speech-cuts.js speechBoundaries for the ranges-only case. */
    fun boundaries(ranges: List<TimeRange>, windowStart: Double, windowEnd: Double, options: Options = Options()): List<Boundary> {
        val sorted = ranges.sortedBy { it.start }
        val out = ArrayList<Boundary>()
        for ((i, range) in sorted.withIndex()) {
            val previous = sorted.getOrNull(i - 1)
            val next = sorted.getOrNull(i + 1)
            val gapBefore = if (previous == null) Double.POSITIVE_INFINITY else range.start - previous.end
            val gapAfter = if (next == null) Double.POSITIVE_INFINITY else next.start - range.end
            val startKind = if (gapBefore >= options.sentenceGapSeconds) Kind.SENTENCE else Kind.CLAUSE
            val endKind = if (gapAfter >= options.sentenceGapSeconds) Kind.SENTENCE else Kind.CLAUSE
            // A boundary right at the decoded window's edge is an artefact of the window.
            if (range.start - windowStart > options.edgeToleranceSeconds) out += Boundary(range.start, "start", startKind)
            if (windowEnd - range.end > options.edgeToleranceSeconds) out += Boundary(range.end, "end", endKind)
        }
        return out
    }

    private fun pick(candidates: List<Move>, preferPositive: Boolean): Move? {
        for (kind in listOf(Kind.SENTENCE, Kind.CLAUSE, Kind.PAUSE)) {
            val inTier = candidates.filter { it.kind == kind }
            if (inTier.isEmpty()) continue
            return inTier.sortedWith { a, b ->
                val closer = kotlin.math.abs(a.shift) - kotlin.math.abs(b.shift)
                if (kotlin.math.abs(closer) > 0.001) closer.compareTo(0.0)
                else if ((a.shift > 0) == (b.shift > 0)) 0
                else if ((a.shift > 0) == preferPositive) -1 else 1
            }.first()
        }
        return null
    }

    /** speech-cuts.js findSentenceStartNear: where a clip opening at [time] should open. Null = nothing in reach. */
    fun sentenceStartNear(ranges: List<TimeRange>, boundaries: List<Boundary>, time: Double, floor: Double, ceiling: Double, options: Options): Move? {
        if (!insideSpeech(ranges, time)) return Move(time, 0.0, Kind.PAUSE)
        val candidates = boundaries.filter { it.side == "start" }.mapNotNull { b ->
            val shift = b.time - time
            when {
                shift == 0.0 -> null
                shift < 0 && (-shift > options.maxHeadPullSeconds || b.time < floor) -> null
                shift > 0 && (shift > options.maxHeadPushSeconds || b.time > ceiling) -> null
                else -> Move(b.time, shift, b.kind)
            }
        }
        return pick(candidates, preferPositive = true)
    }

    /** speech-cuts.js findSentenceEndNear: where a clip ending at [time] should end. */
    fun sentenceEndNear(ranges: List<TimeRange>, boundaries: List<Boundary>, time: Double, floor: Double, ceiling: Double, options: Options): Move? {
        if (!insideSpeech(ranges, time)) return Move(time, 0.0, Kind.PAUSE)
        val candidates = boundaries.filter { it.side == "end" }.mapNotNull { b ->
            val shift = b.time - time
            when {
                shift == 0.0 -> null
                shift > 0 && (shift > options.maxTailExtendSeconds || b.time > ceiling) -> null
                shift < 0 && (-shift > options.maxTailTrimSeconds || b.time < floor) -> null
                else -> Move(b.time, shift, b.kind)
            }
        }
        return pick(candidates, preferPositive = false)
    }

    /** speech-cuts.js planSegmentCut: decide both edges of one clip from its source's speech ranges. */
    fun plan(clip: Clip, ranges: List<TimeRange>, options: Options = Options()): Plan {
        val originalStart = clip.start
        val originalEnd = clip.end
        val minDuration = maxOf(0.3, options.minSegmentSeconds)
        val sourceEnd = clip.sourceDuration
        if (clip.duration <= 0 || ranges.isEmpty()) return Plan(originalStart, clip.duration, null, null)
        val windowStart = maxOf(0.0, originalStart - options.maxHeadPullSeconds - 0.5)
        val windowEnd = minOf(sourceEnd, originalEnd + options.maxTailExtendSeconds + 0.5)
        val bounds = boundaries(ranges, windowStart, windowEnd, options)

        val head = sentenceStartNear(ranges, bounds, originalStart, floor = 0.0, ceiling = originalEnd - minDuration, options)
        val tail = sentenceEndNear(ranges, bounds, originalEnd, floor = originalStart + minDuration, ceiling = sourceEnd, options)

        var start = if (head != null && head.shift != 0.0) head.time else originalStart
        var end = if (tail != null && tail.shift != 0.0) tail.time else originalEnd
        var headKind = if (head != null && head.shift != 0.0) head.kind else null
        var tailKind = if (tail != null && tail.shift != 0.0) tail.kind else null
        if (end - start < minDuration) {
            // The clean start is worth more than the clean end; the tail gives way first.
            if (tailKind != null) { end = originalEnd; tailKind = null }
            if (end - start < minDuration && headKind != null) { start = originalStart; headKind = null }
        }
        return Plan(round3(start), round3(maxOf(0.0, end - start)), headKind, tailKind)
    }

    /**
     * Snap every clip of a timeline, then honour the length budget the way reconcileCutBudget
     * does in spirit: a best-of cut may run 8% over its target but never over a hard cap. When
     * the snapped total is over budget, extensions are given back longest-first until it fits.
     */
    fun snapTimeline(
        clips: List<Clip>,
        speechBySource: (Int) -> List<TimeRange>,
        targetDuration: Double,
        hardCap: Double,
        options: Options = Options(),
    ): List<Clip> {
        if (clips.isEmpty()) return clips
        val planned = clips.map { clip -> clip to plan(clip, speechBySource(clip.sourceIndex), options) }
        var result = planned.map { (clip, p) ->
            if (p.changed) clip.copy(start = p.start, duration = p.duration, speechSnapped = true) else clip
        }.toMutableList()
        val allowed = when {
            hardCap > 0 -> minOf(hardCap, if (targetDuration > 0) targetDuration * 1.08 else hardCap)
            targetDuration > 0 -> targetDuration * 1.08
            else -> Double.POSITIVE_INFINITY
        }
        val originalTotal = clips.sumOf { it.duration }
        var total = result.sumOf { it.duration }
        if (total <= allowed || total <= originalTotal) return result
        // Give back the biggest extensions first, reverting that clip to its original cut.
        val order = result.indices.sortedByDescending { result[it].duration - clips[it].duration }
        for (i in order) {
            if (total <= allowed) break
            val extension = result[i].duration - clips[i].duration
            if (extension <= 0) continue
            result[i] = clips[i]
            total -= extension
        }
        return result
    }

    private fun round3(v: Double) = Math.round(v * 1000) / 1000.0
}
