package com.meera.edits.domain.speech

import com.meera.edits.domain.model.TimeRange
import com.meera.edits.domain.model.clamp
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Speech presence without a model. The Windows app runs Silero VAD; here a heuristic scores
 * 32 ms chunks of 16 kHz mono by energy, zero-crossing rate, voice-band energy ratio
 * (300-3400 Hz) and spectral flatness, smooths the result and then applies exactly the
 * thresholding, hysteresis, minimum-length and padding rules of vad.js
 * `speechRangesFromProbabilities`, so a real VAD can replace [probabilities] later without
 * touching the range logic.
 */
object SpeechDetector {
    const val SAMPLE_RATE = 16_000
    const val CHUNK_SAMPLES = 512
    const val CHUNK_SECONDS = CHUNK_SAMPLES.toDouble() / SAMPLE_RATE

    data class Options(
        val threshold: Double = 0.5,
        val negativeThreshold: Double = 0.35,
        val minSpeechMs: Double = 250.0,
        val minSilenceMs: Double = 300.0,
        val speechPadMs: Double = 100.0,
    )

    /** Chunk feature set, exposed for tests. */
    data class ChunkFeatures(val rms: Double, val zcr: Double, val bandRatio: Double, val flatness: Double)

    /** Simple second-order band-pass (biquad) energy for 300-3400 Hz built from a high-pass at 300 and a low-pass at 3400. */
    private class Biquad(private val b0: Double, private val b1: Double, private val b2: Double, private val a1: Double, private val a2: Double) {
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0
        fun process(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            return y
        }

        companion object {
            fun lowPass(fc: Double, fs: Double, q: Double = 0.7071): Biquad {
                val w0 = 2 * Math.PI * fc / fs
                val alpha = kotlin.math.sin(w0) / (2 * q)
                val cosW0 = kotlin.math.cos(w0)
                val a0 = 1 + alpha
                return Biquad((1 - cosW0) / 2 / a0, (1 - cosW0) / a0, (1 - cosW0) / 2 / a0, -2 * cosW0 / a0, (1 - alpha) / a0)
            }

            fun highPass(fc: Double, fs: Double, q: Double = 0.7071): Biquad {
                val w0 = 2 * Math.PI * fc / fs
                val alpha = kotlin.math.sin(w0) / (2 * q)
                val cosW0 = kotlin.math.cos(w0)
                val a0 = 1 + alpha
                return Biquad((1 + cosW0) / 2 / a0, -(1 + cosW0) / a0, (1 + cosW0) / 2 / a0, -2 * cosW0 / a0, (1 - alpha) / a0)
            }
        }
    }

    /**
     * Streaming chunk analysis: feed 16 kHz mono blocks of any size; 512-sample chunks are
     * completed across block boundaries. [finish] flushes a partial last chunk.
     */
    class FeatureAccumulator {
        private val hp = Biquad.highPass(300.0, SAMPLE_RATE.toDouble())
        private val lp = Biquad.lowPass(3400.0, SAMPLE_RATE.toDouble())
        val features = ArrayList<ChunkFeatures>()
        private var count = 0
        private var sum = 0.0
        private var bandSum = 0.0
        private var crossings = 0
        private var lag1 = 0.0
        private var prev = 0f
        var totalSamples = 0L
            private set

        fun push(samples: FloatArray, length: Int = samples.size) {
            for (i in 0 until length) {
                val xf = samples[i]
                val x = xf.toDouble()
                sum += x * x
                val band = lp.process(hp.process(x))
                bandSum += band * band
                if (count > 0) {
                    if ((xf >= 0) != (prev >= 0)) crossings++
                    lag1 += x * prev
                }
                prev = xf
                count++
                totalSamples++
                if (count == CHUNK_SAMPLES) emit()
            }
        }

        fun finish(): List<ChunkFeatures> {
            if (count > 0) emit()
            return features
        }

        private fun emit() {
            val n = count.coerceAtLeast(1)
            val rms = sqrt(sum / n)
            val zcr = crossings.toDouble() / n
            val bandRatio = if (sum > 1e-12) clamp(bandSum / sum) else 0.0
            val corr = if (sum > 1e-12) clamp(lag1 / sum, -1.0, 1.0) else 0.0
            // Flatness proxy in 0..1 where 1 = noise-like: low lag-1 correlation means a flat spectrum.
            features += ChunkFeatures(rms, zcr, bandRatio, clamp(1 - abs(corr)))
            count = 0; sum = 0.0; bandSum = 0.0; crossings = 0; lag1 = 0.0
        }
    }

    /** Per-chunk features over a whole signal (16 kHz mono, -1..1). */
    fun chunkFeatures(samples: FloatArray): List<ChunkFeatures> = FeatureAccumulator().also { it.push(samples) }.finish()

    fun probabilities(samples: FloatArray): DoubleArray = probabilitiesFromFeatures(chunkFeatures(samples))

