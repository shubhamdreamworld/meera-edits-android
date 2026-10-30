package com.meera.edits

import com.meera.edits.domain.analysis.GrayFrame
import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.Orientation
import com.meera.edits.domain.model.SourceFeatures
import com.meera.edits.domain.model.SourceVideo
import com.meera.edits.domain.model.TimeRange
import com.meera.edits.domain.model.orientationOf
import kotlin.math.sin
import kotlin.random.Random

object TestFixtures {

    fun video(index: Int, duration: Double, width: Int = 1920, height: Int = 1080, createdAt: Long = 1_700_000_000_000L + index * 60_000L, hasAudio: Boolean = true) =
        SourceVideo(index, "content://test/$index", "clip$index.mp4", duration, width, height, 0, orientationOf(width, height), createdAt, "test", hasAudio)

    /** A frame of noise with a given mean and spread; detail gives the Laplacian something to measure. */
    fun noisyFrame(seed: Int, mean: Int, spread: Int, width: Int = 160, height: Int = 90): GrayFrame {
        val rnd = Random(seed)
        val px = IntArray(width * height) { (mean + rnd.nextInt(-spread, spread + 1)).coerceIn(0, 255) }
        return GrayFrame(width, height, px)
    }

    fun flatFrame(value: Int, width: Int = 160, height: Int = 90) = GrayFrame(width, height, IntArray(width * height) { value })

    /**
     * Synthetic feature series: `quality(t)` in 0..1 drives sharpness/contrast/brightness so the
     * window scorer sees good and bad stretches; motion is moderate; optional speech ranges.
     */
    fun features(duration: Double, fps: Double = 2.0, quality: (Double) -> Double = { 0.8 }, speech: List<TimeRange> = emptyList(), audioLevel: (Double) -> Double = { -20.0 }): SourceFeatures {
        val n = maxOf(1, (duration * fps).toInt())
        val times = (0 until n).map { it / fps }
        val q = times.map { quality(it).coerceIn(0.0, 1.0) }
        val audioTimes = (0 until maxOf(1, (duration / 0.5).toInt())).map { it * 0.5 }
        return SourceFeatures(
            sampleFps = fps,
            times = times,
            brightness = q.map { 40 + 78 * it },
            contrast = q.map { 10 + 40 * it },
            sharpness = q.map { 2 + 22 * it },
            motion = times.mapIndexed { i, _ -> if (i == 0) 0.0 else 8.0 + 4 * sin(i.toDouble()) },
            hashes = times.mapIndexed { i, _ -> (i / 6).toLong() * 0x0F0F },
            columnEnergy = (0 until 160).map { x -> if (x in 100..140) 500.0 else 50.0 },
            rowEnergy = (0 until 90).map { 50.0 },
            audioTimes = audioTimes,
            rmsDb = audioTimes.map { audioLevel(it) },
            peakDb = audioTimes.map { audioLevel(it) + 8 },
            speechRanges = speech,
        )
    }

    fun clip(id: String, source: Int, start: Double, duration: Double, score: Double, createdAt: Long = 1_700_000_000_000L + source * 60_000L, sourceDuration: Double = 60.0, orientation: Orientation = Orientation.LANDSCAPE) =
        Clip(
            id = id, sourceIndex = source, sourceName = "clip$source", sourceUri = "content://test/$source", start = start, duration = duration, windowSeconds = duration,
            sourceDuration = sourceDuration, createdAt = createdAt, hasAudio = true, orientation = orientation, width = if (orientation == Orientation.PORTRAIT) 1080 else 1920,
            height = if (orientation == Orientation.PORTRAIT) 1920 else 1080, score = score, visualScore = score,
        )
}
