package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.Recordings
import inc.`fun`.joyride.StartWidget

class SkydiveWindows : AccessibilityService() {
    companion object {
        var instance: SkydiveWindows? = null
            private set
    }
    internal val clean = CleanCheck(this)
    internal val hands = Hands(this, clean)

    override fun onServiceConnected() {
        instance = this
        Recordings.clean(this)
        // Restore Joy if Android killed the previous process before the session could end.
        StartWidget.refresh(this)
        MainActivity.update()
    }
    override fun onUnbind(intent: Intent): Boolean {
        dismissEndAlert()
        Ride.end()
        instance = null
        MainActivity.update()
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        hands.close()
        super.onDestroy()
    }
    override fun onInterrupt() { Ride.end() }
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        hands.happened(event)
        clean.happened(event)
    }

    // The non-interactive pill outlives the cursor's window.
    private var endAlert: View? = null

    internal fun dismissEndAlert() {
        val banner = endAlert ?: return
        endAlert = null
        if (banner.parent != null) getSystemService(WindowManager::class.java)?.removeViewImmediate(banner)
    }

    internal fun keepEndPill(pill: View, durationMs: Long) {
        dismissEndAlert()
        endAlert = pill
        pill.postDelayed({ if (endAlert === pill) dismissEndAlert() }, durationMs)
    }
}

// Match specific panel contents because System UI also owns confirmation dialogs.
private val notificationPanelIds = listOf("notification_stack_scroller", "qs_panel", "quick_settings_panel")

internal fun notificationPanel(root: AccessibilityNodeInfo): Boolean =
    notificationPanelIds.any { root.findAccessibilityNodeInfosByViewId("com.android.systemui:id/$it").isNotEmpty() }

private fun AccessibilityNodeInfo.isNavigationPanel(): Boolean {
    if (notificationPanel(this) || findAccessibilityNodeInfosByViewId("com.android.systemui:id/volume_panel_expand_view_contents").isNotEmpty())
        return true

    // Compose exposes VolumePanel on a virtual node that Android's ID search can miss.
    // Look only near the root so unrelated dialogs never require a full tree walk.
    val pending = ArrayDeque<AccessibilityNodeInfo>()
    pending.add(this)
    var remaining = 24
    while (pending.isNotEmpty()) {
        val node = pending.removeFirst()
        if (node.viewIdResourceName == "com.android.systemui:id/VolumePanel") return true
        for (i in 0 until minOf(node.childCount, remaining)) {
            remaining--
            node.getChild(i)?.let(pending::addLast)
        }
    }
    return false
}

internal fun navigationAllowed(type: Int, pkg: String, root: AccessibilityNodeInfo?): Boolean {
    if (type != AccessibilityWindowInfo.TYPE_APPLICATION && type != AccessibilityWindowInfo.TYPE_SYSTEM) return false
    return when (pkg) {
        "com.android.systemui" -> root?.isNavigationPanel() == true
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.packageinstaller", "com.google.android.packageinstaller" -> false
        else -> type == AccessibilityWindowInfo.TYPE_APPLICATION
    }
}
