package com.mediacard.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager

/**
 * 1. Reports where the Picture-in-Picture window is (TYPE_WINDOWS_CHANGED) → [MediaHub.pipBounds].
 * 2. Watches which app comes to the foreground (TYPE_WINDOW_STATE_CHANGED): leaving the player for the
 *    home screen or another app (and not in PiP) hides the card at once; coming back to a player that is
 *    still playing brings it back.
 */
class PipWatchService : AccessibilityService() {

    private var launchers: Set<String> = emptySet()
    private var imes: Set<String> = emptySet()
    private var lastFg: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        launchers = packageManager
            .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo.packageName }.toSet()
        imes = runCatching {
            getSystemService(InputMethodManager::class.java).enabledInputMethodList.map { it.packageName }.toSet()
        }.getOrDefault(emptySet())
        scan()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        when (event?.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> scan()
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> onForeground(event.packageName?.toString())
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        MediaHub.pipBounds.value = null
        MediaHub.foregroundPkg.value = null
        super.onDestroy()
    }

    // ---- foreground app tracking ------------------------------------------------------

    private fun onForeground(pkg: String?) {
        if (pkg == null || pkg in IGNORED || pkg == packageName || pkg in imes) return
        if (pkg == lastFg) return
        lastFg = pkg
        MediaHub.foregroundPkg.value = pkg
        scan() // make sure PiP state is current before deciding
        if (pkg == MediaHub.CHROME) {
            // Back in Chrome while its video is still playing → show again.
            if (MediaHub.snapshot.value?.isPlaying == true) MediaHub.emit(HubEvent.AutoExpand("returned"))
            return
        }
        // Home screen or any other app, and no Chrome PiP window: hide immediately + lock wake-up,
        // even if Chrome keeps playing audio in the background.
        if (MediaHub.pipBounds.value == null) MediaHub.emit(HubEvent.LeftPlayer)
    }

    // ---- PiP tracking ----------------------------------------------------------------

    private fun scan() {
        val list = runCatching { windows }.getOrNull().orEmpty()
        var found: Rect? = null
        for (w in list) {
            if (w.isInPictureInPictureMode && isChromeWindow(w)) {
                found = Rect().also { w.getBoundsInScreen(it) }
                break
            }
        }
        if (found == null) found = chromeFloatingWindow(list)
        if (found != null && found.isEmpty) found = null
        val before = MediaHub.pipBounds.value
        if (before != found) {
            MediaHub.pipBounds.value = found
            // Chrome PiP closed while the user is elsewhere → hide + lock.
            if (before != null && found == null && MediaHub.foregroundPkg.value.let { it != null && it != MediaHub.CHROME }) {
                MediaHub.emit(HubEvent.LeftPlayer)
            }
            // Entering PiP while playing (possibly right after a "left the player" hide) → show docked.
            if (before == null && found != null && MediaHub.snapshot.value?.isPlaying == true) {
                MediaHub.emit(HubEvent.AutoExpand("pip"))
            }
        }
    }

    /** PiP window belongs to Chrome (if the window content can't be read, trust Chrome's live session). */
    private fun isChromeWindow(w: AccessibilityWindowInfo): Boolean {
        val pkg = runCatching { w.root?.packageName?.toString() }.getOrNull()
        return if (pkg != null) pkg == MediaHub.CHROME else MediaHub.snapshot.value != null
    }

    /** Fallback: a small Chrome application window (< 60% of screen width) that isn't full-screen. */
    private fun chromeFloatingWindow(list: List<AccessibilityWindowInfo>): Rect? {
        val screenW = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds.width()
        for (w in list) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val r = Rect().also { w.getBoundsInScreen(it) }
            if (r.width() <= 0 || r.width() >= screenW * 0.6f) continue
            val pkg = runCatching { w.root?.packageName?.toString() }.getOrNull()
            if (pkg == "com.android.chrome") return r
        }
        return null
    }

    companion object {
        /** System surfaces that pop up over the player without the user actually leaving it. */
        private val IGNORED = setOf(
            "com.android.systemui",
            "android",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
        )
    }
}
