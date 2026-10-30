package com.meera.edits.domain.selection

import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.ClipStyle
import com.meera.edits.domain.model.EditConfig
import com.meera.edits.domain.model.OrderStyle
import com.meera.edits.domain.model.SelectionStyle

/** Picking the cut (analyzer.js pickSegments / pickBestSegments / pickFullJourneySegments and helpers). */
object Selection {

    /** The wall-clock time of a MOMENT, not of the file it came from. */
    fun absoluteMoment(clip: Clip): Double = clip.createdAt.toDouble() + clip.start * 1000

    val chronological: Comparator<Clip> = Comparator { a, b ->
        val left = absoluteMoment(a)
        val right = absoluteMoment(b)
        if (left != right) left.compareTo(right)
        else if (a.sourceIndex != b.sourceIndex) a.sourceIndex.compareTo(b.sourceIndex)
        else a.start.compareTo(b.start)
    }

    fun overlapsExisting(candidate: Clip, selected: List<Clip>, gap: Double): Boolean = selected.any { item ->
        item.sourceIndex == candidate.sourceIndex &&
            candidate.start - gap < item.end &&
            candidate.end + gap > item.start
    }

    private fun rankForCoverage(c: Clip): Double {
        val motion = c.visual?.motionScore ?: 0.5
        val stability = c.visual?.stabilityScore ?: 0.5
        return c.score * 0.78 + motion * 0.16 + stability * 0.06
    }

    /** analyzer.js trimToPeak: cut a candidate down to its most interesting stretch using per-frame scores. */
    fun trimToPeak(candidate: Clip, targetSeconds: Double): Clip {
        val duration = candidate.duration
        val target = maxOf(0.3, minOf(targetSeconds, duration))
        if (target >= duration - 0.05) return candidate
        val frames = candidate.frameScores
        val fps = candidate.sampleFps
        var offset: Double
        if (frames.size >= 2 && fps > 0) {
            val frameSeconds = 1 / fps
            val span = maxOf(1, minOf(frames.size, Math.round(target / frameSeconds).toInt()))
            var best = Double.NEGATIVE_INFINITY
            var bestIndex = 0
            var index = 0
            while (index + span <= frames.size) {
                var sum = 0.0
                for (j in index until index + span) sum += frames[j]
                if (sum > best) { best = sum; bestIndex = index }
                index++
            }
            offset = bestIndex * frameSeconds
        } else {
            offset = (duration - target) * 0.45
        }
        offset = maxOf(0.0, minOf(duration - target, offset))
        return candidate.copy(start = candidate.start + offset, duration = target, peakTrimmed = true)
    }

    /** analyzer.js adaptiveSourceCap: one pick per ~30 s of footage (40 s short-form). */
    private fun adaptiveSourceCap(candidate: Clip, config: EditConfig): Int {
        val shortForm = config.clipStyle == ClipStyle.SHORT
        val maxPerVideo = maxOf(1, config.maxSegmentsPerVideo)
        val per = if (shortForm) 40 else 30
        val cap = 1 + (candidate.sourceDuration / per).toInt()
        return maxOf(1, minOf(cap, if (shortForm) minOf(3, maxPerVideo) else maxPerVideo))
    }

    /** analyzer.js growClip: let a strong moment grow across neighbouring strong windows of the same source. */
    fun growClip(candidate: Clip, pool: List<Clip>, selected: List<Clip>, config: EditConfig, gap: Double, remaining: Double, budget: Double): Clip {
        if (!config.clipGrowth) return candidate
        val windowSeconds = if (candidate.windowSeconds > 0) candidate.windowSeconds else candidate.duration
        val budgetCap = if (budget.isFinite()) maxOf(windowSeconds, budget * 0.34) else Double.POSITIVE_INFINITY
        val maxClip = minOf(if (config.maxClipSeconds > 0) config.maxClipSeconds else windowSeconds * 2.5, budgetCap)
        val threshold = candidate.score * 0.9
        var start = candidate.start
        var end = candidate.end
        val neighbours = pool.filter { it.sourceIndex == candidate.sourceIndex && it.id != candidate.id && it.score >= threshold && !Appeal.isGarbage(it, config) }
        var changed = true
        while (changed) {
            changed = false
            for (other in neighbours) {
                val os = other.start
                val oe = other.end
                if (os <= end + 0.05 && oe > end && oe - start <= maxClip && oe - start <= remaining) {
                    end = oe; changed = true
                } else if (oe >= start - 0.05 && os < start && end - os <= maxClip && end - os <= remaining) {
                    start = os; changed = true
                }
            }
        }
        for (item in selected) {
            if (item.sourceIndex != candidate.sourceIndex) continue
            if (start < item.end + gap && end > item.start - gap) return candidate
        }
        return if (end - start > candidate.duration + 0.05) candidate.copy(start = start, duration = end - start, grown = true) else candidate
    }

