// Adapted for Skydroid from nOS setup. Copyright 2026 Fun Limited Liability Company.
// SPDX-License-Identifier: Apache-2.0
package inc.`fun`.joyride.art

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.text.LineBreaker
import android.media.AudioManager
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.CharacterStyle
import android.view.Gravity
import android.view.accessibility.AccessibilityNodeInfo
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.OvershootInterpolator
import android.view.autofill.AutofillValue
import android.widget.*
import androidx.core.net.toUri
import androidx.core.widget.doAfterTextChanged
import inc.`fun`.joyride.AccessGuide
import inc.`fun`.joyride.R
import inc.`fun`.joyride.filterModels
import kotlin.math.roundToInt

internal const val COLUMN_WIDTH_DP = 520
internal fun Context.dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
private val ink = 0xffe6e6e6.toInt()
private val muted = 0xffa1a1a6.toInt()

// MainActivity already accounts for the system bars and display cutout.
private fun View.setPagePadding(top: Int = 0) {
    val side = context.dp(30)
    setPadding(side, top, side, context.dp(24))
}

private fun Context.label(words: CharSequence, size: Int = 15, color: Int = muted, weight: Int = 500) =
    TextView(this).apply {
        text = words
        textSize = size.toFloat()
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(color)
        setLineSpacing(dp(2).toFloat(), 1f)
        typeface = Typeface.create(Typeface.DEFAULT, weight, false)
        breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED
    }

private fun Context.title(words: CharSequence) = label(words, 24, ink).apply {
    letterSpacing = -.008f
    isAccessibilityHeading = true
    minimumHeight = lineHeight
}

private fun Context.pill(words: String, primary: Boolean = true, tap: () -> Unit) =
    object : Button(this) {
        override fun setPressed(pressed: Boolean) {
            super.setPressed(pressed)
            val scale = if (pressed) .97f else 1f
            animate().scaleX(scale).scaleY(scale).alpha(if (pressed) .85f else 1f)
                .setInterpolator(if (pressed) null else OvershootInterpolator())
                .setDuration(if (pressed) 80 else 200).start()
        }
    }.apply {
        text = words
        isAllCaps = false
        textSize = 17f
        letterSpacing = 0f
        includeFontPadding = false
        gravity = Gravity.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        minimumHeight = dp(60)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        filterTouchesWhenObscured = true
        stateListAnimator = null
        setTextColor(if (primary) Color.BLACK else ink)
        background = GradientDrawable().apply {
            cornerRadius = dp(100).toFloat()
            setColor(if (primary) Color.WHITE else 0xff262626.toInt())
        }
        setOnClickListener { tap() }
    }

private fun Context.supportsArt() =
    getSystemService(ActivityManager::class.java)!!.deviceConfigurationInfo.reqGlEsVersion >= 0x30000

