package com.orgzly.android.ui.notes.query.agenda

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.MenuItem
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import cl.emilym.compose.units.rdp
import com.google.android.material.appbar.MaterialToolbar
import com.orgzly.R

/** Height of the sheet heading, the same with notes selected or not, so that the list stays in place. */
private val AGENDA_PENDING_HEADER_HEIGHT = 56.dp

/** Width the selection bar needs to show Open beside the other actions; on narrower sheets Open goes in its menu. */
private val AGENDA_PENDING_SELECTION_WIDTH = 368.dp

internal val AgendaPendingRow.key: String get() = "${item.note.note.id}_${item.timeType}"

/**
 * Overdue opens from the bottom, as Refine search does. The summary gives the count, the title only the name; with
 * notes selected, [selectionBar] takes the place of the title.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AgendaPendingSheet(expanded: Boolean, onDismissRequest: () -> Unit, title: String,
                                selectionBar: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    if (!expanded) return
    ModalBottomSheet(onDismissRequest = onDismissRequest) {
        Column(Modifier.testTag("agenda_pending_list")) {
            Box(Modifier.fillMaxWidth().heightIn(min = AGENDA_PENDING_HEADER_HEIGHT), contentAlignment = Alignment.CenterStart) {
                if (selectionBar != null) {
                    selectionBar()
                } else {
                    Text(title, Modifier.fillMaxWidth().padding(horizontal = 1.rdp).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            content()
        }
    }
}

/**
 * The bars of the Agenda list with notes selected, in one: the number of notes, the arrow that clears them, their
 * actions and the menu with Clock and Share.
 */
@Composable
internal fun AgendaPendingSelectionBar(count: Int, context: Context, onClear: () -> Unit, onAction: (Int) -> Unit) {
    val clear by rememberUpdatedState(onClear)
    val action by rememberUpdatedState(onAction)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val roomy = maxWidth >= AGENDA_PENDING_SELECTION_WIDTH
        AndroidView(factory = {
            MaterialToolbar(context).apply {
                setNavigationIcon(R.drawable.ic_arrow_back)
                setNavigationContentDescription(androidx.appcompat.R.string.abc_action_bar_up_description)
                contentInsetStartWithNavigation = 0
                inflateMenu(R.menu.query_cab_bottom)
                inflateMenu(R.menu.query_cab_top)
                setNavigationOnClickListener { clear() }
                setOnMenuItemClickListener { item -> action(item.itemId); true }
            }
        }, modifier = Modifier.fillMaxWidth().height(AGENDA_PENDING_HEADER_HEIGHT).testTag("agenda_pending_selection"),
            update = { toolbar ->
                toolbar.title = count.toString()
                toolbar.menu.findItem(R.id.focus)?.apply {
                    // Open acts on one note only, as in the Agenda list.
                    isVisible = count == 1
                    setShowAsAction(if (roomy) MenuItem.SHOW_AS_ACTION_ALWAYS else MenuItem.SHOW_AS_ACTION_NEVER)
                }
            })
    }
}

/** The notes as in the Agenda list: plain rows with its divider between them, those in [selected] marked. */
@Composable
internal fun AgendaPendingList(rows: List<AgendaPendingRow>, selected: Set<String>,
                               onClick: (AgendaPendingRow) -> Unit, onLongClick: (AgendaPendingRow) -> Unit,
                               state: LazyListState, renderer: AgendaPendingNoteRenderer,
                               onNoteAction: (Set<Long>, Int) -> Unit = { _, _ -> }) {
    val divider = renderer.divider
    LazyColumn(Modifier.fillMaxWidth().testTag("agenda_pending_rows"), state = state) {
        itemsIndexed(rows, key = { _, row -> row.key }, contentType = { _, _ -> "note" }) { index, row ->
            AgendaPendingNote(row, onClick = { onClick(row) },
                modifier = if (index < rows.lastIndex) Modifier.dividerBelow(divider) else Modifier,
                renderer = renderer, onNoteAction = onNoteAction, selected = row.key in selected,
                onLongClick = { onLongClick(row) })
        }
    }
}

/** Room below the row for [divider], drawn there as the Agenda list draws it. */
private fun Modifier.dividerBelow(divider: Drawable?): Modifier {
    val height = divider?.intrinsicHeight?.coerceAtLeast(0) ?: 0
    if (divider == null || height == 0) return this
    return drawBehind {
        divider.setBounds(0, size.height.toInt() - height, size.width.toInt(), size.height.toInt())
        divider.draw(drawContext.canvas.nativeCanvas)
    }.layout { measurable, constraints ->
        val placeable = measurable.measure(constraints.copy(
            minHeight = (constraints.minHeight - height).coerceAtLeast(0),
            maxHeight = if (constraints.hasBoundedHeight) (constraints.maxHeight - height).coerceAtLeast(0)
                else constraints.maxHeight))
        layout(placeable.width, placeable.height + height) { placeable.place(0, 0) }
    }
}
