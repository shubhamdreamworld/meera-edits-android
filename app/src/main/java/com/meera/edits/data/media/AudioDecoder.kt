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

/**
 * Decodes the first audio track of a Uri through MediaCodec and streams float PCM to a sink,
 * so an hour-long clip never has to sit in memory. [streamMono16k] adds downmix + resampling
 * to the 16 kHz mono the analysis wants.
 */
@Singleton
class AudioDecoder @Inject constructor(@ApplicationContext private val context: Context) {

    /** Downmix to mono and resample to [outRate] with linear interpolation, keeping phase across calls. */
    class Mono16kResampler(private val inputRate: Int, private val channels: Int, private val outRate: Int = 16_000) {
        private val ratio = inputRate.toDouble() / outRate
        private var carry = 0f
        private var hasCarry = false
        private var pos = 0.0 // position in input mono samples; sample -1 is the carry

        fun push(pcm: FloatArray, frames: Int): FloatArray {
            if (frames <= 0) return FloatArray(0)
            val mono = FloatArray(frames)
            for (i in 0 until frames) {
                var s = 0f
                for (c in 0 until channels) s += pcm[i * channels + c]
                mono[i] = s / channels
            }
            if (inputRate == outRate) return mono
            val out = ArrayList<Float>((frames / ratio).toInt() + 2)
            // Output sample k sits at input position pos_k; we have samples -1 (carry) .. frames-1.
            while (pos <= frames - 1 + 1e-9) {
                val i0 = Math.floor(pos).toInt()
                val frac = (pos - i0).toFloat()
                val a = if (i0 < 0) (if (hasCarry) carry else mono[0]) else mono[minOf(i0, frames - 1)]
                val b = mono[minOf(i0 + 1, frames - 1)]
                out += a * (1 - frac) + b * frac
                pos += ratio
            }
            pos -= frames
            carry = mono[frames - 1]
            hasCarry = true
            return out.toFloatArray()
        }
    }

    suspend fun streamMono16k(uri: Uri, onProgress: (Double) -> Unit = {}, sink: (FloatArray) -> Unit): Boolean {
        var resampler: Mono16kResampler? = null
        return decode(uri, onProgress) { pcm, channels, sampleRate ->
            val r = resampler?.takeIf { true } ?: Mono16kResampler(sampleRate, channels).also { resampler = it }
            val mono = r.push(pcm, pcm.size / channels)
            if (mono.isNotEmpty()) sink(mono)
        }
    }

    /**
     * Streams decoded PCM as interleaved floats. Returns false when the Uri has no audio track or
     * cannot be decoded. The sink is called on the calling thread with (pcm, channels, sampleRate);
     * channels and sampleRate may change once at the start if the codec reports a new format.
     */
    suspend fun decode(uri: Uri, onProgress: (Double) -> Unit, maxSeconds: Double = Double.POSITIVE_INFINITY, sink: (FloatArray, Int, Int) -> Unit): Boolean {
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
            if (track < 0 || format == null) return false
            extractor.selectTrack(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return false
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var pcmEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING) else android.media.AudioFormat.ENCODING_PCM_16BIT
            var totalFrames = 0L
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var lastProgress = 0.0
            var idleRounds = 0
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
                        idleRounds = 0
                        val buf = codec.getOutputBuffer(outIndex)
                        if (buf != null && info.size > 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            val floats = toFloats(buf, pcmEncoding)
                            totalFrames += floats.size / maxOf(1, channels)
                            sink(floats, maxOf(1, channels), sampleRate)
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        if (durationUs > 0 && info.presentationTimeUs > 0) {
                            val p = (info.presentationTimeUs.toDouble() / durationUs).coerceIn(0.0, 1.0)
                            if (p - lastProgress > 0.02) { lastProgress = p; onProgress(p) }
                        }
                        if (maxSeconds.isFinite() && totalFrames >= (maxSeconds * sampleRate).toLong()) outputDone = true
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) pcmEncoding = f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                    else -> {
                        // A decoder that never produces output after EOS: give up instead of spinning forever.
                        if (inputDone && ++idleRounds > 500) outputDone = true
                    }
                }
            }
            return totalFrames > 0
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return false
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
}
