package com.meera.edits

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.meera.edits.data.media.AudioDecoder
import com.meera.edits.data.media.FeatureExtractor
import com.meera.edits.domain.music.MusicGenerator
import com.meera.edits.domain.speech.SpeechDetector
import com.meera.edits.engine.DuckingAudioProcessor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/** The streaming paths must give the same answers as the whole-buffer ones they replaced. */
class StreamingTest {

    @Test
    fun chunkFeaturesAreIdenticalWhetherFedWholeOrInBlocks() {
        val rnd = Random(1)
        val signal = FloatArray(16_000 * 3) { (0.3 * sin(2 * PI * 440 * it / 16_000) + rnd.nextDouble(-0.05, 0.05)).toFloat() }
        val whole = SpeechDetector.chunkFeatures(signal)
        val acc = SpeechDetector.FeatureAccumulator()
        var pos = 0
        val blockSizes = intArrayOf(1000, 37, 4096, 512, 1)
        var k = 0
        while (pos < signal.size) {
            val n = minOf(blockSizes[k % blockSizes.size], signal.size - pos)
            acc.push(signal.copyOfRange(pos, pos + n))
            pos += n
            k++
        }
        val streamed = acc.finish()
        assertEquals(whole.size, streamed.size)
        for (i in whole.indices) {
            assertEquals(whole[i].rms, streamed[i].rms, 1e-9)
            assertEquals(whole[i].zcr, streamed[i].zcr, 1e-9)
            assertEquals(whole[i].bandRatio, streamed[i].bandRatio, 1e-9)
            assertEquals(whole[i].flatness, streamed[i].flatness, 1e-9)
        }
        assertEquals(signal.size.toLong(), acc.totalSamples)
    }

    @Test
    fun levelMeterMatchesWindowArithmetic() {
        val sr = 16_000
        val pcm = FloatArray(sr * 2) { if (it < sr) 0.1f else 0.5f }
        val meter = FeatureExtractor.LevelMeter(sr, 0.5)
        meter.push(pcm.copyOfRange(0, 7000))
        meter.push(pcm.copyOfRange(7000, pcm.size))
        meter.finish()
        assertEquals(4, meter.rms.size)
        assertEquals(listOf(0.0, 0.5, 1.0, 1.5), meter.times)
        assertEquals(-20.0, meter.rms[0], 0.01)
        assertEquals(-6.02, meter.rms[3], 0.01)
        assertEquals(-6.02, meter.peak[2], 0.01)
    }

    @Test
    fun resamplerDownmixesAndKeepsPhaseAcrossBlocks() {
        val inRate = 48_000
        val seconds = 1.0
        val frames = (inRate * seconds).toInt()
        // Stereo: left = 1 kHz sine, right = silence → mono = half amplitude sine.
        val stereo = FloatArray(frames * 2) { i -> if (i % 2 == 0) sin(2 * PI * 1000 * (i / 2) / inRate).toFloat() else 0f }
        val r = AudioDecoder.Mono16kResampler(inRate, 2)
        val out = ArrayList<Float>()
        var pos = 0
        while (pos < frames) {
            val n = minOf(1234, frames - pos)
            out += r.push(stereo.copyOfRange(pos * 2, (pos + n) * 2), n).toList()
            pos += n
        }
        assertEquals(16_000.0, out.size.toDouble(), 3.0)
        // Compare with the ideal 16 kHz sine at half amplitude; linear interpolation at 1 kHz is close.
        var err = 0.0
        for (i in 100 until out.size - 100) err += abs(out[i] - 0.5 * sin(2 * PI * 1000 * i / 16_000))
        assertTrue("mean error ${err / out.size}", err / out.size < 0.03)
    }

    @Test
    fun duckingProcessorAppliesTheGainCurveToPcm16() {
        val p = DuckingAudioProcessor(offsetSeconds = 0.0) { t -> if (t < 1.0) 1.0 else 0.5 }
        val format = p.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        assertEquals(48_000, format.sampleRate)
        p.flush()
        // 2 seconds of a constant 10000 in both channels, queued in two uneven blocks.
        val frames = 96_000
        val input = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames * 2) input.putShort(10_000)
        input.flip()
        val collected = ArrayList<Short>()
        fun drain() { val o = p.output; while (o.hasRemaining()) collected += o.short }
        val first = input.duplicate().order(ByteOrder.nativeOrder()); first.limit(30_000 * 4)
        p.queueInput(first); drain()
        val second = input.duplicate().order(ByteOrder.nativeOrder()); second.position(30_000 * 4)
        p.queueInput(second); drain()
        assertEquals(frames * 2, collected.size)
        assertEquals(10_000.toShort(), collected[0])
        assertEquals(10_000.toShort(), collected[(47_000 * 2)])
        assertEquals(5_000.toShort(), collected[(49_000 * 2) + 1])
        assertEquals(5_000.toShort(), collected.last())
    }

    @Test
    fun duckingProcessorOffsetShiftsTheClock() {
        val p = DuckingAudioProcessor(offsetSeconds = 10.0) { t -> if (t >= 10.5) 0.0 else 1.0 }
        p.configure(AudioProcessor.AudioFormat(8_000, 1, C.ENCODING_PCM_16BIT))
        p.flush()
        val input = ByteBuffer.allocateDirect(8_000 * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until 8_000) input.putShort(1000)
        input.flip()
        p.queueInput(input)
        val o = p.output
        val values = ShortArray(8_000) { o.short }
        assertEquals(1000.toShort(), values[100])
        assertEquals(0.toShort(), values[4_600])
    }

    @Test
    fun streamedSynthEqualsWholeRender() {
        val gen = MusicGenerator(99L, 48_000)
        val whole = gen.render(2.0, bpm = 110.0).pcm
        val synth = gen.synth(110.0)
        val streamed = FloatArray(whole.size)
        var frame = 0
        val sizes = intArrayOf(1024, 4096, 333)
        var k = 0
        while (frame < whole.size / 2) {
            val n = minOf(sizes[k % sizes.size], whole.size / 2 - frame)
            val block = FloatArray(n * 2)
            synth.fill(block, n)
            System.arraycopy(block, 0, streamed, frame * 2, n * 2)
            frame += n; k++
        }
        assertArrayEquals(whole, streamed, 1e-6f)
    }
}
