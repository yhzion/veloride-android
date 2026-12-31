package inc.`fun`.joyride.skydive

import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.view.accessibility.AccessibilityWindowInfo
import android.webkit.WebView
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import inc.`fun`.joyride.GO_HOME
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.NotOnCi
import inc.`fun`.joyride.Tailnet
import inc.`fun`.joyride.TailnetState
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The checks of issue #65 against made-up screens, with the real windows and nodes of a device. On an emulator, or
 * on a phone that its owner has lent for it: `-e lent MODEL`. Its accessibility service is added to those that are
 * on, and taken away again.
 */
class CleanCheckTest {
    private val driver = InstrumentationRegistry.getInstrumentation()
    private val app get() = driver.targetContext
    private val ui = driver.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val stage get() = "${driver.context.packageName}/inc.fun.joyride.touch.Stage"
    private var home: ActivityScenario<MainActivity>? = null

    /** The accessibility settings as they were found. */
    private lateinit var found: List<Pair<String, String>>

    private fun command(cmd: String) =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes().decodeToString() }

    private fun until(what: String, test: () -> Boolean) {
        repeat(300) {
            if (test()) return
            SystemClock.sleep(100)
        }
        fail(what)
    }

    private val service get() = SkydiveWindows.instance!!

    @Before fun begin() {
        assumeTrue("neither an emulator nor lent", Build.HARDWARE == "ranchu" || InstrumentationRegistry.getArguments().getString("lent") == Build.MODEL)
        found = listOf("enabled_accessibility_services", "accessibility_enabled").map { it to command("settings get secure $it").trim() }
        command("input keyevent WAKEUP")
        command("wm dismiss-keyguard")
        // The same value again would not bind a service whose process has ended.
        services(others())
        SystemClock.sleep(500)
        services(others() + "${app.packageName}/${SkydiveWindows::class.java.name}")
        command("settings put secure accessibility_enabled 1")
        until("app control is off") { SkydiveWindows.instance != null }
    }

    @After fun end() {
        if (!::found.isInitialized) return
        try {
            driver.runOnMainSync { Ride.end() }
            home?.close()
        } finally {
            command("am force-stop ${driver.context.packageName}")
            for ((name, value) in found) command(if (value.isEmpty() || value == "null") "settings delete secure $name" else "settings put secure $name $value")
            command(GO_HOME)
        }
    }

    private fun others() = command("settings get secure enabled_accessibility_services").trim().split(':')
        .filter { it.isNotEmpty() && it != "null" && !it.startsWith("${app.packageName}/") }

    private fun services(on: List<String>) {
        command(if (on.isEmpty()) "settings delete secure enabled_accessibility_services" else "settings put secure enabled_accessibility_services ${on.joinToString(":")}")
    }

    /** What one trace is told while it is open for [during]. */
    private fun watched(during: () -> Unit = { SystemClock.sleep(1500) }): List<String> {
        val told = CopyOnWriteArrayList<String>()
        val done = CountDownLatch(1)
        val end = service.clean.begin { told.add(it) }
        during()
        end { done.countDown() }
        assertTrue("the trace was not done", done.await(5, TimeUnit.SECONDS))
        return told
    }

    private fun stage(scene: String) {
        val started = command("am start -W -S -n $stage --es scene $scene --ez side false")
        assertTrue("could not start test scene $scene", "Status: ok" in started || "Status: timeout" in started)
        until("$scene did not come to the front") { service.rootInActiveWindow?.packageName?.toString() == driver.context.packageName }
        SystemClock.sleep(1500)
    }

    /** A screen of this app's own, made for one test. */
    private fun own(content: (Context) -> View) {
        app.getSharedPreferences("setup", Context.MODE_PRIVATE).edit().putBoolean("welcomed", true).putBoolean("finished", true).commit()
        val shown = ActivityScenario.launch(MainActivity::class.java)
        home = shown
        SystemClock.sleep(1000)
        shown.onActivity { it.setContentView(content(it)) }
        SystemClock.sleep(1500)
    }

    @Test fun screensWithoutAPasswordFieldAreClean() {
        for (scene in listOf("buttons", "append")) {
            stage(scene)
            assertEquals(scene, emptyList<String>(), watched())
        }
        own { EditText(it) }
        assertEquals(emptyList<String>(), watched())
    }

    @Test fun passwordInAView() {
        stage("privateEdit") // nothing has the focus
        assertEquals(listOf("password"), watched())
    }

    /** As Compose does, the field exists only as a virtual node of the view that draws it. */
    @Test fun passwordInAVirtualNode() {
        own { Drawn(it) }
        assertEquals(listOf("password"), watched())
    }

    @Test fun passwordOnAWebPage() {
        own { context ->
            WebView(context).apply {
                loadDataWithBaseURL(null, "<meta name=viewport content='width=device-width'><input value=name><input type=password>",
                    "text/html", "utf-8", null)
            }
        }
        assertEquals(listOf("password"), watched())
    }

    @Test fun passwordInTheOtherHalfOfASplitScreen() {
        own { TextView(it).apply { text = "Upper half" } }
        home!!.onActivity {
            it.startActivity(Intent().setClassName(driver.context.packageName, "inc.fun.joyride.touch.Stage").putExtra("scene", "privateEdit")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT))
        }
        fun window(pkg: String) = service.windows.firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName?.toString() == pkg
        }
        // A slow machine takes a while to split the screen.
        for (i in 1..150) if (window(app.packageName) == null || window(driver.context.packageName) == null) SystemClock.sleep(100) else break
        SystemClock.sleep(1500)
        assumeTrue("no split screen here", window(app.packageName) != null && window(driver.context.packageName) != null)
        val mine = Rect().also { window(app.packageName)!!.getBoundsInScreen(it) }
        command("input tap ${mine.centerX()} ${mine.centerY()}")
        until("the other half kept the focus") { window(driver.context.packageName)?.isFocused == false }
        assertEquals(listOf("password"), watched())
    }

    /** A session as its user starts it, but without a server, so that Hands can take pictures. */
    private fun session() {
        command("appops set ${app.packageName} PROJECT_MEDIA allow")
        for (p in listOf("RECORD_AUDIO", "POST_NOTIFICATIONS")) command("pm grant ${app.packageName} android.permission.$p")
        @Suppress("UNCHECKED_CAST")
        (Tailnet.javaClass.getDeclaredField("current").apply { isAccessible = true }.get(Tailnet) as MutableStateFlow<TailnetState>).value =
            TailnetState.Running("test", "100.64.0.1")
        app.getSharedPreferences("setup", Context.MODE_PRIVATE).edit().putBoolean("welcomed", true).putBoolean("finished", true).commit()
        val shown = ActivityScenario.launch(MainActivity::class.java)
        home = shown
        repeat(5) {
            shown.onActivity { a ->
                a.startActivity(Intent(a, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                MainActivity::class.java.getDeclaredField("pendingStart").apply { isAccessible = true }.setBoolean(a, true)
                MainActivity::class.java.getDeclaredMethod("shareScreen").apply { isAccessible = true }.invoke(a)
            }
            for (i in 1..150) {
                SystemClock.sleep(100)
                // On the main thread: a session that is being closed there looks open for a moment.
                var open = false
                driver.runOnMainSync { open = Ride.active && !Ride.connecting }
                if (open) {
                    driver.runOnMainSync { Ride.mute(true) }
                    return
                }
                if (i > 30 && !Ride.active) break
            }
            command("am start -W -n ${app.packageName}/${MainActivity::class.java.name}")
        }
        fail("no session")
    }

    private fun ask(op: String): JSONObject = service.hands.ask(JSONObject().put("op", op).put("look", false))

    private fun look(): Long = ask("look").also { assertTrue(it.optString("error"), it.has("look")) }.getJSONObject("ms").getLong("device_total")

    /** The probe: how many ordinary requests stay clean, and what one look costs. The figures are in the log. */
    @NotOnCi @Test fun ordinaryRequestsStayClean() {
        session()
        val scenes = listOf("buttons", "fields", "posts", "web", "grid", "cart", "adjust", "sheet", "dialog", "toast")
        val spoiled = mutableMapOf<String, List<String>>()
        for (scene in scenes) {
            stage(scene)
            ask("start")
            val told = watched { repeat(3) { look(); SystemClock.sleep(300) } }
            if (told.isNotEmpty()) spoiled[scene] = told
            val costs = List(5) {
                val began = SystemClock.elapsedRealtimeNanos()
                val found = screen(service)
                "$found ${(SystemClock.elapsedRealtimeNanos() - began) / 1_000_000} ms"
            }
            report("$scene: ${if (told.isEmpty()) "kept" else told}, looks $costs")
        }
        assertTrue("not kept: $spoiled", spoiled.size <= scenes.size / 10)
    }

    /** Row 19: a reading of a moving screen while it is being checked. */
    @NotOnCi @Test fun checksHardlySlowAReading() {
        session()
        stage("moving")
        ask("start")
        val plain = mutableListOf<Long>()
        val checked = mutableListOf<Long>()
        repeat(60) { turn ->
            if (turn % 2 == 0) {
                SystemClock.sleep(300)
                plain.add(look())
            } else watched {
                SystemClock.sleep(300)
                checked.add(look())
            }
        }
        plain.sort()
        checked.sort()
        fun at(times: List<Long>, percent: Int) = times[(times.size * percent + 99) / 100 - 1]
        report("device_total without checks $plain, with checks $checked")
        assertTrue("median", at(checked, 50) - at(plain, 50) <= 30)
        assertTrue("95th percentile", at(checked, 95) - at(plain, 95) <= 100)
    }

    private fun report(line: String) {
        Log.i("CleanCheckTest", line)
        driver.sendStatus(0, Bundle().apply { putString("stream", "\n$line") })
    }

    private class Drawn(context: Context) : View(context) {
        private val nodes = object : AccessibilityNodeProvider() {
            override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo {
                val host = this@Drawn
                if (id == HOST_VIEW_ID) return AccessibilityNodeInfo(host).also {
                    host.onInitializeAccessibilityNodeInfo(it)
                    it.addChild(host, 1)
                }
                val at = IntArray(2).also(host::getLocationOnScreen)
                return AccessibilityNodeInfo(host, id).apply {
                    setParent(host)
                    packageName = context.packageName
                    className = EditText::class.java.name
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    isPassword = true
                    isVisibleToUser = true
                    setBoundsInScreen(Rect(at[0], at[1], at[0] + width, at[1] + height / 4))
                }
            }

            override fun performAction(id: Int, action: Int, arguments: Bundle?) = false
        }

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }

        override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = nodes
    }
}
