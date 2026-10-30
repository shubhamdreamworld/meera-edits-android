package com.meera.edits.ui.done

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import com.meera.edits.data.db.OutputEntity
import com.meera.edits.data.db.OutputState
import com.meera.edits.data.repo.ProjectRepository
import com.meera.edits.domain.project.ProjectStateMachine
import com.meera.edits.ui.components.Format
import com.meera.edits.ui.nav.DoneRoute
import com.meera.edits.ui.render.variantLabel
import com.meera.edits.work.ResumeScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@UnstableApi
@HiltViewModel
class DoneViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    savedState: SavedStateHandle,
    private val repo: ProjectRepository,
    private val scheduler: ResumeScheduler,
) : ViewModel() {
    val projectId: Long = savedState.toRoute<DoneRoute>().projectId
    val project = repo.observe(projectId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val outputs = repo.observeOutputs(projectId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Render every chosen variant again (new files; the old exports stay in the gallery). */
    fun rerender(onStarted: () -> Unit) {
        viewModelScope.launch {
            val p = repo.get(projectId) ?: return@launch
            val brief = repo.brief(p)
            repo.resetOutputs(projectId, brief.outputs.map { it.name })
            repo.apply(projectId, ProjectStateMachine.Event.RenderRequested)
            scheduler.startStage(context, projectId)
            onStarted()
        }
    }

    fun backToReview(onDone: () -> Unit) {
        viewModelScope.launch {
            repo.apply(projectId, ProjectStateMachine.Event.BackToReview)
            onDone()
        }
    }
}

@UnstableApi
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DoneScreen(onHome: () -> Unit, onReview: () -> Unit, onRender: () -> Unit, vm: DoneViewModel = hiltViewModel()) {
    val outputs by vm.outputs.collectAsStateWithLifecycle()
    val context = LocalContext.current
    Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.done_title)) }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.done_saved), color = MaterialTheme.colorScheme.onSurfaceVariant)
            for (o in outputs) OutputCard(o, context)
            Spacer(Modifier.height(8.dp))
            Button(onClick = { vm.rerender(onRender) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.done_rerender)) }
            OutlinedButton(onClick = { vm.backToReview(onReview) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.done_back_review)) }
            TextButton(onClick = onHome, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.done_home)) }
        }
    }
}

@Composable
private fun OutputCard(o: OutputEntity, context: Context) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(variantLabel(o.variant), style = MaterialTheme.typography.titleMedium)
            when (o.state) {
                OutputState.DONE -> {
                    Text("${o.width}×${o.height} · ${Format.clock(o.durationMs / 1000.0)} · ${Format.size(o.sizeBytes)}" + if (o.bpm > 0) " · ${o.bpm.toInt()} BPM" else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(if (o.verified) stringResource(R.string.done_verified, Format.clock(o.durationMs / 1000.0)) else stringResource(R.string.done_unverified), style = MaterialTheme.typography.bodySmall, color = if (o.verified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    val uri = o.contentUri?.let { Uri.parse(it) }
                    if (uri != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val share = Intent(Intent.ACTION_SEND).apply { type = "video/mp4"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                            context.startActivity(Intent.createChooser(share, null))
                        }) { Text(stringResource(R.string.done_share)) }
                        OutlinedButton(onClick = {
                            val view = Intent(Intent.ACTION_VIEW).apply { setDataAndType(uri, "video/mp4"); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                            runCatching { context.startActivity(view) }
                        }) { Text(stringResource(R.string.done_open)) }
                    }
                }
                OutputState.FAILED -> Text(o.error ?: "", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                else -> Text(stringResource(R.string.stage_rendering), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
