package com.haloapps.downloader.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Long-press a row to select it, keep your finger down and drag up or down to select every row
 * you pass over (the list scrolls by itself near the edges). Long-pressing an already-selected
 * row and dragging un-selects instead.
 *
 * [idOf] turns a LazyColumn item key into a selectable id (null = not selectable),
 * [order] is every selectable id in list order.
 */
@Composable
fun Modifier.dragSelect(
    state: LazyListState,
    scope: CoroutineScope,
    idOf: (Any) -> String?,
    order: () -> List<String>,
    selected: () -> Set<String>,
    onChange: (Set<String>) -> Unit,
): Modifier {
    val haptic = LocalHapticFeedback.current
    // Always use the latest lists/callbacks (the gesture handler lives across recompositions).
    val idOfNow by rememberUpdatedState(idOf)
    val orderNow by rememberUpdatedState(order)
    val selectedNow by rememberUpdatedState(selected)
    val onChangeNow by rememberUpdatedState(onChange)
    return this.pointerInput(Unit) {
        var anchor: String? = null
        var base: Set<String> = emptySet()
        var adding = true
        var lastY = 0f
        var scroller: Job? = null
        var speed = 0f
        val edge = 72.dp.toPx()

        fun idAt(y: Float): String? {
            val info = state.layoutInfo
            val pos = y.toInt() + info.viewportStartOffset
            return info.visibleItemsInfo.firstOrNull { pos >= it.offset && pos < it.offset + it.size }?.key?.let { idOfNow(it) }
        }

        fun extendTo(id: String) {
            val a = anchor ?: return
            val ids = orderNow()
            val i = ids.indexOf(a)
            val j = ids.indexOf(id)
            if (i < 0 || j < 0) return
            val range = ids.subList(minOf(i, j), maxOf(i, j) + 1)
            onChangeNow(if (adding) base + range else base - range.toSet())
        }

        detectDragGesturesAfterLongPress(
            onDragStart = { off ->
                val id = idAt(off.y) ?: return@detectDragGesturesAfterLongPress
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                anchor = id
                base = selectedNow()
                adding = id !in base
                lastY = off.y
                extendTo(id)
            },
            onDrag = { change, _ ->
                if (anchor == null) return@detectDragGesturesAfterLongPress
                lastY = change.position.y
                idAt(lastY)?.let(::extendTo)
                speed = when {
                    lastY < edge -> -(edge - lastY) / 3f - 4f
                    lastY > size.height - edge -> (lastY - (size.height - edge)) / 3f + 4f
                    else -> 0f
                }
                if (speed != 0f && scroller?.isActive != true) {
                    scroller = scope.launch {
                        while (isActive && speed != 0f && anchor != null) {
                            state.scrollBy(speed)
                            idAt(lastY)?.let(::extendTo)
                            delay(16)
                        }
                    }
                }
            },
            onDragEnd = { anchor = null; speed = 0f; scroller?.cancel() },
            onDragCancel = { anchor = null; speed = 0f; scroller?.cancel() },
        )
    }
}

/** Round tick shown at the start of a row while selecting. */
@Composable
fun SelectDot(checked: Boolean, visible: Boolean) {
    AnimatedVisibility(visible) {
        Box(
            Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(if (checked) MaterialTheme.colorScheme.primary else Color.Transparent)
                .border(2.dp, if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
        }
    }
}
