package com.meera.edits

import com.meera.edits.domain.model.TimeRange
import com.meera.edits.domain.music.Beats
import com.meera.edits.domain.music.Ducking
import com.meera.edits.domain.music.MusicGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

class MusicTest {

    private fun rmsDb(pcm: FloatArray, from: Int, to: Int): Double {
        var s = 0.0
        for (i in from until to) s += pcm[i] * pcm[i]
        return 20 * log10(sqrt(s / (to - from)) + 1e-12)
    }

    @Test
    fun generatorIsDeterministicAndSized() {
        val a = MusicGenerator(7L, 48_000).render(5.0)
        val b = MusicGenerator(7L, 48_000).render(5.0)
        assertArrayEquals(a.pcm, b.pcm, 0f)
        assertEquals(5 * 48_000 * 2, a.pcm.size)
        assertEquals(2, a.channels)
        val c = MusicGenerator(8L, 48_000).render(5.0)
        assertTrue(a.key != c.key || !a.pcm.contentEquals(c.pcm))
    }

    @Test
    fun generatorLevelIsAboutMinus18DbfsAndNeverClips() {
        val r = MusicGenerator(11L, 48_000).render(12.0, bpm = 100.0)
        val level = rmsDb(r.pcm, 0, r.pcm.size)
        assertTrue("level $level", abs(level - (-18.0)) < 1.0)
        assertTrue(r.pcm.all { abs(it) <= 0.95f })
        assertEquals(100.0, r.bpm, 1e-9)
    }

    @Test
    fun beatPulsesLandOnTheGrid() {
        val sr = 48_000
        val r = MusicGenerator(5L, sr).render(6.0, bpm = 120.0)
        // Energy in the 20 ms right after a beat should exceed the 20 ms right before the next beat.
        var onBeat = 0.0
        var offBeat = 0.0
        for (beat in 2 until 10) {
            val t = beat * 0.5
            val a = (t * sr).toInt() * 2
            onBeat += rmsDb(r.pcm, a, a + (0.02 * sr).toInt() * 2)
            val b = ((t + 0.47) * sr).toInt() * 2
            offBeat += rmsDb(r.pcm, b, b + (0.02 * sr).toInt() * 2)
        }
        assertTrue("on $onBeat off $offBeat", onBeat > offBeat + 8 * 2)
    }

    @Test
    fun duckEnvelopeShape() {
        val blocks = listOf(TimeRange(10.0, 12.0))
        val s = Ducking.Settings()
        assertEquals(0.0, Ducking.envelope(blocks, 5.0, s), 1e-9)
        // Fully down before the first word (lead), 0.5 half-way through the attack.
        assertEquals(1.0, Ducking.envelope(blocks, 10.0 - s.lead, s), 1e-9)
        assertEquals(0.5, Ducking.envelope(blocks, 10.0 - s.lead - s.attack / 2, s), 1e-9)
        assertEquals(1.0, Ducking.envelope(blocks, 11.0, s), 1e-9)
        assertEquals(0.5, Ducking.envelope(blocks, 12.0 + s.release / 2, s), 1e-9)
        assertEquals(0.0, Ducking.envelope(blocks, 14.0, s), 1e-9)
        // Gain during speech is the floor (about -11 dB).
        val g = Ducking.gainAt(blocks, 11.0, 0.16, s)
        assertEquals(0.16 * 0.28, g, 1e-9)
        assertTrue(20 * log10(g / 0.16) in -12.0..-10.0)
    }

    @Test
    fun blocksMergeWidenAndCap() {
        val merged = Ducking.mergeBlocks(listOf(TimeRange(1.0, 1.1), TimeRange(1.5, 3.0), TimeRange(10.0, 11.0)), gapSeconds = 1.7, minLengthSeconds = 0.5)
        assertEquals(2, merged.size)
        assertEquals(0.8, merged[0].start, 1e-9) // widened symmetrically to 0.5 s then merged with the next
        assertEquals(3.0, merged[0].end, 1e-9)
        val capped = Ducking.capBlocks((0 until 10).map { TimeRange(it * 3.0, it * 3.0 + 1) }, 3)
        assertEquals(3, capped.size)
        assertEquals(0.0, capped.first().start, 1e-9)
        assertEquals(28.0, capped.last().end, 1e-9)
    }