private fun Context.still() = ImageView(this).apply {
    setImageResource(R.drawable.cursor)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

/** Keep the pouch, floor and landing point fixed while Joy's introduction fades in. */
internal class WelcomeView(context: Context, opened: Boolean, private val next: () -> Unit) :
    LinearLayout(context), SkyView.Listener {
    private fun introLine(text: CharSequence) = context.title(text).apply {
        visibility = INVISIBLE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }

    // The nOS “Take me home.” highlight breathes from the tear dot's blue toward white.
    private val glow = object : CharacterStyle() {
        var light = 1f

        override fun updateDrawState(paint: TextPaint) {
            val blue = SetupTokens.COLOR_TEAR_DOT
            fun tint(channel: Int) = (channel + (255 - channel) * .38f * light).toInt()
            paint.color = Color.rgb(tint(Color.red(blue)), tint(Color.green(blue)), tint(Color.blue(blue)))
            val shadow = Color.argb((145 * light).toInt(), Color.red(blue), Color.green(blue), Color.blue(blue))
            paint.setShadowLayer(.16f * paint.textSize, 0f, 0f, shadow)
        }
    }
    private val greeting = introLine(context.getString(R.string.greeting))
    private val description = introLine(SpannableStringBuilder()
        .append("You can ask me to do anything on your phone and I can do it ")
        .append("really, really fast.", glow, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE))
    private val pulse = ValueAnimator.ofFloat(1f, 0f).apply {
        duration = 1600L
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            glow.light = it.animatedValue as Float
            description.invalidate()
        }
    }
    private val copy = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(context.dp(20), 0, context.dp(20), 0)
        addView(greeting, MATCH_PARENT, WRAP_CONTENT)
        addView(description, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(24) })
    }
    private val words = ScrollView(context).apply {
        visibility = INVISIBLE
        addView(copy)
    }
    private val hint = context.label("Drag the blue dot to open the package").apply {
        minimumHeight = context.dp(48)
        gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
    }
    private val action = context.pill("Next", tap = next).apply { visibility = INVISIBLE }
    private val still = context.still()
    private var art: SkyView? = null
    private var ready = false
    var unwrapped = opened
        private set

    private val stage = object : FrameLayout(context) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            val gap = minOf(height / 10, context.dp(37))
            val y = maxOf(height / 4 + gap, minOf((this@WelcomeView.height - greeting.lineHeight) / 2,
                height - copy.height - gap))
            words.layout(0, y, width, minOf(height - context.dp(10), y + copy.height))
            val size = minOf(context.dp(179), width / 2, y - gap)
            val bottom = y - gap
            art?.position(bottom - size * .5f, size.toFloat())
            val x = (width - size) / 2
            still.layout(x, bottom - size, x + size, bottom)
        }
    }

    init {
        orientation = VERTICAL
        addView(stage, LayoutParams(MATCH_PARENT, context.dp(180), 1f))
        val foot = FrameLayout(context)
        foot.setPagePadding()
        foot.addView(hint, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        foot.addView(action, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        addView(foot, MATCH_PARENT, WRAP_CONTENT)
        stage.addView(words, MATCH_PARENT, MATCH_PARENT)
        if (context.supportsArt()) {
            val surface = SkyView(context, SkyView.Scene.WELCOME, this)
            art = surface
            stage.addView(surface, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            hint.setOnClickListener { surface.performClick() }
            if (opened) surface.rest()
        } else failed()
        for (target in listOf(stage, copy)) {
            target.setOnClickListener { if (ready) next() else art?.advanceIntro() }
            target.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    override fun failed() {
        art?.let(stage::removeView)
        art = null
        stage.addView(still, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        unwrapped = true
        reveal(UnwrapMotion.READ)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) startGlow() else pulse.cancel()
    }

    private fun startGlow() {
        if (description.isShown && !pulse.isStarted && ValueAnimator.areAnimatorsEnabled()) pulse.start()
    }

    override fun progress(motion: UnwrapMotion) {
        if (!unwrapped) {
            unwrapped = true
            hint.animate().alpha(0f).setDuration(210).start()
        }
        if (motion.introTime() >= 0) reveal(motion.introTime())
    }

    private fun reveal(ms: Float) {
        fun fade(v: View, cue: Float) {
            v.alpha = UnwrapMotion.ease(cue, cue + SetupTokens.REVEAL_MS, ms)
            if (v.alpha > 0) v.visibility = VISIBLE
        }
        hint.visibility = INVISIBLE
        words.visibility = VISIBLE
        fade(greeting, UnwrapMotion.HI)
        fade(description, UnwrapMotion.DESCRIPTION)
        startGlow()
        fade(action, UnwrapMotion.BUTTON)
        ready = ms >= UnwrapMotion.BUTTON
    }

    override fun onDetachedFromWindow() {
        pulse.cancel()
        super.onDetachedFromWindow()
    }
}

private fun Context.illustration(scene: SkyView.Scene) = FrameLayout(this).apply {
    fun fallback() {
        removeAllViews()
        if (scene == SkyView.Scene.HOME) setBackgroundResource(R.drawable.widget_button)
        val size = dp(if (scene == SkyView.Scene.HOME) 104 else 150)
        val gravity = if (scene == SkyView.Scene.HOME) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.CENTER
        addView(still(), FrameLayout.LayoutParams(size, size, gravity).apply {
            if (scene == SkyView.Scene.HOME) topMargin = dp(32)
        })
    }
    if (supportsArt()) {
        addView(SkyView(context, scene, object : SkyView.Listener {
            override fun progress(motion: UnwrapMotion) {}
            override fun failed() = fallback()
        }), MATCH_PARENT, MATCH_PARENT)
    } else fallback()
}

/** The tailnet and access steps share nOS's title, interactive stage and footer. */
internal class SetupView(
    context: Context, access: Boolean, back: () -> Unit, private val primary: () -> Unit, skip: () -> Unit
) : LinearLayout(context) {
    private val heading = context.title("")
    private val detail = context.label("").apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val action = context.pill("", tap = primary)
    private val later = context.pill(context.getString(R.string.skip), false, skip)
    private val center: FrameLayout

    init {
        orientation = VERTICAL
        setPagePadding(top = context.dp(4))
        addView(ImageButton(context).apply {
            setImageResource(R.drawable.back)
            contentDescription = "Back"
            background = null
            setOnClickListener { back() }
        }, LayoutParams(context.dp(48), context.dp(48)).apply { marginStart = -context.dp(18) })
        addView(heading, MATCH_PARENT, WRAP_CONTENT)
        center = object : FrameLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                if (getChildAt(0) is VideoView || getChildAt(0) is GalaxyGuideView) return
                val side = minOf(context.dp(if (access) 344 else 150), measuredWidth, measuredHeight)
                val exact = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
                getChildAt(0).measure(exact, exact)
            }
        }
        center.addView(if (access) context.illustration(SkyView.Scene.ACCESS) else context.still(), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        addView(center, LayoutParams(MATCH_PARENT, context.dp(180), 1f))
        addView(detail, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = context.dp(20) })
        addView(action, MATCH_PARENT, WRAP_CONTENT)
        addView(later, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(12) })
    }

    fun showAccessHelp(retrying: Boolean, appInfo: () -> Unit, guide: () -> Unit,
                       profile: AccessGuide = AccessGuide.ANDROID) {
        detail.setTextColor(ink)
        detail.textSize = 17f
        val galaxy = profile != AccessGuide.ANDROID
        val artwork = center.getChildAt(0)
        val controls = context.getString(R.string.controls_name)
        if (retrying || galaxy) {
            later.background = null
            later.setTextColor(muted)
            later.textSize = 15f
        }
        if (retrying) {
            if (artwork is VideoView || artwork is GalaxyGuideView) {
                center.removeAllViews()
                center.addView(context.illustration(SkyView.Scene.ACCESS),
                    FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
            }
            val retry = if (galaxy) context.getString(R.string.galaxy_retry, controls)
                else TextUtils.expandTemplate(context.getText(R.string.retry_help), controls)
            show(context.getString(R.string.retry_title), retry,
                context.getString(R.string.open_accessibility), canSkip = true)
            action.setOnClickListener { primary() }
            later.setText(R.string.still_blocked)
            later.setOnClickListener { guide() }
        } else if (galaxy) {
            if (artwork !is GalaxyGuideView) {
                center.removeAllViews()
                center.addView(GalaxyGuideView(context, profile), MATCH_PARENT, MATCH_PARENT)
            }
            show(context.getString(R.string.access_help_title), context.getString(R.string.galaxy_help, controls),
                context.getString(R.string.open_app_info), canSkip = true)
            action.setOnClickListener { appInfo() }
            later.setText(R.string.open_accessibility)
            later.setOnClickListener { primary() }
        } else {
            if (artwork !is VideoView) addGuideVideo()
            show(context.getString(R.string.access_help_title), context.getText(R.string.access_help),
                context.getString(R.string.open_app_info))
            action.setOnClickListener { appInfo() }
        }
    }

    private fun addGuideVideo() {
        center.removeAllViews()
        center.addView(object : VideoView(context) {
            override fun onVisibilityAggregated(isVisible: Boolean) {
                super.onVisibilityAggregated(isVisible)
                if (isVisible) start() else pause()
            }
        }.apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, context.dp(20).toFloat())
                }
            }
            clipToOutline = true
            setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)
            setOnPreparedListener { it.isLooping = true }
            setOnErrorListener { _, _, _ ->
                // Keep the written instructions and Settings shortcut usable.
                visibility = GONE
                true
            }
            setVideoURI("android.resource://${context.packageName}/${R.raw.allow_restricted_settings}".toUri())
        }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
    }

    fun show(title: String, body: CharSequence, button: String, canSkip: Boolean = false, busy: Boolean = false,
             other: String? = null) {
        heading.text = title
        detail.text = body
        action.text = button
        action.isEnabled = !busy
        action.alpha = if (busy) .6f else 1f
        if (other != null) later.text = other
        later.visibility = if (canSkip) VISIBLE else GONE
    }
}

