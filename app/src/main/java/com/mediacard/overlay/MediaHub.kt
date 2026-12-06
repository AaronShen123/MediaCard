package com.mediacard.overlay

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** Immutable view of the currently focused media session. */
data class MediaSnapshot(
    val packageName: String,
    val appLabel: String,
    val title: String,
    val artist: String,
    val art: Bitmap?,
    val durationMs: Long,
    val state: Int,
    val positionMs: Long,
    val positionUpdateTime: Long,
    val speed: Float,
    val actions: Long,
) {
    val isPlaying: Boolean get() = state == PlaybackState.STATE_PLAYING
    val canSeek: Boolean get() = durationMs > 0 && (actions and PlaybackState.ACTION_SEEK_TO) != 0L

    /** Position extrapolated from the last PlaybackState update (no polling of the session needed). */
    fun positionAt(now: Long = SystemClock.elapsedRealtime()): Long {
        var p = positionMs
        if (state == PlaybackState.STATE_PLAYING && positionUpdateTime > 0) {
            p += ((now - positionUpdateTime) * speed).toLong()
        }
        p = p.coerceAtLeast(0)
        return if (durationMs > 0) p.coerceAtMost(durationMs) else p
    }
}

sealed interface HubEvent {
    /** A session just entered PLAYING (new video, replay, or new session). */
    data class AutoExpand(val reason: String) : HubEvent
    /** No usable media session remains. */
    data object SessionsGone : HubEvent
    /** User left the player (home screen / another app, not in PiP): hide at once and lock wake-up. */
    data object LeftPlayer : HubEvent
}

/**
 * In-process event bus between [MediaListenerService] (producer) and [OverlayService] (consumer).
 * Callbacks arrive on the main looper and are emitted with tryEmit, so the overlay reacts in the same frame.
 */
object MediaHub {
    private val _snapshot = MutableStateFlow<MediaSnapshot?>(null)
    val snapshot: StateFlow<MediaSnapshot?> = _snapshot.asStateFlow()

    private val _events = MutableSharedFlow<HubEvent>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<HubEvent> = _events.asSharedFlow()

    val listenerConnected = MutableStateFlow(false)

    /** The only app whose media sessions are tracked at all. */
    const val CHROME = "com.android.chrome"

    /** Current foreground app as seen by [PipWatchService]; null = unknown (accessibility service off). */
    val foregroundPkg = MutableStateFlow<String?>(null)

    /**
     * May the card be shown / woken right now? Requires a Chrome media session AND Chrome being on
     * screen (foreground or its PiP window). Without the accessibility service the foreground is
     * unknown, so only the session condition applies.
     */
    fun mayShow(): Boolean {
        if (snapshot.value == null) return false
        if (pipBounds.value != null) return true
        val fg = foregroundPkg.value ?: return true
        return fg == CHROME
    }

    /** Screen bounds of the current Picture-in-Picture window (from [PipWatchService]), null if none. */
    val pipBounds = MutableStateFlow<android.graphics.Rect?>(null)

    @Volatile
    var controller: MediaController? = null
        private set

    private val labelCache = HashMap<String, String>()

    fun publish(ctx: Context, c: MediaController?) {
        controller = c
        _snapshot.value = c?.let { snapshotOf(ctx, it) }
    }

    fun emit(e: HubEvent) {
        _events.tryEmit(e)
    }

    private fun snapshotOf(ctx: Context, c: MediaController): MediaSnapshot {
        val md = c.metadata
        val ps = c.playbackState
        val pkg = c.packageName
        val label = labelCache.getOrPut(pkg) {
            runCatching {
                val pm = ctx.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }.getOrDefault(pkg)
        }
        return MediaSnapshot(
            packageName = pkg,
            appLabel = label,
            title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: md?.description?.title?.toString() ?: "",
            artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: md?.description?.subtitle?.toString() ?: "",
            art = md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON),
            durationMs = md?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0) ?: 0L,
            state = ps?.state ?: PlaybackState.STATE_NONE,
            positionMs = ps?.position ?: 0L,
            positionUpdateTime = ps?.lastPositionUpdateTime ?: 0L,
            speed = ps?.playbackSpeed?.takeIf { it != 0f } ?: 1f,
            actions = ps?.actions ?: 0L,
        )
    }
}