    /** analyzer.js orderSegments: chronological, or hook first and runner-up last. */
    fun order(selected: List<Clip>, config: EditConfig): List<Clip> {
        val sorted = selected.sortedWith(chronological)
        if (config.orderStyle != OrderStyle.HOOK || sorted.size < 3) return sorted
        val byScore = selected.sortedByDescending { it.score }
        val hook = byScore[0]
        val closer = byScore[1]
        val middle = sorted.filter { it.id != hook.id && it.id != closer.id }
        return listOf(hook.copy(isHook = true)) + middle + listOf(closer.copy(isCloser = true))
    }

    private fun journeyCoverage(pool: List<Clip>, config: EditConfig, allowBelow: Boolean): List<Clip> {
        if (!config.journeyCoverage) return emptyList()
        val minScore = config.minScore
        val allBySource = HashMap<Int, Clip>()
        for (c in pool) {
            val prev = allBySource[c.sourceIndex]
            if (prev == null || rankForCoverage(c) > rankForCoverage(prev)) allBySource[c.sourceIndex] = c
        }
        val usable = pool.filter { allowBelow || it.score >= minScore }.filter { !Appeal.isGarbage(it, config) }
        val fallback = if (usable.isNotEmpty()) usable else pool.filter { allowBelow || it.score >= minScore }
        if (fallback.isEmpty()) return emptyList()
        val bySource = LinkedHashMap<Int, Clip>()
        for (c in fallback.sortedByDescending { rankForCoverage(it) }) bySource.putIfAbsent(c.sourceIndex, c)
        for ((k, v) in allBySource) bySource.putIfAbsent(k, v)
        return bySource.values.sortedWith(chronological)
    }

    /** analyzer.js pickSegments, journey branch with a target length. */
    fun pickJourney(pool: List<Clip>, config: EditConfig, allowBelow: Boolean = false): List<Clip> {
        val hardCap = config.maxTotalSeconds
        var target = config.targetDuration
        val minScore = config.minScore
        val minSegment = config.minSegmentSeconds
        val journeyMinClip = maxOf(0.75, config.journeyCoverageClipSeconds)
        val maxPerVideo = maxOf(1, config.maxSegmentsPerVideo)
        val maxSimilar = maxOf(1, config.maxSimilarSegments)
        val gap = config.minGapBetweenSegments
        val sourceCounts = HashMap<Int, Int>()
        val clusterCounts = HashMap<String, Int>()
        val selected = ArrayList<Clip>()
        var total = 0.0

        val sorted = pool.filter { allowBelow || it.score >= minScore }.filter { !Appeal.isGarbage(it, config) }.sortedByDescending { it.score }
        val coverage = journeyCoverage(pool, config, allowBelow)
        if (coverage.isNotEmpty() && config.extendTargetForJourneyCoverage) {
            val required = coverage.size * journeyMinClip
            if (required > target) target = required
        }
        if (hardCap > 0) target = minOf(target, hardCap)

        for (c in coverage) {
            if (overlapsExisting(c, selected, gap)) continue
            val count = sourceCounts[c.sourceIndex] ?: 0
            if (count >= maxPerVideo) continue
            val remaining = target - total
            if (remaining < 0.5) break
            val duration = minOf(c.duration, maxOf(0.75, minOf(journeyMinClip, remaining)))
            selected += c.copy(duration = duration, isJourneyCoverage = true)
            sourceCounts[c.sourceIndex] = count + 1
            total += duration
        }
        for (c in sorted) {
            if (total >= target - 0.25) break
            if (overlapsExisting(c, selected, gap)) continue
            val count = sourceCounts[c.sourceIndex] ?: 0
            if (count >= maxPerVideo) continue
            val clusterId = c.similarityCluster ?: c.id
            val clusterCount = clusterCounts[clusterId] ?: 0
            if (clusterCount >= maxSimilar) continue
            val remaining = target - total
            var duration = c.duration
            if (duration > remaining) {
                if (remaining < minSegment) break
                duration = remaining
            }
            selected += c.copy(duration = duration)
            sourceCounts[c.sourceIndex] = count + 1
            clusterCounts[clusterId] = clusterCount + 1
            total += duration
        }
        return selected.sortedWith(chronological)
    }

