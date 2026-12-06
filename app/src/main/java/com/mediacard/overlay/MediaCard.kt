@file:OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)

package com.mediacard.overlay

import android.media.session.PlaybackState
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private val Dim = Color.White.copy(alpha = 0.6f)

/** Drag handler using raw screen Y so the moving window doesn't skew the deltas. */
private fun Modifier.windowDrag(a: CardActions) = pointerInteropFilter { ev ->
    when (ev.actionMasked) {
        MotionEvent.ACTION_DOWN -> a.onDragStart(ev.rawX, ev.rawY)
        MotionEvent.ACTION_MOVE -> a.onDrag(ev.rawX, ev.rawY)
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> a.onDragEnd(ev.rawX, ev.rawY)
    }
    true
}

/** Corner resize handle, also in raw screen coordinates. */
private fun Modifier.resizeDrag(a: CardActions) = pointerInteropFilter { ev ->
    when (ev.actionMasked) {
        MotionEvent.ACTION_DOWN -> a.onResizeStart(ev.rawX, ev.rawY)
        MotionEvent.ACTION_MOVE -> a.onResize(ev.rawX, ev.rawY)
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> a.onResizeEnd()
    }
    true
}

private fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/**
 * Minimal capsule: grabber, one-line seek bar with current / total time, and -10s · play/pause · +10s.
 * The grabber and every empty gap between buttons are drag handles (move up/down, pull down to collapse).
 */
@Composable
fun MediaCard(actions: CardActions, visible: Boolean, scale: Float, docked: Boolean = false) {
    val snap by MediaHub.snapshot.collectAsStateCompat()
    val s = snap
    val base = LocalDensity.current
    // Scale every dp/sp inside the card at once, so the slider and buttons grow proportionally.
    CompositionLocalProvider(LocalDensity provides Density(base.density * scale, base.fontScale)) {
        Box(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = if (docked) 4.dp else 0.dp, bottom = 6.dp),
            ) {
                // Docked under a PiP window the capsule is locked in place: no grabber, no resize handle.
                if (!docked) {
                    Box(
                        Modifier.fillMaxWidth().height(14.dp).windowDrag(actions),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(32.dp, 4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.35f)))
                    }
                }
                SeekRow(s, visible)
                TransportRow(s, actions)
            }
            if (!docked) ResizeHandle(actions, Modifier.align(Alignment.BottomEnd))
        }
    }
}

/** Subtle diagonal grip in the bottom-right corner; drag it to resize the whole capsule. */
@Composable
private fun ResizeHandle(actions: CardActions, modifier: Modifier) {
    Box(modifier.size(30.dp).resizeDrag(actions), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(12.dp).offset(x = (-2).dp, y = (-2).dp)) {
            val c = Color.White.copy(alpha = 0.4f)
            val w = 1.6.dp.toPx()
            drawLine(c, Offset(size.width, size.height * 0.15f), Offset(size.width * 0.15f, size.height), w, StrokeCap.Round)
            drawLine(c, Offset(size.width, size.height * 0.6f), Offset(size.width * 0.6f, size.height), w, StrokeCap.Round)
        }
    }
}

@Composable
private fun SeekRow(s: MediaSnapshot?, visible: Boolean) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(s?.isPlaying, visible) {
        while (s?.isPlaying == true && visible) {
            now = SystemClock.elapsedRealtime()
            delay(100)
        }
        now = SystemClock.elapsedRealtime()
    }
    val dur = s?.durationMs ?: 0L
    val pos = s?.positionAt(now) ?: 0L

    var dragging by remember { mutableStateOf(false) }
    var dragFrac by remember { mutableFloatStateOf(0f) }
    // After release, hold the target until the session reports the new position (avoids snap-back).
    var hold by remember { mutableStateOf<Pair<Float, Long>?>(null) }
    LaunchedEffect(hold) { if (hold != null) { delay(1500); hold = null } }
    val held = hold?.takeIf { (s?.positionUpdateTime ?: 0L) <= it.second }
    var lastSeekAt by remember { mutableLongStateOf(0L) }

    val frac = when {
        dragging -> dragFrac
        held != null -> held.first
        dur > 0 -> pos.toFloat() / dur
        else -> 0f
    }
    val shownPos = if (dur > 0) (frac * dur).toLong() else pos
    val timeStyle = TextStyle(
        color = Dim, fontSize = 11.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum",
    )

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (s != null) fmt(shownPos) else "--:--", style = timeStyle,
            textAlign = TextAlign.Start, modifier = Modifier.widthIn(min = 36.dp))
        Spacer(Modifier.width(8.dp))
        IOSSlider(
            value = frac,
            enabled = dur > 0 && MediaHub.controller != null,
            onActiveChange = { dragging = it },
            onValueChange = { f ->
                dragFrac = f
                val t = SystemClock.uptimeMillis()
                if (t - lastSeekAt >= 80) { // live-scrub, throttled so Chrome isn't flooded
                    lastSeekAt = t
                    MediaHub.controller?.transportControls?.seekTo((f * dur).toLong())
                }
            },
            onValueChangeFinished = { f ->
                MediaHub.controller?.transportControls?.seekTo((f * dur).toLong())
                hold = f to (s?.positionUpdateTime ?: 0L)
                dragFrac = f
            },
            modifier = Modifier.weight(1f),
            idleHeight = 6.dp,
            activeHeight = 12.dp,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            when { s == null -> "--:--"; dur > 0 -> fmt(dur); else -> "LIVE" },
            style = timeStyle, textAlign = TextAlign.End, modifier = Modifier.widthIn(min = 36.dp),
        )
    }
}

