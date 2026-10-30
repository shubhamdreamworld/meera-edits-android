package com.meera.edits.ui.review

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import com.meera.edits.R
import com.meera.edits.domain.model.Clip
import com.meera.edits.domain.selection.Explain
import com.meera.edits.ui.components.Format
import com.meera.edits.ui.components.Thumbnail

@UnstableApi
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(onBack: () -> Unit, onRender: () -> Unit, vm: ReviewViewModel = hiltViewModel()) {
    val editor by vm.state.collectAsStateWithLifecycle()
    val thumbs by vm.thumbnails.collectAsStateWithLifecycle()
    val trimming by vm.trimming.collectAsStateWithLifecycle()
    val comparing by vm.comparing.collectAsStateWithLifecycle()
    var showSkipped by remember { mutableStateOf(false) }
    val e = editor

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.review_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back)) } },
                actions = {
                    IconButton(onClick = { vm.undo() }, enabled = e?.canUndo == true) { Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.review_undo)) }
                    IconButton(onClick = { vm.redo() }, enabled = e?.canRedo == true) { Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = stringResource(R.string.review_redo)) }
                },
            )
        },
        bottomBar = {
            if (e != null) Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { showSkipped = true }) { Text(stringResource(R.string.review_skipped, e.skipped.size)) }
                Spacer(Modifier.weight(1f))
                Button(onClick = { vm.render(onRender) }, enabled = e.kept.isNotEmpty()) { Text(stringResource(R.string.review_render)) }
            }
        },
    ) { padding ->
        if (e == null) { LinearProgressIndicator(Modifier.fillMaxWidth().padding(padding)); return@Scaffold }
        Column(Modifier.fillMaxSize().padding(padding)) {
            Text(stringResource(R.string.review_total, e.kept.size, Format.clock(e.totalSeconds)), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            if (e.kept.isEmpty()) Text(stringResource(R.string.review_empty), modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            ReorderableTimeline(
                clips = e.kept,
                thumbnailFor = { c -> vm.thumbnailFor(c); thumbs[vm.thumbnailKey(c)] },
                onMove = { from, to -> vm.move(from, to) },
                onTrim = { vm.openTrim(it) },
                onRemove = { vm.remove(it.id) },
            )
        }
    }

    trimming?.let { clip ->
        TrimSheet(clip = clip, onDismiss = { vm.closeTrim() }, onApply = { i, o -> vm.trim(clip.id, i, o); vm.closeTrim() })
    }
    if (showSkipped && e != null) {
        ModalBottomSheet(onDismissRequest = { showSkipped = false }) {
            LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(e.skipped, key = { _, c -> c.id }) { _, c ->
                    vm.thumbnailFor(c)
                    SkippedRow(c, thumbs[vm.thumbnailKey(c)], onAddBack = { vm.addBack(c.id) }, onWhyNot = { vm.whyNot(c) })
                }
            }
        }
    }
    comparing?.let { (skipped, kept) ->
        CompareSheet(skipped, kept, onDismiss = { vm.closeCompare() }, onAddBack = { vm.addBack(skipped.id); vm.closeCompare() })
    }
}

@Composable
private fun ReorderableTimeline(
    clips: List<Clip>,
    thumbnailFor: (Clip) -> String?,
    onMove: (Int, Int) -> Unit,
    onTrim: (Clip) -> Unit,
    onRemove: (Clip) -> Unit,
) {
    val listState = rememberLazyListState()
    var draggingIndex by remember { mutableIntStateOf(-1) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    LazyColumn(state = listState, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        itemsIndexed(clips, key = { _, c -> c.id }) { index, clip ->
            val isDragging = index == draggingIndex
            Card(
                Modifier.fillMaxWidth().graphicsLayer { if (isDragging) { translationY = dragOffset; shadowElevation = 12f } },
                colors = CardDefaults.cardColors(containerColor = if (isDragging) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.DragHandle, contentDescription = stringResource(R.string.review_drag_hint),
                        modifier = Modifier.size(28.dp).pointerInput(clips.size) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { draggingIndex = index; dragOffset = 0f },
                                onDrag = { change, amount ->
                                    change.consume()
                                    dragOffset += amount.y
                                    val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == draggingIndex } ?: return@detectDragGesturesAfterLongPress
                                    val centre = info.offset + info.size / 2 + dragOffset
                                    val target = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index != draggingIndex && centre >= it.offset && centre <= it.offset + it.size }
                                    if (target != null) {
                                        onMove(draggingIndex, target.index)
                                        dragOffset += (info.offset - target.offset).toFloat()
                                        draggingIndex = target.index
                                    }
                                },
                                onDragEnd = { draggingIndex = -1; dragOffset = 0f },
                                onDragCancel = { draggingIndex = -1; dragOffset = 0f },
                            )
                        },
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(8.dp))
                    Thumbnail(thumbnailFor(clip), Modifier.size(width = 96.dp, height = 64.dp).clip(RoundedCornerShape(8.dp)))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("${index + 1}. ${clip.sourceName}", style = MaterialTheme.typography.titleSmall, maxLines = 1)
                        Text("${Format.clock(clip.start)} – ${Format.clock(clip.end)} · ${Format.seconds(clip.duration)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        ReasonChips(clip)
                    }
                    Column {
                        IconButton(onClick = { onTrim(clip) }) { Icon(Icons.Outlined.ContentCut, contentDescription = stringResource(R.string.review_trim)) }
                        IconButton(onClick = { onRemove(clip) }) { Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.review_remove)) }
                    }
                }
            }
        }
    }
}

