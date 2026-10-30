package com.meera.edits.ui.review

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import androidx.navigation.toRoute
import com.meera.edits.data.media.FeatureExtractor
import com.meera.edits.data.repo.FeatureStore
import com.meera.edits.data.repo.ProjectRepository
import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.model.EditConfig
import com.meera.edits.domain.project.CutPlanner
import com.meera.edits.domain.project.ProjectStateMachine
import com.meera.edits.domain.project.TimelineEditor
import com.meera.edits.domain.selection.Explain
import com.meera.edits.ui.nav.ReviewRoute
import com.meera.edits.work.ResumeScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

@UnstableApi
@HiltViewModel
class ReviewViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    savedState: SavedStateHandle,
    private val repo: ProjectRepository,
    private val features: FeatureStore,
    private val extractor: FeatureExtractor,
    private val scheduler: ResumeScheduler,
) : ViewModel() {
    val projectId: Long = savedState.toRoute<ReviewRoute>().projectId
    val editor = MutableStateFlow<TimelineEditor?>(null)
    val thumbnails = MutableStateFlow<Map<String, String>>(emptyMap())
    val trimming = MutableStateFlow<Clip?>(null)
    val comparing = MutableStateFlow<Pair<Clip, Clip?>?>(null)
    val projectName = MutableStateFlow("")
    val rendering = MutableStateFlow(false)
    private var config = EditConfig()
    private var initialRemoved: Set<String> = emptySet()
    private val requested = HashSet<String>()

    val state: StateFlow<TimelineEditor?> get() = editor

    init {
        viewModelScope.launch {
            val p = repo.get(projectId) ?: return@launch
            projectName.value = p.name
            config = CutPlanner.filmConfig(repo.brief(p), p.totalFootageSeconds)
            initialRemoved = repo.removedIds(p)
            editor.value = TimelineEditor(repo.timeline(p), repo.rejected(p))
        }
    }

    private fun edit(block: (TimelineEditor) -> TimelineEditor) {
        val e = editor.value ?: return
        editor.value = block(e)
        persist()
    }

    private fun persist() {
        val e = editor.value ?: return
        viewModelScope.launch {
            val removed = initialRemoved + e.skipped.filter { it.skipReason == "removed by you" }.map { it.id }
            repo.saveTimeline(projectId, e.kept, e.skipped, removed)
        }
    }

    fun undo() = edit { it.undo() }
    fun redo() = edit { it.redo() }
    fun remove(id: String) = edit { it.remove(id) }
    fun addBack(id: String) = edit { it.addBack(id) }
    fun move(from: Int, to: Int) = edit { it.move(from, to) }
    fun trim(id: String, inPoint: Double, outPoint: Double) = edit { it.trim(id, inPoint, outPoint) }

    fun openTrim(clip: Clip) { trimming.value = clip }
    fun closeTrim() { trimming.value = null }

    fun whyNot(skipped: Clip) {
        val kept = editor.value?.kept ?: return
        comparing.value = skipped to Explain.rival(skipped, kept, config)
    }

    fun closeCompare() { comparing.value = null }

    /** A clip-specific frame (middle of the window), extracted lazily and cached as a file. */
    fun thumbnailFor(clip: Clip) {
        val key = clip.id + ":" + (clip.start * 10).toInt()
        if (thumbnails.value.containsKey(key) || !requested.add(key)) return
        viewModelScope.launch(Dispatchers.IO) {
            val file: File = features.thumbnailFile(projectId, clip.sourceIndex, "${(clip.start * 10).toInt()}")
            if (!file.exists()) extractor.thumbnail(Uri.parse(clip.sourceUri), clip.start + clip.duration / 2, file, width = 360)
            if (file.exists()) withContext(Dispatchers.Main) { thumbnails.value = thumbnails.value + (key to file.path) }
        }
    }

    fun thumbnailKey(clip: Clip): String = clip.id + ":" + (clip.start * 10).toInt()

    fun render(onStarted: () -> Unit) {
        val e = editor.value ?: return
        if (e.kept.isEmpty() || rendering.value) return
        rendering.value = true
        viewModelScope.launch {
            val p = repo.get(projectId) ?: return@launch
            val removed = initialRemoved + e.skipped.filter { it.skipReason == "removed by you" }.map { it.id }
            repo.saveTimeline(projectId, e.kept, e.skipped, removed)
            repo.resetOutputs(projectId, repo.brief(p).outputs.map { it.name })
            repo.apply(projectId, ProjectStateMachine.Event.RenderRequested)
            scheduler.startStage(context, projectId)
            rendering.value = false
            onStarted()
        }
    }
}
