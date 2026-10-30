package com.meera.edits.ui.selftest

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.meera.edits.R
import com.meera.edits.data.media.AacEncoder
import com.meera.edits.data.media.MediaStoreExporter
import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.FitMode
import com.meera.edits.domain.model.Orientation
import com.meera.edits.domain.model.TimeRange
import com.meera.edits.domain.music.MusicGenerator
import com.meera.edits.domain.render.Variants
import com.meera.edits.engine.MusicTrackBuilder
import com.meera.edits.engine.RenderEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Exercises the parts of the engine that need real hardware: MediaCodec AAC encoding of the
 * generated bed with a ducking envelope, a Media3 image-to-video render, then the real clip
 * path (crop + scale effects, mixed with the music sequence) on that test video, and
 * MediaMetadataRetriever verification of the result. Run it on a phone before trusting a render.
 */
@UnstableApi
@HiltViewModel
class SelfTestViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val encoder: AacEncoder,
    private val render: RenderEngine,
    private val exporter: MediaStoreExporter,
) : ViewModel() {
    val log = MutableStateFlow("")
    val running = MutableStateFlow(false)

    private fun line(s: String) { log.value = log.value + s + "\n" }

    fun run() {
        if (running.value) return
        running.value = true
        log.value = ""
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { steps() }
            } catch (e: Exception) {
                line("FAILED: ${e.message}")
            } finally {
                running.value = false
            }
        }
    }

    private suspend fun steps() {
        val dir = File(context.cacheDir, "selftest").apply { mkdirs() }
        // 1. Music + ducking + AAC.
        val t0 = System.currentTimeMillis()
        val gen = MusicGenerator(42L).render(10.0, bpm = 96.0)
        line("1. Generated 10 s bed in ${gen.key} at 96 BPM (${System.currentTimeMillis() - t0} ms)")
        val music = File(dir, "music.m4a")
        encoder.encode(gen.pcm, 2, gen.sampleRate, music)
        val mv = exporter.verifyFile(music)
        line("   AAC: ${music.length()} bytes, duration ${mv?.durationMs} ms, audio=${mv?.hasAudio}")
        check(mv != null && mv.hasAudio && mv.durationMs in 9_000..11_000) { "AAC music track did not verify" }
        // The same gain curve the render applies through DuckingAudioProcessor: ducked 3-5 s.
        val track = MusicTrackBuilder.Track(
            items = listOf(MusicTrackBuilder.MusicItem(Uri.fromFile(music), 0.0, 4.45, 0.0)),
            blocks = listOf(TimeRange(3.0, 5.0)), baseVolume = 0.16, fadeIn = 0.25, totalSeconds = 4.5, bpm = 96.0, description = "test", tempFile = music,
        )
        line("   gain at 1 s = %.3f, at 4 s (ducked) = %.3f".format(track.gainAt(1.0), track.gainAt(4.0)))

        // 2. A 6 s test video from a drawn image (Media3 image input).
        val png = File(dir, "pattern.png")
        val bmp = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = Paint()
        for (i in 0 until 8) { paint.color = Color.HSVToColor(floatArrayOf(i * 45f, 0.7f, 0.9f)); c.drawRect(i * 160f, 0f, (i + 1) * 160f, 720f, paint) }
        paint.color = Color.WHITE; c.drawCircle(960f, 360f, 120f, paint)
        FileOutputStream(png).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        val testVideo = File(dir, "test-source.mp4")
        val t1 = System.currentTimeMillis()
        exportImage(png, testVideo)
        val tv = exporter.verifyFile(testVideo)
        line("2. Test video: ${tv?.width}x${tv?.height}, ${tv?.durationMs} ms (${System.currentTimeMillis() - t1} ms)")
        check(tv != null && tv.hasVideo && tv.durationMs in 5_000..7_000) { "test video did not verify" }

        // 3. Real render path: two clipped items, Reel geometry (crop), mixed with the music.
        val clip = Clip(
            id = "t", sourceIndex = 0, sourceName = "test", sourceUri = Uri.fromFile(testVideo).toString(), start = 0.5, duration = 2.0, windowSeconds = 2.0,
            sourceDuration = 6.0, createdAt = 0, hasAudio = false, orientation = Orientation.LANDSCAPE, width = 1280, height = 720, reframeOffsetX = 0.75,
        )
        val clip2 = clip.copy(id = "t2", start = 3.0, duration = 2.5)
        val out = File(dir, "reel.mp4")
        val t2 = System.currentTimeMillis()
        val plan = RenderEngine.Plan(listOf(clip, clip2), Variants.OutputSize(540, 960), FitMode.FILL, track, out)
        var lastPct = -1
        render.render(plan) { p -> val pct = (p * 100).toInt(); if (pct / 25 != lastPct / 25) { lastPct = pct; line("   render ${pct}%") } }
        val rv = exporter.verifyFile(out)
        line("3. Reel render: ${rv?.width}x${rv?.height}, ${rv?.durationMs} ms, video=${rv?.hasVideo}, audio=${rv?.hasAudio} (${System.currentTimeMillis() - t2} ms)")
        check(rv != null && rv.hasVideo && rv.hasAudio && rv.durationMs in 3_800..5_200) { "reel render did not verify (expected ~4500 ms with audio)" }

        // 4. Blur-bars path.
        val out2 = File(dir, "blur.mp4")
        render.render(RenderEngine.Plan(listOf(clip), Variants.OutputSize(540, 960), FitMode.BLUR, null, out2)) { }
        val bv = exporter.verifyFile(out2)
        line("4. Blur-bars render: ${bv?.width}x${bv?.height}, ${bv?.durationMs} ms, video=${bv?.hasVideo}")
        check(bv != null && bv.hasVideo && bv.durationMs in 1_600..2_400) { "blur render did not verify" }
        line("ALL PASSED")
        dir.deleteRecursively()
    }

    private suspend fun exportImage(png: File, out: File) = suspendCancellableCoroutine { cont ->
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        handler.post {
            val item = EditedMediaItem.Builder(MediaItem.Builder().setUri(Uri.fromFile(png)).setImageDurationMs(6_000).build()).setFrameRate(30).build()
            val composition = Composition.Builder(EditedMediaItemSequence.Builder(setOf(androidx.media3.common.C.TRACK_TYPE_VIDEO)).addItem(item).build()).build()
            val transformer = Transformer.Builder(context).setVideoMimeType(MimeTypes.VIDEO_H264).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) { if (cont.isActive) cont.resume(Unit) }
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) { if (cont.isActive) cont.resumeWithException(exportException) }
            }).build()
            cont.invokeOnCancellation { handler.post { transformer.cancel() } }
            transformer.start(composition, out.path)
        }
    }
}

@UnstableApi
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelfTestScreen(onBack: () -> Unit, vm: SelfTestViewModel = hiltViewModel()) {
    val log by vm.log.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.selftest_title)) }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back)) } })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.selftest_body), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { vm.run() }, enabled = !running, modifier = Modifier.fillMaxWidth()) { Text(stringResource(if (running) R.string.selftest_running else R.string.selftest_run)) }
            Text(log, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
}
