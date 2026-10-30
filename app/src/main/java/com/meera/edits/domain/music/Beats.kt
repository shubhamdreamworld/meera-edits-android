package com.meera.edits.domain.music

import com.meera.edits.domain.model.Clip
import kotlin.math.abs

/** Tempo fitting and cut alignment for Reels (beats.js synthBeatGrid / fitTempoToClips, editor.js alignTimelineToBeats). */
object Beats {
    const val SYNTH_MIN_BPM = 40.0
    const val SYNTH_MAX_BPM = 200.0

    data class TempoFit(val bpm: Double, val beatsPerBar: Int, val barSeconds: Double, val clipSeconds: Double, val clamped: Boolean)

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }

    /** Beat times (seconds) for music whose tempo we chose ourselves. Exact arithmetic, no tracker. */
    fun synthBeatGrid(bpm: Double, durationSeconds: Double, offset: Double = 0.0): List<Double> {
        if (bpm.isNaN() || bpm < SYNTH_MIN_BPM || bpm > SYNTH_MAX_BPM) return emptyList()
        if (durationSeconds.isNaN() || durationSeconds <= 0) return emptyList()
        val period = 60 / bpm
        val beats = ArrayList<Double>()
        var index = 0
        var time = offset
        while (time <= durationSeconds + 1e-9) {
            beats += Math.round(time * 1e6) / 1e6
            index++
            time = offset + index * period
        }
        return beats
    }

    /** Pick the BPM that makes one bar equal a typical clip (the median), bounded to 72-132. */
    fun fitTempoToClips(clipDurations: List<Double>, minBpm: Double = 72.0, maxBpm: Double = 132.0, beatsPerBar: Int = 4): TempoFit {
        val usable = clipDurations.filter { it.isFinite() && it > 0 }
        val requestedBar = maxOf(1, beatsPerBar)
        if (usable.isEmpty()) return TempoFit(0.0, requestedBar, 0.0, 0.0, false)
        val clipSeconds = median(usable)
        fun fitFor(bar: Int): Triple<Double, Boolean, Double> {
            val wanted = 60.0 * bar / clipSeconds
            val bounded = wanted.coerceIn(minBpm, maxBpm)
            val bpm = Math.round(bounded * 10) / 10.0
            return Triple(bpm, abs(bounded - wanted) > 1e-9, wanted)
        }
        val (bpm, clamped, wanted) = fitFor(requestedBar)
        val primaryBar = 60.0 * requestedBar / bpm
        if (!clamped || abs(bpm - wanted) / wanted <= 0.15 || requestedBar < 2) {
            return TempoFit(bpm, requestedBar, primaryBar, clipSeconds, clamped)
        }
        val halfBar = maxOf(1, Math.round(requestedBar / 2.0).toInt())
        val (bpm2, clamped2, _) = fitFor(halfBar)
        val halvedBar = 60.0 * halfBar / bpm2
        return if (abs(halvedBar - clipSeconds) < abs(primaryBar - clipSeconds)) TempoFit(bpm2, halfBar, halvedBar, clipSeconds, clamped2)
        else TempoFit(bpm, requestedBar, primaryBar, clipSeconds, clamped)
    }

    private fun beatCandidates(time: Double, beats: List<Double>, maxShift: Double, forwardOnly: Boolean): List<Double> {
        val options = ArrayList<Double>()
        for (beat in beats) {
            val shift = beat - time
            if (abs(shift) > maxShift) continue
            if (abs(shift) <= 0.02) return emptyList()
            if (forwardOnly && shift < 0) continue
            options += beat
        }
        return options.sortedBy { abs(it - time) }
    }

    data class Alignment(val timeline: List<Clip>, val aligned: Int, val totalDuration: Double)

    /**
     * editor.js alignTimelineToBeats for hard cuts (no crossfade overlap): each clip's length is
     * nudged within [maxShift] so the next clip starts on a beat; the last clip is left alone.
     */
    fun alignTimelineToBeats(
        timeline: List<Clip>,
        beats: List<Double>,
        maxShift: Double = 0.35,
        minSeconds: Double = 1.2,
        fps: Double = 30.0,
        skipLast: Boolean = true,
        oneSidedFirst: Boolean = false,
    ): Alignment {
        val frameRate = maxOf(1.0, fps)
        fun wholeFrames(seconds: Double) = Math.round(seconds * frameRate) / frameRate
        if (beats.size < 4 || timeline.isEmpty()) return Alignment(timeline, 0, timeline.sumOf { it.duration })
        var start = 0.0
        var aligned = 0
        val out = ArrayList<Clip>()
        for ((index, clip) in timeline.withIndex()) {
            val duration = clip.duration
            val isLast = index == timeline.size - 1
            val sourceLimit = clip.sourceDuration - clip.start
            var chosen = duration
            if (duration > 0 && !(isLast && skipLast)) {
                val wantedStartOfNext = start + duration
                val beatShift = if (clip.speechSnapped) minOf(maxShift, 0.12) else maxShift
                for (beat in beatCandidates(wantedStartOfNext, beats, beatShift, oneSidedFirst && index == 0)) {
                    val candidate = wholeFrames(beat - start)
                    if (candidate >= minSeconds && candidate <= sourceLimit && candidate > 0) {
                        chosen = candidate
                        aligned++
                        break
                    }
                }
            }
            out += if (chosen == duration) clip else clip.copy(duration = chosen, beatAligned = true)
            start += chosen
        }
        return Alignment(out, aligned, start)
    }

    /**
     * editor.js alignReelToMusic for the generated bed: fit a tempo to the clips, build the exact
     * grid, align, and trim the closer back if alignment pushed the reel over its hard cap.
     * Returns the aligned timeline and the BPM the bed should be generated at (0 = no beat).
     */
    fun alignReel(timeline: List<Clip>, hardCap: Double, fallbackClipSeconds: Double = 3.2): Pair<List<Clip>, Double> {
        if (timeline.size < 2) return timeline to 0.0
        val clipSeconds = timeline.map { it.duration }
        val fit = fitTempoToClips(if (clipSeconds.any { it > 0 }) clipSeconds else listOf(fallbackClipSeconds))
        if (fit.bpm <= 0) return timeline to 0.0
        val planned = timeline.sumOf { it.duration }
        val beats = synthBeatGrid(fit.bpm, planned + 4)
        val maxShift = 60 / fit.bpm + 1e-6
        val aligned = alignTimelineToBeats(timeline, beats, maxShift = maxShift, skipLast = true, oneSidedFirst = true)
        val before = timeline.sumOf { it.duration }
        var result = aligned.timeline
        if (hardCap > 0 && aligned.totalDuration > hardCap + 0.001 && aligned.totalDuration > before) {
            val last = result.last()
            val trimmed = Math.floor((last.duration - (aligned.totalDuration - hardCap)) * 30) / 30.0
            result = if (trimmed >= 1.2) result.dropLast(1) + last.copy(duration = trimmed) else timeline
        }
        return result to fit.bpm
    }
}
