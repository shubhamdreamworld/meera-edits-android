package com.meera.edits.domain.project

import com.meera.edits.domain.model.Brief
import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.EditConfig
import com.meera.edits.domain.model.SourceFeatures
import com.meera.edits.domain.model.TargetLength
import com.meera.edits.domain.model.TimeRange
import com.meera.edits.domain.model.VariantKind
import com.meera.edits.domain.music.Beats
import com.meera.edits.domain.render.Variants
import com.meera.edits.domain.selection.Appeal
import com.meera.edits.domain.selection.Candidates
import com.meera.edits.domain.selection.Explain
import com.meera.edits.domain.selection.Selection
import com.meera.edits.domain.speech.SpeechSnap

/**
 * From a scored pool to timelines: the film the user reviews, and the Reel-shaped cut the
 * three social variants share (editor.js runAutoEditMulti: one analysis, several cuts).
 */
object CutPlanner {

    data class FilmCut(val kept: List<Clip>, val rejected: List<Clip>, val config: EditConfig)

    data class ReelCut(val clips: List<Clip>, val bpm: Double)

    /** Appeal + clusters over the whole pool, once. */
    fun preparePool(scored: List<Clip>, config: EditConfig): List<Clip> =
        Appeal.applyToPool(Candidates.assignClusters(scored, config), config)

    fun filmConfig(brief: Brief, totalFootageSeconds: Double): EditConfig =
        EditConfig.forFilm(brief.style, brief.targetLength, totalFootageSeconds)

    /** The main cut: select, land cuts on sentences, explain, and list what was left out and why. */
    fun planFilm(pool: List<Clip>, config: EditConfig, speechBySource: (Int) -> List<TimeRange>): FilmCut {
        val selected = Selection.select(pool, config)
        val snapped = if (config.snapToSpeech) {
            SpeechSnap.snapTimeline(
                selected, speechBySource,
                targetDuration = if (config.fullDuration) 0.0 else config.targetDuration,
                hardCap = config.maxTotalSeconds,
                options = SpeechSnap.Options(maxTailExtendSeconds = config.maxSpeechTailExtendSeconds, minSegmentSeconds = minOf(1.2, config.minSegmentSeconds)),
            )
        } else selected
        val kept = Explain.annotate(refreshSpeech(snapped, speechBySource))
        val rejected = Explain.rejections(pool, kept, config)
        return FilmCut(kept, rejected, config)
    }

    /**
     * The Reel-shaped cut for REEL/SQUARE/TALL. The user's review edits are respected: clips the
     * user removed are excluded from the Reel's pool, trims are honoured as bounds, and the
     * selection then picks the strongest 2-4 s beats within 45 s, hook first, cut to the beat
     * of the generated bed.
     */
    fun planReel(pool: List<Clip>, reviewedKept: List<Clip>, reviewedRemovedIds: Set<String>, speechBySource: (Int) -> List<TimeRange>, beatSync: Boolean): ReelCut {
        val config = EditConfig.forReel()
        val reelPool = pool.filter { it.id !in reviewedRemovedIds }
        var selected = Selection.select(reelPool, config)
        if (selected.isEmpty()) {
            // Thin footage: cut the reviewed film itself to Reel beats.
            selected = Selection.order(reviewedKept.map { Selection.trimToPeak(it, minOf(it.duration, config.shortClipSeconds)) }, config)
        }
        val snapped = SpeechSnap.snapTimeline(
            selected, speechBySource,
            targetDuration = config.targetDuration, hardCap = config.maxTotalSeconds,
            options = SpeechSnap.Options(maxTailExtendSeconds = config.maxSpeechTailExtendSeconds, minSegmentSeconds = 1.2),
        )
        val (aligned, bpm) = if (beatSync) Beats.alignReel(snapped, config.maxTotalSeconds, config.shortClipSeconds) else snapped to 0.0
        return ReelCut(Explain.annotate(refreshSpeech(aligned, speechBySource)), bpm)
    }

    /** After edges move, the clip's speech ranges must describe the new window. */
    fun refreshSpeech(clips: List<Clip>, speechBySource: (Int) -> List<TimeRange>): List<Clip> = clips.map { c ->
        val ranges = speechBySource(c.sourceIndex).filter { it.end > c.start && it.start < c.end }
        c.copy(speech = ranges, speechDetected = ranges.sumOf { minOf(it.end, c.end) - maxOf(it.start, c.start) } >= 0.4)
    }

    /** The saliency placement for a clip going into a frame of another shape (reframe.js), from the source's column/row energy. */
    fun withReframe(clip: Clip, features: SourceFeatures?, kind: VariantKind, filmOrientation: com.meera.edits.domain.model.Orientation): Clip {
        if (features == null) return clip
        val out = Variants.outputSize(kind, filmOrientation)
        val sa = Variants.sourceAspect(clip)
        val x = Variants.reframeOffset(features.columnEnergy, Variants.widthFraction(sa, out.aspect))
        val y = Variants.reframeOffset(features.rowEnergy, Variants.heightFraction(sa, out.aspect))
        return clip.copy(reframeOffsetX = x ?: clip.reframeOffsetX, reframeOffsetY = y ?: clip.reframeOffsetY)
    }

    fun describeTarget(brief: Brief, total: Double): String = when (brief.targetLength) {
        TargetLength.FULL -> "full journey"
        else -> "${EditConfig.forFilm(brief.style, brief.targetLength, total).targetDuration.toInt()} s"
    }
}
