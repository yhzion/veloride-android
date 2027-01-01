package inc.`fun`.joyride.tasks

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import inc.`fun`.joyride.R
import kotlin.math.roundToInt

internal fun Activity.taskSheet(question: VelodyPeer.Question, decline: () -> Unit, allow: () -> Unit): AlertDialog {
    fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
    val metrics = windowManager.currentWindowMetrics
    val safe = metrics.windowInsets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
    val width = minOf(dp(560), metrics.bounds.width() - safe.left - safe.right)
    val pad = if (width < dp(360)) dp(16) else dp(20)
    val primary = 0xff7cd6f4.toInt()
    val text = 0xfff2f4ff.toInt()
    val secondary = 0xffb7bed3.toInt()
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad, dp(16), pad, dp(8))
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        accessibilityPaneTitle = "Velody"
    }
    fun line(words: String, size: Float, color: Int, gap: Int) = TextView(this).apply {
        textSize = size
        setTextColor(color)
        setLineSpacing(0f, 1.1f)
        setText(words)
        body.addView(this, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(gap) })
    }
    line("Velody", 14f, primary, 0).typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    line("이 휴대폰에서 실행할까요?", 22f, text, 4).isAccessibilityHeading = true
    line("홈 화면에서 시작해요. 답변은 Velody에 표시돼요. 허용하기 전에 계정, 대상, 공개 범위를 확인해 주세요.", 15f, secondary, 10)
    if (question.spoken) line("답변을 PC에도 보내요. PC가 답변을 소리 내어 읽어 주므로 주변 사람도 들을 수 있어요.", 15f, secondary, 8)
    line(question.handoff.goal, 16f, text, 14).apply {
        background = GradientDrawable().apply { setColor(0xff1b2030.toInt()); cornerRadius = dp(16).toFloat() }
        setPadding(dp(16), dp(12), dp(16), dp(12))
    }
    val sheet = object : AlertDialog(this, R.style.TaskSheet) {
        private var obscured = false

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            val covered = MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
            if (event.actionMasked == MotionEvent.ACTION_DOWN) obscured = false
            if (event.flags and covered != 0) obscured = true
            return obscured || super.dispatchTouchEvent(event)
        }
    }
    val panel = checkNotNull(sheet.window)
    panel.setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
    panel.setBackgroundDrawable(GradientDrawable().apply {
        setColor(0xff10131d.toInt())
        val r = dp(28).toFloat()
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    })
    sheet.setView(ScrollView(this).apply { addView(body, MATCH_PARENT, WRAP_CONTENT) })
    sheet.setButton(AlertDialog.BUTTON_NEGATIVE, "Decline") { _, _ -> decline() }
    sheet.setButton(AlertDialog.BUTTON_POSITIVE, "Allow once", null as android.content.DialogInterface.OnClickListener?)
    sheet.setOnCancelListener { decline() }
    sheet.secure()
    panel.setLayout(width, WRAP_CONTENT)
    for (which in listOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE)) {
        val positive = which == AlertDialog.BUTTON_POSITIVE
        sheet.getButton(which).apply {
            isAllCaps = false
            setTextColor(if (positive) 0xff06202b.toInt() else primary)
            background = RippleDrawable(ColorStateList.valueOf(0x33ffffff), GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(if (positive) primary else 0xff10131d.toInt())
            }, null)
            minimumHeight = dp(48)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            if (positive) setOnClickListener { if (isEnabled && hasWindowFocus()) allow() }
        }
    }
    return sheet
}