private fun Context.field(hint: Int, type: Int, fill: Int = 0xff1a1a1a.toInt()) = object : EditText(this) {
    // TextView also reads and fills editable text independently of its importance flag.
    override fun getAutofillType() = AUTOFILL_TYPE_NONE
    override fun getAutofillValue(): AutofillValue? = null
    override fun autofill(value: AutofillValue) = Unit
}.apply {
    setHint(hint)
    inputType = InputType.TYPE_CLASS_TEXT or type
    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    isSaveEnabled = false
    textSize = 17f
    setTextColor(ink)
    setHintTextColor(muted)
    minimumHeight = context.dp(56)
    setPadding(context.dp(20), context.dp(12), context.dp(20), context.dp(12))
    background = GradientDrawable().apply {
        cornerRadius = context.dp(20).toFloat()
        setColor(fill)
    }
}

internal class DecisionView(context: Context, enabledAt: String?, back: () -> Unit,
    change: (String, String) -> Unit) : LinearLayout(context) {
    private val address = context.field(R.string.decision_address, InputType.TYPE_TEXT_VARIATION_URI)
    private val token = context.field(R.string.decision_token, InputType.TYPE_TEXT_VARIATION_PASSWORD)
    private val status = context.label("").apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val action = context.pill(if (enabledAt == null) "Test and enable" else "Turn off") {
        change(address.text.toString(), token.text.toString())
    }

    init {
        orientation = VERTICAL
        setPagePadding(top = context.dp(4))
        addBack(back)
        addView(context.title(context.getString(R.string.decisions)), MATCH_PARENT, WRAP_CONTENT)
        fun row(v: View) = addView(v, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(16) })
        row(context.label(context.getString(R.string.decision_detail)))
        if (enabledAt == null) {
            row(address)
            row(token)
        } else row(context.label("On · $enabledAt", color = ink))
        addView(status, LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f).apply { topMargin = context.dp(16) })
        row(action)
    }

    fun show(message: String, busy: Boolean = false) {
        status.text = message
        address.isEnabled = !busy
        token.isEnabled = !busy
        action.isEnabled = !busy
        action.alpha = if (busy) .6f else 1f
    }
}

