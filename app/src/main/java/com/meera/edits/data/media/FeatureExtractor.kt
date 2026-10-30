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
 * keyframe-only pass), audio through MediaExtractor + MediaCodec to 16 kHz mono PCM for
 * loudness per half second and the speech heuristic.
 */
@Singleton
class FeatureExtractor @Inject constructor(@ApplicationContext private val context: Context, private val audio: AudioDecoder) {

    /** Short clips want 2 frames a second to locate a peak; long ones are happy with fewer. */
    fun sampleFps(duration: Double, shortForm: Boolean): Double = when {
        shortForm || duration <= 60 -> 2.0
        duration <= 600 -> 1.0
        else -> 0.5
    }

    suspend fun extract(video: SourceVideo, shortForm: Boolean, thumbnailOut: File?, onProgress: (Double) -> Unit = {}): SourceFeatures {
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
            var thumbnailSaved = false
            var index = 0
            while (index < count) {
                coroutineContext.ensureActive()
                val t = minOf(video.duration - 0.05, index * step + 0.05)
                val bitmap = frameAt(mmr, t, video)
                if (bitmap != null) {
                    val gray = toGray(bitmap)
                    val stats = FrameStats.stats(gray)
                    times += Math.round(t * 1000) / 1000.0
                    brightness += round2(stats.brightness)
                    contrast += round2(stats.contrast)
                    sharpness += round2(stats.sharpness)
                    motion += if (previous != null) round2(FrameStats.delta(previous, gray)) else 0.0
                    hashes += FrameStats.aHash(gray)
                    val ce = FrameStats.columnEnergy(gray, previous)
                    val re = FrameStats.rowEnergy(gray, previous)
                    columns = accumulate(columns, ce)
                    rows = accumulate(rows, re)
                    if (!thumbnailSaved && thumbnailOut != null && t >= minOf(1.0, video.duration / 3)) {
                        saveThumbnail(bitmap, thumbnailOut)
                        thumbnailSaved = true
                    }
                    previous = gray
                    bitmap.recycle()
                }
                index++
                onProgress(0.7 * index / count)
            }
            if (!thumbnailSaved && thumbnailOut != null) {
                frameAt(mmr, minOf(0.5, video.duration / 2), video)?.let { saveThumbnail(it, thumbnailOut); it.recycle() }
            }
        } finally {
            runCatching { mmr.release() }
        }

        var audioTimes = emptyList<Double>()
        var rms = emptyList<Double>()
        var peak = emptyList<Double>()
        var speech = emptyList<com.meera.edits.domain.model.TimeRange>()
        if (video.hasAudio) {
            val pcm = runCatching { audio.decodeMono16k(uri) { onProgress(0.7 + 0.25 * it) } }.getOrNull()
            if (pcm != null && pcm.isNotEmpty()) {
                val levels = levelsPerWindow(pcm, SpeechDetector.SAMPLE_RATE, 0.5)
                audioTimes = levels.first
                rms = levels.second
                peak = levels.third
                speech = SpeechDetector.detect(pcm)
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

    private fun saveThumbnail(bitmap: Bitmap, out: File) {
        runCatching {
            // A thumbnail at roughly 480 px wide is read back from the same keyframe later by the UI only when missing.
            FileOutputStream(out).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        }
    }

    /** Larger thumbnail for the review cards, taken once per source. */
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

        /** RMS and peak in dBFS per window of [windowSeconds] (features.js measureAudio). */
        fun levelsPerWindow(pcm: FloatArray, sampleRate: Int, windowSeconds: Double): Triple<List<Double>, List<Double>, List<Double>> {
            val n = maxOf(1, (sampleRate * windowSeconds).toInt())
            val times = ArrayList<Double>()
            val rms = ArrayList<Double>()
            val peak = ArrayList<Double>()
            var offset = 0
            while (offset < pcm.size) {
                val end = minOf(pcm.size, offset + n)
                var sum = 0.0
                var p = 0.0
                for (i in offset until end) {
                    val v = pcm[i].toDouble()
                    sum += v * v
                    if (kotlin.math.abs(v) > p) p = kotlin.math.abs(v)
                }
                val r = kotlin.math.sqrt(sum / (end - offset))
                times += Math.round(offset.toDouble() / sampleRate * 1000) / 1000.0
                rms += if (r > 1e-6) round2(20 * log10(r)) else -120.0
                peak += if (p > 1e-6) round2(20 * log10(p)) else -120.0
                offset = end
            }
            return Triple(times, rms, peak)
        }
    }
}
