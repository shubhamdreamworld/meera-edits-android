package com.meera.edits.ui.home

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.meera.edits.BuildConfig
import com.meera.edits.R
import com.meera.edits.data.db.ProjectEntity
import com.meera.edits.data.media.MetadataReader
import com.meera.edits.data.prefs.UserPrefsRepository
import com.meera.edits.data.repo.ProjectRepository
import com.meera.edits.domain.project.ProjectStage
import com.meera.edits.ui.components.Format
import com.meera.edits.ui.components.Thumbnail
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@UnstableApi
@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repo: ProjectRepository,
    private val metadata: MetadataReader,
    private val prefs: UserPrefsRepository,
) : ViewModel() {
    val projects: StateFlow<List<ProjectEntity>?> = repo.all.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val created = MutableStateFlow<Long?>(null)
    val thumbnails = MutableStateFlow<Map<Long, String?>>(emptyMap())
    private val requested = HashSet<Long>()

    fun thumbnailFor(projectId: Long) {
        if (thumbnails.value.containsKey(projectId) || !requested.add(projectId)) return
        viewModelScope.launch {
            val first = repo.sourcesOf(projectId).firstOrNull { it.thumbnailPath != null }
            thumbnails.value = thumbnails.value + (projectId to first?.thumbnailPath)
        }
    }

    fun createFromTree(tree: Uri) {
        busy.value = true
        viewModelScope.launch {
            try {
                context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                prefs.setLastTreeUri(tree.toString())
                val picked = withContext(Dispatchers.IO) { metadata.listTree(tree) }
                if (picked.isEmpty()) { error.value = context.getString(R.string.error_no_videos); return@launch }
                val name = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, tree)?.name ?: "Project"
                created.value = repo.create(name, picked.map { it.uri.toString() to it.name }, picked.map { it.size })
            } catch (e: Exception) {
                error.value = e.message ?: "error"
            } finally {
                busy.value = false
            }
        }
    }

    fun createFromUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        busy.value = true
        viewModelScope.launch {
            try {
                for (u in uris) runCatching { context.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                val picked = withContext(Dispatchers.IO) { uris.map { metadata.describe(it) } }
                val stamp = java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(java.util.Date())
                created.value = repo.create("Clips $stamp", picked.map { it.uri.toString() to it.name }, picked.map { it.size })
            } catch (e: Exception) {
                error.value = e.message ?: "error"
            } finally {
                busy.value = false
            }
        }
    }

    fun delete(id: Long) { viewModelScope.launch { repo.delete(id) } }
}

@UnstableApi
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenBrief: (Long) -> Unit,
    onOpenAnalysis: (Long) -> Unit,
    onOpenReview: (Long) -> Unit,
    onOpenRender: (Long) -> Unit,
    onOpenDone: (Long) -> Unit,
    onSelfTest: () -> Unit,
    vm: HomeViewModel = hiltViewModel(),
) {
    val projects by vm.projects.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val created by vm.created.collectAsStateWithLifecycle()
    val thumbs by vm.thumbnails.collectAsStateWithLifecycle()
    var showPicker by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ProjectEntity?>(null) }

    val treeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) vm.createFromTree(uri) }
    val filesLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> vm.createFromUris(uris) }

    LaunchedEffect(created) {
        val id = created ?: return@LaunchedEffect
        vm.created.value = null
        onOpenBrief(id)
    }

    fun open(p: ProjectEntity) = when (p.stage) {
        ProjectStage.NEW -> onOpenBrief(p.id)
        ProjectStage.ANALYSING -> onOpenAnalysis(p.id)
        ProjectStage.REVIEW -> onOpenReview(p.id)
        ProjectStage.RENDERING -> onOpenRender(p.id)
        ProjectStage.DONE -> onOpenDone(p.id)
        ProjectStage.FAILED, ProjectStage.CANCELLED -> if (p.previousStage == ProjectStage.RENDERING) onOpenRender(p.id) else onOpenAnalysis(p.id)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.home_title)) },
                actions = {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = null) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.home_self_test)) }, onClick = { menu = false; onSelfTest() })
                        DropdownMenuItem(text = { Text(stringResource(R.string.home_about)) }, onClick = { menu = false; showAbout = true })
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { showPicker = true }, icon = { Icon(Icons.Filled.Add, contentDescription = null) }, text = { Text(stringResource(R.string.home_new_project)) })
        },
    ) { padding ->
        val list = projects
        when {
            list == null || busy -> Column(Modifier.fillMaxSize().padding(padding), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) { CircularProgressIndicator() }
            list.isEmpty() -> Column(Modifier.fillMaxSize().padding(padding).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(Icons.Outlined.VideoLibrary, contentDescription = null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.home_empty_title), style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.home_empty_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.home_privacy_line), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(list, key = { it.id }) { p ->
                    vm.thumbnailFor(p.id)
                    ProjectCard(p, thumbs[p.id], onClick = { open(p) }, onDelete = { deleting = p })
                }
            }
        }
    }

    if (showPicker) {
        ModalBottomSheet(onDismissRequest = { showPicker = false }) {
            Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.home_new_project), style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { showPicker = false; treeLauncher.launch(null) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Folder, contentDescription = null); Spacer(Modifier.size(16.dp)); Text(stringResource(R.string.home_pick_folder))
                }
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { showPicker = false; filesLauncher.launch(arrayOf("video/*")) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.VideoLibrary, contentDescription = null); Spacer(Modifier.size(16.dp)); Text(stringResource(R.string.home_pick_videos))
                }
                Text(stringResource(R.string.home_privacy_line), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (error != null) {
        AlertDialog(onDismissRequest = { vm.error.value = null }, confirmButton = { TextButton(onClick = { vm.error.value = null }) { Text(stringResource(R.string.ok)) } }, text = { Text(error!!) })
    }
    if (showAbout) {
        AlertDialog(onDismissRequest = { showAbout = false }, confirmButton = { TextButton(onClick = { showAbout = false }) { Text(stringResource(R.string.ok)) } }, title = { Text(stringResource(R.string.app_name)) }, text = { Text(stringResource(R.string.about_body, BuildConfig.VERSION_NAME)) })
    }
    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.home_delete)) },
            text = { Text(stringResource(R.string.home_delete_confirm)) },
            confirmButton = { TextButton(onClick = { vm.delete(p.id); deleting = null }) { Text(stringResource(R.string.home_delete)) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.review_cancel)) } },
        )
    }
}

@Composable
private fun ProjectCard(p: ProjectEntity, thumbnail: String?, onClick: () -> Unit, onDelete: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Thumbnail(thumbnail, Modifier.size(width = 96.dp, height = 64.dp).clip(RoundedCornerShape(8.dp)))
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(stringResource(R.string.home_project_clips, p.sourceCount, if (p.totalFootageSeconds > 0) Format.clock(p.totalFootageSeconds) else "–"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                AssistChip(onClick = onClick, label = { Text(stageLabel(p.stage)) })
            }
            IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.home_delete)) }
        }
    }
}

@Composable
fun stageLabel(stage: ProjectStage): String = stringResource(
    when (stage) {
        ProjectStage.NEW -> R.string.stage_new
        ProjectStage.ANALYSING -> R.string.stage_analysing
        ProjectStage.REVIEW -> R.string.stage_review
        ProjectStage.RENDERING -> R.string.stage_rendering
        ProjectStage.DONE -> R.string.stage_done
        ProjectStage.FAILED -> R.string.stage_failed
        ProjectStage.CANCELLED -> R.string.stage_cancelled
    },
)