    @Test
    fun blocksComeFromClipSpeechOnTheTimelineClock() {
        val a = TestFixtures.clip("a", 0, 10.0, 5.0, 0.7).copy(speech = listOf(TimeRange(11.0, 13.0)))
        val b = TestFixtures.clip("b", 1, 0.0, 4.0, 0.7).copy(speech = listOf(TimeRange(1.0, 3.5)))
        val blocks = Ducking.buildBlocks(listOf(a, b))
        assertEquals(2, blocks.size)
        assertEquals(1.0, blocks[0].start, 1e-9)
        assertEquals(3.0, blocks[0].end, 1e-9)
        assertEquals(6.0, blocks[1].start, 1e-9)
        assertEquals(8.5, blocks[1].end, 1e-9)
    }

    @Test
    fun applyToPcmDucksFadesInAndOut() {
        val sr = 48_000
        val total = 10.0
        val pcm = FloatArray((total * sr).toInt() * 2) { 0.5f }
        Ducking.applyToPcm(pcm, 2, sr, listOf(TimeRange(4.0, 6.0)), baseVolume = 0.16, fadeInSeconds = 1.0, totalSeconds = total)
        fun at(t: Double) = pcm[(t * sr).toInt() * 2]
        assertEquals(0.0f, at(0.0), 1e-3f)
        assertEquals(0.5f * 0.16f * 0.5f, at(0.5), 0.01f) // half-way through the fade-in
        assertEquals(0.5f * 0.16f, at(2.5), 1e-3f)
        assertEquals(0.5f * 0.16f * 0.28f, at(5.0), 1e-3f) // ducked
        assertTrue(at(9.5) < 0.5f * 0.16f * 0.3f) // fading out
    }

    @Test
    fun tempoFitAndGrid() {
        val fit = Beats.fitTempoToClips(listOf(3.0, 3.2, 2.8, 6.0))
        assertEquals(4, fit.beatsPerBar)
        assertEquals(3.1, fit.clipSeconds, 1e-9)
        assertEquals(77.4, fit.bpm, 0.05)
        // One-second clips: four beats to the bar would need 240 BPM, so half a bar at 120 is used instead.
        val halved = Beats.fitTempoToClips(listOf(1.0))
        assertEquals(2, halved.beatsPerBar)
        assertEquals(120.0, halved.bpm, 1e-9)
        val clamped = Beats.fitTempoToClips(listOf(0.3))
        assertTrue(clamped.clamped)
        assertTrue(clamped.bpm <= 132.0)
        val grid = Beats.synthBeatGrid(120.0, 2.0)
        assertEquals(listOf(0.0, 0.5, 1.0, 1.5, 2.0), grid)
        assertTrue(Beats.synthBeatGrid(10.0, 2.0).isEmpty())
    }

    @Test
    fun alignmentNudgesCutsOntoBeatsAndLeavesTheLastClip() {
        val clips = listOf(TestFixtures.clip("a", 0, 0.0, 2.3, 0.9), TestFixtures.clip("b", 1, 0.0, 3.1, 0.8), TestFixtures.clip("c", 2, 0.0, 2.9, 0.7))
        val beats = Beats.synthBeatGrid(120.0, 20.0)
        val result = Beats.alignTimelineToBeats(clips, beats, maxShift = 0.35)
        assertEquals(2, result.aligned)
        assertEquals(2.5, result.timeline[0].duration, 1e-6)
        assertTrue(result.timeline[0].beatAligned)
        // The second clip ends where the third starts, on a beat: 2.5 + x on the 0.5 grid.
        val secondEnd = result.timeline[0].duration + result.timeline[1].duration
        assertEquals(0.0, secondEnd % 0.5, 1e-6)
        assertEquals(2.9, result.timeline[2].duration, 1e-9)
    }

    @Test
    fun reelAlignmentNeverRunsOverTheHardCap() {
        val clips = (0 until 15).map { TestFixtures.clip("c$it", it, 0.0, 3.9, 0.7) } // 58.5 s
        val (aligned, bpm) = Beats.alignReel(clips, hardCap = 60.0)
        assertTrue(bpm > 0)
        assertTrue(aligned.sumOf { it.duration } <= 60.0 + 1e-6)
    }
}
