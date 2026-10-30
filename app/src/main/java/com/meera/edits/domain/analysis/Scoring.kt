package com.meera.edits.domain.analysis

import com.meera.edits.domain.model.AudioMetrics
import com.meera.edits.domain.model.DEFAULT_AUDIO_SCORE
import com.meera.edits.domain.model.SourceFeatures
import com.meera.edits.domain.model.VisualMetrics
import com.meera.edits.domain.model.clamp
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/** Window scoring from the per-frame series (features.js windowVisual/windowAudio, analyzer.js scoreVisualMetrics/scoreAudio). */
object Scoring {

    data class VisualWindow(val metrics: VisualMetrics, val score: Double, val frameScores: List<Double>, val hash: Long?)

    private fun mean(values: List<Double>): Double = if (values.isEmpty()) 0.0 else values.sum() / values.size

    private fun standardDeviation(values: List<Double>): Double {
        if (values.size < 2) return 0.0
        val m = mean(values)
        return sqrt(values.sumOf { (it - m) * (it - m) } / values.size)
    }

    /** Frames whose time falls inside [start, end), or the nearest frame when the window is shorter than the sampling. */
    fun indexRange(times: List<Double>, start: Double, end: Double): IntRange {
        if (times.isEmpty()) return IntRange.EMPTY
        var from = 0
        while (from < times.size && times[from] < start) from++
        var to = from
        while (to < times.size && times[to] < end) to++
        if (to == from) {
            val nearest = if (from < times.size) from else times.size - 1
            return nearest..nearest
        }
        return from until to
    }

    fun motionScore(motion: Double): Double = when {
        motion < 1.2 -> 0.25
        motion < 5 -> clamp(motion / 5)
        motion <= 34 -> 1.0
        else -> clamp(1 - (motion - 34) / 55, 0.25, 1.0)
    }

    /** analyzer.js scoreVisualMetrics: sharpness, exposure, contrast, motion and stability blended into one technical score. */
    fun scoreVisual(brightness: List<Double>, contrast: List<Double>, sharpness: List<Double>, motions: List<Double>): Pair<VisualMetrics, Double> {
        val sharp = mean(sharpness)
        val bright = mean(brightness)
        val contr = mean(contrast)
        val motion = if (motions.isEmpty()) 0.0 else mean(motions)
        val sharpnessScore = clamp((sharp - 4) / 18)
        val exposureScore = clamp(1 - abs(bright - 118) / 105)
        val contrastScore = clamp((contr - 16) / 42)
        val motionSc = motionScore(motion)
        val motionSpread = standardDeviation(motions)
        val stabilityScore = clamp(1 - maxOf(0.0, motionSpread - 16) / 40, 0.35, 1.0)
        val score = sharpnessScore * 0.32 + exposureScore * 0.22 + contrastScore * 0.16 + motionSc * 0.18 + stabilityScore * 0.12
        return VisualMetrics(bright, contr, sharp, motion, sharpnessScore, exposureScore, contrastScore, motionSc, stabilityScore) to clamp(score)
    }

    /** analyzer.js frameInterestScores: per-frame interest used to trim a pick to its peak. */
    fun frameInterestScores(sharpness: List<Double>, contrast: List<Double>, motion: List<Double?>): List<Double> {
        val n = minOf(90, sharpness.size)
        return (0 until n).map { i ->
            val sharp = clamp((sharpness[i] - 4) / 18)
            val contr = clamp((contrast[i] - 16) / 42)
            val m = if (i == 0) null else motion.getOrNull(i)
            val motionInterest = if (m == null) 0.5 else motionScore(m)
            Math.round(clamp(sharp * 0.45 + motionInterest * 0.35 + contr * 0.2) * 1000) / 1000.0
        }
    }

    fun windowVisual(features: SourceFeatures, start: Double, end: Double): VisualWindow? {
        if (features.times.isEmpty()) return null
        val range = indexRange(features.times, start, end)
        val b = ArrayList<Double>()
        val c = ArrayList<Double>()
        val s = ArrayList<Double>()
        val m = ArrayList<Double>()
        val mNullable = ArrayList<Double?>()
        for (i in range) {
            b += features.brightness[i]
            c += features.contrast[i]
            s += features.sharpness[i]
            if (i != 0) {
                m += features.motion[i]
                mNullable += features.motion[i]
            } else {
                mNullable += null
            }
        }
        val (metrics, score) = scoreVisual(b, c, s, m)
        val middle = range.first + (range.last - range.first) / 2
        val hash = features.hashes.getOrNull(middle)
        return VisualWindow(metrics, score, frameInterestScores(s, c, mNullable), hash)
    }

    /** features.js windowAudio: power-mean level, peak, and how far the loudest half second rises above the median. */
    fun windowAudio(features: SourceFeatures, start: Double, end: Double): AudioMetrics? {
        if (features.audioTimes.isEmpty()) return null
        val range = indexRange(features.audioTimes, start, end)
        var power = 0.0
        var count = 0
        var maxPeak = -120.0
        val levels = ArrayList<Double>()
        for (i in range) {
            val rms = features.rmsDb.getOrElse(i) { -120.0 }
            power += 10.0.pow(rms / 10)
            count++
            maxPeak = maxOf(maxPeak, features.peakDb.getOrElse(i) { rms })
            levels += rms
        }
        if (count == 0) return null
        val meanVolume = 10 * log10(power / count)
        val sorted = levels.filter { it > -70 }.sorted()
        var excitement: Double? = null
        if (sorted.size >= 4) {
            fun at(q: Double) = sorted[minOf(sorted.size - 1, maxOf(0, Math.round(q * (sorted.size - 1)).toInt()))]
            excitement = clamp((at(0.95) - at(0.5)) / 12)
        }
        return AudioMetrics(Math.round(meanVolume * 100) / 100.0, Math.round(maxPeak * 100) / 100.0, excitement)
    }

    /** analyzer.js scoreAudio. */
    fun scoreAudio(audio: AudioMetrics?): Double {
        if (audio == null) return DEFAULT_AUDIO_SCORE
        val meanVolume = audio.meanVolume
        var score = when {
            meanVolume < -46 -> 0.25
            meanVolume < -34 -> 0.55
            meanVolume < -9 -> 1.0
            meanVolume < -4 -> 0.75
            else -> 0.45
        }
        if (audio.maxVolume > -0.5) score -= 0.2
        return clamp(score)
    }

    /** analyzer.js combineScores. */
    fun combine(visualScore: Double, audioScore: Double): Double = clamp(visualScore * 0.84 + audioScore * 0.16)
}