@Composable
private fun TransportRow(s: MediaSnapshot?, actions: CardActions) {
    fun seekBy(delta: Long) {
        val c = MediaHub.controller ?: return
        val snap = MediaHub.snapshot.value ?: return
        var target = (snap.positionAt() + delta).coerceAtLeast(0)
        if (snap.durationMs > 0) target = target.coerceAtMost(snap.durationMs)
        c.transportControls.seekTo(target)
    }
    Row(Modifier.fillMaxWidth().height(60.dp), verticalAlignment = Alignment.CenterVertically) {
        DragGap(actions)
        PressButton(hit = 56.dp, onClick = { seekBy(-10_000) }) {
            Icon(Icons.Rounded.Replay10, "Back 10 seconds", tint = Color.White, modifier = Modifier.size(30.dp))
        }
        DragGap(actions)
        PressButton(hit = 60.dp, onClick = {
            val c = MediaHub.controller ?: return@PressButton
            if (MediaHub.snapshot.value?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause()
            else c.transportControls.play()
        }) {
            AnimatedContent(
                targetState = s?.isPlaying == true,
                transitionSpec = {
                    (scaleIn(spring(0.6f, 600f), 0.6f) + fadeIn()) togetherWith (scaleOut(targetScale = 0.6f) + fadeOut())
                },
                label = "pp",
            ) { playing ->
                Icon(
                    if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (playing) "Pause" else "Play",
                    tint = Color.White,
                    modifier = Modifier.size(44.dp),
                )
            }
        }
        DragGap(actions)
        PressButton(hit = 56.dp, onClick = { seekBy(10_000) }) {
            Icon(Icons.Rounded.Forward10, "Forward 10 seconds", tint = Color.White, modifier = Modifier.size(30.dp))
        }
        DragGap(actions)
    }
}

/** Empty space between buttons that doubles as a drag handle for moving / collapsing the capsule. */
@Composable
private fun RowScope.DragGap(actions: CardActions) {
    Box(Modifier.weight(1f).fillMaxHeight().windowDrag(actions))
}

/** Wide hit area with an iOS-style shrink + soft highlight on press. */
@Composable
private fun PressButton(hit: Dp, onClick: () -> Unit, content: @Composable () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val sc by animateFloatAsState(if (pressed) 0.82f else 1f, spring(0.45f, 800f), label = "pb")
    val bg by animateFloatAsState(if (pressed) 0.14f else 0f, label = "pbg")
    Box(
        Modifier.size(hit).combinedClickable(src, null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(hit - 6.dp).scale(sc).clip(CircleShape).background(Color.White.copy(alpha = bg)),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

/** Thin glowing pill at the bottom-right edge; tap or swipe left to bring the card back. */
@Composable
fun GlowBar(onExpand: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    Box(
        Modifier
            .fillMaxSize()
            .combinedClickable(src, null, onClick = onExpand)
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, dx -> if (dx < -6f) { change.consume(); onExpand() } }
            },
    ) {
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 3.dp)
                .size(5.dp, 72.dp)
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.White.copy(alpha = 0.25f),
                            Color.White.copy(alpha = 0.85f),
                            Color.White.copy(alpha = 0.25f),
                        ),
                    ),
                ),
        )
    }
}
