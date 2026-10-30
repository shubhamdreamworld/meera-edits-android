package com.meera.edits.data.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.meera.edits.domain.analysis.FrameStats
import com.meera.edits.domain.analysis.GrayFrame
import com.meera.edits.domain.model.SourceFeatures
import com.meera.edits.domain.model.SourceVideo
import com.meera.edits.domain.model.TimeRange
import com.meera.edits.domain.speech.SpeechDetector
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlin.math.log10

/**
 * features.js extractSourceFeatures on Android: frames every 0.5-2 s through
 * MediaMetadataRetriever (nearest keyframe, scaled to about 160 px, like the Windows app's
 * keyframe-only pass), audio streamed through MediaExtractor + MediaCodec as 16 kHz mono for
 * loudness per half second and the speech heuristic. Nothing is held whole.
 */
@Singleton
class FeatureExtractor @Inject constructor(@ApplicationContext private val context: Context, private val audio: AudioDecoder) {

    /** Short clips want 2 frames a second to locate a peak; long ones are happy with fewer. */
    fun sampleFps(duration: Double, shortForm: Boolean): Double = when {
        shortForm || duration <= 60 -> 2.0
        duration <= 600 -> 1.0
        else -> 0.5
    }

    /** RMS and peak in dBFS per window (features.js measureAudio), fed in blocks. */
    class LevelMeter(private val sampleRate: Int, windowSeconds: Double) {
        private val n = maxOf(1, (sampleRate * windowSeconds).toInt())
        val times = ArrayList<Double>()
        val rms = ArrayList<Double>()
        val peak = ArrayList<Double>()
        private var count = 0
        private var sum = 0.0
        private var p = 0.0
        private var windows = 0L

        fun push(pcm: FloatArray) {
            for (v in pcm) {
                sum += v.toDouble() * v
                val a = kotlin.math.abs(v.toDouble())
                if (a > p) p = a
                if (++count == n) emit()
            }
        }

        fun finish() { if (count > 0) emit() }

        private fun emit() {
            val r = kotlin.math.sqrt(sum / count)
            times += Math.round(windows * n.toDouble() / sampleRate * 1000) / 1000.0
            rms += if (r > 1e-6) round2(20 * log10(r)) else -120.0
            peak += if (p > 1e-6) round2(20 * log10(p)) else -120.0
            windows++
            count = 0; sum = 0.0; p = 0.0
        }
    }

