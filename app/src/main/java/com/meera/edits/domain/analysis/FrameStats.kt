package com.meera.edits.domain.analysis

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** A small grey frame: `pixels[y * width + x]` in 0..255. */
class GrayFrame(val width: Int, val height: Int, val pixels: IntArray) {
    init {
        require(pixels.size >= width * height) { "frame too small" }
    }
}

data class FrameStatistics(val brightness: Double, val contrast: Double, val sharpness: Double)

/** Pure ports of analyzer.js frameStats / frameDelta / aHash, so they can be unit tested without Android. */
object FrameStats {
    const val FRAME_WIDTH = 160
    const val FRAME_HEIGHT = 90
    const val HASH_SIZE = 8

    /** Mean luma, luma standard deviation, and mean absolute Laplacian on every second pixel. */
    fun stats(frame: GrayFrame): FrameStatistics {
        val n = frame.width * frame.height
        if (n == 0) return FrameStatistics(0.0, 0.0, 0.0)
        var sum = 0L
        var squared = 0L
        val p = frame.pixels
        for (i in 0 until n) {
            val v = p[i]
            sum += v
            squared += v.toLong() * v
        }
        val brightness = sum.toDouble() / n
        val variance = squared.toDouble() / n - brightness * brightness
        val contrast = sqrt(max(0.0, variance))

        var laplacian = 0L
        var count = 0
        val w = frame.width
        var y = 1
        while (y < frame.height - 1) {
            var x = 1
            while (x < w - 1) {
                val o = y * w + x
                val v = 4 * p[o] - p[o - 1] - p[o + 1] - p[o - w] - p[o + w]
                laplacian += abs(v)
                count++
                x += 2
            }
            y += 2
        }
        return FrameStatistics(brightness, contrast, if (count > 0) laplacian.toDouble() / count else 0.0)
    }

    /** Mean absolute difference on every fourth pixel (analyzer.js frameDelta). */
    fun delta(previous: GrayFrame?, current: GrayFrame): Double {
        if (previous == null) return 0.0
        val n = minOf(previous.pixels.size, current.pixels.size)
        if (n == 0) return 0.0
        var total = 0L
        var count = 0
        var i = 0
        while (i < n) {
            total += abs(current.pixels[i] - previous.pixels[i])
            count++
            i += 4
        }
        return if (count > 0) total.toDouble() / count else 0.0
    }

    /** 64-bit average hash of the frame downsampled to 8x8 (analyzer.js computeHashFromFrame). */
    fun aHash(frame: GrayFrame): Long {
        val cellW = max(1, frame.width / HASH_SIZE)
        val cellH = max(1, frame.height / HASH_SIZE)
        val cells = DoubleArray(HASH_SIZE * HASH_SIZE)
        for (cy in 0 until HASH_SIZE) {
            for (cx in 0 until HASH_SIZE) {
                var sum = 0L
                var count = 0
                val y0 = cy * cellH
                val x0 = cx * cellW
                for (y in y0 until minOf(frame.height, y0 + cellH)) {
                    for (x in x0 until minOf(frame.width, x0 + cellW)) {
                        sum += frame.pixels[y * frame.width + x]
                        count++
                    }
                }
                cells[cy * HASH_SIZE + cx] = if (count > 0) sum.toDouble() / count else 0.0
            }
        }
        val mean = cells.average()
        var hash = 0L
        for (i in cells.indices) {
            if (cells[i] >= mean) hash = hash or (1L shl i)
        }
        return hash
    }

    fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    /**
     * Per-column saliency (reframe.js): horizontal edge energy plus inter-frame motion, so a
     * portrait crop can be placed over the busiest part of a wide frame. Returned with the
     * frame's own width; callers accumulate across frames.
     */
    fun columnEnergy(frame: GrayFrame, previous: GrayFrame?): DoubleArray {
        val w = frame.width
        val h = frame.height
        val out = DoubleArray(w)
        val p = frame.pixels
        for (x in 0 until w) {
            val xr = minOf(w - 1, x + 1)
            var edge = 0L
            var motion = 0L
            for (y in 0 until h) {
                val i = y * w + x
                edge += abs(p[i] - p[y * w + xr])
                if (previous != null) motion += abs(p[i] - previous.pixels[i])
            }
            out[x] = edge + motion * 1.5
        }
        return out
    }

    /** Vertical counterpart of [columnEnergy], for tall sources going into a wide frame. */
    fun rowEnergy(frame: GrayFrame, previous: GrayFrame?): DoubleArray {
        val w = frame.width
        val h = frame.height
        val out = DoubleArray(h)
        val p = frame.pixels
        for (y in 0 until h) {
            val yd = minOf(h - 1, y + 1)
            var edge = 0L
            var motion = 0L
            for (x in 0 until w) {
                val i = y * w + x
                edge += abs(p[i] - p[yd * w + x])
                if (previous != null) motion += abs(p[i] - previous.pixels[i])
            }
            out[y] = edge + motion * 1.5
        }
        return out
    }
}
