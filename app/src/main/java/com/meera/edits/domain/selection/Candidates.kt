package com.meera.edits.domain.selection

import com.meera.edits.domain.analysis.FrameStats
import com.meera.edits.domain.analysis.GrayFrame
import com.meera.edits.domain.analysis.Scorer
import com.meera.edits.domain.analysis.Scoring
import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.ClipStyle
import com.meera.edits.domain.model.EditConfig
import com.meera.edits.domain.model.SourceFeatures
import com.meera.edits.domain.model.SourceVideo
import com.meera.edits.domain.model.TimeRange
import kotlin.math.ceil
import kotlin.math.floor

/** Candidate windows adapt to the footage (analyzer.js adaptiveWindowSeconds / createCandidates). */
object Candidates {

    fun adaptiveWindowSeconds(videoDuration: Double, config: EditConfig): Double {
        val duration = maxOf(0.0, videoDuration)
        val base = maxOf(0.5, config.segmentSeconds)
        if (!config.adaptiveWindows) return minOf(base, if (duration > 0) duration else base)
        if (config.clipStyle == ClipStyle.SHORT) {
            val shortBase = maxOf(1.5, config.shortClipSeconds)
            if (duration <= shortBase * 1.6) return duration
            return minOf(shortBase * 1.35, duration)
        }
        if (duration <= 8) return duration
        if (duration <= 30) return minOf(base, maxOf(3.0, duration / 3))
        if (duration <= 180) return minOf(base, maxOf(5.0, duration / 8))
        return base
    }

    /** Unscored windows over one source. Ids are `sourceIndex:start` like the Windows app. */
    fun create(video: SourceVideo, config: EditConfig): List<Clip> {
        val minSegment = config.minSegmentSeconds
        val shortForm = config.clipStyle == ClipStyle.SHORT
        val minUsable = if (shortForm) minOf(minSegment, 1.2) else minSegment
        val baseMax = maxOf(1, config.maxCandidatesPerVideo)
        val fullJourney = config.fullDuration
        val durationFactor = if (fullJourney) 1.0 else if (video.duration > 1800) 1.5 else if (video.duration > 900) 1.25 else 1.0

        val windowSeconds = adaptiveWindowSeconds(video.duration, config)
        val segmentLength = maxOf(0.3, minOf(windowSeconds, video.duration))
        val canTrim = video.duration > segmentLength + config.trimHeadSeconds + config.trimTailSeconds + minUsable
        val firstStart = if (canTrim) config.trimHeadSeconds else 0.0
        val lastEnd = if (canTrim) video.duration - config.trimTailSeconds else video.duration
        val usable = maxOf(0.0, lastEnd - firstStart)
        if (usable < minOf(minUsable, segmentLength)) return emptyList()

        val overlap = if (!fullJourney && config.candidateOverlap && usable >= segmentLength * 2) 0.5 else 1.0
        val stepBase = maxOf(0.3, segmentLength * overlap)
        val estimated = maxOf(1, ceil(maxOf(0.0, usable - segmentLength) / stepBase).toInt() + 1)
        val fullCap = maxOf(baseMax, config.fullTripMaxCandidatesPerVideo)
        val maxCandidates = if (fullJourney) minOf(estimated, fullCap) else maxOf(10, floor(baseMax * durationFactor).toInt())
        val stride = if (estimated > maxCandidates) maxOf(stepBase, (usable - segmentLength) / maxOf(1, maxCandidates - 1)) else stepBase

        val out = ArrayList<Clip>()
        var start = firstStart
        while (start < lastEnd - 0.1 && out.size < maxCandidates) {
            val duration = minOf(segmentLength, lastEnd - start)
            if (duration >= minUsable) {
                out += Clip(
                    id = "${video.index}:${"%.2f".format(java.util.Locale.ROOT, start)}",
                    sourceIndex = video.index,
                    sourceName = video.name,
                    sourceUri = video.uri,
                    start = start,
                    duration = duration,
                    windowSeconds = segmentLength,
                    sourceDuration = video.duration,
                    createdAt = video.createdAt,
                    hasAudio = video.hasAudio,
                    orientation = video.orientation,
                    width = video.width,
                    height = video.height,
                )
            }
            start += stride
        }
        return out
    }

    /**
     * Score every window of one source from its feature series (features.js scoring + the
     * optional [Scorer]s), returning candidates with technical score, audio score, frame scores,
     * perceptual hash cluster key and speech ranges attached. Appeal is computed later, once
     * the whole pool is known (rankWithinPool).
     */
    fun score(
        video: SourceVideo,
        features: SourceFeatures,
        config: EditConfig,
        scorers: List<Scorer> = emptyList(),
        frameProvider: (Double) -> GrayFrame? = { null },
    ): List<Clip> {
        return create(video, config).mapNotNull { raw ->
            val visual = Scoring.windowVisual(features, raw.start, raw.end) ?: return@mapNotNull null
            val audio = if (features.hasAudio) Scoring.windowAudio(features, raw.start, raw.end) else null
            val audioScore = Scoring.scoreAudio(audio)
            val speech = features.speechRanges.filter { it.end > raw.start && it.start < raw.end }
            var clip = raw.copy(
                visual = visual.metrics,
                audio = audio,
                frameScores = visual.frameScores,
                sampleFps = features.sampleFps,
                visualScore = visual.score,
                audioScore = audioScore,
                score = Scoring.combine(visual.score, audioScore),
                similarityCluster = visual.hash?.let { "h:$it" },
                speech = speech,
                speechDetected = speech.sumOf { minOf(it.end, raw.end) - maxOf(it.start, raw.start) } >= 0.4,
            )
            for (scorer in scorers) {
                val output = scorer.score(clip, features, frameProvider) ?: continue
                clip = clip.copy(
                    aiScore = output.aiScore ?: clip.aiScore,
                    peopleScore = output.peopleScore ?: clip.peopleScore,
                    aiModel = output.model,
                )
            }
            clip
        }
    }

    /**
     * Group near-identical windows across the pool by perceptual hash (analyzer.js similarity
     * clustering, hash variant): two windows closer than [EditConfig.similarityThreshold] bits
     * share a cluster. Greedy, in score order, so the cluster takes the best window's id.
     */
    fun assignClusters(pool: List<Clip>, config: EditConfig): List<Clip> {
        val hashes = pool.map { it.similarityCluster?.removePrefix("h:")?.toLongOrNull() }
        val assigned = arrayOfNulls<String>(pool.size)
        val order = pool.indices.sortedByDescending { pool[it].score }
        val representatives = ArrayList<Pair<Long, String>>()
        for (i in order) {
            val h = hashes[i]
            if (h == null) continue
            val match = representatives.firstOrNull { FrameStats.hamming(it.first, h) <= config.similarityThreshold }
            if (match != null) {
                assigned[i] = match.second
            } else {
                val id = "c:${pool[i].id}"
                representatives += h to id
                assigned[i] = id
            }
        }
        val counts = assigned.filterNotNull().groupingBy { it }.eachCount()
        return pool.mapIndexed { i, clip ->
            val id = assigned[i]
            clip.copy(similarityCluster = id, clusterSize = id?.let { counts[it] } ?: 1)
        }
    }

    /** Speech ranges inside a source, exposed for the ducking pass. */
    fun speechWithin(features: SourceFeatures, start: Double, end: Double): List<TimeRange> =
        features.speechRanges.mapNotNull { r ->
            val s = maxOf(r.start, start)
            val e = minOf(r.end, end)
            if (e - s > 0.05) TimeRange(s, e) else null
        }
}