    suspend fun extract(video: SourceVideo, shortForm: Boolean, onProgress: (Double) -> Unit = {}): SourceFeatures {
        val uri = Uri.parse(video.uri)
        val fps = sampleFps(video.duration, shortForm)
        val step = 1 / fps
        val count = maxOf(1, (video.duration / step).toInt())
        val times = ArrayList<Double>(count)
        val brightness = ArrayList<Double>(count)
        val contrast = ArrayList<Double>(count)
        val sharpness = ArrayList<Double>(count)
        val motion = ArrayList<Double>(count)
        val hashes = ArrayList<Long>(count)
        var columns: DoubleArray? = null
        var rows: DoubleArray? = null

        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, uri)
            var previous: GrayFrame? = null
            var index = 0
            while (index < count) {
                coroutineContext.ensureActive()
                val t = minOf(video.duration - 0.05, index * step + 0.05)
                val bitmap = frameAt(mmr, t, video)
                if (bitmap != null) {
                    val gray = toGray(bitmap)
                    bitmap.recycle()
                    val stats = FrameStats.stats(gray)
                    times += Math.round(t * 1000) / 1000.0
                    brightness += round2(stats.brightness)
                    contrast += round2(stats.contrast)
                    sharpness += round2(stats.sharpness)
                    motion += if (previous != null) round2(FrameStats.delta(previous, gray)) else 0.0
                    hashes += FrameStats.aHash(gray)
                    columns = accumulate(columns, FrameStats.columnEnergy(gray, previous))
                    rows = accumulate(rows, FrameStats.rowEnergy(gray, previous))
                    previous = gray
                }
                index++
                onProgress(0.7 * index / count)
            }
        } finally {
            runCatching { mmr.release() }
        }

        var audioTimes = emptyList<Double>()
        var rms = emptyList<Double>()
        var peak = emptyList<Double>()
        var speech = emptyList<TimeRange>()
        if (video.hasAudio) {
            val meter = LevelMeter(SpeechDetector.SAMPLE_RATE, 0.5)
            val acc = SpeechDetector.FeatureAccumulator()
            val ok = runCatching {
                audio.streamMono16k(uri, { onProgress(0.7 + 0.25 * it) }) { block ->
                    meter.push(block)
                    acc.push(block)
                }
            }.getOrDefault(false)
            if (ok) {
                meter.finish()
                audioTimes = meter.times
                rms = meter.rms
                peak = meter.peak
                val features = acc.finish()
                speech = SpeechDetector.rangesFromProbabilities(
                    SpeechDetector.probabilitiesFromFeatures(features),
                    duration = acc.totalSamples.toDouble() / SpeechDetector.SAMPLE_RATE,
                )
            }
        }
        onProgress(1.0)
        return SourceFeatures(
            sampleFps = fps, times = times, brightness = brightness, contrast = contrast, sharpness = sharpness, motion = motion, hashes = hashes,
            columnEnergy = columns?.map { round2(it) } ?: emptyList(), rowEnergy = rows?.map { round2(it) } ?: emptyList(),
            audioWindowSeconds = 0.5, audioTimes = audioTimes, rmsDb = rms, peakDb = peak, speechRanges = speech,
        )
    }

    private fun accumulate(acc: DoubleArray?, part: DoubleArray): DoubleArray {
        if (acc == null) return part.copyOf()
        if (acc.size != part.size) return acc
        for (i in acc.indices) acc[i] += part[i]
        return acc
    }

    private fun frameAt(mmr: MediaMetadataRetriever, seconds: Double, video: SourceVideo): Bitmap? {
        val us = (seconds * 1_000_000).toLong()
        val targetW: Int
        val targetH: Int
        if (video.width >= video.height) { targetW = FrameStats.FRAME_WIDTH; targetH = maxOf(16, (FrameStats.FRAME_WIDTH.toDouble() * video.height / video.width).toInt()) }
        else { targetH = FrameStats.FRAME_WIDTH; targetW = maxOf(16, (FrameStats.FRAME_WIDTH.toDouble() * video.width / video.height).toInt()) }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                mmr.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, targetW, targetH)
            } else {
                mmr.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { full ->
                    val scaled = Bitmap.createScaledBitmap(full, targetW, targetH, true)
                    if (scaled != full) full.recycle()
                    scaled
                }
            }
        }.getOrNull()
    }

    private fun toGray(bitmap: Bitmap): GrayFrame {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            pixels[i] = (r * 299 + g * 587 + b * 114) / 1000
        }
        return GrayFrame(w, h, pixels)
    }

    /** A thumbnail for the review cards, about [width] px wide, at [seconds]. */
    fun thumbnail(uri: Uri, seconds: Double, out: File, width: Int = 480): Boolean {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(context, uri)
            val us = (seconds * 1_000_000).toLong()
            val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                val w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1920
                val h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1080
                val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val (ew, eh) = if (kotlin.math.abs(rot) % 180 == 90) h to w else w to h
                val scale = width.toDouble() / maxOf(ew, 1)
                mmr.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxOf(16, (ew * scale).toInt()), maxOf(16, (eh * scale).toInt()))
            } else mmr.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            if (bmp == null) false else {
                FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                bmp.recycle()
                true
            }
        } catch (e: Exception) {
            false
        } finally {
            runCatching { mmr.release() }
        }
    }

    companion object {
        fun round2(v: Double) = Math.round(v * 100) / 100.0
    }
}
