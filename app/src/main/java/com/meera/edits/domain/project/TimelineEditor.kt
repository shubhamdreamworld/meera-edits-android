package com.meera.edits.domain.project

import com.meera.edits.domain.model.Clip

/**
 * The review screen's edits as a pure, undoable value: kept clips in order plus the skipped
 * pool. Every operation returns a new editor; the history is a stack of states, so undo and
 * redo are exact and the ViewModel holds nothing else.
 */
data class TimelineEditor(
    val kept: List<Clip>,
    val skipped: List<Clip>,
    private val past: List<Pair<List<Clip>, List<Clip>>> = emptyList(),
    private val future: List<Pair<List<Clip>, List<Clip>>> = emptyList(),
) {
    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()
    val totalSeconds: Double get() = kept.sumOf { it.duration }

    private fun push(newKept: List<Clip>, newSkipped: List<Clip>): TimelineEditor =
        copy(kept = newKept, skipped = newSkipped, past = past + (kept to skipped), future = emptyList())

    fun undo(): TimelineEditor {
        val previous = past.lastOrNull() ?: return this
        return copy(kept = previous.first, skipped = previous.second, past = past.dropLast(1), future = future + (kept to skipped))
    }

    fun redo(): TimelineEditor {
        val next = future.lastOrNull() ?: return this
        return copy(kept = next.first, skipped = next.second, past = past + (kept to skipped), future = future.dropLast(1))
    }

    fun remove(clipId: String): TimelineEditor {
        val clip = kept.firstOrNull { it.id == clipId } ?: return this
        return push(kept.filter { it.id != clipId }, listOf(clip.copy(skipReason = "removed by you")) + skipped)
    }

    /** Bring a skipped clip back, placed by shooting time among the kept clips. */
    fun addBack(clipId: String): TimelineEditor {
        val clip = skipped.firstOrNull { it.id == clipId } ?: return this
        val restored = clip.copy(skipReason = null)
        val newKept = kept.toMutableList()
        val moment = restored.createdAt + restored.start * 1000
        val index = newKept.indexOfFirst { it.createdAt + it.start * 1000 > moment }.let { if (it < 0) newKept.size else it }
        newKept.add(index, restored)
        return push(newKept, skipped.filter { it.id != clipId })
    }

    fun move(fromIndex: Int, toIndex: Int): TimelineEditor {
        if (fromIndex !in kept.indices || toIndex !in kept.indices || fromIndex == toIndex) return this
        val list = kept.toMutableList()
        val item = list.removeAt(fromIndex)
        list.add(toIndex, item)
        return push(list, skipped)
    }

    /** Trim within the source: [inPoint]..[outPoint] in source seconds, at least 0.5 s long. */
    fun trim(clipId: String, inPoint: Double, outPoint: Double): TimelineEditor {
        val index = kept.indexOfFirst { it.id == clipId }
        if (index < 0) return this
        val clip = kept[index]
        val start = inPoint.coerceIn(0.0, maxOf(0.0, clip.sourceDuration - 0.5))
        val end = outPoint.coerceIn(start + 0.5, clip.sourceDuration)
        if (start == clip.start && end == clip.end) return this
        val list = kept.toMutableList()
        list[index] = clip.copy(start = start, duration = end - start, userTrimmed = true, speech = clip.speech.filter { it.end > start && it.start < end })
        return push(list, skipped)
    }
}
