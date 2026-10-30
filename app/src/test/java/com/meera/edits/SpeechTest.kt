package com.meera.edits

import com.meera.edits.domain.model.TimeRange
import com.meera.edits.domain.speech.SpeechDetector
import com.meera.edits.domain.speech.SpeechSnap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class SpeechTest {

    private fun probabilities(vararg spans: Pair<Int, Int>, total: Int = 200): DoubleArray {
        val p = DoubleArray(total) { 0.05 }
        for ((a, b) in spans) for (i in a until b) p[i] = 0.9
        return p
    }

    @Test
    fun rangesFollowSileroRulesThresholdsMinLengthsAndPadding() {
        // 32 ms chunks: 40 chunks = 1.28 s of speech, then a 20-chunk (0.64 s) pause, then 30 chunks.
        val ranges = SpeechDetector.rangesFromProbabilities(probabilities(10 to 50, 70 to 100))
        assertEquals(2, ranges.size)
        assertEquals(10 * SpeechDetector.CHUNK_SECONDS - 0.1, ranges[0].start, 0.002)
        assertEquals(50 * SpeechDetector.CHUNK_SECONDS + 0.1, ranges[0].end, 0.002)
        // A 5-chunk pause (160 ms) is a breath, not the end of a sentence: one range.
        assertEquals(1, SpeechDetector.rangesFromProbabilities(probabilities(10 to 50, 55 to 100)).size)
        // A 3-chunk blip (96 ms) is a click, not speech.
        assertEquals(0, SpeechDetector.rangesFromProbabilities(probabilities(10 to 13)).size)
    }

    @Test
    fun hysteresisKeepsAWobblingProbabilityInOneRange() {
        val p = DoubleArray(100) { 0.05 }
        for (i in 10 until 60) p[i] = if (i % 2 == 0) 0.9 else 0.42 // between the two thresholds
        assertEquals(1, SpeechDetector.rangesFromProbabilities(p).size)
    }

    @Test
    fun rangeOpenAtTheEndClosesWhereSpeechStopped() {
        val p = DoubleArray(100) { 0.9 }
        for (i in 95 until 100) p[i] = 0.05
        val r = SpeechDetector.rangesFromProbabilities(p, duration = 3.2)
        assertEquals(1, r.size)
        assertEquals(95 * SpeechDetector.CHUNK_SECONDS + 0.1, r[0].end, 0.002)
    }

    private fun voiceLike(seconds: Double, rnd: Random): FloatArray {
        // Harmonic series at 140 Hz with a 4 Hz syllable envelope and formant-ish energy in 300-3400 Hz.
        val n = (seconds * SpeechDetector.SAMPLE_RATE).toInt()
        return FloatArray(n) { i ->
            val t = i.toDouble() / SpeechDetector.SAMPLE_RATE
            val env = 0.55 + 0.45 * sin(2 * PI * 4 * t)
            var s = 0.0
            for (h in 1..12) s += sin(2 * PI * 140 * h * t + h) / (if (h in 3..9) 1.0 else 3.0)
            ((s / 6) * env * 0.3 + rnd.nextDouble(-0.005, 0.005)).toFloat()
        }
    }

    @Test
    fun heuristicFindsVoiceAndIgnoresSilenceToneAndNoise() {
        val rnd = Random(3)
        val silence = FloatArray((2 * SpeechDetector.SAMPLE_RATE)) { (rnd.nextDouble(-0.002, 0.002)).toFloat() }
        val voice = voiceLike(2.0, rnd)
        val tone = FloatArray(2 * SpeechDetector.SAMPLE_RATE) { (0.3 * sin(2 * PI * 196 * it / SpeechDetector.SAMPLE_RATE)).toFloat() }
        val noise = FloatArray(2 * SpeechDetector.SAMPLE_RATE) { rnd.nextDouble(-0.3, 0.3).toFloat() }
        val signal = silence + voice + silence + tone + noise
        val ranges = SpeechDetector.detect(signal)
        // Speech found roughly in 2..4 s.
        assertTrue(ranges.toString(), ranges.any { it.start < 2.6 && it.end > 3.4 })
        val covered = ranges.sumOf { maxOf(0.0, minOf(it.end, 4.0) - maxOf(it.start, 2.0)) }
        assertTrue("covered $covered", covered > 1.5)
        // Silence, the tone and the noise are not speech.
        assertFalse(ranges.any { it.start < 1.8 })
        val toneAndNoise = ranges.sumOf { maxOf(0.0, minOf(it.end, 10.0) - maxOf(it.start, 6.2)) }
        assertTrue("tone/noise covered $toneAndNoise", toneAndNoise < 0.6)
    }

    @Test
    fun speechRatio() {
        assertEquals(0.25, SpeechDetector.speechRatio(listOf(TimeRange(0.0, 1.0), TimeRange(2.0, 3.5)), 10.0), 1e-9)
        assertEquals(0.0, SpeechDetector.speechRatio(emptyList(), 0.0), 1e-9)
    }

    @Test
    fun snapMovesBothEdgesOntoPauses() {
        // Speech 2.0-5.0 (sentence), 5.3-7.0 (clause after a 0.3 s gap), 8.0-10.0 (sentence after 1 s).
        val speech = listOf(TimeRange(2.0, 5.0), TimeRange(5.3, 7.0), TimeRange(8.0, 10.0))
        val clip = TestFixtures.clip("a", 0, 2.6, 6.6, 0.7, sourceDuration = 20.0) // 2.6..9.2, both edges mid-word
        val plan = SpeechSnap.plan(clip, speech)
        assertTrue(plan.changed)
        assertEquals(2.0, plan.start, 1e-6) // pulled back to the sentence start
        assertEquals(10.0, plan.start + plan.duration, 1e-6) // extended to the sentence end
        assertEquals(SpeechSnap.Kind.SENTENCE, plan.headKind)
        assertEquals(SpeechSnap.Kind.SENTENCE, plan.tailKind)
    }

    @Test
    fun snapLeavesAClipAlreadyInAPauseAlone() {
        val speech = listOf(TimeRange(2.0, 5.0))
        val clip = TestFixtures.clip("a", 0, 6.0, 4.0, 0.7, sourceDuration = 20.0)
        val plan = SpeechSnap.plan(clip, speech)
        assertFalse(plan.changed)
        assertEquals(6.0, plan.start, 1e-9)
    }

    @Test
    fun snapRespectsTheLengthBudget() {
        val speech = listOf(TimeRange(0.0, 12.0))
        val clips = listOf(TestFixtures.clip("a", 0, 5.0, 4.0, 0.7, sourceDuration = 20.0))
        // Alone it would extend to 12 s (within the 2.5 s cap? 9 -> 12 is 3 s, over the cap, so trim to... no boundary): keeps.
        val snapped = SpeechSnap.snapTimeline(clips, { speech }, targetDuration = 4.0, hardCap = 4.0)
        assertTrue(snapped.sumOf { it.duration } <= 4.0 + 1e-9)
    }
}
