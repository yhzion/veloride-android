package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.PowerManager
import android.util.Base64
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
        @Volatile var instance: SkydiveWindows? = null
            private set
    }
    internal val clean = CleanCheck(this)
    internal val hands = Hands(this, clean)

    /** Full-display capture also covers other visible apps. Never use a password, owner or unreadable window. */
    internal fun textReadable(avoid: String?): Boolean {
        if (instance !== this || !getSystemService(PowerManager::class.java).isInteractive ||
            getSystemService(KeyguardManager::class.java).isKeyguardLocked) return false
        if (avoid != null && front() == avoid) return false
        if (screen(this) != Sight.CLEAN) return false
        val root = rootInActiveWindow ?: return false
        if (root.window?.type != AccessibilityWindowInfo.TYPE_APPLICATION || !root.isVisibleToUser) return false
        val app = root.packageName?.toString().orEmpty()
        return app != avoid && textPackageAllowed(app, packageName) && windows.none {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.id != root.windowId
        }
    }

    /** A bound accessibility service can bring back a task after its owner has approved it in another app. */
    internal fun resumeTask(app: String?, returnToCaller: Boolean = false): Boolean = try {
        val intent = if (app == null || !returnToCaller && app == launcher()) {
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        } else {
            packageManager.getLaunchIntentForPackage(app)?.apply {
                if (returnToCaller) addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        }
        // Recheck after intent resolution. Skipping a return must not close the caller's polling session.
        if (intent == null) false else launchHandoff(handoffScreenReady(), instance === this) {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    } catch (_: android.content.ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    /** The app in front, whether a text task may read it or not, also under a prompt of the system: [SYSTEM_UI] for the open notification panel. */
    internal fun front(): String? {
        if (instance !== this) return null
        val active = rootInActiveWindow
        val name = active?.packageName?.toString()
        if (name == SYSTEM_UI && notificationPanel(active)) return name
        if (active?.window?.type == AccessibilityWindowInfo.TYPE_APPLICATION) return name
        // The uppermost comes first.
        return windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.root?.packageName?.toString()
    }

    /** The app that shows the home screen. */
    internal fun launcher(): String? =
        packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName

    override fun onServiceConnected() {
        if (instance != null && instance !== this) Ride.end()
        instance = this
        Recordings.clean(this)
        // Restore Joy if Android killed the previous process before the session could end.
        StartWidget.refresh(this)
        MainActivity.update()
    }
    override fun onUnbind(intent: Intent): Boolean {
        dismissEndAlert()
        disconnect()
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        disconnect()
        hands.close()
        super.onDestroy()
    }
    private fun disconnect() {
        if (instance !== this) return
        Ride.end()
        instance = null
        MainActivity.update()
    }
    override fun onInterrupt() { if (instance === this) Ride.end() }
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

internal fun Context.handoffScreenReady(): Boolean {
    val lock = getSystemService(KeyguardManager::class.java)
    return handoffScreenReady(getSystemService(PowerManager::class.java).isInteractive, lock.isKeyguardLocked, lock.isDeviceLocked)
}

internal fun handoffScreenReady(interactive: Boolean, keyguardLocked: Boolean, deviceLocked: Boolean) =
    interactive && !keyguardLocked && !deviceLocked

internal inline fun launchHandoff(screenReady: Boolean, current: Boolean, launch: () -> Unit): Boolean {
    if (!current || !screenReady) return false
    launch()
    return true
}

internal const val SYSTEM_UI = "com.android.systemui"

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

/** Check the actual JPEG before disclosing even its accessibility labels. Exclude bars, keyboard and an isolated cursor. */
internal fun textFrameReadable(jpeg: String): Boolean {
    val bytes = Base64.decode(jpeg, Base64.NO_WRAP)
    val options = BitmapFactory.Options().apply { inSampleSize = 8 }
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return false
    return try {
        visibleContent(bitmap.width, bitmap.height, bitmap::getPixel)
    } finally {
        bitmap.recycle()
    }
}

internal fun visibleContent(width: Int, height: Int, pixel: (Int, Int) -> Int): Boolean {
    if (width < 32 || height < 32) return false
    var varied = 0
    for (band in 0 until 4) {
        var low = 255
        var high = 0
        var lit = 0
        for (row in 0 until 8) for (column in 0 until 48) {
            val color = pixel(width * (column + 4) / 56, height * (8 + band * 8 + row) / 80)
            val value = ((color shr 16 and 255) + 2 * (color shr 8 and 255) + (color and 255)) / 4
            if (value > 24) lit++
            low = minOf(low, value)
            high = maxOf(high, value)
        }
        if (lit >= 8 && high - low >= 24) varied++
    }
    return varied >= 2
}