    private data class Pass(
        val clusterCap: Int,
        val sourceCapScale: Int,
        val sourceCapLimit: Int,
        val spread: Double,
        val gap: Double,
        val minScoreScale: Double,
        val onlyIfUnder: Double? = null,
    )

    /** analyzer.js pickBestSegments: the moments a viewer most wants, within a strict budget, spread across the footage. */
    fun pickBest(pool: List<Clip>, config: EditConfig, allowBelow: Boolean = false): List<Clip> {
        val shortForm = config.clipStyle == ClipStyle.SHORT
        val target = config.targetDuration
        val hardCap = config.maxTotalSeconds
        val budget = if (hardCap > 0) minOf(target, hardCap) else target
        val minScore = config.minScore
        val minSegment = if (shortForm) minOf(1.2, config.minSegmentSeconds) else config.minSegmentSeconds
        val clipTarget = if (shortForm) maxOf(1.5, config.shortClipSeconds) else 0.0
        val maxSimilar = maxOf(1, config.maxSimilarSegments)
        val spreadSeconds = if (shortForm) 6.0 else 15.0

        val usable = pool.filter { !Appeal.isGarbage(it, config) }.sortedByDescending { it.score }
        val sorted = usable.filter { allowBelow || it.score >= minScore }

        val selected = ArrayList<Clip>()
        val sourceCounts = HashMap<Int, Int>()
        val clusterCounts = HashMap<String, Int>()
        var total = 0.0

        val eligibleSources = sorted.map { it.sourceIndex }.toSet().size
        val typicalClip = if (shortForm) clipTarget else maxOf(minSegment, if (sorted.isNotEmpty()) sorted.sumOf { it.duration } / sorted.size else minSegment)
        val slots = maxOf(1, Math.round(budget / maxOf(0.5, typicalClip)).toInt())
        val fairShare = maxOf(1, Math.ceil(slots.toDouble() / maxOf(1, eligibleSources)).toInt())
        val baseGap = config.minGapBetweenSegments
        val passes = listOf(
            Pass(maxSimilar, 1, fairShare, spreadSeconds, baseGap, 1.0),
            Pass(maxSimilar * 2 + 1, 2, Int.MAX_VALUE, spreadSeconds * 0.6, baseGap * 0.5, 1.0),
            Pass(Int.MAX_VALUE, 4, Int.MAX_VALUE, maxOf(2.0, spreadSeconds * 0.35), minOf(baseGap, 1.0), 1.0),
            Pass(Int.MAX_VALUE, 6, Int.MAX_VALUE, 1.5, 0.5, 0.8, onlyIfUnder = 0.85),
        )

        fun varietyBonus(c: Clip): Double {
            var bonus = 0.0
            if (!sourceCounts.containsKey(c.sourceIndex)) bonus += 0.05
            if (c.similarityCluster != null && !clusterCounts.containsKey(c.similarityCluster)) bonus += 0.04
            return bonus
        }

        for ((passIndex, pass) in passes.withIndex()) {
            if (total >= budget - maxOf(0.5, minSegment)) break
            if (pass.onlyIfUnder != null && total >= budget * pass.onlyIfUnder) break
            val poolForPass = if (pass.minScoreScale < 1) usable.filter { allowBelow || it.score >= minScore * pass.minScoreScale } else sorted
            fun order(): List<Clip> = if (passIndex == 0) poolForPass.sortedByDescending { it.score + varietyBonus(it) } else poolForPass
            var queue = ArrayDeque(order())
            while (queue.isNotEmpty()) {
                val c = queue.removeFirst()
                val remaining = budget - total
                if (remaining < maxOf(0.5, minSegment)) break
                if (selected.any { it.id == c.id }) continue
                if (overlapsExisting(c, selected, pass.gap)) continue
                val sourceCount = sourceCounts[c.sourceIndex] ?: 0
                val capScaled = adaptiveSourceCap(c, config).toLong() * pass.sourceCapScale
                if (sourceCount >= minOf(capScaled, pass.sourceCapLimit.toLong())) continue
                val clusterId = c.similarityCluster
                if (clusterId != null && (clusterCounts[clusterId] ?: 0) >= pass.clusterCap) continue
                val tooClose = selected.any { it.sourceIndex == c.sourceIndex && kotlin.math.abs(it.start - c.start) < pass.spread && c.score < it.score * 1.08 }
                if (tooClose) continue

                var clip: Clip
                if (shortForm) {
                    val wantsSpeech = Appeal.hasSpeechHint(c)
                    val length = minOf(c.duration, if (wantsSpeech) clipTarget * 1.8 else clipTarget, remaining)
                    clip = trimToPeak(c, length)
                } else {
                    clip = growClip(c, pool, selected, config, pass.gap, remaining, budget)
                    if (clip.duration > remaining) clip = trimToPeak(clip, remaining)
                }
                if (clip.duration < minSegment * 0.8) continue
                selected += clip.copy(id = c.id, isBestPick = true)
                sourceCounts[c.sourceIndex] = sourceCount + 1
                if (clusterId != null) clusterCounts[clusterId] = (clusterCounts[clusterId] ?: 0) + 1
                total += clip.duration
                if (passIndex == 0) queue = ArrayDeque(order().filter { item -> selected.none { it.id == item.id } })
            }
        }
        return order(selected, config)
    }

