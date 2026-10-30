package com.meera.edits.domain.model

import kotlinx.serialization.Serializable

enum class Orientation { LANDSCAPE, PORTRAIT, SQUARE }

/** Which selection shape the editor uses (ported from the Windows app's `selectionStyle`). */
enum class SelectionStyle { BEST, JOURNEY }

/** `clipStyle`: AUTO lets clips run their natural length; SHORT cuts 2-4 s beats for a Reel. */
enum class ClipStyle { AUTO, SHORT }

/** `orderStyle`: chronological, or hook-first / runner-up-last for short-form. */
enum class OrderStyle { CHRONOLOGICAL, HOOK }

enum class MusicChoice { GENERATED, SONG, NONE }

/** How a clip whose shape differs from the output is fitted. */
enum class FitMode { FILL, BLUR }

enum class TargetLength { AUTO, ONE_MINUTE, TWO_MINUTES, FIVE_MINUTES, FULL }

enum class VariantKind { FILM, REEL, SQUARE, TALL }

@Serializable
data class TimeRange(val start: Double, val end: Double) {
    val length: Double get() = (end - start).coerceAtLeast(0.0)
}

/** What the user asked for on the Brief sheet. */
@Serializable
data class Brief(
    val name: String = "",
    val targetLength: TargetLength = TargetLength.AUTO,
    val style: SelectionStyle = SelectionStyle.BEST,
    val outputs: Set<VariantKind> = setOf(VariantKind.FILM, VariantKind.REEL, VariantKind.SQUARE, VariantKind.TALL),
    val music: MusicChoice = MusicChoice.GENERATED,
    val songUri: String? = null,
    val duckMusic: Boolean = true,
    val fitMode: FitMode = FitMode.FILL,
    val seed: Long = 0L,
)

/** One source video after the metadata pass (metadata.js `discoverVideos`). */
@Serializable
data class SourceVideo(
    val index: Int,
    val uri: String,
    val name: String,
    val duration: Double,
    val width: Int,
    val height: Int,
    val rotation: Int,
    val orientation: Orientation,
    val createdAt: Long,
    val createdAtSource: String,
    val hasAudio: Boolean,
    val sizeBytes: Long = 0,
)

/** Per-frame and per-window series for one source (features.js). Arrays are parallel. */
@Serializable
data class SourceFeatures(
    val sampleFps: Double,
    val times: List<Double>,
    val brightness: List<Double>,
    val contrast: List<Double>,
    val sharpness: List<Double>,
    val motion: List<Double>,
    val hashes: List<Long>,
    /** Horizontal saliency per column (edge + motion energy), summed over the sampled frames. */
    val columnEnergy: List<Double> = emptyList(),
    /** Vertical saliency per row, for portrait sources going into a wide frame. */
    val rowEnergy: List<Double> = emptyList(),
    val audioWindowSeconds: Double = 0.5,
    val audioTimes: List<Double> = emptyList(),
    val rmsDb: List<Double> = emptyList(),
    val peakDb: List<Double> = emptyList(),
    val speechRanges: List<TimeRange> = emptyList(),
) {
    val frameCount: Int get() = times.size
    val hasAudio: Boolean get() = audioTimes.isNotEmpty()
}

@Serializable
data class VisualMetrics(
    val brightness: Double,
    val contrast: Double,
    val sharpness: Double,
    val motion: Double,
    val sharpnessScore: Double,
    val exposureScore: Double,
    val contrastScore: Double,
    val motionScore: Double,
    val stabilityScore: Double,
)

@Serializable
data class AudioMetrics(
    val meanVolume: Double,
    val maxVolume: Double,
    /** How far the loudest half second rises above the median, 0..1; null when too few windows. */
    val excitement: Double? = null,
)

/** A scored candidate window, and after selection a timeline clip (analyzer.js candidate/segment). */
@Serializable
data class Clip(
    val id: String,
    val sourceIndex: Int,
    val sourceName: String,
    val sourceUri: String,
    val start: Double,
    val duration: Double,
    val windowSeconds: Double,
    val sourceDuration: Double,
    val createdAt: Long,
    val hasAudio: Boolean,
    val orientation: Orientation,
    val width: Int,
    val height: Int,
    val visual: VisualMetrics? = null,
    val audio: AudioMetrics? = null,
    val frameScores: List<Double> = emptyList(),
    val sampleFps: Double = 0.0,
    val visualScore: Double = 0.5,
    val audioScore: Double = DEFAULT_AUDIO_SCORE,
    /** Appeal, 0..1 (analyzer.js computeAppealScore). */
    val score: Double = 0.0,
    val aiScore: Double? = null,
    val peopleScore: Double? = null,
    val aiRank: Double? = null,
    val peopleRank: Double? = null,
    val aiModel: String? = null,
    val similarityCluster: String? = null,
    val clusterSize: Int = 1,
    /** Speech ranges inside this source, in source seconds, overlapping the window. */
    val speech: List<TimeRange> = emptyList(),
    val speechDetected: Boolean = false,
    val reasons: List<String> = emptyList(),
    val bucket: String = "uncertain",
    val skipReason: String? = null,
    val isHook: Boolean = false,
    val isCloser: Boolean = false,
    val isJourneyCoverage: Boolean = false,
    val isBestPick: Boolean = false,
    val isFullJourney: Boolean = false,
    val grown: Boolean = false,
    val peakTrimmed: Boolean = false,
    val speechSnapped: Boolean = false,
    val beatAligned: Boolean = false,
    val userTrimmed: Boolean = false,
    val reframeOffsetX: Double? = null,
    val reframeOffsetY: Double? = null,
) {
    val end: Double get() = start + duration
}

