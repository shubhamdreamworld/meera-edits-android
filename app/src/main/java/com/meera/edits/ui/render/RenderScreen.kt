package com.meera.edits.ui.render

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import androidx.navigation.toRoute
import com.meera.edits.R
import com.meera.edits.data.db.OutputState
import com.meera.edits.data.repo.ProjectRepository
import com.meera.edits.domain.model.VariantKind
import com.meera.edits.domain.project.ProjectStage
import com.meera.edits.domain.project.ProjectStateMachine
import com.meera.edits.engine.PipelineRunner
import com.meera.edits.ui.nav.RenderRoute
import com.meera.edits.work.ResumeScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@UnstableApi
@HiltViewModel
class RenderViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    savedState: SavedStateHandle,
    private val repo: ProjectRepository,
    private val scheduler: ResumeScheduler,
    runner: PipelineRunner,
) : ViewModel() {
    val projectId: Long = savedState.toRoute<RenderRoute>().projectId
    val project = repo.observe(projectId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val outputs = repo.observeOutputs(projectId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val live = runner.progress

    fun stop() { scheduler.cancelStage(context, projectId) }

    fun resume() {
        viewModelScope.launch {
            repo.apply(projectId, ProjectStateMachine.Event.Resume)
            scheduler.startStage(context, projectId)
        }
    }
}

@Composable
fun variantLabel(variant: String): String = stringResource(
    when (runCatching { VariantKind.valueOf(variant) }.getOrDefault(VariantKind.FILM)) {
        VariantKind.FILM -> R.string.variant_film
        VariantKind.REEL -> R.string.variant_reel
        VariantKind.SQUARE -> R.string.variant_square
        VariantKind.TALL -> R.string.variant_tall
    },
)

@UnstableApi
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RenderScreen(onBack: () -> Unit, onDone: () -> Unit, onReview: () -> Unit, vm: RenderViewModel = hiltViewModel()) {
    val project by vm.project.collectAsStateWithLifecycle()
    val outputs by vm.outputs.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val p = project
    LaunchedEffect(p?.stage) { if (p?.stage == ProjectStage.DONE) onDone() }
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.render_title)) }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back)) } })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (p == null) return@Column
            val current = live?.takeIf { it.projectId == p.id }
            val fraction = current?.fraction ?: (if (p.variantCount > 0) p.renderedCount.toDouble() / p.variantCount else 0.0)
            LinearProgressIndicator(progress = { fraction.toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.render_queue, p.renderedCount, p.variantCount), style = MaterialTheme.typography.titleMedium)
            if (p.stage == ProjectStage.RENDERING && p.currentItem.isNotBlank()) {
                val pct = current?.let { ((it.fraction * p.variantCount - p.renderedCount) * 100).toInt().coerceIn(0, 100) } ?: 0
                Text(stringResource(R.string.render_variant, p.currentItem, pct), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            for (o in outputs) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    when (o.state) {
                        OutputState.DONE -> Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        OutputState.FAILED -> Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        else -> Icon(Icons.Outlined.HourglassEmpty, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.padding(horizontal = 6.dp))
                    Column {
                        Text(variantLabel(o.variant))
                        if (o.error != null) Text(o.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            when (p.stage) {
                ProjectStage.RENDERING -> {
                    Text(stringResource(R.string.render_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = { vm.stop() }) { Text(stringResource(R.string.render_stop)) }
                }
                ProjectStage.FAILED -> {
                    Text(stringResource(R.string.render_failed, p.error ?: ""), color = MaterialTheme.colorScheme.error)
                    Button(onClick = { vm.resume() }) { Text(stringResource(R.string.analysis_resume)) }
                    OutlinedButton(onClick = onReview) { Text(stringResource(R.string.done_back_review)) }
                }
                ProjectStage.CANCELLED -> {
                    Button(onClick = { vm.resume() }) { Text(stringResource(R.string.analysis_resume)) }
                    OutlinedButton(onClick = onReview) { Text(stringResource(R.string.done_back_review)) }
                }
                else -> OutlinedButton(onClick = onReview) { Text(stringResource(R.string.done_back_review)) }
            }
        }
    }
}
