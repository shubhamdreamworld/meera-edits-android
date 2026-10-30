package com.meera.edits.domain.music

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * A peaceful ambient bed made on the phone: a slow chord progression in a gentle scale played
 * by detuned sine/triangle pads with soft envelopes, a sparse arpeggio of sine plucks, a
 * light Schroeder reverb, and, when a tempo is asked for (a Reel), the same soft 90 Hz thud
 * and noise tick on every beat as the Windows bed (render.js ambientSourceExpression), so the
 * cuts have something to land on. Deterministic from a seed.
 */
class MusicGenerator(private val seed: Long, val sampleRate: Int = 48_000) {

    data class Result(val pcm: FloatArray, val channels: Int, val sampleRate: Int, val bpm: Double, val key: String)

    private class Comb(size: Int, private val feedback: Double, private val damp: Double) {
        private val buf = DoubleArray(size)
        private var idx = 0
        private var store = 0.0
        fun process(x: Double): Double {
            val out = buf[idx]
            store = out * (1 - damp) + store * damp
            buf[idx] = x + store * feedback
            idx = (idx + 1) % buf.size
            return out
        }
    }

    private class AllPass(size: Int, private val feedback: Double) {
        private val buf = DoubleArray(size)
        private var idx = 0
        fun process(x: Double): Double {
            val bufOut = buf[idx]
            val out = -x + bufOut
            buf[idx] = x + bufOut * feedback
            idx = (idx + 1) % buf.size
            return out
        }
    }

    private class Reverb(sampleRate: Int, seedShift: Int) {
        private val scale = sampleRate / 44_100.0
        private val combs = intArrayOf(1116, 1188, 1277, 1356).map { Comb((it * scale).toInt() + seedShift, 0.82, 0.3) }
        private val allpasses = intArrayOf(556, 441).map { AllPass((it * scale).toInt() + seedShift / 2, 0.5) }
        fun process(x: Double): Double {
            var sum = 0.0
            for (c in combs) sum += c.process(x)
            var out = sum / combs.size
            for (a in allpasses) out = a.process(out)
            return out
        }
    }

    companion object {
        /** Scale degrees in semitones. All gentle; no minor seconds against the root. */
        val SCALES: Map<String, IntArray> = linkedMapOf(
            "major pentatonic" to intArrayOf(0, 2, 4, 7, 9),
            "major" to intArrayOf(0, 2, 4, 5, 7, 9, 11),
            "dorian" to intArrayOf(0, 2, 3, 5, 7, 9, 10),
            "lydian" to intArrayOf(0, 2, 4, 6, 7, 9, 11),
        )
        private val KEY_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

        /** Four-chord progressions as scale-degree roots (0-based), each held for two bars. */
        private val PROGRESSIONS = arrayOf(
            intArrayOf(0, 3, 4, 0),
            intArrayOf(0, 5, 3, 4),
            intArrayOf(0, 4, 5, 3),
            intArrayOf(3, 0, 4, 0),
        )

        fun midiToHz(midi: Double): Double = 440.0 * 2.0.pow((midi - 69) / 12)
    }

