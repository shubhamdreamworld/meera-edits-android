package com.meera.edits.engine

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/**
 * Applies a time-varying gain to a music item inside the Media3 audio graph: base volume,
 * fade in/out and the speech ducking envelope, recomputed every 512 frames (about 10.7 ms at
 * 48 kHz, the step the Windows graph pins the envelope to). [gainAt] takes seconds on the
 * finished video's clock; [offsetSeconds] is where this item starts on that clock.
 */
@UnstableApi
class DuckingAudioProcessor(private val offsetSeconds: Double, private val gainAt: (Double) -> Double) : BaseAudioProcessor() {

    private var framesProcessed = 0L
    private var sampleRate = 48_000
    private var channels = 2
    private var encoding = C.ENCODING_PCM_16BIT

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRate = inputAudioFormat.sampleRate
        channels = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytesPerSample = if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        val frameBytes = bytesPerSample * channels
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val out = replaceOutputBuffer(remaining)
        var frameInBlock = 0
        var gain = gainAt(offsetSeconds + framesProcessed.toDouble() / sampleRate).toFloat()
        var pos = inputBuffer.position()
        val end = inputBuffer.limit()
        while (pos + frameBytes <= end) {
            if (frameInBlock == 0) gain = gainAt(offsetSeconds + framesProcessed.toDouble() / sampleRate).toFloat()
            for (c in 0 until channels) {
                if (encoding == C.ENCODING_PCM_FLOAT) {
                    out.putFloat(inputBuffer.getFloat(pos) * gain)
                } else {
                    val v = (inputBuffer.getShort(pos) * gain).toInt().coerceIn(-32768, 32767)
                    out.putShort(v.toShort())
                }
                pos += bytesPerSample
            }
            framesProcessed++
            frameInBlock = (frameInBlock + 1) % 512
        }
        // Any trailing partial frame is passed through untouched.
        while (pos < end) { out.put(inputBuffer.get(pos)); pos++ }
        inputBuffer.position(end)
        out.flip()
    }

    override fun onFlush() {
        framesProcessed = 0
    }

    override fun onReset() {
        framesProcessed = 0
    }
}