@Composable
fun bucketLabel(bucket: String): String = stringResource(
    when (bucket) {
        "strong" -> R.string.bucket_strong
        "good" -> R.string.bucket_good
        else -> R.string.bucket_uncertain
    },
)

@Composable
private fun ReasonChips(clip: Clip) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        SuggestionChip(onClick = {}, label = { Text(bucketLabel(clip.bucket), style = MaterialTheme.typography.labelSmall) }, modifier = Modifier.height(26.dp))
        for (r in clip.reasons.take(3)) AssistChip(onClick = {}, label = { Text(r, style = MaterialTheme.typography.labelSmall) }, modifier = Modifier.height(26.dp))
    }
}

@Composable
private fun SkippedRow(clip: Clip, thumbnail: String?, onAddBack: () -> Unit, onWhyNot: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Thumbnail(thumbnail, Modifier.size(width = 84.dp, height = 56.dp).clip(RoundedCornerShape(8.dp)))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(clip.sourceName, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                Text("${Format.clock(clip.start)} · ${Format.seconds(clip.duration)} · ${clip.skipReason ?: ""}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onAddBack) { Text(stringResource(R.string.review_add_back)) }
                    TextButton(onClick = onWhyNot) { Text(stringResource(R.string.review_why_not)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrimSheet(clip: Clip, onDismiss: () -> Unit, onApply: (Double, Double) -> Unit) {
    val lower = maxOf(0.0, clip.start - 8.0)
    val upper = minOf(clip.sourceDuration, clip.end + 8.0)
    var range by remember(clip.id) { mutableStateOf(clip.start.toFloat()..clip.end.toFloat()) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.review_trim), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.review_in_out, Format.clock(range.start.toDouble()), Format.clock(range.endInclusive.toDouble()), Format.seconds((range.endInclusive - range.start).toDouble())))
            RangeSlider(
                value = range,
                onValueChange = { r -> if (r.endInclusive - r.start >= 0.5f) range = r },
                valueRange = lower.toFloat()..upper.toFloat(),
                modifier = Modifier.semantics { contentDescription = "Trim In and Out points" },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.review_cancel)) }
                FilledTonalButton(onClick = { onApply(range.start.toDouble(), range.endInclusive.toDouble()) }) { Text(stringResource(R.string.review_apply)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompareSheet(skipped: Clip, kept: Clip?, onDismiss: () -> Unit, onAddBack: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.review_why_not), style = MaterialTheme.typography.titleMedium)
            Text("${skipped.sourceName} · ${Format.clock(skipped.start)} · ${skipped.skipReason ?: ""}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (kept != null) {
                val lostOn = Explain.lostOn(skipped, kept)
                Text(if (lostOn == null) stringResource(R.string.review_too_close) else stringResource(R.string.review_lost_on, skipped.sourceName, labelFor(lostOn)))
                for (c in Explain.compare(skipped, kept)) {
                    Column {
                        Row(Modifier.fillMaxWidth()) {
                            Text(labelFor(c.label), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                            Text(if (c.kept >= c.skipped) stringResource(R.string.compare_kept) + " " + stringResource(R.string.review_beat) else stringResource(R.string.compare_skipped) + " " + stringResource(R.string.review_beat), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Bar(stringResource(R.string.compare_kept), c.kept, MaterialTheme.colorScheme.primary)
                        Bar(stringResource(R.string.compare_skipped), c.skipped, MaterialTheme.colorScheme.tertiary)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
                FilledTonalButton(onClick = onAddBack) { Text(stringResource(R.string.review_add_back)) }
            }
        }
    }
}

@Composable
private fun labelFor(key: String): String = stringResource(
    when (key) {
        "picture" -> R.string.compare_picture
        "sound" -> R.string.compare_sound
        "movement" -> R.string.compare_movement
        else -> R.string.compare_appeal
    },
)

@Composable
private fun Bar(label: String, value: Double, color: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(72.dp), style = MaterialTheme.typography.labelSmall)
        Box(Modifier.weight(1f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
            Box(Modifier.fillMaxWidth(value.toFloat().coerceIn(0f, 1f)).height(10.dp).background(color))
        }
        Spacer(Modifier.width(8.dp))
        Text(String.format(java.util.Locale.getDefault(), "%.2f", value), style = MaterialTheme.typography.labelSmall)
    }
}
