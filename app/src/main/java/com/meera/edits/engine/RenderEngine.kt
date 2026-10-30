package com.meera.edits.engine

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.GaussianBlurWithFrameOverlaid
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.FitMode
import com.meera.edits.domain.render.Variants
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Media3 Transformer render of one variant: a sequence of clipped MediaItems with per-clip
 * crop/scale/blur effects, mixed with an optional looping audio-only music sequence, encoded
 * to H.264 + AAC. Hard cuts between clips (Transformer has no cross-fade), like the Windows
 * app's fast-concat path.
 */
@UnstableApi
@Singleton
class RenderEngine @Inject constructor(@ApplicationContext private val context: Context) {

    class RenderFailed(message: String, cause: Throwable? = null) : Exception(message, cause)

    data class Plan(
        val clips: List<Clip>,
        val output: Variants.OutputSize,
        val fitMode: FitMode,
        val music: MusicTrackBuilder.Track?,
        val outFile: File,
    )

    private val thread = HandlerThread("meera-render").apply { start() }
    private val handler = Handler(thread.looper)

    fun effectsFor(clip: Clip, output: Variants.OutputSize, fitMode: FitMode): List<Effect> {
        val fit = Variants.fitFor(clip, output, fitMode)
        val list = ArrayList<Effect>()
        when (fit) {
            Variants.Fit.Scale -> Unit
            is Variants.Fit.Crop -> list += Crop(fit.crop.left, fit.crop.right, fit.crop.bottom, fit.crop.top)
            is Variants.Fit.Blur -> {
                list += GaussianBlurWithFrameOverlaid(/* sigma= */ 20f, fit.scaleSharp, fit.scaleSharp)
                list += Presentation.createForAspectRatio(output.aspect.toFloat(), Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
            }
        }
        list += Presentation.createForWidthAndHeight(output.width, output.height, Presentation.LAYOUT_SCALE_TO_FIT)
        return list
    }

    fun composition(plan: Plan): Composition {
        val items = plan.clips.map { clip ->
            val mediaItem = MediaItem.Builder()
                .setUri(Uri.parse(clip.sourceUri))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs((clip.start * 1000).toLong())
                        .setEndPositionMs(((clip.start + clip.duration) * 1000).toLong())
                        .build(),
                )
                .build()
            EditedMediaItem.Builder(mediaItem)
                .setEffects(Effects(emptyList(), effectsFor(clip, plan.output, plan.fitMode)))
                .build()
        }
        // Audio and video on the main sequence so clips without sound get silence instead of a failed mix.
        val main = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO)).addItems(items).build()
        val sequences = ArrayList<EditedMediaItemSequence>()
        sequences += main
        val music = plan.music
        if (music != null && music.items.isNotEmpty()) {
            val items = music.items.map { item ->
                val mediaItem = MediaItem.Builder()
                    .setUri(item.uri)
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs((item.startSeconds * 1000).toLong())
                            .setEndPositionMs((item.endSeconds * 1000).toLong())
                            .build(),
                    )
                    .build()
                EditedMediaItem.Builder(mediaItem)
                    .setRemoveVideo(true)
                    .setEffects(Effects(listOf(DuckingAudioProcessor(item.offsetSeconds) { t -> music.gainAt(t) }), emptyList()))
                    .build()
            }
            sequences += EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO)).addItems(items).build()
        }
        return Composition.Builder(sequences).build()
    }

    /** Runs the export on the render thread; progress 0..1 is reported about twice a second. */
    suspend fun render(plan: Plan, onProgress: (Double) -> Unit): ExportResult = suspendCancellableCoroutine { cont ->
        handler.post {
            if (plan.outFile.exists()) plan.outFile.delete()
            val transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setLooper(thread.looper)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (cont.isActive) cont.resume(exportResult)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        if (cont.isActive) cont.resumeWithException(RenderFailed(describe(exportException), exportException))
                    }
                })
                .build()
            val holder = ProgressHolder()
            val poll = object : Runnable {
                override fun run() {
                    if (!cont.isActive) return
                    val state = transformer.getProgress(holder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100.0)
                    handler.postDelayed(this, 500)
                }
            }
            cont.invokeOnCancellation {
                handler.post {
                    handler.removeCallbacks(poll)
                    runCatching { transformer.cancel() }
                }
            }
            try {
                transformer.start(composition(plan), plan.outFile.path)
                handler.post(poll)
            } catch (e: Exception) {
                if (cont.isActive) cont.resumeWithException(RenderFailed(e.message ?: "could not start the render", e))
            }
        }
    }

    private fun describe(e: ExportException): String {
        val code = when (e.errorCode) {
            ExportException.ERROR_CODE_DECODER_INIT_FAILED, ExportException.ERROR_CODE_DECODING_FAILED -> "a clip could not be decoded"
            ExportException.ERROR_CODE_ENCODER_INIT_FAILED, ExportException.ERROR_CODE_ENCODING_FAILED -> "the phone's video encoder refused"
            ExportException.ERROR_CODE_IO_FILE_NOT_FOUND, ExportException.ERROR_CODE_IO_NO_PERMISSION -> "a source clip is no longer readable"
            ExportException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED -> "a video effect failed"
            ExportException.ERROR_CODE_AUDIO_PROCESSING_FAILED -> "audio processing failed"
            ExportException.ERROR_CODE_MUXING_FAILED -> "writing the file failed"
            else -> "render error ${e.errorCode}"
        }
        return "$code (${e.message ?: e.cause?.message ?: ""})".trim()
    }
}
