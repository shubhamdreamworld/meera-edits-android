package com.meera.edits.engine

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.meera.edits.data.media.AacEncoder
import com.meera.edits.domain.model.Brief
import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.MusicChoice
import com.meera.edits.domain.model.TimeRange
import com.meera.edits.domain.music.Ducking
import com.meera.edits.domain.music.MusicGenerator
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The music for one variant as items of an audio-only Media3 sequence, each carrying a
 * [DuckingAudioProcessor] that applies base volume (render.js: 0.16 for the generated bed,
 * 0.12 for a song), fade-in (1.2 s, or 0.25 s when the bed carries a beat), a 2 s fade-out
 * and the speech ducking envelope. The generated bed is streamed straight into an AAC file;
 * a song is used in place, repeated (stream_loop) or clipped to the timeline length. The
 * sequence is kept 50 ms shorter than the video so the composition ends with the picture.
 */
@Singleton
class MusicTrackBuilder @Inject constructor(@ApplicationContext private val context: Context, private val encoder: AacEncoder) {

    data class MusicItem(val uri: Uri, val startSeconds: Double, val endSeconds: Double, val offsetSeconds: Double)

    data class Track(val items: List<MusicItem>, val blocks: List<TimeRange>, val baseVolume: Double, val fadeIn: Double, val totalSeconds: Double, val bpm: Double, val description: String, val tempFile: File?) {
        fun gainAt(t: Double): Double = Ducking.trackGain(blocks, t, baseVolume, fadeIn, totalSeconds)
    }

    suspend fun build(brief: Brief, timeline: List<Clip>, bpm: Double, seed: Long, bedFile: File): Track? {
        if (brief.music == MusicChoice.NONE || timeline.isEmpty()) return null
        val total = timeline.sumOf { it.duration }
        val musicEnd = maxOf(0.5, total - 0.05)
        val blocks = if (brief.duckMusic) Ducking.buildBlocks(timeline) else emptyList()

        if (brief.music == MusicChoice.SONG) {
            val uri = brief.songUri?.let { Uri.parse(it) }
            val songSeconds = uri?.let { durationOf(it) } ?: 0.0
            if (uri != null && songSeconds > 0.5) {
                val items = ArrayList<MusicItem>()
                var offset = 0.0
                while (offset < musicEnd - 0.01) {
                    val length = minOf(songSeconds, musicEnd - offset)
                    items += MusicItem(uri, 0.0, length, offset)
                    offset += length
                }
                return Track(items, blocks, 0.12, 1.2, total, 0.0, "your song", null)
            }
            // The song could not be read: fall back to the bed rather than lose the music.
        }
        val key = generateBed(seed, bpm, musicEnd, bedFile)
        val fadeIn = if (bpm > 0) 0.25 else 1.2
        val description = "generated bed in $key" + (if (bpm > 0) " at ${bpm.toInt()} BPM" else "") + (if (brief.music == MusicChoice.SONG) "; the chosen song could not be read" else "")
        return Track(listOf(MusicItem(Uri.fromFile(bedFile), 0.0, musicEnd, 0.0)), blocks, 0.16, fadeIn, total, bpm, description, bedFile)
    }

    /** Streams the bed into an AAC file; returns the key it was written in. */
    fun generateBed(seed: Long, bpm: Double, seconds: Double, out: File): String {
        val sampleRate = 48_000
        val synth = MusicGenerator(seed, sampleRate).synth(bpm)
        val frames = (seconds * sampleRate).toLong()
        encoder.encodeStreaming(out, 2, sampleRate, frames) { buffer, _, count -> synth.fill(buffer, count) }
        return synth.key
    }

    private fun durationOf(uri: Uri): Double? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(context, uri)
            if (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != "yes") null
            else (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
        } catch (e: Exception) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }
}
