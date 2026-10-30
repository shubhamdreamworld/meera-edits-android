package com.meera.edits.data.media

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Float PCM to an AAC-LC .m4a through MediaCodec + MediaMuxer. The streaming form pulls
 * blocks from a producer, so a thirty-minute bed is encoded without ever being held whole.
 */
@Singleton
class AacEncoder @Inject constructor() {

    /** Convenience for a buffer already in memory (tests, self-test). */
    fun encode(pcm: FloatArray, channels: Int, sampleRate: Int, out: File, bitrate: Int = 160_000) {
        val frames = pcm.size / channels
        encodeStreaming(out, channels, sampleRate, frames.toLong(), bitrate) { buffer, startFrame, count ->
            System.arraycopy(pcm, (startFrame * channels).toInt(), buffer, 0, count * channels)
        }
    }

    /**
     * [fill] writes `count` interleaved frames starting at `startFrame` into the buffer
     * (buffer.size >= count * channels).
     */
    fun encodeStreaming(out: File, channels: Int, sampleRate: Int, totalFrames: Long, bitrate: Int = 160_000, fill: (FloatArray, Long, Int) -> Unit) {
        if (out.exists()) out.delete()
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384 * 2)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        var muxerStarted = false
        var scratch = FloatArray(0)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var frame = 0L
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buf = codec.getInputBuffer(inIndex)!!
                        buf.clear()
                        val capacityFrames = buf.capacity() / 2 / channels
                        val n = minOf(capacityFrames.toLong(), totalFrames - frame).toInt()
                        if (n <= 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, frame * 1_000_000 / sampleRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            if (scratch.size < n * channels) scratch = FloatArray(n * channels)
                            fill(scratch, frame, n)
                            val sb = buf.order(ByteOrder.nativeOrder()).asShortBuffer()
                            for (i in 0 until n * channels) {
                                val v = (scratch[i] * 32767f).coerceIn(-32768f, 32767f)
                                sb.put(v.toInt().toShort())
                            }
                            codec.queueInputBuffer(inIndex, 0, n * channels * 2, frame * 1_000_000 / sampleRate, 0)
                            frame += n
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    outIndex >= 0 -> {
                        val buf: ByteBuffer = codec.getOutputBuffer(outIndex)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && muxerStarted) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buf, info)
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }
}
