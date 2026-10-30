package com.meera.edits.engine

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import com.meera.edits.data.db.OutputEntity
import com.meera.edits.data.db.OutputState
import com.meera.edits.data.db.ProjectEntity
import com.meera.edits.data.media.FeatureExtractor
import com.meera.edits.data.media.MediaStoreExporter
import com.meera.edits.data.media.MetadataReader
import com.meera.edits.data.repo.FeatureStore
import com.meera.edits.data.repo.ProjectRepository
import com.meera.edits.domain.analysis.Scorer
import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.EditConfig
import com.meera.edits.domain.model.SourceFeatures
import com.meera.edits.domain.model.TimeRange
import com.meera.edits.domain.model.VariantKind
import com.meera.edits.domain.project.CutPlanner
import com.meera.edits.domain.project.ProjectStage
import com.meera.edits.domain.project.ProjectStateMachine.Event
import com.meera.edits.domain.render.Variants
import com.meera.edits.domain.selection.Candidates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Runs whatever a project's journal says is left: the analysis stage (per source, resumable
 * at the source) or the render stage (per variant, resumable at the variant). The foreground
 * service and the WorkManager resume job both call [run]; a mutex keeps them from working the
 * same project twice.
 */
@UnstableApi
@Singleton
class PipelineRunner @Inject constructor(
    private val repo: ProjectRepository,
    private val features: FeatureStore,
    private val metadata: MetadataReader,
    private val extractor: FeatureExtractor,
    private val render: RenderEngine,
    private val music: MusicTrackBuilder,
    private val exporter: MediaStoreExporter,
    private val scorers: List<@JvmSuppressWildcards Scorer>,
) {
    data class Progress(val projectId: Long, val stage: ProjectStage, val title: String, val detail: String, val fraction: Double)

    private val mutex = Mutex()
    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress
    val isRunning: Boolean get() = mutex.isLocked

    /** Does the stage work for one project. Returns when the stage is complete, cancelled or failed. */
    suspend fun run(projectId: Long) = mutex.withLock {
        withContext(Dispatchers.Default) {
            val project = repo.get(projectId) ?: return@withContext
            try {
                when (project.stage) {
                    ProjectStage.ANALYSING -> analyse(project)
                    ProjectStage.RENDERING -> renderAll(project)
                    else -> Unit
                }
            } catch (e: CancellationException) {
                // The user stopped it, or Android reclaimed the service: the journal already says where we were.
                throw e
            } catch (e: Exception) {
                repo.apply(projectId, Event.Fail(e.message ?: e.javaClass.simpleName))
            } finally {
                _progress.value = null
            }
        }
    }

    // ------------------------------------------------------------------ analysis

    private suspend fun analyse(project: ProjectEntity) {
        val brief = repo.brief(project)
        val sources = repo.sourcesOf(project.id)
        val total = sources.size
        var done = sources.count { it.analysed }
        for (source in sources) {
            if (source.analysed) continue
            _progress.value = Progress(project.id, ProjectStage.ANALYSING, "Analysing clips", "${done + 1} of $total · ${source.name}", done.toDouble() / maxOf(1, total))
            repo.setProgress(project.id, source.name, 0)
            try {
                val uri = Uri.parse(source.uri)
                val picked = runCatching { metadata.describe(uri) }.getOrNull()
                val video = repo.metadata(source) ?: metadata.read(source.sourceIndex, uri, source.name, source.sizeBytes, picked?.lastModified ?: 0L).also { repo.saveMetadata(source, it, null) }
                val thumb = features.thumbnailFile(project.id, source.sourceIndex, "src")
                val feats = extractor.extract(video, shortForm = false, thumbnailOut = null) { p ->
                    val pct = (p * 1000).toInt()
                    _progress.value = Progress(project.id, ProjectStage.ANALYSING, "Analysing clips", "${done + 1} of $total · ${source.name}", (done + p) / maxOf(1, total))
                    if (pct % 100 == 0) runCatching { kotlinx.coroutines.runBlocking { repo.setProgress(project.id, source.name, pct) } }
                }
                features.save(project.id, source.sourceIndex, feats)
                extractor.thumbnail(uri, minOf(1.0, video.duration / 3), thumb)
                val config = CutPlanner.filmConfig(brief, 0.0)
                val scored = Candidates.score(video, feats, config, scorers)
                repo.saveAnalysed(source, scored, thumb.takeIf { it.exists() }?.path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // An unreadable clip is logged and skipped; it never fails the edit (Windows: overnight durability).
                repo.saveSourceError(source, e.message ?: "could not be read")
            }
            done++
            repo.apply(project.id, Event.SourceAnalysed)
        }
        buildTimeline(project.id)
        repo.apply(project.id, Event.AnalysisComplete)
    }

    /** The reviewed film: pool → appeal → selection → speech snap → reasons; persisted for the review screen. */
    private suspend fun buildTimeline(projectId: Long) {
        val project = repo.get(projectId) ?: return
        val brief = repo.brief(project)
        val sources = repo.sourcesOf(projectId)
        val videos = sources.mapNotNull { repo.metadata(it) }
        val totalFootage = videos.sumOf { it.duration }
        val config = CutPlanner.filmConfig(brief, totalFootage)
        // Candidates were cut with a 12 s window; the film config may want another window length only for
        // the Reel, which is re-cut at render time from the same features.
        val pool = CutPlanner.preparePool(sources.flatMap { repo.candidates(it) }, config)
        val speech = speechLookup(projectId, sources.map { it.sourceIndex })
        val cut = CutPlanner.planFilm(pool, config, speech)
        repo.saveTimeline(projectId, cut.kept, cut.rejected, emptySet(), totalFootage)
    }

    private suspend fun speechLookup(projectId: Long, indices: List<Int>): (Int) -> List<TimeRange> {
        val cache = HashMap<Int, List<TimeRange>>()
        for (i in indices) cache[i] = features.load(projectId, i)?.speechRanges ?: emptyList()
        return { idx -> cache[idx] ?: emptyList() }
    }

    // ------------------------------------------------------------------ render

    private suspend fun renderAll(project: ProjectEntity) {
        val brief = repo.brief(project)
        val outputs = repo.outputsOf(project.id)
        val kept = repo.timeline(project)
        if (kept.isEmpty()) throw IllegalStateException("nothing is kept in the cut")
        val sources = repo.sourcesOf(project.id)
        val pool = CutPlanner.preparePool(sources.flatMap { repo.candidates(it) }, EditConfig.forReel())
        val speech = speechLookup(project.id, sources.map { it.sourceIndex })
        val featuresByIndex = HashMap<Int, SourceFeatures?>()
        suspend fun featuresOf(i: Int): SourceFeatures? = featuresByIndex.getOrPut(i) { features.load(project.id, i) }
        val filmOrientation = Variants.dominantOrientation(kept)
        val removed = repo.removedIds(project)
        var reelCut: CutPlanner.ReelCut? = null
        val total = outputs.size
        var done = outputs.count { it.state == OutputState.DONE }
        val dir = features.renderDir(project.id)

        for (output in outputs) {
            if (output.state == OutputState.DONE) continue
            val kind = VariantKind.valueOf(output.variant)
            val title = titleFor(kind)
            _progress.value = Progress(project.id, ProjectStage.RENDERING, "Rendering $title", "${done + 1} of $total", done.toDouble() / maxOf(1, total))
            repo.setProgress(project.id, title, 0)
            repo.updateOutput(output.copy(state = OutputState.RENDERING, error = null))
            try {
                val (clipsRaw, bpm) = if (Variants.isReelLike(kind)) {
                    val cut = reelCut ?: CutPlanner.planReel(pool, kept, removed, speech, brief.music != com.meera.edits.domain.model.MusicChoice.NONE).also { reelCut = it }
                    cut.clips to cut.bpm
                } else kept to 0.0
                if (clipsRaw.isEmpty()) throw IllegalStateException("no clips for $title")
                val clips = clipsRaw.map { CutPlanner.withReframe(it, featuresOf(it.sourceIndex), kind, filmOrientation) }
                val size = Variants.outputSize(kind, filmOrientation)
                val musicFile = music.build(brief, clips, bpm, brief.seed + kind.ordinal, File(dir, "music-${Variants.fileSuffix(kind)}.m4a"))?.file
                val outFile = File(dir, "render-${Variants.fileSuffix(kind)}.mp4")
                render.render(RenderEngine.Plan(clips, size, if (kind == VariantKind.FILM) brief.fitMode else brief.fitMode, musicFile, outFile)) { p ->
                    _progress.value = Progress(project.id, ProjectStage.RENDERING, "Rendering $title", "${done + 1} of $total · ${(p * 100).toInt()}%", (done + p) / maxOf(1, total))
                    runCatching { kotlinx.coroutines.runBlocking { repo.setProgress(project.id, title, (p * 1000).toInt()) } }
                }
                val displayName = exportName(project.name, kind)
                val uri = exporter.export(outFile, displayName)
                val verified = exporter.verify(uri)
                val expectedMs = (clips.sumOf { it.duration } * 1000).toLong()
                val ok = verified != null && verified.hasVideo && (verified.hasAudio || brief.music == com.meera.edits.domain.model.MusicChoice.NONE && clips.none { it.hasAudio }) && kotlin.math.abs(verified.durationMs - expectedMs) < maxOf(1500L, expectedMs / 20)
                repo.updateOutput(
                    output.copy(
                        state = OutputState.DONE, contentUri = uri.toString(), displayName = displayName,
                        durationMs = verified?.durationMs ?: 0L, width = verified?.width ?: 0, height = verified?.height ?: 0,
                        sizeBytes = outFile.length(), hasVideo = verified?.hasVideo ?: false, hasAudio = verified?.hasAudio ?: false,
                        verified = ok, bpm = bpm, finishedAt = System.currentTimeMillis(),
                    ),
                )
                outFile.delete()
                musicFile?.delete()
            } catch (e: CancellationException) {
                repo.updateOutput(output.copy(state = OutputState.PENDING))
                throw e
            } catch (e: Exception) {
                // One failed variant is reported; the remaining variants still render.
                repo.updateOutput(output.copy(state = OutputState.FAILED, error = e.message ?: e.javaClass.simpleName, finishedAt = System.currentTimeMillis()))
            }
            done++
            repo.apply(project.id, Event.VariantRendered)
        }
        repo.apply(project.id, Event.AllVariantsRendered)
    }

    private fun titleFor(kind: VariantKind) = when (kind) {
        VariantKind.FILM -> "Full film"
        VariantKind.REEL -> "Reel 9:16"
        VariantKind.SQUARE -> "Square 1:1"
        VariantKind.TALL -> "Portrait 4:5"
    }

    private fun exportName(projectName: String, kind: VariantKind): String {
        val safe = projectName.ifBlank { "Meera Edits" }.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifBlank { "Meera Edits" }.take(40)
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(java.util.Date())
        return "$safe-$stamp-${Variants.fileSuffix(kind)}.mp4"
    }

    /** Re-plan the film from the stored candidates without re-analysing (used by the review screen's reset). */
    suspend fun replanFilm(projectId: Long): Pair<List<Clip>, List<Clip>>? {
        val project = repo.get(projectId) ?: return null
        val brief = repo.brief(project)
        val sources = repo.sourcesOf(projectId)
        val config = CutPlanner.filmConfig(brief, project.totalFootageSeconds)
        val pool = CutPlanner.preparePool(sources.flatMap { repo.candidates(it) }, config)
        val cut = CutPlanner.planFilm(pool, config, speechLookup(projectId, sources.map { it.sourceIndex }))
        return cut.kept to cut.rejected
    }
}
