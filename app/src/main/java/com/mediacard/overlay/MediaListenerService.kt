package com.mediacard.overlay

import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.util.Log

/**
 * Event-driven media session tracker. No polling: everything is driven by
 * OnActiveSessionsChangedListener + MediaController.Callback on the main looper.
 */
class MediaListenerService : NotificationListenerService() {

    private val handler = Handler(Looper.getMainLooper())
    private var msm: MediaSessionManager? = null
    private val tracked = LinkedHashMap<MediaSession.Token, Tracked>()
    private var active: MediaSession.Token? = null

    private var lastTriggerKey: String? = null
    private var lastTriggerAt = 0L

    private val sessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { list -> sync(list.orEmpty()) }


    private inner class Tracked(val c: MediaController) : MediaController.Callback() {
        val token: MediaSession.Token = c.sessionToken
        var stable: Int = normalize(c.playbackState?.state) ?: PlaybackState.STATE_NONE
        var identity: String = identityOf(c.metadata)

        override fun onPlaybackStateChanged(state: PlaybackState?) = onState(this, state)
        override fun onMetadataChanged(metadata: MediaMetadata?) = onMeta(this, metadata)
        override fun onSessionDestroyed() {
            remove(token)
            recomputeActive()
            publish()
            if (tracked.isEmpty()) MediaHub.emit(HubEvent.SessionsGone)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        MediaHub.listenerConnected.value = true
        val m = getSystemService(MediaSessionManager::class.java)
        msm = m
        val cn = ComponentName(this, MediaListenerService::class.java)
        try {
            m.addOnActiveSessionsChangedListener(sessionsListener, cn, handler)
            sync(m.getActiveSessions(cn))
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification access missing", e)
        }
        OverlayService.start(this)
    }

    override fun onListenerDisconnected() {
        MediaHub.listenerConnected.value = false
        runCatching { msm?.removeOnActiveSessionsChangedListener(sessionsListener) }
        tracked.keys.toList().forEach { remove(it) }
        active = null
        publish()
        super.onListenerDisconnected()
    }

    // ---------------------------------------------------------------------

    private val pauseHide = Runnable {
        val t = active?.let { tracked[it] }
        if (t == null || t.stable != PlaybackState.STATE_PLAYING) MediaHub.emit(HubEvent.SessionsGone)
    }

    override fun onDestroy() {
        handler.removeCallbacks(pauseHide)
        super.onDestroy()
    }

    private fun sync(all: List<MediaController>) {
        // Strict whitelist: only Google Chrome. YouTube app, Spotify, etc. are never tracked.
        val list = all.filter { it.packageName == MediaHub.CHROME }
        val tokens = list.map { it.sessionToken }.toSet()
        tracked.keys.filter { it !in tokens }.forEach { remove(it) }
        for (c in list) {
            if (c.sessionToken in tracked) continue
            val t = Tracked(c)
            c.registerCallback(t, handler)
            tracked[t.token] = t
            if (t.stable == PlaybackState.STATE_PLAYING) trigger(t, "new-session")
        }
        recomputeActive()
        publish()
        if (tracked.isEmpty()) MediaHub.emit(HubEvent.SessionsGone)
    }

    private fun remove(token: MediaSession.Token) {
        tracked.remove(token)?.let { runCatching { it.c.unregisterCallback(it) } }
        if (active == token) active = null
    }

    private fun onState(t: Tracked, s: PlaybackState?) {
        when (val st = normalize(s?.state)) {
            PlaybackState.STATE_PLAYING -> {
                handler.removeCallbacks(pauseHide)
                active = t.token
                val wasPlaying = t.stable == PlaybackState.STATE_PLAYING
                t.stable = st
                if (!wasPlaying) trigger(t, "play")
            }
            null -> Unit // transient (buffering / seeking): keep last stable state
            else -> {
                t.stable = st
                // STOPPED / NONE / ERROR on the focused session: hide in the same callback (no delay),
                // unless some other session is still playing.
                if (t.token == active && tracked.values.none { it.stable == PlaybackState.STATE_PLAYING }) {
                    if (st == PlaybackState.STATE_PAUSED) {
                        // Paused for more than 3 s (e.g. switched to a tab without video) → hide + lock.
                        handler.removeCallbacks(pauseHide)
                        handler.postDelayed(pauseHide, 3000)
                    } else {
                        handler.removeCallbacks(pauseHide)
                        MediaHub.emit(HubEvent.SessionsGone)
                    }
                }
            }
        }
        recomputeActive()
        publish()
    }

    private fun onMeta(t: Tracked, m: MediaMetadata?) {
        val id = identityOf(m)
        if (id != t.identity) {
            t.identity = id
            if (t.stable == PlaybackState.STATE_PLAYING && id.isNotBlank()) trigger(t, "new-media")
        }
        if (t.token == active) publish()
    }

    /** Debounced: the same session + same media won't re-trigger within 1.2 s (Chrome often bounces states). */
    private fun trigger(t: Tracked, reason: String) {
        val key = "${t.token.hashCode()}|${t.identity}"
        val now = SystemClock.elapsedRealtime()
        if (key == lastTriggerKey && now - lastTriggerAt < 1200) return
        lastTriggerKey = key
        lastTriggerAt = now
        active = t.token
        publish()
        MediaHub.emit(HubEvent.AutoExpand(reason))
    }

    private fun recomputeActive() {
        val cur = active?.let { tracked[it] }
        if (cur != null && cur.stable == PlaybackState.STATE_PLAYING) return
        val playing = tracked.values.firstOrNull { it.stable == PlaybackState.STATE_PLAYING }
        active = playing?.token ?: cur?.token ?: tracked.keys.firstOrNull()
    }

    private fun publish() {
        MediaHub.publish(this, active?.let { tracked[it]?.c })
    }

    companion object {
        private const val TAG = "MediaListener"

        /** Map to a stable state, or null for transient states we should ignore for triggering. */
        fun normalize(state: Int?): Int? = when (state) {
            null, PlaybackState.STATE_NONE -> PlaybackState.STATE_NONE
            PlaybackState.STATE_PLAYING -> PlaybackState.STATE_PLAYING
            PlaybackState.STATE_PAUSED -> PlaybackState.STATE_PAUSED
            PlaybackState.STATE_STOPPED -> PlaybackState.STATE_STOPPED
            PlaybackState.STATE_ERROR -> PlaybackState.STATE_ERROR
            else -> null
        }

        fun identityOf(m: MediaMetadata?): String {
            if (m == null) return ""
            val title = m.getString(MediaMetadata.METADATA_KEY_TITLE) ?: m.description?.title ?: ""
            val artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
            return "$title|$artist"
        }
    }
}
