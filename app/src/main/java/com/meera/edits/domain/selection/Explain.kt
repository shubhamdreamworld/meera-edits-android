package com.meera.edits.domain.selection

import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.EditConfig

/** Plain-language reasons, confidence buckets and skip reasons (analyzer.js describeSelection / explainRejections). */
object Explain {

    data class Description(val bucket: String, val reasons: List<String>)

    fun describe(clip: Clip): Description {
        val visual = clip.visual
        val reasons = ArrayList<String>()
        val sharpness = visual?.sharpnessScore ?: 0.5
        val stability = visual?.stabilityScore ?: 0.7
        val exposure = visual?.exposureScore ?: 0.6
        val motion = visual?.motionScore ?: 0.5

        if ((clip.peopleScore ?: 0.0) >= 0.75) reasons += "people"
        if (Appeal.hasSpeechHint(clip)) reasons += "has speech"
        val excitement = clip.audio?.excitement
        if (excitement != null && excitement >= 0.5) reasons += "exciting sound"
        if (clip.aiModel == "clip") {
            val rank = clip.aiRank
            if (rank != null) {
                if (rank >= 0.75) reasons += "among the best-looking shots" else if (rank <= 0.15) reasons += "weaker-looking shot"
            } else if (clip.aiScore != null) {
                if (clip.aiScore >= 0.65) reasons += "good-looking shot" else if (clip.aiScore < 0.3) reasons += "weaker-looking shot"
            }
        }
        if (motion >= 0.6) reasons += "lively" else if (motion < 0.2) reasons += "static"
        if (sharpness >= 0.6) reasons += "sharp"
        if (stability >= 0.8) reasons += "steady" else if (stability < 0.45) reasons += "shaky"
        if (exposure >= 0.7) reasons += "well lit" else if (exposure < 0.35) reasons += if ((visual?.brightness ?: 118.0) < 118) "dark" else "blown out"
        if (clip.isHook) reasons += "opening hook"
        if (clip.isCloser) reasons += "closing moment"
        if (clip.isJourneyCoverage) reasons += "keeps this video in the story"
        if (clip.clusterSize > 1) reasons += "best of ${clip.clusterSize} similar takes"

        val bucket = if (clip.score >= 0.66) "strong" else if (clip.score >= 0.48) "good" else "uncertain"
        return Description(bucket, reasons.take(4))
    }

    fun annotate(clips: List<Clip>): List<Clip> = clips.map { c ->
        val d = describe(c)
        c.copy(bucket = d.bucket, reasons = d.reasons)
    }

    /** Why each unselected candidate was left out, best first. */
    fun rejections(pool: List<Clip>, selected: List<Clip>, config: EditConfig, limit: Int = 60): List<Clip> {
        val selectedIds = selected.map { it.id }.toSet()
        val selectedClusters = selected.mapNotNull { it.similarityCluster }.toSet()
        val selectedBySource = selected.groupingBy { it.sourceIndex }.eachCount()
        val minScore = config.minScore
        val gap = config.minGapBetweenSegments
        val out = ArrayList<Clip>()
        for (c in pool.sortedByDescending { it.score }) {
            if (c.id in selectedIds) continue
            val visual = c.visual
            val skipReason = when {
                Appeal.isGarbage(c, config) -> when {
                    (visual?.sharpnessScore ?: 1.0) < config.minSharpnessScore -> "too blurry"
                    (visual?.exposureScore ?: 1.0) < config.minExposureScore -> if ((visual?.brightness ?: 118.0) < 118) "too dark" else "blown out"
                    (visual?.stabilityScore ?: 1.0) < config.minStabilityScore -> "too shaky"
                    else -> "unusable footage"
                }
                selected.any { s -> s.sourceIndex == c.sourceIndex && c.start - gap < s.end && c.end + gap > s.start } -> "part of a kept moment"
                c.score < minScore -> "below the quality bar"
                c.similarityCluster != null && c.similarityCluster in selectedClusters -> "looks like a kept clip"
                (selectedBySource[c.sourceIndex] ?: 0) >= 1 -> "this video already has its best moments"
                else -> "no room in the target length"
            }
            val d = describe(c)
            out += c.copy(bucket = d.bucket, reasons = d.reasons, skipReason = skipReason)
            if (out.size >= limit) break
        }
        return out
    }

    /**
     * "Why not this one?": the kept clip that beat a skipped one. The same source and an
     * overlapping window wins; otherwise the kept clip in the same cluster; otherwise the
     * weakest kept clip (the one the skipped clip would have had to displace).
     */
    fun rival(skipped: Clip, kept: List<Clip>, config: EditConfig): Clip? {
        if (kept.isEmpty()) return null
        val gap = config.minGapBetweenSegments
        kept.firstOrNull { it.sourceIndex == skipped.sourceIndex && skipped.start - gap < it.end && skipped.end + gap > it.start }?.let { return it }
        if (skipped.similarityCluster != null) kept.firstOrNull { it.similarityCluster == skipped.similarityCluster }?.let { return it }
        return kept.minByOrNull { it.score }
    }

    data class Comparison(val label: String, val kept: Double, val skipped: Double)

    /** Paired bars for the comparison sheet: the pool-relative signals appeal actually weighs. */
    fun compare(skipped: Clip, kept: Clip): List<Comparison> = listOf(
        Comparison("picture", kept.visualScore, skipped.visualScore),
        Comparison("sound", kept.audioScore, skipped.audioScore),
        Comparison("movement", kept.visual?.motionScore ?: 0.5, skipped.visual?.motionScore ?: 0.5),
        Comparison("appeal", kept.score, skipped.score),
    )

    /** The signal with the biggest gap, or null when the two are too close to call. */
    fun lostOn(skipped: Clip, kept: Clip): String? {
        if (kotlin.math.abs(kept.score - skipped.score) < 0.03) return null
        return compare(skipped, kept).filter { it.label != "appeal" }.maxByOrNull { it.kept - it.skipped }?.takeIf { it.kept - it.skipped > 0.02 }?.label
    }
}
