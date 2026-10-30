package com.meera.edits

import com.meera.edits.data.media.MetadataReader
import com.meera.edits.domain.model.FitMode
import com.meera.edits.domain.model.Orientation
import com.meera.edits.domain.model.VariantKind
import com.meera.edits.domain.project.ProjectStage
import com.meera.edits.domain.project.ProjectStateMachine
import com.meera.edits.domain.project.ProjectStateMachine.Event
import com.meera.edits.domain.project.TimelineEditor
import com.meera.edits.domain.render.Variants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VariantsAndStateTest {

    @Test
    fun outputSizesPerVariant() {
        assertEquals(Variants.OutputSize(1920, 1080), Variants.outputSize(VariantKind.FILM, Orientation.LANDSCAPE))
        assertEquals(Variants.OutputSize(1080, 1920), Variants.outputSize(VariantKind.FILM, Orientation.PORTRAIT))
        assertEquals(Variants.OutputSize(1080, 1920), Variants.outputSize(VariantKind.REEL, Orientation.LANDSCAPE))
        assertEquals(Variants.OutputSize(1080, 1080), Variants.outputSize(VariantKind.SQUARE, Orientation.LANDSCAPE))
        assertEquals(Variants.OutputSize(1080, 1350), Variants.outputSize(VariantKind.TALL, Orientation.LANDSCAPE))
    }

    @Test
    fun dominantOrientationByDuration() {
        val clips = listOf(TestFixtures.clip("a", 0, 0.0, 10.0, 0.5), TestFixtures.clip("b", 1, 0.0, 4.0, 0.5, orientation = Orientation.PORTRAIT), TestFixtures.clip("c", 2, 0.0, 8.0, 0.5, orientation = Orientation.PORTRAIT))
        assertEquals(Orientation.PORTRAIT, Variants.dominantOrientation(clips))
        assertEquals(Orientation.LANDSCAPE, Variants.dominantOrientation(emptyList()))
    }

    @Test
    fun cropMathsLandscapeIntoReel() {
        val ndc = Variants.cropNdc(16.0 / 9, 9.0 / 16, offsetX = 0.5, offsetY = 0.5)
        val wf = (9.0 / 16) / (16.0 / 9)
        assertEquals(-wf, ndc.left.toDouble(), 1e-5)
        assertEquals(wf, ndc.right.toDouble(), 1e-5)
        assertEquals(-1f, ndc.bottom); assertEquals(1f, ndc.top)
        val left = Variants.cropNdc(16.0 / 9, 9.0 / 16, offsetX = 0.0, offsetY = 0.5)
        assertEquals(-1f, left.left)
        val right = Variants.cropNdc(16.0 / 9, 9.0 / 16, offsetX = 1.0, offsetY = 0.5)
        assertEquals(1f, right.right)
    }

    @Test
    fun cropMathsPortraitIntoLandscapeUsesVerticalOffset() {
        val ndc = Variants.cropNdc(9.0 / 16, 16.0 / 9, offsetX = 0.5, offsetY = 0.0)
        assertEquals(1f, ndc.top)
        val hf = (9.0 / 16) / (16.0 / 9)
        assertEquals(1 - 2 * hf, ndc.bottom.toDouble(), 1e-5)
        assertEquals(-1f, ndc.left); assertEquals(1f, ndc.right)
    }

    @Test
    fun fitChoosesScaleCropOrBlur() {
        val landscape = TestFixtures.clip("a", 0, 0.0, 3.0, 0.5)
        assertTrue(Variants.fitFor(landscape, Variants.OutputSize(1920, 1080), FitMode.FILL) is Variants.Fit.Scale)
        assertTrue(Variants.fitFor(landscape, Variants.OutputSize(1080, 1920), FitMode.FILL) is Variants.Fit.Crop)
        val blur = Variants.fitFor(landscape, Variants.OutputSize(1080, 1920), FitMode.BLUR)
        assertTrue(blur is Variants.Fit.Blur)
        assertEquals(((9.0 / 16) / (16.0 / 9)).toFloat(), (blur as Variants.Fit.Blur).scaleSharp, 1e-5f)
        val square = Variants.fitFor(landscape, Variants.OutputSize(1080, 1080), FitMode.FILL) as Variants.Fit.Crop
        assertEquals(-9f / 16, square.crop.left, 1e-5f)
    }

    @Test
    fun reframeOffsetFollowsSaliencyWithCentreBias() {
        val energy = (0 until 160).map { x -> if (x in 110..150) 500.0 else 50.0 }
        val offset = Variants.reframeOffset(energy, 9.0 / 16 / (16.0 / 9))
        assertNotNull(offset)
        assertTrue("offset $offset", offset!! > 0.7)
        val flat = Variants.reframeOffset(List(160) { 50.0 }, 0.5)!!
        assertEquals(0.5, flat, 0.02)
        assertNull(Variants.reframeOffset(energy, 1.0))
    }

    @Test
    fun stateMachineJournalsTheWholeLife() {
        var s = ProjectStateMachine.State(ProjectStage.NEW, sourceCount = 3, variantCount = 4)
        s = ProjectStateMachine.next(s, Event.BriefConfirmed)
        assertEquals(ProjectStage.ANALYSING, s.stage)
        s = ProjectStateMachine.next(s, Event.SourceAnalysed)
        s = ProjectStateMachine.next(s, Event.SourceAnalysed)
        assertEquals(2, s.analysedCount)
        assertEquals("analyse sources 2 to 3", ProjectStateMachine.remainingWork(s))
        s = ProjectStateMachine.next(s, Event.Cancel)
        assertEquals(ProjectStage.CANCELLED, s.stage)
        assertEquals(ProjectStage.ANALYSING, s.previousStage)
        s = ProjectStateMachine.next(s, Event.Resume)
        assertEquals(ProjectStage.ANALYSING, s.stage)
        assertEquals(2, s.analysedCount) // resume keeps the per-item progress
        s = ProjectStateMachine.next(s, Event.AnalysisComplete)
        assertEquals(ProjectStage.REVIEW, s.stage)
        assertEquals(3, s.analysedCount)
        s = ProjectStateMachine.next(s, Event.RenderRequested)
        assertEquals(ProjectStage.RENDERING, s.stage)
        s = ProjectStateMachine.next(s, Event.VariantRendered)
        s = ProjectStateMachine.next(s, Event.Fail("encoder"))
        assertEquals(ProjectStage.FAILED, s.stage)
        assertEquals("encoder", s.error)
        s = ProjectStateMachine.next(s, Event.Resume)
        assertEquals(ProjectStage.RENDERING, s.stage)
        assertEquals(1, s.renderedCount)
        s = ProjectStateMachine.next(s, Event.AllVariantsRendered)
        assertEquals(ProjectStage.DONE, s.stage)
        // Events that do not apply are ignored.
        assertEquals(s, ProjectStateMachine.next(s, Event.SourceAnalysed))
        assertEquals(ProjectStage.REVIEW, ProjectStateMachine.next(s, Event.BackToReview).stage)
    }

    @Test
    fun timelineEditorUndoRedoAndOperations() {
        val a = TestFixtures.clip("a", 0, 0.0, 5.0, 0.8)
        val b = TestFixtures.clip("b", 1, 0.0, 5.0, 0.7)
        val c = TestFixtures.clip("c", 2, 0.0, 5.0, 0.6)
        var e = TimelineEditor(listOf(a, b), listOf(c.copy(skipReason = "no room in the target length")))
        assertFalse(e.canUndo)
        e = e.remove("a")
        assertEquals(listOf("b"), e.kept.map { it.id })
        assertEquals("removed by you", e.skipped.first().skipReason)
        e = e.addBack("c")
        assertEquals(listOf("b", "c"), e.kept.map { it.id })
        e = e.move(1, 0)
        assertEquals(listOf("c", "b"), e.kept.map { it.id })
        e = e.trim("b", 1.0, 3.5)
        assertEquals(1.0, e.kept[1].start, 1e-9)
        assertEquals(2.5, e.kept[1].duration, 1e-9)
        assertTrue(e.kept[1].userTrimmed)
        assertTrue(e.canUndo)
        e = e.undo()
        assertEquals(5.0, e.kept[1].duration, 1e-9)
        assertTrue(e.canRedo)
        e = e.redo()
        assertEquals(2.5, e.kept[1].duration, 1e-9)
        e = e.undo().undo().undo().undo()
        assertEquals(listOf("a", "b"), e.kept.map { it.id })
        assertFalse(e.canUndo)
        // A new edit clears the redo stack.
        e = e.remove("b")
        assertFalse(e.canRedo)
    }

    @Test
    fun filenameTimestampsAndMetadataDates() {
        val now = 1_900_000_000_000L
        assertNotNull(MetadataReader.parseFilenameTimestamp("DJI_20260308174745_0714_D.MP4", now))
        assertNotNull(MetadataReader.parseFilenameTimestamp("IMG_20240101_123456.mp4", now))
        assertNotNull(MetadataReader.parseFilenameTimestamp("VID_2024-01-01_12-34-56.mp4", now))
        assertNull(MetadataReader.parseFilenameTimestamp("holiday.mp4", now))
        assertNull(MetadataReader.parseFilenameTimestamp("VID_20241399_123456.mp4", now))
        assertNotNull(MetadataReader.parseMetadataDate("20240101T123456.000Z"))
        assertNull(MetadataReader.parseMetadataDate("19040101T000000.000Z"))
        assertNull(MetadataReader.parseMetadataDate(null))
    }
}