const val DEFAULT_AUDIO_SCORE = 0.55

/** The editor's tunables, a faithful subset of editor.js DEFAULT_CONFIG. */
data class EditConfig(
    val selectionStyle: SelectionStyle = SelectionStyle.JOURNEY,
    val clipStyle: ClipStyle = ClipStyle.AUTO,
    val orderStyle: OrderStyle = OrderStyle.CHRONOLOGICAL,
    val fullDuration: Boolean = true,
    val targetDuration: Double = 90.0,
    val maxTotalSeconds: Double = 0.0,
    val minScore: Double = 0.38,
    val fullTripMinScore: Double = 0.36,
    val segmentSeconds: Double = 12.0,
    val minSegmentSeconds: Double = 2.0,
    val trimHeadSeconds: Double = 0.75,
    val trimTailSeconds: Double = 0.75,
    val maxCandidatesPerVideo: Int = 24,
    val fullTripMaxCandidatesPerVideo: Int = 600,
    val maxSegmentsPerVideo: Int = 12,
    val minGapBetweenSegments: Double = 1.5,
    val maxSimilarSegments: Int = 1,
    val fullTripMaxSimilarSegments: Int = 4,
    val similarityThreshold: Int = 4,
    val rejectGarbage: Boolean = true,
    val minSharpnessScore: Double = 0.22,
    val minExposureScore: Double = 0.25,
    val minStabilityScore: Double = 0.30,
    val shortClipSeconds: Double = 3.2,
    val maxClipSeconds: Double = 0.0,
    val adaptiveWindows: Boolean = true,
    val candidateOverlap: Boolean = true,
    val clipGrowth: Boolean = true,
    val journeyCoverage: Boolean = true,
    val journeyCoverageClipSeconds: Double = 1.5,
    val extendTargetForJourneyCoverage: Boolean = true,
    val diversity: Boolean = true,
    val snapToSpeech: Boolean = true,
    val maxSpeechTailExtendSeconds: Double = 2.5,
    val aiWeight: Double = 0.35,
    val peoplePriority: Boolean = false,
    val beatSync: Boolean = true,
) {
    companion object {
        /** The main film for a brief: journey or best-of at the asked length. */
        fun forFilm(style: SelectionStyle, target: TargetLength, totalFootageSeconds: Double): EditConfig {
            val full = target == TargetLength.FULL
            val seconds = when (target) {
                TargetLength.AUTO -> autoTargetSeconds(totalFootageSeconds)
                TargetLength.ONE_MINUTE -> 60.0
                TargetLength.TWO_MINUTES -> 120.0
                TargetLength.FIVE_MINUTES -> 300.0
                TargetLength.FULL -> 0.0
            }
            return EditConfig(
                selectionStyle = if (full) SelectionStyle.JOURNEY else style,
                fullDuration = full,
                targetDuration = if (full) 90.0 else seconds,
            )
        }

        /** editor.js reelVariantConfig: strict best-of, 2-4 s beats, hook first. */
        fun forReel(seconds: Double = 45.0): EditConfig = EditConfig(
            selectionStyle = SelectionStyle.BEST,
            clipStyle = ClipStyle.SHORT,
            orderStyle = OrderStyle.HOOK,
            fullDuration = false,
            targetDuration = seconds.coerceIn(15.0, 60.0),
            maxTotalSeconds = 60.0,
            minSegmentSeconds = 1.2,
            maxSegmentsPerVideo = 3,
            maxSimilarSegments = 1,
            minGapBetweenSegments = 4.0,
            journeyCoverage = false,
            extendTargetForJourneyCoverage = false,
            maxSpeechTailExtendSeconds = 3.0,
        )

        /** editor.js resolveAutoTarget: about 12% of the footage, 40 s to 6 min. */
        fun autoTargetSeconds(totalFootageSeconds: Double): Double =
            Math.round((totalFootageSeconds * 0.12).coerceIn(40.0, 360.0)).toDouble()
    }
}

fun orientationOf(width: Int, height: Int): Orientation = when {
    width <= 0 || height <= 0 -> Orientation.LANDSCAPE
    kotlin.math.abs(width - height) <= maxOf(width, height) * 0.04 -> Orientation.SQUARE
    width > height -> Orientation.LANDSCAPE
    else -> Orientation.PORTRAIT
}

fun clamp(value: Double, min: Double = 0.0, max: Double = 1.0): Double = when {
    value.isNaN() -> min
    value < min -> min
    value > max -> max
    else -> value
}
