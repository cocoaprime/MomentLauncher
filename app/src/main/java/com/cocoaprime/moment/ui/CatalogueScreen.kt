package com.cocoaprime.moment.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cocoaprime.moment.state.MenuNavigator

private val secondary = Color(0xFFBAC2CE)

private fun LazyListState.isVisible(index: Int): Boolean {
    val info = layoutInfo
    val item = info.visibleItemsInfo.find { it.index == index } ?: return false
    return item.offset >= info.viewportStartOffset &&
        (item.offset + item.size <= (info.viewportEndOffset - info.afterContentPadding) || item.offset == info.viewportStartOffset)
}

/** A full controller order, even while most rows are outside the lazy composition. */
@Composable
internal fun NavigableRows(
    scope: MenuScope, rows: List<String>, position: Map<String, Int>,
    type: (Int) -> String, footerLabel: String = "Details", content: @Composable (Int, Boolean) -> Unit,
) {
    val model = scope.model
    val list = rememberLazyListState()
    if (scope.active) RevealFocusedRow(scope, list, rows, position)
    LazyColumn(Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(9.dp),
        contentPadding = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues()) {
        itemsIndexed(rows, key = { _, key -> key }, contentType = { index, _ -> type(index) }) { index, key ->
            val focused by remember(scope, key) {
                derivedStateOf { scope.active && model.focusedControl() == key }
            }
            content(index, focused)
        }
        item(key = "details", contentType = "footer") {
            val focus = if (scope.active) model.focusedControl() else null
            FlowRow(itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = model::confirm, enabled = scope.active, modifier = Modifier.rowFocus(focus == "details")) {
                    Text(footerLabel)
                }
                val action = if (focus == "details" || focus in position) footerLabel else "Select"
                val hint = "${model.confirmLabel}  $action    ·    ${model.backLabel}  Back"
                Text(hint, color = secondary, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
    }
}

// Observe focus and manual reveal requests outside the lazy item provider. A
// one-step move should update the old and new highlight, not rebuild all rows.
@Composable
private fun RevealFocusedRow(
    scope: MenuScope, list: LazyListState, rows: List<String>, position: Map<String, Int>,
) {
    val model = scope.model
    val focus = model.focusedControl()
    var reveal by remember { mutableIntStateOf(0) }
    DisposableEffect(scope.navigator, scope.page, list) {
        val catalogue = MenuNavigator.Catalogue(list::isVisible) { reveal++ }
        if (scope.active) scope.navigator.attach(catalogue)
        onDispose {
            scope.navigator.detach(catalogue)
        }
    }
    val index = if (focus == "details") rows.size else position[focus]
        ?: position[model.defaultControl()]
    // A retry banner, queue controls or newly wrapped filters can shrink the list
    // while the same row stays focused. Re-reveal it without reacting to manual scrolling.
    val viewport by remember(list) { derivedStateOf {
        list.layoutInfo.viewportEndOffset - list.layoutInfo.afterContentPadding
    } }
    LaunchedEffect(list, index, reveal, rows, viewport) {
        if (index == null) return@LaunchedEffect
        withFrameNanos { }
        val info = list.layoutInfo
        val item = info.visibleItemsInfo.find { it.index == index }
        when {
            item == null || item.size > info.viewportEndOffset - info.afterContentPadding - info.viewportStartOffset ->
                list.scrollToItem(index)
            item.offset < info.viewportStartOffset -> list.scrollBy((item.offset - info.viewportStartOffset).toFloat())
            item.offset + item.size > (info.viewportEndOffset - info.afterContentPadding) ->
                list.scrollBy((item.offset + item.size - (info.viewportEndOffset - info.afterContentPadding)).toFloat())
        }
    }
}

internal fun Modifier.rowFocus(focused: Boolean): Modifier = if (focused) {
    border(3.dp, Color(0xFF83F5D6), RoundedCornerShape(14.dp))
} else this
