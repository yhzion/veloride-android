package inc.`fun`.joyride.skydive

import android.app.KeyguardManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.PowerManager
import android.view.*
import android.view.WindowManager.LayoutParams.*
import android.widget.*
import org.json.JSONObject
import kotlin.math.roundToInt

/** The cursor, ink and messages never intercept user touches. */
internal class SkydiveOverlays(private val ax: SkydiveWindows, announcementMs: Long, val quiet: Boolean) : AutoCloseable {
    private val wm = ax.getSystemService(WindowManager::class.java)!!
    private fun dp(v: Int) = (v * ax.resources.displayMetrics.density).roundToInt()
    private fun layout(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(w, h, TYPE_ACCESSIBILITY_OVERLAY,
        FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or flags, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }
    private val topInset = wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
        WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
    private val banner by lazy(LazyThreadSafetyMode.NONE) { SkydiveAnnouncement(ax, announcementMs) }
    private val ink by lazy(LazyThreadSafetyMode.NONE) { SkydiveInk(ax) }
    private val pointer by lazy(LazyThreadSafetyMode.NONE) { SkydivePointer(ax) }
    private var checking = false
    private var covered: SharedScreen? = null
    private var notice: CaptureFence.Notice? = null
    private var clearing = false

    private fun releaseNotice() {
        val screen = covered
        val ticket = notice
        covered = null
        notice = null
        clearing = false
        screen?.noticeCleared(ticket)
    }

    private val layer = object : FrameLayout(ax) {
        override fun dispatchDraw(canvas: Canvas) {
            val sharing = Ride.screen
            if (sharing !== covered && covered != null) releaseNotice()
            val showing = checking && banner.visibility == View.VISIBLE
            // A request dismissed before its first draw never fences a frame.
            if (showing && sharing != null && (notice == null || clearing)) {
                covered = sharing
                notice = sharing.coveredByNotice()
                clearing = false
            }
            super.dispatchDraw(canvas)
            val ticket = notice ?: return
            if (showing || clearing) return
            clearing = true
            // Finish drawing without the notice before switching the projection to a fresh queue.
            // A later notice owns a different ticket, even if the first commit arrives late.
            val release = Runnable { if (notice === ticket) releaseNotice() }
            if (isHardwareAccelerated) {
                viewTreeObserver.registerFrameCommitCallback { postOnAnimation(release) }
                // The renderer may already have collected the callbacks for this draw.
                postInvalidateOnAnimation()
            } else {
                postOnAnimation(release)
            }
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            releaseNotice()
        }
    }.apply {
        clipChildren = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (!quiet) {
            addView(ink, MATCH_PARENT, MATCH_PARENT)
            addView(pointer, MATCH_PARENT, MATCH_PARENT)
            addView(banner, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                .apply { setMargins(dp(16), topInset + dp(8), dp(16), dp(48)) })
        }
    }
    /** Joy says "Connecting..." until [ready] or [begin]. */
    private var connecting = true
    init {
        ax.dismissEndAlert()
        if (!quiet) pointer.connecting()
        wm.addView(layer, layout(MATCH_PARENT, MATCH_PARENT, FLAG_NOT_TOUCHABLE or FLAG_KEEP_SCREEN_ON))
    }

    /** The connection is there: the greeting takes the place of "Connecting..." for a moment. Nothing once a request has begun. */
    fun ready() {
        if (!connecting) return
        connecting = false
        targetChanged(true)
        pointer.greet()
    }

    /** A voice session opens while Joy is still there with the answer to an earlier request. */
    fun connect() {
        connecting = true
        targetChanged(true)
        pointer.connecting()
    }

    /** A request begins: the greeting and what was said are gone. Joy stays where it is. Whether a message was up. */
    fun begin(): Boolean {
        // Only the empty screen-on layer is attached on a handoff.
        if (quiet) return false
        val said = banner.visibility == View.VISIBLE
        connecting = false
        targetChanged(true)
        pointer.finishConnecting()
        return said
    }

    fun announce(value: String): Boolean {
        if (quiet) return false
        checking(null)
        return banner.show(value).also { if (it) pointer.dismissGreeting() }
    }

    fun checking(words: String?) {
        if (quiet) return
        if (words != null) {
            if (banner.visibility != View.VISIBLE) {
                checking = banner.show(words, persistent = true)
                if (checking) layer.invalidate()
            }
        } else if (checking) {
            dismissBanner()
        }
    }

    private fun dismissBanner() {
        checking = false
        banner.dismiss()
        if (notice != null) layer.invalidate()
    }

    fun draw(params: JSONObject, width: Int, height: Int): Boolean {
        if (quiet || !layer.isAttachedToWindow) return false
        if (params.optBoolean("clear")) {
            ink.clear()
            dismissBanner()
            return true
        }
        return ink.add(params, width, height).also { if (it) pointer.dismissGreeting() }
    }

    fun point(x: Float, y: Float, press: Boolean, travelMs: Long = 100) {
        if (!quiet) pointer.point(x, y, press, travelMs)
    }

    fun pass() = pointer.pass()

    fun targetChanged(available: Boolean) {
        if (quiet) return
        ink.clear()
        pointer.targetChanged(available)
        dismissBanner()
    }

    /** The cursor goes and [message] stands where a message was for five seconds. False when the screen is locked or dark. */
    fun showEndPill(message: String): Boolean {
        close()
        if (SkydiveWindows.instance !== ax || ax.getSystemService(KeyguardManager::class.java)!!.isKeyguardLocked ||
            !ax.getSystemService(PowerManager::class.java)!!.isInteractive) return false
        val notice = TextView(ax).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            background = GradientDrawable().apply {
                setColor(0xff101014.toInt())
                cornerRadius = dp(32).toFloat()
                setStroke(maxOf(1, dp(1) - 1), 0x55ffffff)
            }
            text = message
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            includeFontPadding = false
            gravity = Gravity.CENTER
            setPadding(dp(17), dp(8), dp(17), dp(8))
            minimumHeight = dp(36)
        }
        wm.addView(notice, layout(WRAP_CONTENT, WRAP_CONTENT, FLAG_NOT_TOUCHABLE).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topInset + dp(6)
            title = "Veloride session end"
        })
        ax.keepEndPill(notice, 5_000L)
        return true
    }

    override fun close() {
        targetChanged(false)
        try {
            if (layer.parent != null) wm.removeViewImmediate(layer)
        } finally {
            releaseNotice()
        }
    }
}
