package com.meera.edits.ui.brief

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import com.meera.edits.data.repo.ProjectRepository
import com.meera.edits.domain.model.Brief
import com.meera.edits.domain.model.FitMode
import com.meera.edits.domain.model.MusicChoice
import com.meera.edits.domain.model.SelectionStyle
import com.meera.edits.domain.model.TargetLength
import com.meera.edits.domain.model.VariantKind
import com.meera.edits.ui.components.Format
import com.meera.edits.ui.nav.BriefRoute
import com.meera.edits.work.ResumeScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@UnstableApi
@HiltViewModel
class BriefViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    savedState: SavedStateHandle,
    private val repo: ProjectRepository,
    private val scheduler: ResumeScheduler,
) : ViewModel() {
    val projectId: Long = savedState.toRoute<BriefRoute>().projectId
    val project = repo.observe(projectId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val brief = MutableStateFlow(Brief(seed = System.currentTimeMillis()))
    val footage = MutableStateFlow(0.0)
    val started = MutableStateFlow(false)

    init {
        viewModelScope.launch {
            val p = repo.get(projectId) ?: return@launch
            val existing = repo.brief(p)
            brief.value = existing.copy(name = existing.name.ifBlank { p.name }, seed = if (existing.seed == 0L) System.currentTimeMillis() else existing.seed)
            footage.value = repo.sourcesOf(projectId).mapNotNull { repo.metadata(it) }.sumOf { it.duration }
        }
    }

    fun update(block: (Brief) -> Brief) { brief.value = block(brief.value) }

    fun pickSong(uri: Uri) {
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        update { it.copy(music = MusicChoice.SONG, songUri = uri.toString()) }
    }

    fun start() {
        viewModelScope.launch {
            repo.confirmBrief(projectId, brief.value)
            scheduler.startStage(context, projectId)
            started.value = true
        }
    }
}

@UnstableApi
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BriefScreen(onBack: () -> Unit, onStarted: () -> Unit, vm: BriefViewModel = hiltViewModel()) {
    val brief by vm.brief.collectAsStateWithLifecycle()
    val project by vm.project.collectAsStateWithLifecycle()
    val footage by vm.footage.collectAsStateWithLifecycle()
    val started by vm.started.collectAsStateWithLifecycle()
    LaunchedEffect(started) {
        if (started) { vm.started.value = false; onStarted() }
    }
    val songLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.pickSong(uri) }

    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.brief_title)) }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back)) } })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedTextField(value = brief.name, onValueChange = { v -> vm.update { it.copy(name = v) } }, label = { Text(stringResource(R.string.brief_name_hint)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            project?.let { Text(stringResource(R.string.brief_clips_found, it.sourceCount, if (footage > 0) Format.clock(footage) else "…"), color = MaterialTheme.colorScheme.onSurfaceVariant) }

            Section(stringResource(R.string.brief_length)) {
                ChipRow {
                    val options = listOf(
                        TargetLength.AUTO to R.string.brief_length_auto, TargetLength.ONE_MINUTE to R.string.brief_length_1, TargetLength.TWO_MINUTES to R.string.brief_length_2,
                        TargetLength.FIVE_MINUTES to R.string.brief_length_5, TargetLength.FULL to R.string.brief_length_full,
                    )
                    for ((value, label) in options) FilterChip(selected = brief.targetLength == value, onClick = { vm.update { it.copy(targetLength = value) } }, label = { Text(stringResource(label)) })
                }
            }
            Section(stringResource(R.string.brief_style)) {
                ChipRow {
                    FilterChip(selected = brief.style == SelectionStyle.BEST, onClick = { vm.update { it.copy(style = SelectionStyle.BEST) } }, label = { Text(stringResource(R.string.brief_style_best)) }, enabled = brief.targetLength != TargetLength.FULL)
                    FilterChip(selected = brief.style == SelectionStyle.JOURNEY || brief.targetLength == TargetLength.FULL, onClick = { vm.update { it.copy(style = SelectionStyle.JOURNEY) } }, label = { Text(stringResource(R.string.brief_style_journey)) })
                }
                Text(stringResource(if (brief.style == SelectionStyle.BEST && brief.targetLength != TargetLength.FULL) R.string.brief_style_best_help else R.string.brief_style_journey_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Section(stringResource(R.string.brief_outputs)) {
                ChipRow {
                    val outputs = listOf(VariantKind.FILM to R.string.brief_output_film, VariantKind.REEL to R.string.brief_output_reel, VariantKind.SQUARE to R.string.brief_output_square, VariantKind.TALL to R.string.brief_output_tall)
                    for ((kind, label) in outputs) FilterChip(
                        selected = kind in brief.outputs,
                        onClick = { vm.update { b -> b.copy(outputs = if (kind in b.outputs && b.outputs.size > 1) b.outputs - kind else b.outputs + kind) } },
                        label = { Text(stringResource(label)) },
                    )
                }
            }
            Section(stringResource(R.string.brief_music)) {
                ChipRow {
                    FilterChip(selected = brief.music == MusicChoice.GENERATED, onClick = { vm.update { it.copy(music = MusicChoice.GENERATED) } }, label = { Text(stringResource(R.string.brief_music_generated)) })
                    FilterChip(selected = brief.music == MusicChoice.SONG, onClick = { if (brief.songUri == null) songLauncher.launch(arrayOf("audio/*")) else vm.update { it.copy(music = MusicChoice.SONG) } }, label = { Text(stringResource(R.string.brief_music_song)) })
                    FilterChip(selected = brief.music == MusicChoice.NONE, onClick = { vm.update { it.copy(music = MusicChoice.NONE) } }, label = { Text(stringResource(R.string.brief_music_none)) })
                }
                if (brief.music == MusicChoice.SONG) {
                    OutlinedButton(onClick = { songLauncher.launch(arrayOf("audio/*")) }) { Text(stringResource(if (brief.songUri == null) R.string.brief_music_pick else R.string.brief_music_picked)) }
                }
                if (brief.music != MusicChoice.NONE) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.brief_music_duck), Modifier.weight(1f))
                        Switch(checked = brief.duckMusic, onCheckedChange = { v -> vm.update { it.copy(duckMusic = v) } })
                    }
                }
            }
            Section(stringResource(R.string.brief_fit)) {
                ChipRow {
                    FilterChip(selected = brief.fitMode == FitMode.FILL, onClick = { vm.update { it.copy(fitMode = FitMode.FILL) } }, label = { Text(stringResource(R.string.brief_fit_fill)) })
                    FilterChip(selected = brief.fitMode == FitMode.BLUR, onClick = { vm.update { it.copy(fitMode = FitMode.BLUR) } }, label = { Text(stringResource(R.string.brief_fit_blur)) })
                }
            }
            Text(stringResource(R.string.brief_captions_off), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Button(onClick = { vm.start() }, modifier = Modifier.fillMaxWidth().height(52.dp), enabled = (brief.music != MusicChoice.SONG || brief.songUri != null)) { Text(stringResource(R.string.brief_start)) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        content()
    }
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
}

@Suppress("unused")
private fun Modifier.gap() = this.width(8.dp)
