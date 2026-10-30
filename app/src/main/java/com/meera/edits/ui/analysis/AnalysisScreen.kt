package com.meera.edits.ui.analysis

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.ErrorOutline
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
import com.meera.edits.data.repo.ProjectRepository
import com.meera.edits.domain.project.ProjectStage
import com.meera.edits.domain.project.ProjectStateMachine
import com.meera.edits.engine.PipelineRunner
import com.meera.edits.ui.nav.AnalysisRoute
import com.meera.edits.work.ResumeScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@UnstableApi
@HiltViewModel
class AnalysisViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    savedState: SavedStateHandle,
    private val repo: ProjectRepository,
    private val scheduler: ResumeScheduler,
    runner: PipelineRunner,
) : ViewModel() {
    val projectId: Long = savedState.toRoute<AnalysisRoute>().projectId
    val project = repo.observe(projectId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val sources = repo.observeSources(projectId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val live = runner.progress

    fun stop() { scheduler.cancelStage(context, projectId) }

    fun resume() {
        viewModelScope.launch {
            repo.apply(projectId, ProjectStateMachine.Event.Resume)
            scheduler.startStage(context, projectId)
        }
    }
}

@UnstableApi
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnalysisScreen(onBack: () -> Unit, onReview: () -> Unit, vm: AnalysisViewModel = hiltViewModel()) {
    val project by vm.project.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val p = project
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.analysis_title)) }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back)) } })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (p == null) return@Column
            val fraction = live?.takeIf { it.projectId == p.id }?.fraction ?: (if (p.sourceCount > 0) p.analysedCount.toDouble() / p.sourceCount else 0.0)
            LinearProgressIndicator(progress = { fraction.toFloat() }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.analysis_progress, minOf(p.sourceCount, p.analysedCount + if (p.stage == ProjectStage.ANALYSING) 1 else 0), p.sourceCount), style = MaterialTheme.typography.titleMedium)
            if (p.stage == ProjectStage.ANALYSING && p.currentItem.isNotBlank()) Text(stringResource(R.string.analysis_current, p.currentItem), color = MaterialTheme.colorScheme.onSurfaceVariant)
            when (p.stage) {
                ProjectStage.ANALYSING -> {
                    Text(stringResource(R.string.analysis_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = { vm.stop() }) { Text(stringResource(R.string.analysis_stop)) }
                }
                ProjectStage.FAILED -> {
                    Text(stringResource(R.string.analysis_failed, p.error ?: ""), color = MaterialTheme.colorScheme.error)
                    Button(onClick = { vm.resume() }) { Text(stringResource(R.string.analysis_resume)) }
                }
                ProjectStage.CANCELLED -> Button(onClick = { vm.resume() }) { Text(stringResource(R.string.analysis_resume)) }
                ProjectStage.REVIEW, ProjectStage.RENDERING, ProjectStage.DONE -> Button(onClick = onReview, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.analysis_review)) }
                ProjectStage.NEW -> Unit
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(sources, key = { it.id }) { s ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        when {
                            s.error != null -> Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                            s.analysed -> Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            else -> Spacer(Modifier.height(24.dp).fillMaxWidth(0.06f))
                        }
                        Spacer(Modifier.padding(horizontal = 6.dp))
                        Column(Modifier.weight(1f)) {
                            Text(s.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                            if (s.error != null) Text(s.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 2)
                        }
                    }
                }
            }
        }
    }
}
