package com.meera.edits.domain.render

import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.FitMode
import com.meera.edits.domain.model.Orientation
import com.meera.edits.domain.model.VariantKind
import com.meera.edits.domain.model.clamp

/** Output geometry per variant and the crop maths for a clip of another shape (reframe.js + render.js). */
object Variants {

    data class OutputSize(val width: Int, val height: Int) {
        val aspect: Double get() = width.toDouble() / height
    }

    /** Normalised device coordinates for Media3's Crop effect: -1..1 on both axes. */
    data class CropNdc(val left: Float, val right: Float, val bottom: Float, val top: Float)

    sealed class Fit {
        /** The source already has the output shape: scale only. */
        data object Scale : Fit()
        /** Crop a target-shaped window placed by saliency, then scale. */
        data class Crop(val crop: CropNdc) : Fit()
        /** Blur the whole frame, overlay the sharp original scaled to fit, then crop to shape. */
        data class Blur(val scaleSharp: Float) : Fit()
    }

    /** Dominant orientation of a cut by total kept duration (editor.js outputMode 'auto'). */
    fun dominantOrientation(clips: List<Clip>): Orientation {
        if (clips.isEmpty()) return Orientation.LANDSCAPE
        val byOrientation = clips.groupBy { it.orientation }.mapValues { (_, v) -> v.sumOf { it.duration } }
        return byOrientation.maxByOrNull { it.value }?.key ?: Orientation.LANDSCAPE
    }

    /** 1080p tier like the Windows default `outputQuality: '1080p'`. */
    fun outputSize(kind: VariantKind, filmOrientation: Orientation): OutputSize = when (kind) {
        VariantKind.FILM -> when (filmOrientation) {
            Orientation.LANDSCAPE -> OutputSize(1920, 1080)
            Orientation.PORTRAIT -> OutputSize(1080, 1920)
            Orientation.SQUARE -> OutputSize(1080, 1080)
        }
        VariantKind.REEL -> OutputSize(1080, 1920)
        VariantKind.SQUARE -> OutputSize(1080, 1080)
        VariantKind.TALL -> OutputSize(1080, 1350)
    }

    /** Effective (rotation-applied) aspect of a source clip. */
    fun sourceAspect(clip: Clip): Double = if (clip.width > 0 && clip.height > 0) clip.width.toDouble() / clip.height else 16.0 / 9

    /**
     * Fraction of the source width a target-shaped window occupies (reframe.js widthFraction),
     * or 1 when the source is not wider than the target.
     */
    fun widthFraction(sourceAspect: Double, targetAspect: Double): Double = minOf(1.0, targetAspect / sourceAspect)

    fun heightFraction(sourceAspect: Double, targetAspect: Double): Double = minOf(1.0, sourceAspect / targetAspect)

    /**
     * Crop window in NDC for a source of [sourceAspect] going into [targetAspect]. [offsetX] is
     * the horizontal placement 0..1 (0 flush left, 1 flush right); [offsetY] the vertical
     * placement 0..1 (0 flush top) used when the source is taller than the target.
     */
    fun cropNdc(sourceAspect: Double, targetAspect: Double, offsetX: Double, offsetY: Double): CropNdc {
        val wf = widthFraction(sourceAspect, targetAspect)
        val hf = heightFraction(sourceAspect, targetAspect)
        var left = -1.0
        var right = 1.0
        var bottom = -1.0
        var top = 1.0
        if (wf < 0.999) {
            val span = 2 * wf
            left = -1 + clamp(offsetX) * (2 - span)
            right = left + span
        }
        if (hf < 0.999) {
            val span = 2 * hf
            top = 1 - clamp(offsetY) * (2 - span)
            bottom = top - span
        }
        return CropNdc(left.toFloat(), right.toFloat(), bottom.toFloat(), top.toFloat())
    }

    /** How a clip is fitted into an output of [out]: scale, saliency crop, or blurred bars. */
    fun fitFor(clip: Clip, out: OutputSize, mode: FitMode): Fit {
        val sa = sourceAspect(clip)
        val ta = out.aspect
        if (kotlin.math.abs(sa - ta) / ta < 0.02) return Fit.Scale
        return when (mode) {
            FitMode.FILL -> Fit.Crop(cropNdc(sa, ta, clip.reframeOffsetX ?: 0.5, clip.reframeOffsetY ?: 0.35))
            FitMode.BLUR -> Fit.Blur(if (sa > ta) (ta / sa).toFloat() else (sa / ta).toFloat())
        }
    }

    /**
     * reframe.js: place a target-shaped window over the busiest columns, with a gentle centre
     * bias (1.0 at the centre down to 0.85 at the edges). Returns 0..1, or null when the
     * source is not wider than the target.
     */
    fun reframeOffset(energy: List<Double>, fraction: Double): Double? {
        if (energy.isEmpty() || fraction >= 0.999) return null
        val n = energy.size
        val windowCols = maxOf(1, minOf(n, Math.round(n * fraction).toInt()))
        val maxStart = n - windowCols
        if (maxStart <= 0) return null
        val prefix = DoubleArray(n + 1)
        for (x in 0 until n) prefix[x + 1] = prefix[x] + energy[x]
        val centreStart = maxStart / 2.0
        var best = 0
        var bestScore = Double.NEGATIVE_INFINITY
        for (s in 0..maxStart) {
            val e = prefix[s + windowCols] - prefix[s]
            val bias = 1 - 0.15 * kotlin.math.abs(s - centreStart) / centreStart
            val score = e * bias
            if (score > bestScore) { bestScore = score; best = s }
        }
        return clamp(best.toDouble() / maxStart)
    }

    /** The Reel/square/tall variants are cut like a Reel; the film keeps the brief's cut. */
    fun isReelLike(kind: VariantKind): Boolean = kind != VariantKind.FILM

    fun fileSuffix(kind: VariantKind): String = when (kind) {
        VariantKind.FILM -> "film"
        VariantKind.REEL -> "reel"
        VariantKind.SQUARE -> "square"
        VariantKind.TALL -> "4x5"
    }
}
