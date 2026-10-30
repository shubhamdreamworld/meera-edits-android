package com.meera.edits.engine

import android.net.Uri
import com.meera.edits.data.media.AacEncoder
import com.meera.edits.data.media.AudioDecoder
import com.meera.edits.domain.model.Brief
import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.MusicChoice
import com.meera.edits.domain.music.Ducking
import com.meera.edits.domain.music.MusicGenerator
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One finished music track per variant: the generated bed (render.js addAmbientAudio: base
 * volume 0.16, 1.2 s fade-in or 0.25 s when it carries a beat) or the user's song (mixMusic:
 * base volume 0.12, 1.2 s fade-in), looped or cut to the timeline length, ducked under speech
 * and faded out over the last 2 s, then encoded to AAC. Media3 mixes it with the clip audio.
 */
@Singleton
class MusicTrackBuilder @Inject constructor(private val decoder: AudioDecoder, private val encoder: AacEncoder) {

    data class Track(val file: File, val durationSeconds: Double, val bpm: Double, val description: String)

    suspend fun build(brief: Brief, timeline: List<Clip>, bpm: Double, seed: Long, out: File): Track? {
        if (brief.music == MusicChoice.NONE || timeline.isEmpty()) return null
        val total = timeline.sumOf { it.duration }
        val sampleRate = 48_000
        val blocks = if (brief.duckMusic) Ducking.buildBlocks(timeline) else emptyList()
        val pcm: FloatArray
        val baseVolume: Double
        val fadeIn: Double
        val description: String
        when (brief.music) {
            MusicChoice.SONG -> {
                val uri = brief.songUri?.let { Uri.parse(it) }
                val song = uri?.let { decoder.decodeStereo(it, sampleRate, maxSeconds = total + 1) }
                if (song == null || song.isEmpty()) {
                    // The song could not be read: fall back to the bed rather than lose the music.
                    val gen = MusicGenerator(seed, sampleRate).render(total, bpm)
                    pcm = gen.pcm; baseVolume = 0.16; fadeIn = if (bpm > 0) 0.25 else 1.2
                    description = "generated bed (${gen.key}); the chosen song could not be read"
                } else {
                    pcm = loopOrCut(song, 2, sampleRate, total)
                    baseVolume = 0.12; fadeIn = 1.2
                    description = "your song"
                }
            }
            else -> {
                val gen = MusicGenerator(seed, sampleRate).render(total, bpm)
                pcm = gen.pcm; baseVolume = 0.16; fadeIn = if (bpm > 0) 0.25 else 1.2
                description = "generated bed in ${gen.key}" + if (bpm > 0) " at ${bpm.toInt()} BPM" else ""
            }
        }
        Ducking.applyToPcm(pcm, 2, sampleRate, blocks, baseVolume, fadeIn, total)
        encoder.encode(pcm, 2, sampleRate, out)
        return Track(out, total, bpm, description)
    }

    companion object {
        /** Repeat (stream_loop -1) or truncate interleaved PCM to exactly [seconds]. */
        fun loopOrCut(pcm: FloatArray, channels: Int, sampleRate: Int, seconds: Double): FloatArray {
            val wanted = maxOf(1, (seconds * sampleRate).toInt()) * channels
            if (pcm.isEmpty()) return FloatArray(wanted)
            val out = FloatArray(wanted)
            var pos = 0
            while (pos < wanted) {
                val n = minOf(pcm.size, wanted - pos)
                System.arraycopy(pcm, 0, out, pos, n)
                pos += n
            }
            return out
        }
    }
}
