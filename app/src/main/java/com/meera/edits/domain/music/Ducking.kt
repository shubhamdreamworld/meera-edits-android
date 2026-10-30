package com.meera.edits.domain.music

import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.TimeRange
import com.meera.edits.domain.model.clamp

/**
 * Music steps aside while someone speaks (render.js duckSettings / buildDuckBlocks /
 * duckEnvelopeExpression). Blocks are on the finished video's clock; the envelope is 1 while
 * a block is spoken over and 0 outside it, with a lead so the dip is finished before the
 * first syllable.
 */
object Ducking {
    data class Settings(
        val lead: Double = 0.25,
        val attack: Double = 0.30,
        val release: Double = 0.90,
        /** What is left of the music while someone speaks: 0.28 is about 11 dB down. */
        val floor: Double = 0.28,
        val maxBlocks: Int = 120,
    )

    /** Timeline offset of each clip when they are joined with hard cuts. */
    fun offsets(timeline: List<Clip>): List<Double> {
        var cursor = 0.0
        return timeline.map { c -> val o = cursor; cursor += c.duration; o }
    }

    fun mergeBlocks(blocks: List<TimeRange>, gapSeconds: Double, minLengthSeconds: Double): List<TimeRange> {
        val sorted = blocks.sortedBy { it.start }
        val merged = ArrayList<DoubleArray>()
        for (block in sorted) {
            var start = block.start
            var end = block.end
            val short = minLengthSeconds - (end - start)
            if (short > 0) {
                start = maxOf(0.0, start - short / 2)
                end += short / 2
            }
            val last = merged.lastOrNull()
            if (last != null && start - last[1] < gapSeconds) {
                last[1] = maxOf(last[1], end)
                continue
            }
            merged += doubleArrayOf(start, end)
        }
        return merged.map { TimeRange(it[0], it[1]) }
    }

    /** Close the narrowest pause first until the list fits the cap. */
    fun capBlocks(blocks: List<TimeRange>, maxBlocks: Int): List<TimeRange> {
        val list = blocks.map { doubleArrayOf(it.start, it.end) }.toMutableList()
        while (list.size > maxBlocks) {
            var narrowest = 1
            var smallest = Double.POSITIVE_INFINITY
            for (i in 1 until list.size) {
                val gap = list[i][0] - list[i - 1][1]
                if (gap < smallest) { smallest = gap; narrowest = i }
            }
            list[narrowest - 1][1] = maxOf(list[narrowest - 1][1], list[narrowest][1])
            list.removeAt(narrowest)
        }
        return list.map { TimeRange(it[0], it[1]) }
    }

    /** Where the music must step aside, from each clip's speech ranges (source seconds) mapped onto the timeline. */
    fun buildBlocks(timeline: List<Clip>, settings: Settings = Settings()): List<TimeRange> {
        val offs = offsets(timeline)
        val raw = ArrayList<TimeRange>()
        for ((index, clip) in timeline.withIndex()) {
            val offset = offs[index]
            for (range in clip.speech) {
                val start = maxOf(0.0, range.start - clip.start)
                val end = minOf(clip.duration, range.end - clip.start)
                if (end - start < 0.2) continue
                raw += TimeRange(Math.round((offset + start) * 1000) / 1000.0, Math.round((offset + end) * 1000) / 1000.0)
            }
        }
        if (raw.isEmpty()) return emptyList()
        val minLength = settings.attack + 0.2
        val gap = settings.lead + settings.attack + settings.release + 0.25
        return capBlocks(mergeBlocks(raw, gap, minLength), settings.maxBlocks)
    }

    /** One trapezoid per block: ramps up over [Settings.attack] ending [Settings.lead] before the block, down over [Settings.release] after it. */
    fun envelope(blocks: List<TimeRange>, t: Double, settings: Settings = Settings()): Double {
        if (blocks.isEmpty() || t.isNaN()) return 0.0
        val attack = maxOf(0.05, settings.attack)
        val release = maxOf(0.05, settings.release)
        var sum = 0.0
        for (block in blocks) {
            val rampStart = maxOf(0.0, block.start - settings.lead - attack)
            val rampEnd = block.end + release
            val up = clamp((t - rampStart) / attack)
            val down = clamp((rampEnd - t) / release)
            sum += minOf(up, down)
        }
        return minOf(1.0, sum)
    }

    /** The music's gain multiplier at time [t]: baseVolume * (1 - depth * envelope). */
    fun gainAt(blocks: List<TimeRange>, t: Double, baseVolume: Double, settings: Settings = Settings()): Double =
        baseVolume * (1 - (1 - settings.floor) * envelope(blocks, t, settings))

    /** Complete music gain at [t]: base volume, ducking, fade-in and the 2 s fade-out. */
    fun trackGain(blocks: List<TimeRange>, t: Double, baseVolume: Double, fadeInSeconds: Double, totalSeconds: Double, settings: Settings = Settings(), fadeOutSeconds: Double = 2.0): Double {
        var gain = gainAt(blocks, t, baseVolume, settings)
        if (fadeInSeconds > 0 && t < fadeInSeconds) gain *= clamp(t / fadeInSeconds)
        val fadeStart = maxOf(0.0, totalSeconds - fadeOutSeconds)
        if (fadeOutSeconds > 0 && t > fadeStart) gain *= clamp((totalSeconds - t) / fadeOutSeconds)
        return gain
    }

    /**
     * Apply ducking, fade-in and a 2 s fade-out to interleaved stereo PCM in place. Gain is
     * recomputed every 512 frames (about 10.7 ms at 48 kHz), the step the Windows graph pins
     * the envelope to.
     */
    fun applyToPcm(
        pcm: FloatArray,
        channels: Int,
        sampleRate: Int,
        blocks: List<TimeRange>,
        baseVolume: Double,
        fadeInSeconds: Double,
        totalSeconds: Double,
        settings: Settings = Settings(),
        fadeOutSeconds: Double = 2.0,
    ) {
        val frames = pcm.size / channels
        val step = 512
        var frame = 0
        while (frame < frames) {
            val end = minOf(frames, frame + step)
            val t = frame.toDouble() / sampleRate
            val g = trackGain(blocks, t, baseVolume, fadeInSeconds, totalSeconds, settings, fadeOutSeconds).toFloat()
            for (i in frame * channels until end * channels) pcm[i] *= g
            frame = end
        }
    }
}
