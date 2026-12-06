package com.mediacard.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentDialog
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import java.util.function.Consumer
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Owns two overlay windows:
 *  - the card capsule: opens bottom-centred, then can be dragged anywhere (x + y) and scaled 0.7x–1.4x
 *    via the corner handle or a two-finger pinch;
 *  - the thin glow bar at the bottom-right edge shown after the user pulls the card off the bottom.
 */
class OverlayController(private val service: Service) : CardActions {

    private enum class Mode { HIDDEN, CARD, BAR }

    private val ctx = ContextThemeWrapper(service, R.style.Theme_MediaCard_Overlay)
    private val wm = service.getSystemService(WindowManager::class.java)
    private val prefs = service.getSharedPreferences("overlay", Context.MODE_PRIVATE)
    private val density get() = service.resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).roundToInt()

    private var mode = Mode.HIDDEN
    private var leaving = false
    private var card: ComponentDialog? = null
    private var bar: ComponentDialog? = null
    private var cardBg: GradientDrawable? = null
    private var cardX = 0
    private var cardY = 0
    private var yAnim: SpringAnimation? = null
    private var barAnim: ValueAnimator? = null

    // ---- auto-hide state ----
    private val handler = Handler(Looper.getMainLooper())
    private var asleep = false      // card faded out by the idle timer (still "in CARD mode")
    private var touching = false    // a finger is currently down on the card
    private var fade = 1f           // idle fade multiplier applied on top of the slide-in alpha
    private var fadeAnim: ValueAnimator? = null
    private var watcher: View? = null
    private val sleepRunnable = Runnable {
        if (mode == Mode.CARD && !touching && !leaving && !asleep && !dragActive && rsW == 0) sleep()
    }

    /** Lets the composable pause its progress ticker while the card is off-screen. */
    val cardVisible = mutableStateOf(false)

    /** Content scale; the composable renders with density × scale so everything scales together. */
    val scale = mutableFloatStateOf(prefs.getFloat(KEY_SCALE, 1f).coerceIn(MIN_SCALE, MAX_SCALE))

    /** The user's own scale (handle / pinch); [scale] temporarily differs while docked to a PiP window. */
    private var userScale = scale.floatValue

    /** PiP window bounds while docked; null = normal free-floating mode. */
    private var pip: Rect? = null
    val pipDocked = mutableStateOf(false)

    private val blurListener = Consumer<Boolean> { card?.window?.let { applyCardBackground(it) } }

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            wm.addCrossWindowBlurEnabledListener(service.mainExecutor, blurListener)
        }
    }

    // ---- geometry ---------------------------------------------------------

    private val metrics get() = wm.currentWindowMetrics
    private val navInset: Int
        get() = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
    private val statusInset: Int
        get() = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
    private val screenW get() = metrics.bounds.width()
    private val screenH get() = metrics.bounds.height()

    private val baseWidth get() = min(screenW - dp(32f), dp(480f))
    private fun widthFor(s: Float) = min((baseWidth * s).roundToInt(), screenW - dp(16f))
    private val cardW: Int get() = card?.window?.decorView?.width?.takeIf { it > 0 } ?: widthFor(scale.floatValue)
    private val cardH: Int get() = card?.window?.decorView?.height?.takeIf { it > 0 } ?: dp(130f * scale.floatValue)

    /** Default resting spot: bottom-centre, 16dp above the gesture/navigation bar. */
    private val homeY get() = navInset + dp(16f)
    private val minY get() = 0
    private val maxY get() = (screenH - statusInset - cardH).coerceAtLeast(minY)
    private val maxX get() = ((screenW - cardW) / 2).coerceAtLeast(0)
    private val offY get() = -cardH - dp(16f)

    // ---- public API -----------------------------------------------------------

    fun expand() {
        if (!Settings.canDrawOverlays(service)) return
        if (!MediaHub.mayShow()) return // dormant lock: Chrome not on screen or no Chrome video
        if (mode == Mode.CARD && !leaving) {
            if (asleep) wake() else if (!touching) scheduleSleep()
            return
        }
        leaving = false
        asleep = false
        fadeAnim?.cancel()
        fade = 1f
        mode = Mode.CARD
        hideBar()
        val d = card ?: createCard().also { card = it }
        val w = d.window ?: return
        val wasVisible = cardVisible.value
        if (pip != null) {
            // Docked: appear in place under the PiP window with a quick fade.
            applyLayoutForMode()
            fade = 0f
            d.show()
            cardVisible.value = true
            w.decorView.post { placeOnPip(); animateFade(1f, 140L) }
            addWatcher()
            scheduleSleep()
            return
        }
        w.setLayout(widthFor(scale.floatValue), ViewGroup.LayoutParams.WRAP_CONTENT)
        // Every (re)appearance starts from the default bottom-centre spot.
        cardX = 0
        if (!wasVisible) setCardPos(0, offY)
        d.show()
        cardVisible.value = true
        w.decorView.post {
            if (mode != Mode.CARD) return@post
            if (!wasVisible) setCardPos(0, offY)
            springTo(homeY, stiffness = 420f, damping = 0.80f)
        }
        addWatcher()
        scheduleSleep()
    }

    fun minimize() {
        if (mode != Mode.CARD) return
        mode = Mode.BAR
        leaving = true
        stopIdleTracking()
        springTo(offY, stiffness = 900f, damping = 1f) {
            leaving = false
            hideCardWindow()
            if (mode == Mode.BAR) showBar()
        }
    }

    /**
     * Instantly remove everything (no fade) and enter the dormant lock: the tap-to-wake watcher is
     * removed, so touching the screen can't bring the card back. Only a new STATE_PLAYING
     * (-> [expand]) unlocks it.
     */
    fun hideAll() {
        stopIdleTracking()
        leaving = false
        dragActive = false
        rsW = 0
        mode = Mode.HIDDEN
        hideCardWindow()
        hideBar()
    }

    fun onConfigurationChanged() {
        if (pip != null) {
            applyLayoutForMode()
        } else {
            card?.window?.setLayout(widthFor(scale.floatValue), ViewGroup.LayoutParams.WRAP_CONTENT)
            if (mode == Mode.CARD) card?.window?.decorView?.post { clampIntoScreen(animate = false) }
        }
        if (mode == Mode.BAR) bar?.window?.let { positionBar(it) }
    }

    fun destroy() {
        stopIdleTracking()
        yAnim?.cancel()
        barAnim?.cancel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { wm.removeCrossWindowBlurEnabledListener(blurListener) }
        }
        runCatching { card?.dismiss() }
        runCatching { bar?.dismiss() }
        card = null
        bar = null
    }

    // ---- free drag (x + y, raw screen coordinates) -------------------------------------

    private var dragActive = false
    private var startX = 0
    private var startY = 0
    private var startRawX = 0f
    private var startRawY = 0f
    private var lastRaw = 0f
    private var lastT = 0L
    private var velocity = 0f // px/s, positive = finger moving down

    override fun onDragStart(rawX: Float, rawY: Float) {
        if (mode != Mode.CARD || leaving || pip != null) return
        yAnim?.cancel()
        dragActive = true
        startX = cardX
        startY = cardY
        startRawX = rawX
        startRawY = rawY
        lastRaw = rawY
        lastT = SystemClock.uptimeMillis()
        velocity = 0f
    }

    override fun onDrag(rawX: Float, rawY: Float) {
        if (!dragActive || mode != Mode.CARD || leaving) return
        val now = SystemClock.uptimeMillis()
        val dt = (now - lastT).coerceAtLeast(1)
        velocity = 0.6f * velocity + 0.4f * ((rawY - lastRaw) * 1000f / dt)
        lastRaw = rawY
        lastT = now
        val x = (startX + (rawX - startRawX).roundToInt()).coerceIn(-maxX, maxX)
        val ty = startY + (startRawY - rawY).roundToInt() // finger up = larger y (gravity BOTTOM)
        val y = when {
            ty > maxY -> maxY
            ty < minY -> minY + ((ty - minY) * 0.8f).roundToInt() // may slip past the bottom edge to collapse
            else -> ty
        }
        setCardPos(x, y)
    }

    override fun onDragEnd(rawX: Float, rawY: Float) {
        if (!dragActive) return
        dragActive = false
        if (mode != Mode.CARD || leaving) return
        val pulledOff = cardY < minY - dp(40f)
        val flungDown = velocity > 1800f && cardY <= homeY + dp(12f)
        if (pulledOff || flungDown) {
            minimize()
            return
        }
        clampIntoScreen(animate = true) // stays where it was dropped, only nudged back inside the screen
    }

    /** Called when a second finger lands: abandon any one-finger drag without collapsing. */
    fun cancelDrag() {
        if (!dragActive) return
        dragActive = false
        clampIntoScreen(animate = true)
    }

    // ---- scaling: corner handle + pinch ----------------------------------------------------

    private var rsScale = 1f
    private var rsW = 0
    private var rsH = 0
    private var rsX = 0
    private var rsY = 0
    private var rsRawX = 0f
    private var rsRawY = 0f

    private fun beginScale() {
        yAnim?.cancel()
        rsScale = scale.floatValue
        rsW = cardW
        rsH = cardH
        rsX = cardX
        rsY = cardY
    }

    override fun onResizeStart(rawX: Float, rawY: Float) {
        if (mode != Mode.CARD || leaving || pip != null) return
        beginScale()
        rsRawX = rawX
        rsRawY = rawY
    }

    /** Corner handle: keeps the top-left corner fixed so the handle stays under the finger. */
    override fun onResize(rawX: Float, rawY: Float) {
        if (mode != Mode.CARD || leaving || rsW == 0) return
        val f = 1f + ((rawX - rsRawX) / rsW + (rawY - rsRawY) / rsH) / 2f
        val s = applyScale(rsScale * f)
        val newW = widthFor(s)
        val newH = (rsH * s / rsScale).roundToInt()
        setCardPos(rsX + (newW - rsW) / 2, rsY - (newH - rsH))
    }

    override fun onResizeEnd() {
        if (rsW == 0) return
        rsW = 0
        persistScale()
        card?.window?.decorView?.post { clampIntoScreen(animate = true) }
    }

    private var pinchD0 = 0f

    fun onPinchStart(d0: Float) {
        if (mode != Mode.CARD || leaving || pip != null) return
        cancelDrag()
        beginScale()
        pinchD0 = d0.coerceAtLeast(1f)
    }

    /** Pinch: keeps the capsule's centre fixed. */
    fun onPinch(d: Float) {
        if (pinchD0 == 0f || rsW == 0) return
        val s = applyScale(rsScale * d / pinchD0)
        val newH = (rsH * s / rsScale).roundToInt()
        setCardPos(rsX, rsY - (newH - rsH) / 2)
    }

    fun onPinchEnd() {
        if (pinchD0 == 0f) return
        pinchD0 = 0f
        onResizeEnd()
    }

    private fun applyScale(raw: Float): Float {
        val s = raw.coerceIn(MIN_SCALE, MAX_SCALE)
        userScale = s
        scale.floatValue = s
        cardBg?.let { setCorners(it) }
        card?.window?.setLayout(widthFor(s), ViewGroup.LayoutParams.WRAP_CONTENT)
        return s
    }

    private fun persistScale() = prefs.edit().putFloat(KEY_SCALE, userScale).apply()

    // ---- PiP docking ------------------------------------------------------------------------

    /** Called with the PiP window's screen bounds (or null) every time they change. */
    fun setPip(bounds: Rect?) {
        val was = pip
        pip = bounds?.let { Rect(it) }
        pipDocked.value = pip != null
        if (was == pip) return
        if (pip != null) {
            yAnim?.cancel()
            dragActive = false
            rsW = 0
        }
        applyLayoutForMode()
        if (mode != Mode.CARD || asleep || leaving) return
        if (pip != null) {
            card?.window?.decorView?.post { placeOnPip() }
        } else if (was != null) {
            // Left PiP: back to the standard width at the bottom-centre.
            card?.window?.decorView?.post {
                setCardPos(0, cardY)
                springTo(homeY, stiffness = 500f, damping = 0.85f)
            }
        }
    }

    /** Width, content scale and corner shape for the current mode (docked or free). */
    private fun applyLayoutForMode() {
        val w = card?.window ?: return
        val p = pip
        if (p != null) {
            // Match the PiP width exactly; shrink the content so the 4 controls still fit.
            scale.floatValue = (p.width() / dp(300f).toFloat()).coerceIn(0.55f, 1f)
            w.setLayout(p.width(), ViewGroup.LayoutParams.WRAP_CONTENT)
        } else {
            scale.floatValue = userScale
            w.setLayout(widthFor(userScale), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        cardBg?.let { setCorners(it) }
    }

    /** Pin the card flush under the PiP window (or inside its bottom edge if there's no room below). */
    private fun placeOnPip() {
        val p = pip ?: return
        val w = card?.window ?: return
        val width = p.width()
        val h = w.decorView.height.takeIf { it > 0 } ?: cardH
        val x = p.left - (screenW - width) / 2 // gravity CENTER_HORIZONTAL: x is relative to the centred spot
        val below = screenH - p.bottom - h      // gravity BOTTOM: y is the gap to the screen bottom
        val y = if (below >= navInset) below else screenH - p.bottom
        setCardPos(x, y)
    }

    private fun setCorners(bg: GradientDrawable) {
        if (pip != null) {
            val top = dp(2f).toFloat()
            val bottom = dp(14f).toFloat()
            bg.cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
        } else {
            bg.cornerRadius = dp(28f * scale.floatValue).toFloat()
        }
    }

    // ---- auto-hide (2.5 s idle) + wake on any touch ---------------------------------------

    private fun scheduleSleep() {
        handler.removeCallbacks(sleepRunnable)
        handler.postDelayed(sleepRunnable, IDLE_MS)
    }

    /** Any finger down on the card pauses the idle timer... */
    fun onCardTouchDown() {
        touching = true
        handler.removeCallbacks(sleepRunnable)
        if (asleep) wake()
    }

    /** ...and the countdown restarts only once every finger has left the card. */
    fun onCardTouchUp() {
        touching = false
        if (mode == Mode.CARD && !leaving) scheduleSleep()
    }

    private fun sleep() {
        asleep = true
        animateFade(0f, 280L) { if (asleep && mode == Mode.CARD) hideCardWindow() }
    }

    /** Fade straight back in at the default bottom-centre spot and start a new 2.5 s countdown. */
    private fun wake() {
        if (mode != Mode.CARD || leaving) return
        if (!MediaHub.mayShow()) {
            hideAll()
            return
        }
        if (!asleep) {
            if (!touching) scheduleSleep()
            return
        }
        asleep = false
        yAnim?.cancel()
        val d = card ?: return
        d.show()
        cardVisible.value = true
        if (pip != null) placeOnPip() else setCardPos(0, homeY)
        animateFade(1f, 140L)
        scheduleSleep()
    }

    private fun animateFade(to: Float, ms: Long, onEnd: (() -> Unit)? = null) {
        fadeAnim?.cancel()
        fadeAnim = ValueAnimator.ofFloat(fade, to).apply {
            duration = ms
            addUpdateListener { a ->
                fade = a.animatedValue as Float
                setCardPos(cardX, cardY)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var canceled = false
                override fun onAnimationCancel(animation: android.animation.Animator) { canceled = true }
                override fun onAnimationEnd(animation: android.animation.Animator) { if (!canceled) onEnd?.invoke() }
            })
            start()
        }
    }

    private fun stopIdleTracking() {
        handler.removeCallbacks(sleepRunnable)
        fadeAnim?.cancel()
        asleep = false
        touching = false
        fade = 1f
        removeWatcher()
    }

    /**
     * A 1×1 px transparent overlay with FLAG_WATCH_OUTSIDE_TOUCH: the system sends it ACTION_OUTSIDE on
     * every touch-down anywhere on screen, while the touch itself still goes to the app underneath.
     * That's the "tap anywhere to wake" signal — no accessibility permission needed.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun addWatcher() {
        if (watcher != null) return
        val v = View(service).apply {
            setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_OUTSIDE && !touching) wake()
                false
            }
        }
        val lp = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "MediaCardTouchWatcher"
        }
        runCatching { wm.addView(v, lp) }.onSuccess { watcher = v }
    }

    private fun removeWatcher() {
        watcher?.let { runCatching { wm.removeViewImmediate(it) } }
        watcher = null
    }

    // ---- windows -----------------------------------------------------------------

    private fun clampIntoScreen(animate: Boolean) {
        val x = cardX.coerceIn(-maxX, maxX)
        val y = cardY.coerceIn(minY, maxY)
        if (x != cardX) setCardPos(x, cardY)
        if (y != cardY) {
            if (animate) springTo(y, stiffness = 600f, damping = 0.8f) else setCardPos(cardX, y)
        }
    }

    private fun baseParams(d: ComponentDialog, gravity: Int) {
        val w = d.window!!
        w.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        w.setWindowAnimations(0)
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        w.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        )
        val lp = w.attributes
        lp.gravity = gravity
        lp.fitInsetsTypes = 0 // positions are relative to the physical screen; insets are added by hand
        lp.x = 0
        w.attributes = lp
        d.setCancelable(false)
        d.setCanceledOnTouchOutside(false)
    }

    private fun createCard(): ComponentDialog {
        val d = ComponentDialog(ctx, R.style.Theme_MediaCard_Overlay)
        val compose = ComposeView(ctx).apply {
            setContent {
                MediaCard(
                    actions = this@OverlayController,
                    visible = cardVisible.value,
                    scale = scale.floatValue,
                    docked = pipDocked.value,
                )
            }
        }
        d.setContentView(PinchFrame(ctx, this).apply { addView(compose) })
        baseParams(d, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        val w = d.window!!
        w.setLayout(widthFor(scale.floatValue), ViewGroup.LayoutParams.WRAP_CONTENT)
        applyCardBackground(w)
        w.decorView.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
            if (pip != null && mode == Mode.CARD && !asleep && (b - t) != (ob - ot)) placeOnPip()
        }
        return d
    }

    private fun applyCardBackground(w: android.view.Window) {
        val blur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && wm.isCrossWindowBlurEnabled
        val bg = GradientDrawable().apply {
            setCorners(this)
            setColor(if (blur) 0x8C1C1C1E.toInt() else 0xF0202022.toInt())
            setStroke(maxOf(1, dp(0.5f)), 0x24FFFFFF)
        }
        cardBg = bg
        w.setBackgroundDrawable(bg)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            w.setBackgroundBlurRadius(if (blur) dp(36f) else 0)
        }
    }

    private fun setCardPos(x: Int, y: Int) {
        val w = card?.window ?: return
        cardX = x
        cardY = y
        val lp = w.attributes
        lp.x = x
        lp.y = y
        val span = (homeY - offY).coerceAtLeast(1)
        val posAlpha = if (pip != null) 1f else ((y - offY).toFloat() / span).coerceIn(0f, 1f) * 0.6f + 0.4f
        lp.alpha = posAlpha * fade
        w.attributes = lp
    }

    private fun springTo(to: Int, stiffness: Float, damping: Float, onEnd: (() -> Unit)? = null) {
        yAnim?.cancel()
        val holder = FloatValueHolder(cardY.toFloat())
        yAnim = SpringAnimation(holder).apply {
            spring = SpringForce(to.toFloat()).setStiffness(stiffness).setDampingRatio(damping)
            setStartValue(cardY.toFloat())
            setMinimumVisibleChange(1f)
            addUpdateListener { _, v, _ -> setCardPos(cardX, v.roundToInt()) }
            addEndListener { _, canceled, _, _ -> if (!canceled) onEnd?.invoke() }
            start()
        }
    }

    private fun hideCardWindow() {
        yAnim?.cancel()
        card?.hide()
        cardVisible.value = false
    }

    private fun createBar(): ComponentDialog {
        val d = ComponentDialog(ctx, R.style.Theme_MediaCard_Overlay)
        d.setContentView(ComposeView(ctx).apply { setContent { GlowBar(onExpand = { expand() }) } })
        baseParams(d, Gravity.BOTTOM or Gravity.END)
        d.window!!.setBackgroundDrawable(ColorDrawable(0))
        return d
    }

    private fun positionBar(w: android.view.Window) {
        w.setLayout(dp(26f), dp(96f))
        val lp = w.attributes
        lp.y = navInset + dp(120f)
        w.attributes = lp
    }

    private fun showBar() {
        val d = bar ?: createBar().also { bar = it }
        val w = d.window ?: return
        positionBar(w)
        w.attributes = w.attributes.also { it.alpha = 0f }
        d.show()
        w.decorView.visibility = View.VISIBLE
        barAnim?.cancel()
        barAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220
            addUpdateListener { a -> w.attributes = w.attributes.also { it.alpha = a.animatedValue as Float } }
            start()
        }
    }

    private fun hideBar() {
        barAnim?.cancel()
        bar?.hide()
    }

    companion object {
        private const val KEY_SCALE = "scale"
        private const val IDLE_MS = 1800L
        const val MIN_SCALE = 0.7f
        const val MAX_SCALE = 1.4f
    }
}

/**
 * Root of the card window. One-finger touches go to Compose as usual; as soon as a second finger lands
 * the children get ACTION_CANCEL and the gesture becomes a pinch measured in raw screen coordinates
 * (so the window resizing under the fingers doesn't distort it).
 */
@SuppressLint("ViewConstructor")
private class PinchFrame(context: Context, private val ctl: OverlayController) : FrameLayout(context) {
    private var pinching = false

    private fun spread(ev: MotionEvent): Float =
        hypot(ev.getRawX(0) - ev.getRawX(1), ev.getRawY(0) - ev.getRawY(1))

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> ctl.onCardTouchDown()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> ctl.onCardTouchUp()
        }
        if (!pinching && ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN && ev.pointerCount >= 2) {
            pinching = true
            val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
            ctl.onPinchStart(spread(ev))
            return true
        }
        if (pinching) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (ev.pointerCount >= 2) ctl.onPinch(spread(ev))
                MotionEvent.ACTION_POINTER_UP -> ctl.onPinchEnd()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    ctl.onPinchEnd()
                    pinching = false
                }
            }
            return true
        }
        return super.dispatchTouchEvent(ev)
    }
}

/** Callbacks the composable card uses to talk to the window controller. */
interface CardActions {
    fun onDragStart(rawX: Float, rawY: Float)
    fun onDrag(rawX: Float, rawY: Float)
    fun onDragEnd(rawX: Float, rawY: Float)
    fun onResizeStart(rawX: Float, rawY: Float)
    fun onResize(rawX: Float, rawY: Float)
    fun onResizeEnd()
}
