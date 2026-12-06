package com.mediacard.overlay

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * iOS-style "fat" slider: thin pill at rest, grows thicker while the finger is down.
 * Dragging is relative (like iOS) so grabbing the bar never makes the value jump; a tap jumps.
 */
@Composable
fun IOSSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    idleHeight: Dp = 7.dp,
    activeHeight: Dp = 13.dp,
    onActiveChange: (Boolean) -> Unit = {},
) {
    var active by remember { mutableStateOf(false) }
    var local by remember { mutableFloatStateOf(value) }
    val latestValue by rememberUpdatedState(value)
    val change by rememberUpdatedState(onValueChange)
    val finished by rememberUpdatedState(onValueChangeFinished)
    val activeCb by rememberUpdatedState(onActiveChange)

    val h by animateDpAsState(
        if (active) activeHeight else idleHeight,
        spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMediumLow), label = "h",
    )
    val sx by animateFloatAsState(if (active) 1.025f else 1f, spring(0.6f, 500f), label = "sx")
    val shown = (if (active) local else value).coerceIn(0f, 1f)

    Box(
        modifier
            .height(32.dp)
            .graphicsLayer { scaleX = sx }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val width = size.width.toFloat().coerceAtLeast(1f)
                    active = true
                    activeCb(true)
                    local = latestValue.coerceIn(0f, 1f)
                    var last = down.position.x
                    var travelled = 0f
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        val dx = ch.position.x - last
                        last = ch.position.x
                        travelled += abs(dx)
                        if (dx != 0f) {
                            local = (local + dx / width).coerceIn(0f, 1f)
                            change(local)
                            ch.consume()
                        }
                    }
                    if (travelled < viewConfiguration.touchSlop) {
                        local = (down.position.x / width).coerceIn(0f, 1f)
                        change(local)
                    }
                    finished(local)
                    active = false
                    activeCb(false)
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(h)
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = if (enabled) 0.22f else 0.12f)),
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(shown)
                    .background(Color.White.copy(alpha = if (active) 1f else 0.82f)),
            )
        }
    }
}