    /**
     * Speech probability per chunk. Energy is judged relative to the clip's own noise floor
     * (20th percentile), speech sits in the voice band with a moderate zero-crossing rate, a
     * harmonic but not pure spectrum, and a syllabic level modulation. A pure tone, wind roar
     * or silence score low.
     */
    fun probabilitiesFromFeatures(features: List<ChunkFeatures>): DoubleArray {
        if (features.isEmpty()) return DoubleArray(0)
        val levelOf = DoubleArray(features.size) { 20 * kotlin.math.log10(features[it].rms + 1e-6) }
        val sortedLevels = levelOf.sorted()
        val floor = sortedLevels[(sortedLevels.size * 0.2).toInt().coerceIn(0, sortedLevels.size - 1)]
        // Syllabic modulation: speech swings several dB within half a second; a steady tone, a
        // wind roar or broadband noise barely moves. Standard deviation of the level over ±8 chunks.
        val modulation = DoubleArray(features.size) { i ->
            val from = maxOf(0, i - 8)
            val to = minOf(features.size - 1, i + 8)
            var s = 0.0
            var s2 = 0.0
            var n = 0
            for (j in from..to) {
                val v = maxOf(levelOf[j], floor - 10)
                s += v; s2 += v * v; n++
            }
            val mean = s / n
            sqrt(maxOf(0.0, s2 / n - mean * mean))
        }
        val raw = DoubleArray(features.size)
        for ((i, f) in features.withIndex()) {
            val level = levelOf[i]
            val above = level - floor
            // Logistic blend tuned on synthetic voice-like, tone, noise and silence signals.
            val energyTerm = clamp((above - 6) / 14)
            val absoluteTerm = clamp((level + 45) / 20)
            val bandTerm = clamp((f.bandRatio - 0.25) / 0.45)
            val zcrTerm = if (f.zcr in 0.02..0.30) 1.0 else if (f.zcr < 0.02) clamp(f.zcr / 0.02) else clamp(1 - (f.zcr - 0.30) / 0.2)
            // Harmonic but not a pure tone: a lone sine has a lag-1 correlation of ~1 (flatness ~0).
            val harmonicTerm = clamp(f.flatness / 0.03) * clamp(1 - f.flatness / 0.6)
            val modTerm = clamp((modulation[i] - 1.5) / 4)
            val z = -7.5 + 2.2 * energyTerm + 1.0 * absoluteTerm + 2.2 * bandTerm + 1.2 * zcrTerm + 1.2 * harmonicTerm + 5.0 * modTerm
            raw[i] = 1 / (1 + exp(-z))
        }
        // Light smoothing (3-chunk moving average, ~100 ms) so one noisy chunk does not flicker.
        val out = DoubleArray(raw.size)
        for (i in raw.indices) {
            var s = 0.0
            var c = 0
            for (j in maxOf(0, i - 1)..minOf(raw.size - 1, i + 1)) { s += raw[j]; c++ }
            out[i] = s / c
        }
        return out
    }

    /** vad.js speechRangesFromProbabilities, verbatim in behaviour. */
    fun rangesFromProbabilities(
        probabilities: DoubleArray,
        options: Options = Options(),
        chunkSeconds: Double = CHUNK_SECONDS,
        offset: Double = 0.0,
        duration: Double = 0.0,
    ): List<TimeRange> {
        val threshold = clamp(options.threshold)
        val negative = minOf(threshold, clamp(options.negativeThreshold))
        val minSpeech = maxOf(0.0, options.minSpeechMs) / 1000
        val minSilence = maxOf(0.0, options.minSilenceMs) / 1000
        val pad = maxOf(0.0, options.speechPadMs) / 1000
        val total = if (duration > 0) duration else probabilities.size * chunkSeconds

        class Range(var start: Double, var end: Double)
        val speeches = ArrayList<Range>()
        var currentStart: Double? = null
        var tentativeEnd: Double? = null
        for ((index, p) in probabilities.withIndex()) {
            val time = index * chunkSeconds
            if (p >= threshold) {
                tentativeEnd = null
                if (currentStart == null) currentStart = time
                continue
            }
            if (currentStart != null && p < negative) {
                if (tentativeEnd == null) tentativeEnd = time
                if (time - tentativeEnd < minSilence) continue
                if (tentativeEnd - currentStart >= minSpeech) speeches += Range(currentStart, tentativeEnd)
                currentStart = null
                tentativeEnd = null
            }
        }
        if (currentStart != null) {
            val end = tentativeEnd ?: total
            if (end - currentStart >= minSpeech) speeches += Range(currentStart, end)
        }
        for (index in speeches.indices) {
            val speech = speeches[index]
            if (index == 0) speech.start = maxOf(0.0, speech.start - pad)
            val next = speeches.getOrNull(index + 1)
            if (next != null) {
                val gap = next.start - speech.end
                if (gap < 2 * pad) {
                    speech.end += gap / 2
                    next.start -= gap / 2
                } else {
                    speech.end = minOf(total, speech.end + pad)
                    next.start = maxOf(0.0, next.start - pad)
                }
            } else {
                speech.end = minOf(total, speech.end + pad)
            }
        }
        return speeches.map { TimeRange(round3(offset + it.start), round3(offset + it.end)) }
    }

    fun detect(samples: FloatArray, offset: Double = 0.0): List<TimeRange> =
        rangesFromProbabilities(probabilities(samples), offset = offset, duration = samples.size.toDouble() / SAMPLE_RATE)

    /** vad.js speechRatioFromRanges. */
    fun speechRatio(ranges: List<TimeRange>, duration: Double): Double {
        if (duration <= 0) return 0.0
        return clamp(ranges.sumOf { it.length } / duration)
    }

    private fun round3(v: Double) = Math.round(v * 1000) / 1000.0

    @Suppress("unused")
    private fun safeLn(v: Double) = ln(maxOf(v, 1e-12))
}
