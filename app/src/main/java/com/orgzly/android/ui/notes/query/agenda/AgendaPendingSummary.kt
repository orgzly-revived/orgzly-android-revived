package com.orgzly.android.ui.notes.query.agenda

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.orgzly.R
import com.orgzly.android.prefs.AppPreferences

internal val AgendaGridColors.pendingBackground: Color
    get() = lerp(blockBackground, Color.White, 0.06f)

@Composable
internal fun agendaPendingCaption(entries: List<AgendaPendingEntry>, compact: Boolean = false): String {
    val overdue = stringResource(R.string.overdue)
    return if (compact) overdue else "$overdue ${entries.sumOf { it.dates.size }}"
}

@Composable
internal fun AgendaPendingSummary(entries: List<AgendaPendingEntry>, onNoteOpen: (Long) -> Unit, modifier: Modifier,
                                  mode: AgendaViewMode = AgendaViewMode.DAY,
                                  dayProgress: () -> Float = { if (mode == AgendaViewMode.DAY) 0f else 1f },
                                  onNoteAction: (Set<Long>, Int) -> Unit = { _, _ -> }) {
    val colors = agendaGridColors()
    val dimensions = mode.gridDimensions
    val density = LocalDensity.current
    val rowHeight = dimensions.allDayRowHeight * maxOf(1f, density.fontScale)
    val paint = rememberAgendaTitlePaints(dimensions.allDayTextSize, colors).regular
    var expanded by rememberSaveable { mutableStateOf(false) }
    var contentFits by remember { mutableStateOf(true) }
    val rows = remember(entries) { agendaPendingRows(entries) }
    val renderer = rememberAgendaPendingNoteRenderer()
    // Notes chosen with a long press, as in the Agenda list; those that leave Overdue leave the selection too.
    var selectedKeys by rememberSaveable { mutableStateOf(listOf<String>()) }
    val selected = remember(selectedKeys, rows) { rows.map { it.key }.filterTo(linkedSetOf()) { it in selectedKeys } }
    LaunchedEffect(selected) { if (selected.size != selectedKeys.size) selectedKeys = selected.toList() }
    val reverseClick = remember(expanded) { AppPreferences.isReverseNoteClickAction(renderer.context) }
    val listState = rememberLazyListState()
    val caption = agendaPendingCaption(entries)
    val description = stringResource(if (expanded) R.string.agenda_grid_collapse_pending else R.string.agenda_grid_expand_pending)

    Spacer(modifier.fillMaxWidth().height(rowHeight)
        .padding(bottom = dimensions.allDayBlockSpacing).clip(RoundedCornerShape(5.dp))
        .background(colors.pendingBackground)
        .clickable(role = Role.Button, onClickLabel = description) { expanded = true }
        .semantics {
            stateDescription = description
            contentDescription = caption
            if (contentFits) text = AnnotatedString(caption)
        }
        .testTag("agenda_pending_summary")
        .onSizeChanged { size ->
            contentFits = density.agendaBlockTitleFits(Size(size.width.toFloat(), size.height.toFloat()),
                agendaBlockPadding(dayProgress()), dimensions.allDayTextSize)
        }
        .drawWithCache {
            val geometry = agendaBlockGeometry(size, this, agendaBlockPadding(dayProgress()), dimensions.allDayTextSize,
                centered = true, compactLane = false, layoutDirection)
            val rtl = layoutDirection == LayoutDirection.Rtl
            onDrawBehind {
                if (geometry != null) {
                    drawAgendaSingleLineTitle(drawContext.canvas.nativeCanvas, caption, geometry.title, size.height, paint, rtl,
                        secondaryFrom = caption.lastIndexOf(' ') + 1, secondaryColor = colors.secondaryText.toArgb())
                }
            }
        })
    fun close() {
        expanded = false
        selectedKeys = emptyList()
    }
    fun toggle(row: AgendaPendingRow) {
        selectedKeys = (if (row.key in selected) selected - row.key else selected + row.key).toList()
    }
    fun open(row: AgendaPendingRow) {
        close()
        onNoteOpen(row.item.note.note.id)
    }
    val selectedIds = rows.filter { it.key in selected }.mapTo(linkedSetOf()) { it.item.note.note.id }
    AgendaPendingSheet(expanded = expanded, onDismissRequest = ::close,
        title = agendaPendingCaption(entries, compact = true),
        selectionBar = if (selected.isEmpty()) null else {
            { AgendaPendingSelectionBar(selected.size, renderer.context, onClear = { selectedKeys = emptyList() },
                onAction = { onNoteAction(selectedIds, it) }) }
        }) {
        BackHandler(enabled = selected.isNotEmpty()) { selectedKeys = emptyList() }
        // A tap and a long press as in the Agenda list, the setting that swaps them included.
        AgendaPendingList(rows, selected,
            onClick = { row -> if (reverseClick || selected.isNotEmpty()) toggle(row) else open(row) },
            onLongClick = { row -> if (reverseClick) open(row) else toggle(row) },
            state = listState, renderer = renderer, onNoteAction = onNoteAction)
    }
}
