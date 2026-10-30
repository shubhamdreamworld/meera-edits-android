package com.meera.edits.domain.analysis

import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.SourceFeatures

/**
 * What an optional on-device model adds to a candidate. The Windows app fills these from CLIP
 * (shot quality, people in frame, scene tags); v0.1.0 ships no model, so [TechnicalScorer] is
 * the only implementation and every field stays null. The appeal formula renormalises its
 * weights over whichever signals are present, so plugging a model in later changes the
 * ranking without changing any other code (see docs/ARCHITECTURE.md).
 */
data class ScorerOutput(
    /** 0..1 how good the shot looks (CLIP-IQA style). */
    val aiScore: Double? = null,
    /** 0..1 likelihood that people are in frame. */
    val peopleScore: Double? = null,
    /** Plain-language labels, strongest first ("beach", "dog"). */
    val tags: List<String> = emptyList(),
    /** Identifies the model, e.g. "clip". The Windows app gives CLIP a larger weight than MobileNet. */
    val model: String,
)

interface Scorer {
    val id: String

    /**
     * Score one candidate window of a source. [frameProvider] hands back the sampled grey
     * frames inside the window should the model want pixels; it may be ignored. Returning
     * null means "no opinion" and the technical score stands alone.
     */
    fun score(candidate: Clip, features: SourceFeatures, frameProvider: (Double) -> GrayFrame?): ScorerOutput?
}

/** The default: sharpness, light, steadiness and sound only. */
object TechnicalScorer : Scorer {
    override val id: String = "technical"
    override fun score(candidate: Clip, features: SourceFeatures, frameProvider: (Double) -> GrayFrame?): ScorerOutput? = null
}