/** The address and API key of the model server, and the model that was chosen there. */
internal class ModelView(context: Context, back: () -> Unit, connect: (String, String) -> Unit, private val next: () -> Unit) :
    LinearLayout(context) {
    private val address = context.field(R.string.server_address, InputType.TYPE_TEXT_VARIATION_URI)
    private val key = context.field(R.string.server_key, InputType.TYPE_TEXT_VARIATION_PASSWORD)
    private val status = context.label("").apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val action = context.pill(context.getString(R.string.server_connect)) { connect(address.text.toString(), key.text.toString()) }
    private val done = context.pill("Continue", false) { next() }.apply { visibility = GONE }

    init {
        orientation = VERTICAL
        setPagePadding(top = context.dp(4))
        addBack(back)
        addView(context.title(context.getString(R.string.server_title)), MATCH_PARENT, WRAP_CONTENT)
        addView(context.label(context.getString(R.string.server_detail)), LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(16) })
        addView(address, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(28) })
        addView(key, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(12) })
        addView(status, LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = context.dp(20) })
        addView(action, MATCH_PARENT, WRAP_CONTENT)
        addView(done, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(12) })
    }

    fun fill(origin: String, hasKey: Boolean) {
        address.setText(origin)
        if (hasKey) key.setHint(R.string.server_key_saved)
    }

    fun show(text: String, busy: Boolean = false, failed: Boolean = false) {
        status.text = text
        status.setTextColor(if (failed) 0xffff9b9b.toInt() else muted)
        action.isEnabled = !busy
        action.alpha = if (busy) .6f else 1f
        if (busy) done.visibility = GONE
    }

    fun chosen(text: String) {
        show(text)
        key.text = null
        key.setHint(R.string.server_key_saved)
        action.setText(R.string.server_change)
        done.visibility = VISIBLE
    }
}