    /** analyzer.js pickFullJourneySegments: every usable moment, in shooting order. */
    fun pickFullJourney(pool: List<Clip>, config: EditConfig, allowBelow: Boolean = false): List<Clip> {
        val minScore = if (allowBelow) -1.0 else minOf(config.minScore, config.fullTripMinScore)
        val maxSimilar = maxOf(1, config.maxSimilarSegments)
        val repeatLimit = maxOf(maxSimilar + 1, config.fullTripMaxSimilarSegments)
        val sourceSeen = HashSet<Int>()
        val clusterCounts = HashMap<String, Int>()
        val selected = ArrayList<Clip>()
        val sorted = pool.filter { allowBelow || it.score >= minScore }.filter { !Appeal.isGarbage(it, config) }.sortedWith(chronological)
        for (c in sorted) {
            val clusterId = c.similarityCluster
            if (config.diversity && clusterId != null) {
                val count = clusterCounts[clusterId] ?: 0
                val needsCoverage = !sourceSeen.contains(c.sourceIndex)
                val strong = c.score >= maxOf(0.68, minScore + 0.22)
                if (count >= repeatLimit && !needsCoverage && !strong) continue
                clusterCounts[clusterId] = count + 1
            }
            selected += c.copy(isFullJourney = true)
            sourceSeen += c.sourceIndex
        }
        if (selected.isNotEmpty()) return selected
        return pool.filter { allowBelow || it.score >= minScore }.sortedByDescending { it.score }.map { it.copy(isFullJourney = true) }
    }

    fun pick(pool: List<Clip>, config: EditConfig, allowBelow: Boolean = false): List<Clip> = when {
        config.selectionStyle == SelectionStyle.BEST -> pickBest(pool, config, allowBelow)
        config.fullDuration -> pickFullJourney(pool, config, allowBelow)
        else -> pickJourney(pool, config, allowBelow)
    }

    /** analyzer.js selectSegmentsFromCandidates: fall back to the best available footage when nothing clears the bar. */
    fun select(pool: List<Clip>, config: EditConfig): List<Clip> {
        var selected = pick(pool, config)
        if (selected.isEmpty() && pool.isNotEmpty()) selected = pick(pool, config, allowBelow = true)
        return selected
    }
}
