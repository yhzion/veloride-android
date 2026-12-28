package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.Tailnet
import inc.`fun`.joyride.TailnetState
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Joy's real hands on the [inc.fun.joyride.touch.Stage] of another app. On an unlocked emulator only: it switches accessibility services off and on. */
class TouchTest {
    private val driver = InstrumentationRegistry.getInstrumentation()
    private val app get() = driver.targetContext
    private val ui = driver.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private lateinit var home: ActivityScenario<MainActivity>

    private fun command(cmd: String) =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes().decodeToString() }

    private fun until(what: String, test: () -> Boolean) {
        repeat(300) {
            if (test()) return
            SystemClock.sleep(100)
        }
        fail(what)
    }

    /** A session as he starts it, but without a server: nothing here asks a model. */
    @Before fun begin() {
        assumeTrue("not an emulator", Build.HARDWARE == "ranchu")
        command("appops set ${app.packageName} PROJECT_MEDIA allow")
        for (p in listOf("RECORD_AUDIO", "POST_NOTIFICATIONS")) command("pm grant ${app.packageName} android.permission.$p")
        // The same value again would not bind a service whose process has ended.
        command("settings delete secure enabled_accessibility_services")
        SystemClock.sleep(500)
        command("settings put secure enabled_accessibility_services ${app.packageName}/${SkydiveWindows::class.java.name}")
        command("settings put secure accessibility_enabled 1")
        until("app control is off") { SkydiveWindows.instance != null }
        @Suppress("UNCHECKED_CAST")
        (Tailnet.javaClass.getDeclaredField("current").apply { isAccessible = true }.get(Tailnet) as MutableStateFlow<TailnetState>).value =
            TailnetState.Running("test", "100.64.0.1")
        // Straight to Home: the welcome animation is too much for an emulator without a graphics card.
        app.getSharedPreferences("setup", Context.MODE_PRIVATE).edit().putBoolean("welcomed", true).putBoolean("finished", true).commit()
        home = ActivityScenario.launch(MainActivity::class.java)
        // A slow emulator may miss the two seconds that the home screen has to come up.
        repeat(5) {
            home.onActivity { a ->
                a.startActivity(android.content.Intent(a, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                MainActivity::class.java.getDeclaredField("pendingStart").apply { isAccessible = true }.setBoolean(a, true)
                MainActivity::class.java.getDeclaredMethod("shareScreen").apply { isAccessible = true }.invoke(a)
            }
            for (i in 1..150) {
                SystemClock.sleep(100)
                if (Ride.active && !Ride.connecting) return
                if (i > 30 && !Ride.active) break
            }
            command("am start -W -n ${app.packageName}/${MainActivity::class.java.name}")
        }
        fail("no session")
    }

    @After fun end() {
        if (!::home.isInitialized) return
        driver.runOnMainSync { Ride.end() }
        home.close()
        command("input keyevent HOME")
    }

    private fun stage(scene: String) {
        command("am start -W -S -n ${driver.context.packageName}/inc.fun.joyride.touch.Stage --es scene $scene")
        SystemClock.sleep(1500)
    }

    /** Something happens in the app after it was looked at. */
    private fun then(what: String) {
        command("am start -W -f 0x20000000 -n ${driver.context.packageName}/inc.fun.joyride.touch.Stage --es scene $what")
        SystemClock.sleep(500)
    }

    private fun ask(op: String, vararg more: Pair<String, Any>) =
        SkydiveWindows.instance!!.hands.ask(JSONObject().put("op", op).apply { more.forEach { (k, v) -> put(k, v) } })

    private fun hits(): String = Regex("STAGE \\{(.*)\\}").find(command("dumpsys activity ${driver.context.packageName}/inc.fun.joyride.touch.Stage"))
        ?.groupValues?.get(1) ?: "?"

    private fun names(view: JSONObject) = view.list("elements").map { it.getString("head") }

    private fun press(view: JSONObject, name: String, again: Boolean = false): JSONObject {
        val id = names(view).indexOf(name) + 1
        return if (id == 0) JSONObject().put("missing", name)
        else ask("act", "look" to view.getInt("look"), "steps" to JSONArray().put(JSONObject().put("do", "tap").put("id", id).put("again", again)))
    }

    private fun looked(scene: String, name: String): JSONObject {
        stage(scene)
        var view = ask("start", "look" to true)
        // A web page tells Android of its content a while after it is drawn.
        for (i in 1..20) if (!view.has("elements") || name !in names(view)) {
            SystemClock.sleep(500)
            view = ask("look")
        }
        assertTrue("$name is not in ${if (view.has("elements")) names(view) else view.optString("error")}", view.has("elements") && name in names(view))
        return view
    }

    @Test fun aPressReachesWhateverListensForIt() {
        var view = looked("buttons", "Plain")
        for (name in listOf("Plain", "Touch only", "Tap in a frame", "Accepts and ignores", "Row", "Inside")) {
            assertEquals("", press(view, name).optString("refused"))
            view = ask("look")
        }
        assertEquals("frame=1, inside=1, lies=1, plain=1, row=1, touch=1", hits())
    }

    @Test fun aPressReachesWhateverListensInAWebPage() {
        var view = looked("web", "Web button")
        for (name in listOf("Web button", "Web touch")) {
            assertEquals("", press(view, name).optString("refused"))
            view = ask("look")
        }
        assertEquals("web button=1, web touch=1", hits())
    }

    @Test fun aBarThatStaysOnTopOfAWebPageIsNotPressedForWhatItCovers() {
        assertEquals("", press(looked("webhead", "Web article"), "Web article").optString("refused"))
        assertEquals("", press(ask("look"), "Web hidden").optString("refused"))
        assertEquals("web article=1, web hidden=1", hits())
    }

    @Test fun aLowRowIsPushedAlongAndTheListBelowStaysWhereItIs() {
        val view = looked("chips", "Chip 1")
        val right = scroll(view, "right")
        assertEquals("", right.optString("refused"))
        assertFalse("Chip 1" in names(right))
        assertTrue("Line 1" in names(right))
        SystemClock.sleep(1500) // It rolls on for a while.
        val rest = ask("look")
        val down = scroll(rest, "down")
        assertEquals(names(rest).filter { "Chip" in it }, names(down).filter { "Chip" in it })
        assertFalse("Line 1" in names(down))
        var left = scroll(down, "left")
        for (i in 1..6) if (!left.has("refused")) left = scroll(left, "left")
        assertTrue("end of the list" in left.optString("refused"))
        // Smaller than a finger needs, but nothing covers it.
        fun second(view: JSONObject) = view.list("elements").first { it.getString("head") == "Few 2" }.getInt("y")
        val few = looked("few", "Few 1")
        val on = scroll(few, "down")
        assertEquals("", on.optString("refused"))
        assertTrue("${second(few)} ${second(on)}", second(on) < second(few))
    }

    private fun scroll(view: JSONObject, way: String) =
        ask("act", "look" to view.getInt("look"), "steps" to JSONArray().put(JSONObject().put("do", "scroll").put("way", way)))

    @Test fun whatIsDrawnOnTopDecidesWhereAFingerGoes() {
        val view = looked("late", "One more")
        assertTrue(names(view).indexOf("Order bar") < names(view).indexOf("One more"))
        // Under the bar only a click reaches it, and on the map only a finger does.
        assertEquals("", press(view, "One more").optString("refused"))
        assertEquals("", press(ask("look"), "Search here").optString("refused"))
        assertEquals("more=1, search=1", hits())
    }

    @Test fun aRequestThatEndsWithoutALookDoesNotSpoilTheNext() {
        val view = looked("late", "Under")
        // He stops it while the finger is on its way.
        val stop = Thread { SystemClock.sleep(150); SkydiveWindows.instance!!.hands.halt() }.apply { start() }
        press(view, "Under")
        stop.join()
        val next = ask("start", "look" to true)
        assertTrue(next.optString("error"), next.has("elements"))
    }

    @Test fun whatChangedAfterTheLookIsNotPressedForWhatWasThere() {
        var view = looked("late", "146 · 3분 후")
        then("rename")
        assertTrue("nothing done" in press(view, "146 · 3분 후").optString("refused"))
        view = ask("look")
        then("cover")
        // Still there, but no finger gets to it.
        assertEquals("", press(view, "Under").optString("refused"))
        assertEquals("under=1", hits())
    }

    @Test fun aNameThatChangesAllTheTimeIsPressedAtTheSecondTryUnlessItTellsOneFromAnother() {
        for ((names, refused) in listOf(listOf("146 · 3분 후", "341 · 5분 후") to true, listOf("North 5", "North 20") to false)) {
            var view = looked("late", names[0])
            then("rename")
            view = press(view, names[0])
            assertTrue("nothing done" in view.optString("refused"))
            then("rename")
            assertEquals(refused, "nothing done" in press(view, names[1]).optString("refused"))
        }
        assertEquals("compass=1", hits())
    }

    @Test fun aChoiceThatOnlyGetsAnotherColourIsSeen() {
        val view = looked("late", "Click only")
        val size = app.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        val above = view.list("elements").first { it.getString("head") == "North 5" }.getInt("y")
        fun at(y: Int) = ask("act", "look" to ask("look").getInt("look"), "steps" to JSONArray().put(JSONObject().put("do", "tap").put("x", 500).put("y", y)))
        val choice = above + (64 + 80) * 1000 / size.height()
        // Beside it nothing happens, and Joy's own cursor is no sign.
        assertFalse(at(choice + 300 * 1000 / size.height()).optBoolean("nearby"))
        assertTrue(at(choice).optBoolean("nearby"))
        assertFalse(at(choice).optBoolean("nearby"))
        assertEquals("choice=2", hits())
    }

    @Test fun theSecondTryUsesTheOtherWayToPress() {
        val view = looked("late", "Click only")
        assertEquals("", press(view, "Click only").optString("refused"))
        assertEquals("", hits())
        assertEquals("", press(ask("look"), "Click only", again = true).optString("refused"))
        assertEquals("click=1", hits())
    }

    @Test fun aSheetThatNeverTakesTheFocusIsReadAndCoversWhatIsBehindIt() {
        val view = looked("sheet", "OK")
        assertTrue(names(view).containsAll(listOf("By distance", "OK")))
        assertFalse("Touch only" in names(view))
        assertEquals("", press(view, "OK").optString("refused"))
        assertEquals("ok=1", hits())
    }

    @Test fun onlyTheDialogIsOfferedWhileItIsOpen() {
        val view = looked("dialog", "OK")
        assertEquals(listOf("By distance", "OK"), names(view))
        assertEquals("", press(view, "By distance").optString("refused"))
        assertEquals("distance=1", hits())
    }

    @Test fun movementElsewhereDoesNotKeepAPointFromBeingPressed() {
        looked("moving", "Row")
        val size = app.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        repeat(5) {
            val view = ask("look")
            SystemClock.sleep(400) // a fast model
            val row = view.list("elements").first { it.getString("head") == "Row" }
            // The drawn button starts where the row ends.
            val after = ask("act", "look" to view.getInt("look"), "steps" to JSONArray().put(JSONObject().put("do", "tap")
                .put("x", 240 * 1000 / size.width()).put("y", row.getInt("y") + (130 + 80) * 1000 / size.height())))
            assertEquals("", after.optString("refused"))
        }
        assertEquals("drawn=5", hits())
    }
}