/** What the dialog for the choice of a model holds: a filter above the models, with [current] marked. */
internal class ModelPicker(context: Context, models: List<String>, private val current: String, pick: (String) -> Unit) :
    LinearLayout(context) {
    // As much lighter than the dialog as the other fields are than their black page.
    private val filter = context.field(R.string.model_filter_hint, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, 0xff3a3a3e.toInt())
    private val rows = ArrayAdapter(context, R.layout.choice, models.toMutableList())
    private val list = ListView(context).apply {
        adapter = rows
        choiceMode = ListView.CHOICE_MODE_SINGLE
        divider = null
        setOnItemClickListener { _, _, row, _ -> rows.getItem(row)?.let(pick) }
    }

    init {
        orientation = VERTICAL
        val side = context.dp(24)
        addView(filter, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(side, context.dp(16), side, context.dp(8)) })
        val none = context.label(context.getString(R.string.model_no_matches))
        list.emptyView = none
        // The weight lets the list give way on a low screen or to the keyboard.
        addView(FrameLayout(context).apply {
            addView(list, MATCH_PARENT, MATCH_PARENT)
            addView(none, MATCH_PARENT, MATCH_PARENT)
        }, LayoutParams(MATCH_PARENT, context.dp(360), 1f))
        mark()
        filter.doAfterTextChanged {
            rows.clear()
            rows.addAll(filterModels(models, it.toString()))
            mark()
        }
    }

    private fun mark() {
        val row = rows.getPosition(current)
        list.clearChoices()
        if (row >= 0) list.setItemChecked(row, true)
        list.setSelection(maxOf(row, 0))
    }
}

private fun LinearLayout.addBack(back: () -> Unit) = addView(ImageButton(context).apply {
    setImageResource(R.drawable.back)
    contentDescription = "Back"
    background = null
    setOnClickListener { back() }
}, LinearLayout.LayoutParams(context.dp(48), context.dp(48)).apply { marginStart = -context.dp(18) })

/** Whether there is a newer version, what it brings, and the way to get it. */
internal class UpdatesView(context: Context, back: () -> Unit, act: () -> Unit) : LinearLayout(context) {
    private val heading = context.title("")
    private val detail = context.label("")
    private val notes = context.label("", color = ink).apply {
        gravity = Gravity.START
        breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
        setLineSpacing(context.dp(4).toFloat(), 1f)
    }
    private val status = context.label("").apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val action = context.pill("") { act() }

    init {
        orientation = VERTICAL
        setPagePadding(top = context.dp(4))
        addBack(back)
        addView(heading, MATCH_PARENT, WRAP_CONTENT)
        addView(detail, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(16) })
        addView(notes, LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = context.dp(28) })
        addView(status, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(20) })
        addView(action, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(20) })
    }

    fun show(title: String, installed: String, changes: String, act: Int, said: String = "", busy: Boolean = false, failed: Boolean = false) {
        heading.text = title
        detail.text = installed
        notes.text = changes
        status.text = said
        status.visibility = if (said.isEmpty()) GONE else VISIBLE
        status.setTextColor(if (failed) 0xffff9b9b.toInt() else muted)
        action.setText(act)
        action.isEnabled = !busy
        action.alpha = if (busy) .6f else 1f
    }
}

