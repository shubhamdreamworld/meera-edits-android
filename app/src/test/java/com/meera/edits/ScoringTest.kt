package com.meera.edits

import com.meera.edits.domain.analysis.FrameStats
import com.meera.edits.domain.analysis.Scoring
import com.meera.edits.domain.model.AudioMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoringTest {

    @Test
    fun frameStatsFlatFrameHasNoContrastOrSharpness() {
        val s = FrameStats.stats(TestFixtures.flatFrame(118))
        assertEquals(118.0, s.brightness, 1e-9)
        assertEquals(0.0, s.contrast, 1e-9)
        assertEquals(0.0, s.sharpness, 1e-9)
    }

    @Test
    fun frameStatsNoisyFrameIsSharperThanSmooth() {
        val sharp = FrameStats.stats(TestFixtures.noisyFrame(1, 120, 40))
        val smooth = FrameStats.stats(TestFixtures.noisyFrame(1, 120, 3))
        assertTrue(sharp.sharpness > smooth.sharpness * 3)
        assertTrue(sharp.contrast > smooth.contrast)
    }

    @Test
    fun frameDeltaIsZeroForIdenticalFramesAndPositiveOtherwise() {
        val a = TestFixtures.noisyFrame(7, 100, 30)
        val b = TestFixtures.noisyFrame(8, 100, 30)
        assertEquals(0.0, FrameStats.delta(a, a), 1e-9)
        assertTrue(FrameStats.delta(a, b) > 10)
        assertEquals(0.0, FrameStats.delta(null, a), 1e-9)
    }

    @Test
    fun aHashSimilarFramesAreCloseDifferentFramesAreFar() {
        val base = TestFixtures.noisyFrame(3, 120, 10)
        val similar = TestFixtures.noisyFrame(3, 125, 10)
        val gradient = com.meera.edits.domain.analysis.GrayFrame(160, 90, IntArray(160 * 90) { (it % 160) * 255 / 159 })
        assertTrue(FrameStats.hamming(FrameStats.aHash(base), FrameStats.aHash(similar)) <= 12)
        assertTrue(FrameStats.hamming(FrameStats.aHash(base), FrameStats.aHash(gradient)) > 12)
    }

    @Test
    fun scoreVisualRewardsSharpWellExposedSteadyFootage() {
        val good = Scoring.scoreVisual(brightness = listOf(118.0, 120.0), contrast = listOf(50.0, 52.0), sharpness = listOf(22.0, 23.0), motions = listOf(10.0))
        val dark = Scoring.scoreVisual(brightness = listOf(15.0, 14.0), contrast = listOf(6.0, 5.0), sharpness = listOf(2.0, 2.0), motions = listOf(0.5))
        assertTrue(good.second > 0.8)
        assertTrue(dark.second < 0.35)
        assertEquals(1.0, good.first.sharpnessScore, 1e-9)
        assertEquals(0.25, dark.first.motionScore, 1e-9)
    }

    @Test
    fun motionScoreFollowsTheWindowsCurve() {
        assertEquals(0.25, Scoring.motionScore(0.5), 1e-9)
        assertEquals(0.5, Scoring.motionScore(2.5), 1e-9)
        assertEquals(1.0, Scoring.motionScore(20.0), 1e-9)
        assertTrue(Scoring.motionScore(60.0) < 1.0 && Scoring.motionScore(60.0) >= 0.25)
    }

    @Test
    fun scoreAudioBands() {
        assertEquals(0.55, Scoring.scoreAudio(null), 1e-9)
        assertEquals(0.25, Scoring.scoreAudio(AudioMetrics(-50.0, -30.0)), 1e-9)
        assertEquals(1.0, Scoring.scoreAudio(AudioMetrics(-20.0, -6.0)), 1e-9)
        assertEquals(0.8, Scoring.scoreAudio(AudioMetrics(-20.0, 0.0)), 1e-9)
        assertEquals(0.45, Scoring.scoreAudio(AudioMetrics(-2.0, -3.0)), 1e-9)
    }

    @Test
    fun windowScoringUsesOnlyFramesInsideTheWindow() {
        val f = TestFixtures.features(20.0, quality = { t -> if (t < 10) 0.2 else 0.9 })
        val early = Scoring.windowVisual(f, 0.0, 8.0)
        val late = Scoring.windowVisual(f, 12.0, 20.0)
        assertNotNull(early); assertNotNull(late)
        assertTrue(late!!.score > early!!.score + 0.3)
        assertEquals(16, late.frameScores.size)
        val audio = Scoring.windowAudio(f, 0.0, 8.0)
        assertNotNull(audio)
        assertEquals(-20.0, audio!!.meanVolume, 0.01)
    }

    @Test
    fun excitementMeasuresAStandOutPeak() {
        val f = TestFixtures.features(20.0, audioLevel = { t -> if (t in 9.0..11.0) -8.0 else -30.0 })
        val a = Scoring.windowAudio(f, 0.0, 20.0)!!
        assertTrue(a.excitement!! > 0.9)
        val flat = Scoring.windowAudio(TestFixtures.features(20.0), 0.0, 20.0)!!
        assertEquals(0.0, flat.excitement!!, 1e-9)
    }
}
