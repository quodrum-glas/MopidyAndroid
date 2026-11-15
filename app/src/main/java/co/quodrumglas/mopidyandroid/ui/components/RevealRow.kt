package co.quodrumglas.mopidyandroid.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** One revealable action button. */
data class RevealAction(
    val icon: ImageVector,
    val label: String,
    val container: Color,
    val content: Color,
    val onAction: () -> Unit,
)

/**
 * Remembers which single row (by key) is currently swiped open, so opening one
 * closes any other. Create one per list and pass it to each [RevealRow].
 */
class RevealController {
    var openKey by mutableStateOf<Any?>(null)
        internal set

    fun open(key: Any) { openKey = key }
    fun closeAll() { openKey = null }
}

@Composable
fun rememberRevealController(): RevealController = remember { RevealController() }

/**
 * A row that slides horizontally to reveal action buttons:
 *   - swipe RIGHT (content moves right) reveals [leftActions] on the left edge,
 *   - swipe LEFT reveals [rightActions] on the right edge.
 * Up to 2 actions per side. Tap a revealed button to run it (the row then
 * closes). A normal tap on the content (when closed) runs [onClick]; when open,
 * a content tap just closes the row. Only one row in a [controller] stays open.
 *
 * The buttons sit in a fixed-width strip behind the sliding [content]; the
 * content is translated by the drag offset to expose them.
 */
@Composable
fun RevealRow(
    rowKey: Any,
    controller: RevealController,
    leftActions: List<RevealAction>,
    rightActions: List<RevealAction>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongPress: (() -> Unit)? = null,
    actionWidth: Dp = 72.dp,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }

    val leftWidthPx = with(density) { (actionWidth * leftActions.size).toPx() }
    val rightWidthPx = with(density) { (actionWidth * rightActions.size).toPx() }

    // If another row opens (controller key changes away from us), snap closed.
    LaunchedEffect(controller.openKey) {
        if (controller.openKey != rowKey && offset.value != 0f) {
            offset.animateTo(0f)
        }
    }

    fun settle() {
        scope.launch {
            val target = when {
                offset.value > leftWidthPx * 0.4f && leftActions.isNotEmpty() -> leftWidthPx
                offset.value < -rightWidthPx * 0.4f && rightActions.isNotEmpty() -> -rightWidthPx
                else -> 0f
            }
            offset.animateTo(target)
            if (target == 0f) {
                if (controller.openKey == rowKey) controller.closeAll()
            } else {
                controller.open(rowKey)
            }
        }
    }

    fun close() {
        scope.launch { offset.animateTo(0f) }
        if (controller.openKey == rowKey) controller.closeAll()
    }

    Box(modifier = modifier.fillMaxWidth()) {
        // Left action strip (revealed when content slides right). matchParentSize
        // ties the strip's height to the Box, whose height the content defines,
        // so the buttons are exactly as tall as the row.
        if (leftActions.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .matchParentSize()
                    .align(Alignment.CenterStart),
            ) {
                leftActions.forEach { action ->
                    ActionButton(action, actionWidth) {
                        action.onAction()
                        close()
                    }
                }
            }
        }
        // Right action strip (revealed when content slides left).
        if (rightActions.isNotEmpty()) {
            Row(
                modifier = Modifier.matchParentSize(),
                horizontalArrangement = Arrangement.End,
            ) {
                rightActions.forEach { action ->
                    ActionButton(action, actionWidth) {
                        action.onAction()
                        close()
                    }
                }
            }
        }

        // Sliding content.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { translationX = offset.value }
                .pointerInput(leftWidthPx, rightWidthPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // Wait for horizontal touch-slop to be crossed. Returns
                        // the pointer change and the signed slop direction, or
                        // null if the gesture ended first.
                        var overSlop = 0f
                        val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                            overSlop = over
                            // Decide ownership on the FIRST horizontal move:
                            // claim only if the row can reveal in this
                            // direction (rightward needs a left strip, leftward
                            // a right strip). Otherwise leave the gesture
                            // unconsumed so the parent pager handles it (e.g.
                            // swipe back to Now Playing).
                            val canMove = when {
                                over > 0f -> leftWidthPx > 0f
                                over < 0f -> rightWidthPx > 0f
                                else -> false
                            }
                            if (canMove) change.consume()
                        }
                        val canMove = when {
                            overSlop > 0f -> leftWidthPx > 0f
                            overSlop < 0f -> rightWidthPx > 0f
                            else -> false
                        }
                        if (drag == null || !canMove) return@awaitEachGesture

                        // We own the gesture: apply the slop delta, then track
                        // the rest of the drag until release.
                        scope.launch {
                            offset.snapTo(
                                (offset.value + overSlop).coerceIn(-rightWidthPx, leftWidthPx),
                            )
                        }
                        horizontalDrag(drag.id) { change ->
                            val delta = change.positionChange().x
                            change.consume()
                            scope.launch {
                                offset.snapTo(
                                    (offset.value + delta).coerceIn(-rightWidthPx, leftWidthPx),
                                )
                            }
                        }
                        settle()
                    }
                }
                .combinedClickable(
                    onClick = {
                        if (offset.value != 0f) close() else onClick()
                    },
                    onLongClick = onLongPress?.let {
                        { if (offset.value == 0f) it() }
                    },
                ),
        ) {
            content()
        }
    }
}

@Composable
private fun ActionButton(
    action: RevealAction,
    width: Dp,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .width(width)
            .fillMaxHeight()
            .background(action.container)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = action.icon,
            contentDescription = action.label,
            tint = action.content,
        )
    }
}
