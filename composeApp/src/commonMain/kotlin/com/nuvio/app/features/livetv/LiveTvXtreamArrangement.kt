package com.nuvio.app.features.livetv

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import kotlinx.serialization.json.Json

@Composable
internal fun rememberXtreamArrangement(key: String): XtreamArrangement =
    remember(key) { XtreamArrangement(key) }

/**
 * Per-account channel/catalog order + hidden state. The [key] already carries
 * the account suffix, so each Xtream account keeps its own arrangement.
 */
internal class XtreamArrangement(private val key: String) {
    private data class Arrangement(val order: List<String>, val hiddenIds: Set<String>)

    private var saved by mutableStateOf(Arrangement(read("order"), read("hidden").toSet()))
    private var draft by mutableStateOf<Arrangement?>(null)
    private val current get() = draft ?: saved

    fun begin() { draft = saved }
    fun cancel() { draft = null }

    fun save() {
        val updated = draft ?: return
        write("order", updated.order)
        write("hidden", updated.hiddenIds.toList())
        saved = updated
        draft = null
    }

    fun hidden(id: String): Boolean = id in current.hiddenIds

    fun <T> ordered(items: List<T>, id: (T) -> String): List<T> {
        val order = current.order
        if (order.isEmpty()) return items
        val rank = order.withIndex().associate { it.value to it.index }
        return items.sortedBy { rank[id(it)] ?: Int.MAX_VALUE }
    }

    fun move(ids: List<String>, index: Int, offset: Int) {
        val currentDraft = draft ?: return
        if (index + offset !in ids.indices) return
        val order = ids.toMutableList().apply {
            val movingId = removeAt(index)
            add(index + offset, movingId)
        }
        draft = currentDraft.copy(order = order)
    }

    fun setVisible(id: String, visible: Boolean) {
        val currentDraft = draft ?: return
        val hidden = if (visible) currentDraft.hiddenIds - id else currentDraft.hiddenIds + id
        draft = currentDraft.copy(hiddenIds = hidden)
    }

    /** Move one row and persist immediately (catalog edit sheet). */
    fun moveAndSave(ids: List<String>, index: Int, offset: Int) {
        if (draft == null) begin()
        move(ids, index, offset)
        save()
    }

    /** Hide/show one row and persist immediately (options-sheet action). */
    fun setVisibleAndSave(id: String, visible: Boolean) {
        begin()
        setVisible(id, visible)
        save()
    }

    private fun read(suffix: String): List<String> = runCatching {
        Json.decodeFromString<List<String>>(LiveTvStorage.loadXtreamCatalogPreference("$key-$suffix").orEmpty())
    }.getOrDefault(emptyList())

    private fun write(suffix: String, ids: List<String>) =
        LiveTvStorage.saveXtreamCatalogPreference("$key-$suffix", Json.encodeToString(ids))
}

@Composable
internal fun XtreamCatalogName(name: String, onOpen: () -> Unit, onArrange: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Surface(
        modifier = Modifier.fillMaxWidth()
            .combinedClickable(onClick = onOpen, onLongClick = onArrange),
        color = tokens.colors.surface,
        shape = tokens.shapes.compactCard,
        border = BorderStroke(NuvioTokens.Border.thin, tokens.colors.borderSubtle),
    ) {
        Text(
            name,
            color = tokens.colors.textPrimary,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        )
    }
}

@Composable
internal fun XtreamArrangeActions(onSave: () -> Unit, onCancel: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onSave) { Text("Save") }
        TextButton(onClick = onCancel) { Text("Cancel") }
    }
}

/**
 * One reorder/hide row as a neat card in the app style. Reordering is by
 * long-press + drag (no arrows); visibility is a switch with an eye icon.
 */
@Composable
internal fun XtreamArrangementRow(
    name: String,
    visible: Boolean,
    index: Int,
    size: Int,
    onVisibility: (Boolean) -> Unit,
    onMove: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onDraggingChanged: (Boolean) -> Unit = {},
) {
    val tokens = MaterialTheme.nuvio
    val move by rememberUpdatedState(onMove)
    val currentIndex by rememberUpdatedState(index)
    val count by rememberUpdatedState(size)
    var dragging by remember { mutableStateOf(false) }
    var dragOffsetY by remember { mutableStateOf(0f) }
    var rowHeightPx by remember { mutableStateOf(0f) }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { rowHeightPx = it.height.toFloat() }
            .zIndex(if (dragging) 1f else 0f)
            .graphicsLayer {
                translationY = if (dragging) dragOffsetY else 0f
                scaleX = if (dragging) 1.02f else 1f
                scaleY = if (dragging) 1.02f else 1f
                shadowElevation = if (dragging) 12f else 0f
            }
            .alpha(if (visible) 1f else 0.55f)
            .pointerInput(Unit) {
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        dragging = true
                        dragOffsetY = 0f
                        onDraggingChanged(true)
                    },
                    onDragEnd = {
                        dragging = false
                        dragOffsetY = 0f
                        onDraggingChanged(false)
                    },
                    onDragCancel = {
                        dragging = false
                        dragOffsetY = 0f
                        onDraggingChanged(false)
                    },
                    onDrag = { change, delta ->
                        change.consume()
                        val rowHeight = if (rowHeightPx > 0f) rowHeightPx else 76.dp.toPx()
                        dragOffsetY += delta.y
                        while (dragOffsetY >= rowHeight && currentIndex < count - 1) {
                            move(1)
                            dragOffsetY -= rowHeight
                        }
                        while (dragOffsetY <= -rowHeight && currentIndex > 0) {
                            move(-1)
                            dragOffsetY += rowHeight
                        }
                    },
                )
            },
        color = if (dragging) tokens.colors.surfaceElevated else tokens.colors.surface,
        shape = tokens.shapes.compactCard,
        border = BorderStroke(
            NuvioTokens.Border.thin,
            if (dragging) tokens.colors.accent else tokens.colors.borderSubtle,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(tokens.colors.overlaySelected),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DragHandle,
                    contentDescription = null,
                    tint = tokens.colors.accent,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    name,
                    color = tokens.colors.textPrimary,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { onVisibility(!visible) }) {
                Icon(
                    imageVector = if (visible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                    contentDescription = null,
                    tint = if (visible) tokens.colors.accent else tokens.colors.textMuted,
                )
            }
            Switch(checked = visible, onCheckedChange = onVisibility)
        }
    }
}