    /**
     * Render [durationSeconds] of stereo bed at about -18 dBFS RMS before the mix gain. [bpm]
     * = 0 gives the beatless drone (slow 0.07 Hz breathing like the Windows bed); otherwise the
     * arpeggio and pulses sit on the tempo grid.
     */
    fun render(durationSeconds: Double, bpm: Double = 0.0): Result {
        val rnd = Random(seed)
        val scaleName = SCALES.keys.elementAt(rnd.nextInt(SCALES.size))
        val scale = SCALES.getValue(scaleName)
        val rootMidi = 48 + rnd.nextInt(12) // C3..B3
        val progression = PROGRESSIONS[rnd.nextInt(PROGRESSIONS.size)]
        val keyName = "${KEY_NAMES[rootMidi % 12]} $scaleName"
        val frames = maxOf(1, (durationSeconds * sampleRate).toInt())
        val out = FloatArray(frames * 2)

        val effectiveBpm = if (bpm in 40.0..200.0) bpm else 0.0
        val beatSeconds = if (effectiveBpm > 0) 60 / effectiveBpm else 0.75
        val barSeconds = beatSeconds * 4
        val chordSeconds = barSeconds * 2

        fun degreeMidi(degree: Int, octave: Int = 0): Double {
            val size = scale.size
            val oct = floor(degree.toDouble() / size).toInt() + octave
            val step = ((degree % size) + size) % size
            return (rootMidi + scale[step] + 12 * oct).toDouble()
        }

        // Pad voices per chord: root, third, fifth (scale degrees 0, 2, 4 from the chord root) plus the root an octave up.
        val padLevel = 0.11
        val arpLevel = 0.07
        val detune = 1.0 + rnd.nextDouble(0.0015, 0.0035)
        val breathHz = 0.07
        val lfoPhase = rnd.nextDouble(0.0, 2 * PI)

        // Arpeggio pattern (which chord tone on which eighth), chosen once per piece.
        val arpPattern = IntArray(8) { rnd.nextInt(5) }
        val arpDensity = if (effectiveBpm > 0) 0.75 else 0.35
        val arpGate = BooleanArray(8) { rnd.nextDouble() < arpDensity }

        val reverbL = Reverb(sampleRate, rnd.nextInt(0, 23))
        val reverbR = Reverb(sampleRate, rnd.nextInt(23, 47))
        val dry = DoubleArray(2)

        val phases = DoubleArray(8)
        var lastChordIndex = -1
        var chordTones = DoubleArray(0)
        var chordStartSec = 0.0
        val noise = Random(seed xor 0x5bd1e995)

        for (i in 0 until frames) {
            val t = i.toDouble() / sampleRate
            val chordIndex = (t / chordSeconds).toInt() % progression.size
            if (chordIndex != lastChordIndex) {
                lastChordIndex = chordIndex
                chordStartSec = floor(t / chordSeconds) * chordSeconds
                val root = progression[chordIndex]
                chordTones = doubleArrayOf(
                    midiToHz(degreeMidi(root)),
                    midiToHz(degreeMidi(root + 2)),
                    midiToHz(degreeMidi(root + 4)),
                    midiToHz(degreeMidi(root, 1)),
                )
            }
            val sinceChord = t - chordStartSec
            // Pad envelope: 1.5 s attack, held, 1.5 s release into the next chord, overlapping softly.
            val attack = minOf(1.0, sinceChord / 1.5)
            val release = minOf(1.0, (chordSeconds - sinceChord) / 1.5)
            val env = minOf(attack, maxOf(0.25, release))
            val breath = 0.72 + 0.28 * sin(2 * PI * breathHz * t + lfoPhase)

            var padL = 0.0
            var padR = 0.0
            for ((v, hz) in chordTones.withIndex()) {
                val w = 2 * PI * hz / sampleRate
                phases[v] += w
                phases[v + 4] += w * detune
                val a = sin(phases[v])
                // Triangle-ish partner for a little warmth.
                val tri = 2 / PI * kotlin.math.asin(sin(phases[v + 4]))
                val level = padLevel * (1.0 - v * 0.18)
                padL += (a * 0.7 + tri * 0.3) * level
                padR += (a * 0.3 + tri * 0.7) * level
            }
            padL *= env * breath
            padR *= env * breath

            // Arpeggio: a pluck on eighth notes; sine with a 0.6 s exponential decay.
            val eighth = beatSeconds / 2
            val slot = floor(t / eighth).toInt()
            val slotStart = slot * eighth
            val within = t - slotStart
            var arp = 0.0
            if (arpGate[slot % 8] && chordTones.isNotEmpty()) {
                val tone = chordTones[arpPattern[slot % 8] % chordTones.size] * 2
                arp = sin(2 * PI * tone * within) * exp(-within / 0.6) * arpLevel * minOf(1.0, within / 0.004)
            }

            // Beat pulses, only when a tempo was asked for.
            var pulse = 0.0
            if (effectiveBpm > 0) {
                val inBeat = t % beatSeconds
                val kick = (sin(2 * PI * 90 * t) * 0.5 + sin(2 * PI * 180 * t) * 0.18) * exp(-14 * inBeat)
                val tick = (noise.nextDouble() - 0.5) * 0.25 * exp(-45 * inBeat)
                pulse = (kick + tick) * 0.35
            }

            dry[0] = padL + arp * 0.9 + pulse
            dry[1] = padR + arp * 1.1 + pulse
            val wetL = reverbL.process(dry[0] * 0.5)
            val wetR = reverbR.process(dry[1] * 0.5)
            out[i * 2] = (dry[0] + wetL * 0.35).toFloat()
            out[i * 2 + 1] = (dry[1] + wetR * 0.35).toFloat()
        }

        // Normalise to -18 dBFS RMS and keep peaks under 0.95.
        var sum = 0.0
        var peak = 0f
        for (v in out) { sum += v * v; if (abs(v) > peak) peak = abs(v) }
        val rms = kotlin.math.sqrt(sum / out.size)
        val targetRms = 10.0.pow(-18.0 / 20)
        var gain = if (rms > 1e-9) targetRms / rms else 1.0
        if (peak * gain > 0.95) gain = 0.95 / peak
        for (i in out.indices) out[i] = (out[i] * gain).toFloat()
        return Result(out, 2, sampleRate, effectiveBpm, keyName)
    }
}
