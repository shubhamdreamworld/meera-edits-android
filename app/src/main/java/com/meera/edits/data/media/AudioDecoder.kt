package com.meera.edits.data.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/** Decodes the first audio track of a Uri to float PCM through MediaCodec; mono 16 kHz for analysis, stereo at any rate for music. */
@Singleton
class AudioDecoder @Inject constructor(@ApplicationContext private val context: Context) {

    data class Decoded(val pcm: FloatArray, val channels: Int, val sampleRate: Int)

    suspend fun decodeMono16k(uri: Uri, onProgress: (Double) -> Unit = {}): FloatArray {
        val d = decode(uri, onProgress) ?: return FloatArray(0)
        val mono = downmix(d.pcm, d.channels)
        return resample(mono, d.sampleRate, 16_000)
    }

    /** Stereo float PCM at [targetRate], for a user-supplied song. */
    suspend fun decodeStereo(uri: Uri, targetRate: Int, maxSeconds: Double, onProgress: (Double) -> Unit = {}): FloatArray? {
        val d = decode(uri, onProgress, maxSeconds) ?: return null
        val left: FloatArray
        val right: FloatArray
        if (d.channels == 1) { left = d.pcm; right = d.pcm } else {
            val frames = d.pcm.size / d.channels
            left = FloatArray(frames) { d.pcm[it * d.channels] }
            right = FloatArray(frames) { d.pcm[it * d.channels + 1] }
        }
        val l = resample(left, d.sampleRate, targetRate)
        val r = resample(right, d.sampleRate, targetRate)
        val out = FloatArray(l.size * 2)
        for (i in l.indices) { out[i * 2] = l[i]; out[i * 2 + 1] = r[i] }
        return out
    }

    suspend fun decode(uri: Uri, onProgress: (Double) -> Unit, maxSeconds: Double = Double.POSITIVE_INFINITY): Decoded? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; format = f; break }
            }
            if (track < 0 || format == null) return null
            extractor.selectTrack(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var pcmEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING) else android.media.AudioFormat.ENCODING_PCM_16BIT
            val chunks = ArrayList<FloatArray>()
            var totalFrames = 0L
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            val maxFrames = if (maxSeconds.isFinite()) (maxSeconds * sampleRate).toLong() else Long.MAX_VALUE
            var lastProgress = 0.0
            while (!outputDone) {
                coroutineContext.ensureActive()
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buf = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIndex >= 0 -> {
                        val buf = codec.getOutputBuffer(outIndex)
                        if (buf != null && info.size > 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            val floats = toFloats(buf, pcmEncoding)
                            chunks += floats
                            totalFrames += floats.size / maxOf(1, channels)
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        if (durationUs > 0 && info.presentationTimeUs > 0) {
                            val p = (info.presentationTimeUs.toDouble() / durationUs).coerceIn(0.0, 1.0)
                            if (p - lastProgress > 0.02) { lastProgress = p; onProgress(p) }
                        }
                        if (totalFrames >= maxFrames) outputDone = true
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) pcmEncoding = f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                }
            }
            val total = chunks.sumOf { it.size }
            val pcm = FloatArray(total)
            var pos = 0
            for (c in chunks) { System.arraycopy(c, 0, pcm, pos, c.size); pos += c.size }
            return Decoded(pcm, maxOf(1, channels), sampleRate)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun toFloats(buf: ByteBuffer, encoding: Int): FloatArray {
        val bb = buf.order(ByteOrder.nativeOrder())
        return when (encoding) {
            android.media.AudioFormat.ENCODING_PCM_FLOAT -> {
                val fb = bb.asFloatBuffer()
                FloatArray(fb.remaining()).also { fb.get(it) }
            }
            android.media.AudioFormat.ENCODING_PCM_8BIT -> FloatArray(bb.remaining()) { ((bb.get().toInt() and 0xff) - 128) / 128f }
            else -> {
                val sb = bb.asShortBuffer()
                FloatArray(sb.remaining()) { sb.get() / 32768f }
            }
        }
    }

    companion object {
        fun downmix(pcm: FloatArray, channels: Int): FloatArray {
            if (channels <= 1) return pcm
            val frames = pcm.size / channels
            val out = FloatArray(frames)
            for (i in 0 until frames) {
                var s = 0f
                for (c in 0 until channels) s += pcm[i * channels + c]
                out[i] = s / channels
            }
            return out
        }

        /** Linear interpolation resampler; after a 4-tap box average when decimating heavily, which is enough for level and speech features. */
        fun resample(input: FloatArray, from: Int, to: Int): FloatArray {
            if (from == to || input.isEmpty()) return input
            var src = input
            var rate = from
            if (from > to * 2) {
                val factor = from / to
                val n = input.size / factor
                val boxed = FloatArray(n)
                for (i in 0 until n) {
                    var s = 0f
                    for (k in 0 until factor) s += input[i * factor + k]
                    boxed[i] = s / factor
                }
                src = boxed
                rate = from / factor
                if (rate == to) return boxed
            }
            val outLen = (src.size.toLong() * to / rate).toInt()
            val out = FloatArray(outLen)
            val ratio = rate.toDouble() / to
            for (i in 0 until outLen) {
                val pos = i * ratio
                val i0 = pos.toInt()
                val i1 = minOf(src.size - 1, i0 + 1)
                val frac = (pos - i0).toFloat()
                out[i] = src[minOf(i0, src.size - 1)] * (1 - frac) + src[i1] * frac
            }
            return out
        }
    }
}
