package com.meera.edits.domain.selection

import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.DEFAULT_AUDIO_SCORE
import com.meera.edits.domain.model.EditConfig
import com.meera.edits.domain.model.clamp

/** Appeal, garbage rejection and pool-relative ranks (analyzer.js). */
object Appeal {

    /** analyzer.js hasSpeechHint: a loud-enough peak with a usable overall level, or the heuristic VAD agreeing. */
    fun hasSpeechHint(clip: Clip): Boolean {
        if (clip.speechDetected) return true
        val audio = clip.audio ?: return false
        return audio.maxVolume > -18 && clip.audioScore >= 0.5
    }

    /** analyzer.js computeAppealScore without the talk-mode branch. */
    fun compute(clip: Clip, config: EditConfig): Double {
        val visual = clip.visual
        val technical = clamp(clip.visualScore)
        val audio = clamp(clip.audioScore)
        val motion = clamp(visual?.motionScore ?: 0.5)
        val ai = (clip.aiRank ?: clip.aiScore)?.let { clamp(it) }
        val people = (clip.peopleRank ?: clip.peopleScore)?.let { clamp(it) }
        val excitement = clip.audio?.excitement?.let { clamp(it) }
        val speech = hasSpeechHint(clip)

        val liveliness = if (motion < 0.3) 0.3 else if (motion < 0.5) 0.65 else motion
        val configuredAiWeight = clamp(config.aiWeight, 0.0, 0.6)
        val aiWeight = if (ai == null) 0.0 else if (clip.aiModel == "clip") configuredAiWeight else minOf(0.2, configuredAiWeight)
        val peopleWeight = if (people == null) 0.0 else if (config.peoplePriority) 0.24 else 0.12
        val audioWeight = 0.14
        val livelinessWeight = 0.12
        val technicalWeight = maxOf(0.2, 1 - aiWeight - peopleWeight - audioWeight - livelinessWeight)
        val total = technicalWeight + aiWeight + peopleWeight + audioWeight + livelinessWeight

        var score = (
            technical * technicalWeight +
                (ai ?: 0.0) * aiWeight +
                (people ?: 0.0) * peopleWeight +
                audio * audioWeight +
                liveliness * livelinessWeight
            ) / total

        if (speech) score *= 1.05
        if (excitement != null && excitement > 0.5) score *= 1 + 0.08 * excitement
        if (motion < 0.2 && audio < 0.45 && (people ?: 0.0) < 0.4) score *= 0.85
        return clamp(score)
    }

    /** analyzer.js isGarbageCandidate. */
    fun isGarbage(clip: Clip, config: EditConfig): Boolean {
        if (!config.rejectGarbage) return false
        val visual = clip.visual ?: return false
        val brightness = visual.brightness
        val contrast = visual.contrast
        val sharpnessScore = visual.sharpnessScore
        val exposureScore = visual.exposureScore
        val contrastScore = visual.contrastScore
        val motionScore = visual.motionScore
        val stabilityScore = visual.stabilityScore
        val visualScore = clip.visualScore
        val audioScore = clip.audioScore

        val minSharpness = config.minSharpnessScore
        val minExposure = config.minExposureScore
        val minStability = config.minStabilityScore

        val blackFrame = brightness < 12 && contrast < 5
        val overexposedBlown = brightness > 235 && contrast < 8
        val washedOrDark = exposureScore < minExposure * 0.45 && contrastScore < 0.16
        val unusablyBlurred = sharpnessScore < minSharpness * 0.45 && contrastScore < 0.20
        val severeShake = stabilityScore < minStability * 0.45 && motionScore > 0.72
        val staticBlank = motionScore < 0.08 && sharpnessScore < 0.12 && contrastScore < 0.10
        if (blackFrame || overexposedBlown || washedOrDark || unusablyBlurred || severeShake || staticBlank) return true

        val weakSignals = listOf(
            sharpnessScore < minSharpness,
            exposureScore < minExposure,
            stabilityScore < minStability,
            contrastScore < 0.14,
            motionScore < 0.2,
        ).count { it }

        val audio = clip.audio
        val audioClipped = audio != null && audio.maxVolume > -0.5
        val audioSilent = audio != null && !audioClipped && audio.meanVolume < -55
        val hasUsefulSignal = visualScore >= 0.55 || audioScore >= 0.75 || motionScore >= 0.55
        if (weakSignals >= 3 && !hasUsefulSignal) return true
        if (audioSilent && weakSignals >= 2) return true
        if (audioClipped && weakSignals >= 2) return true
        return false
    }

    /**
     * analyzer.js rankWithinPool: map a per-candidate value onto 0..1 by where it sits between
     * the pool's 10th and 90th percentiles. A flat pool maps to 0.5; tiny pools keep raw values.
     */
    fun rankWithinPool(values: List<Double?>): List<Double?> {
        val present = values.filterNotNull().sorted()
        if (present.size < 6) return values
        fun at(q: Double) = present[minOf(present.size - 1, maxOf(0, Math.round(q * (present.size - 1)).toInt()))]
        val low = at(0.1)
        val high = at(0.9)
        val spread = high - low
        return values.map { v -> if (v == null) null else if (spread < 0.04) 0.5 else clamp((v - low) / spread) }
    }

    /** Attach ranks (when a model scored the pool) and the appeal score to every candidate. */
    fun applyToPool(pool: List<Clip>, config: EditConfig): List<Clip> {
        val aiRanks = rankWithinPool(pool.map { it.aiScore })
        val peopleRanks = rankWithinPool(pool.map { it.peopleScore })
        return pool.mapIndexed { i, clip ->
            val ranked = clip.copy(aiRank = aiRanks[i], peopleRank = peopleRanks[i])
            ranked.copy(score = compute(ranked, config))
        }
    }

    @Suppress("unused")
    private val defaultAudio = DEFAULT_AUDIO_SCORE
}
