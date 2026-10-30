package com.meera.edits

import com.meera.edits.domain.model.ClipStyle
import com.meera.edits.domain.model.EditConfig
import com.meera.edits.domain.model.OrderStyle
import com.meera.edits.domain.model.SelectionStyle
import com.meera.edits.domain.model.TimeRange
import com.meera.edits.domain.project.CutPlanner
import com.meera.edits.domain.selection.Appeal
import com.meera.edits.domain.selection.Candidates
import com.meera.edits.domain.selection.Explain
import com.meera.edits.domain.selection.Selection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionTest {

    private val longForm = EditConfig(selectionStyle = SelectionStyle.BEST, fullDuration = false, targetDuration = 60.0)

    @Test
    fun adaptiveWindowsFollowTheWindowsRules() {
        val c = EditConfig()
        assertEquals(6.0, Candidates.adaptiveWindowSeconds(6.0, c), 1e-9)
        assertEquals(10.0, Candidates.adaptiveWindowSeconds(30.0, c), 1e-9)
        assertEquals(12.0, Candidates.adaptiveWindowSeconds(180.0, c), 1e-9)
        assertEquals(12.0, Candidates.adaptiveWindowSeconds(3600.0, c), 1e-9)
        val short = c.copy(clipStyle = ClipStyle.SHORT, shortClipSeconds = 3.2)
        assertEquals(4.0, Candidates.adaptiveWindowSeconds(4.0, short), 1e-9)
        assertEquals(3.2 * 1.35, Candidates.adaptiveWindowSeconds(60.0, short), 1e-9)
    }

    @Test
    fun shortClipIsTakenWholeLongClipIsScannedWithOverlap() {
        val short = Candidates.create(TestFixtures.video(0, 6.0), longForm)
        assertEquals(1, short.size)
        assertEquals(6.0, short[0].duration, 1e-9)
        val long = Candidates.create(TestFixtures.video(1, 120.0), longForm)
        assertTrue(long.size >= 10)
        assertTrue(long.all { it.duration <= 12.0 + 1e-9 })
        // Overlapping windows: consecutive starts half a window apart.
        assertEquals(long[0].windowSeconds / 2, long[1].start - long[0].start, 1e-6)
        assertEquals(0.75, long[0].start, 1e-9)
    }

    @Test
    fun scoringAttachesMetricsAndClustersAndAppeal() {
        val video = TestFixtures.video(0, 60.0)
        val feats = TestFixtures.features(60.0, quality = { t -> if (t in 20.0..32.0) 0.95 else 0.5 }, speech = listOf(TimeRange(24.0, 28.0)))
        val scored = Candidates.score(video, feats, longForm)
        assertTrue(scored.isNotEmpty())
        val best = scored.maxByOrNull { it.visualScore }!!
        assertTrue(best.start in 18.0..26.0)
        assertTrue(best.speechDetected)
        val pool = CutPlanner.preparePool(scored, longForm)
        assertTrue(pool.all { it.score in 0.0..1.0 })
        assertTrue(pool.any { it.clusterSize > 1 })
    }

    @Test
    fun bestOfPicksWithinBudgetSpreadAcrossSources() {
        val pool = ArrayList<com.meera.edits.domain.model.Clip>()
        for (source in 0 until 4) {
            val video = TestFixtures.video(source, 90.0)
            val feats = TestFixtures.features(90.0, quality = { t -> 0.55 + 0.4 * kotlin.math.sin(t / 7.0 + source) })
            pool += Candidates.score(video, feats, longForm)
        }
        val prepared = CutPlanner.preparePool(pool, longForm)
        val picked = Selection.pickBest(prepared, longForm)
        val total = picked.sumOf { it.duration }
        assertTrue("total $total", total <= 60.0 + 1e-6)
        assertTrue("total $total", total >= 40.0)
        assertTrue(picked.map { it.sourceIndex }.toSet().size >= 3)
        // Chronological by default.
        assertEquals(picked.sortedWith(Selection.chronological).map { it.id }, picked.map { it.id })
        assertTrue(picked.all { it.isBestPick })
    }

    @Test
    fun hookOrderPutsStrongestFirstAndRunnerUpLast() {
        val clips = listOf(
            TestFixtures.clip("a", 0, 0.0, 3.0, 0.5), TestFixtures.clip("b", 1, 0.0, 3.0, 0.9), TestFixtures.clip("c", 2, 0.0, 3.0, 0.7), TestFixtures.clip("d", 3, 0.0, 3.0, 0.6),
        )
        val ordered = Selection.order(clips, EditConfig(orderStyle = OrderStyle.HOOK))
        assertEquals("b", ordered.first().id)
        assertTrue(ordered.first().isHook)
        assertEquals("c", ordered.last().id)
        assertTrue(ordered.last().isCloser)
        assertEquals(listOf("a", "d"), ordered.subList(1, 3).map { it.id })
    }

    @Test
    fun reelConfigNeverRunsOverSixtySeconds() {
        val pool = ArrayList<com.meera.edits.domain.model.Clip>()
        for (source in 0 until 6) {
            pool += Candidates.score(TestFixtures.video(source, 45.0), TestFixtures.features(45.0, quality = { 0.6 + 0.3 * kotlin.math.sin(it + source) }), EditConfig.forReel())
        }
        val reel = Selection.pickBest(CutPlanner.preparePool(pool, EditConfig.forReel()), EditConfig.forReel())
        val total = reel.sumOf { it.duration }
        assertTrue("total $total", total <= 45.0 + 1e-6)
        assertTrue(reel.all { it.duration <= 3.2 * 1.8 + 1e-6 })
        assertTrue(reel.first().isHook)
    }

    @Test
    fun journeyKeepsEverySourceRepresented() {
        val config = EditConfig(selectionStyle = SelectionStyle.JOURNEY, fullDuration = false, targetDuration = 30.0)
        val pool = ArrayList<com.meera.edits.domain.model.Clip>()
        for (source in 0 until 5) pool += Candidates.score(TestFixtures.video(source, 40.0), TestFixtures.features(40.0, quality = { 0.4 + 0.1 * source }), config)
        val prepared = CutPlanner.preparePool(pool, config)
        val picked = Selection.pickJourney(prepared, config)
        assertEquals(5, picked.map { it.sourceIndex }.toSet().size)
        assertEquals(picked.sortedWith(Selection.chronological).map { it.id }, picked.map { it.id })
    }

    @Test
    fun fullJourneyKeepsEverythingUsableInOrder() {
        val config = EditConfig()
        val pool = ArrayList<com.meera.edits.domain.model.Clip>()
        for (source in 0 until 3) pool += Candidates.score(TestFixtures.video(source, 60.0), TestFixtures.features(60.0, quality = { 0.8 }), config)
        val picked = Selection.pickFullJourney(CutPlanner.preparePool(pool, config), config)
        assertTrue(picked.size >= 3)
        assertTrue(picked.all { it.isFullJourney })
        assertEquals(picked.sortedWith(Selection.chronological).map { it.id }, picked.map { it.id })
    }

    @Test
    fun garbageIsRejectedWithAReason() {
        val config = EditConfig()
        val dark = Candidates.score(TestFixtures.video(0, 10.0), TestFixtures.features(10.0, quality = { 0.0 }, audioLevel = { -70.0 }), config)
        assertTrue(dark.all { Appeal.isGarbage(it, config) })
        val rejected = Explain.rejections(dark, emptyList(), config)
        assertEquals("too blurry", rejected.first().skipReason)
    }

    @Test
    fun selectFallsBackWhenNothingClearsTheBar() {
        // Above any reachable score, even after the last pass relaxes the bar to 80%.
        val config = EditConfig(selectionStyle = SelectionStyle.BEST, fullDuration = false, targetDuration = 20.0, minScore = 1.5)
        val pool = CutPlanner.preparePool(Candidates.score(TestFixtures.video(0, 30.0), TestFixtures.features(30.0), config), config)
        assertTrue(Selection.pick(pool, config).isEmpty())
        assertFalse(Selection.select(pool, config).isEmpty())
    }

    @Test
    fun trimToPeakFindsTheBestStretch() {
        val clip = TestFixtures.clip("a", 0, 10.0, 8.0, 0.7).copy(frameScores = listOf(0.1, 0.1, 0.1, 0.1, 0.9, 0.9, 0.9, 0.9, 0.2, 0.2, 0.2, 0.2, 0.1, 0.1, 0.1, 0.1), sampleFps = 2.0)
        val trimmed = Selection.trimToPeak(clip, 2.0)
        assertEquals(12.0, trimmed.start, 1e-9)
        assertEquals(2.0, trimmed.duration, 1e-9)
        assertTrue(trimmed.peakTrimmed)
        val whole = Selection.trimToPeak(clip, 8.0)
        assertFalse(whole.peakTrimmed)
    }

    @Test
    fun rankWithinPoolMapsPercentilesAndLeavesTinyPools() {
        val ranked = Appeal.rankWithinPool(listOf(0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9, 1.0))
        assertEquals(0.0, ranked.first()!!, 1e-9)
        assertEquals(1.0, ranked.last()!!, 1e-9)
        assertEquals(listOf(0.2, 0.3), Appeal.rankWithinPool(listOf(0.2, 0.3)))
        assertTrue(Appeal.rankWithinPool(List(10) { 0.5 }).all { it == 0.5 })
    }

    @Test
    fun appealRenormalisesWhenNoModelIsPresent() {
        val clip = TestFixtures.clip("a", 0, 0.0, 5.0, 0.0).copy(visualScore = 0.8, audioScore = 0.6, visual = com.meera.edits.domain.model.VisualMetrics(118.0, 40.0, 20.0, 10.0, 0.9, 0.9, 0.6, 1.0, 0.9))
        val withoutModel = Appeal.compute(clip, EditConfig())
        val withModel = Appeal.compute(clip.copy(aiScore = 1.0, aiModel = "clip"), EditConfig())
        assertTrue(withoutModel in 0.7..0.9)
        assertTrue(withModel > withoutModel)
    }

    @Test
    fun describeAndRivalExplainDecisions() {
        val kept = TestFixtures.clip("k", 0, 0.0, 5.0, 0.8).copy(visual = com.meera.edits.domain.model.VisualMetrics(118.0, 40.0, 20.0, 20.0, 0.9, 0.9, 0.6, 1.0, 0.95), speechDetected = true)
        val d = Explain.describe(kept)
        assertEquals("strong", d.bucket)
        assertTrue(d.reasons.contains("has speech"))
        assertTrue(d.reasons.contains("sharp"))
        val skipped = TestFixtures.clip("s", 0, 2.0, 5.0, 0.5)
        assertEquals("k", Explain.rival(skipped, listOf(kept), EditConfig())!!.id)
        assertNotNull(Explain.lostOn(skipped, kept))
    }
}