internal class HomeView(context: Context, start: () -> Unit, options: (View) -> Unit) : FrameLayout(context) {
    private val art = context.illustration(SkyView.Scene.HOME)
    private val control = FrameLayout(context)
    private val status = context.label("").apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val menu = ImageButton(context).apply {
        setImageResource(R.drawable.more)
        setBackgroundResource(R.drawable.more_background)
        contentDescription = context.getString(R.string.more_options)
        filterTouchesWhenObscured = true
        setOnClickListener { options(it) }
    }
    private val button = object : Button(context) {
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            if (isLongClickable) info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_LONG_CLICK, context.getString(R.string.more_options)))
        }

        override fun setPressed(pressed: Boolean) {
            super.setPressed(pressed)
            val scale = if (pressed) .94f else 1f
            (parent as? View)?.animate()?.scaleX(scale)?.scaleY(scale)
                ?.setInterpolator(if (pressed) null else OvershootInterpolator())
                ?.setDuration(if (pressed) 80 else 240)?.start()
        }
    }.apply {
        background = null
        isAllCaps = false
        letterSpacing = -.02f
        includeFontPadding = false
        stateListAnimator = null
        setTextColor(Color.WHITE)
        textSize = 23f
        typeface = Typeface.create(Typeface.DEFAULT, 600, false)
        gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
        setPadding(0, 0, 0, context.dp(32))
        filterTouchesWhenObscured = true
        setOnClickListener { start() }
        setOnLongClickListener { options(menu); true }
    }

    init {
        val size = context.dp(204)
        addView(menu, LayoutParams(context.dp(48), context.dp(48), Gravity.TOP or Gravity.END).apply {
            topMargin = context.dp(8)
            marginEnd = context.dp(14)
        })
        control.addView(art, MATCH_PARENT, MATCH_PARENT)
        control.addView(button, MATCH_PARENT, MATCH_PARENT)
        addView(control, LayoutParams(size, size, Gravity.CENTER))
        status.setPadding(context.dp(20), 0, context.dp(20), 0)
        addView(status, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
    }

    // Keep the button centered unless a multi-line error would overlap it.
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val column = if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) context.dp(COLUMN_WIDTH_DP)
            else minOf(MeasureSpec.getSize(widthSpec), context.dp(COLUMN_WIDTH_DP))
        status.layoutParams.width = column
        super.onMeasure(widthSpec, heightSpec)
        val required = control.measuredHeight + status.measuredHeight + context.dp(104)
        if (measuredHeight < required) super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(required, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val room = height - status.measuredHeight - context.dp(40)
        control.offsetTopAndBottom(minOf(0, room - control.bottom))
        status.offsetTopAndBottom(control.bottom + context.dp(16) - status.top)
    }

    /** [offer] is a line to press, shown while there is nothing else to say. */
    fun show(live: Boolean, pending: Boolean, message: String, offer: Pair<String, () -> Unit>? = null) {
        (art.getChildAt(0) as? SkyView)?.setLive(live)
        button.text = if (live) "Stop" else "Start"
        button.contentDescription = context.getString(if (live) R.string.stop_session else R.string.start_voice)
        button.isEnabled = live || !pending
        button.isLongClickable = !live && !pending
        menu.visibility = if (pending) INVISIBLE else VISIBLE
        if (offer != null && !live && !pending && message.isEmpty()) {
            status.text = offer.first
            status.setTextColor(0xff67b3ff.toInt())
            status.minimumHeight = context.dp(48)
            status.setOnClickListener { offer.second() }
            status.isFocusable = true
            status.visibility = VISIBLE
        } else {
            status.setOnClickListener(null)
            status.isClickable = false
            status.isFocusable = false
            status.minimumHeight = 0
            status.setTextColor(muted)
            status.text = message
            status.visibility = if (message.isEmpty()) GONE else VISIBLE
        }
    }
}
