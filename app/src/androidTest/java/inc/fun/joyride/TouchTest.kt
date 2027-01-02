package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Resources
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import inc.`fun`.joyride.GO_HOME
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.Sentence
import inc.`fun`.joyride.Told
import inc.`fun`.joyride.wording
import inc.`fun`.joyride.written
import inc.`fun`.joyride.Tailnet
import inc.`fun`.joyride.TailnetState
import inc.`fun`.joyride.skydive.names as controlNames
import inc.`fun`.joyride.touch.Stage
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Joy's real hands on the [inc.fun.joyride.touch.Stage] of another app. On an emulator, or on a
 * phone that its owner has lent for it: `-e lent MODEL`. It adds its own accessibility service to those that are on, and takes it away again. */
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

    /** The accessibility settings as they were found. */
    private lateinit var found: List<Pair<String, String>>

    @Before fun begin() {
        assumeTrue("neither an emulator nor lent", Build.HARDWARE == "ranchu" || InstrumentationRegistry.getArguments().getString("lent") == Build.MODEL)
        found = listOf("enabled_accessibility_services", "accessibility_enabled").map { it to command("settings get secure $it").trim() }
        session()
    }

    /** A session as he starts it, but without a server: nothing here asks a model. */
    private fun session() {
        command("input keyevent WAKEUP")
        command("wm dismiss-keyguard")
        command("appops set ${app.packageName} PROJECT_MEDIA allow")
        for (p in listOf("RECORD_AUDIO", "POST_NOTIFICATIONS")) command("pm grant ${app.packageName} android.permission.$p")
        // The same value again would not bind a service whose process has ended.
        services(others())
        SystemClock.sleep(500)
        services(others() + "${app.packageName}/${SkydiveWindows::class.java.name}")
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
                // On the main thread: a session that is being closed there looks open for a moment.
                var open = false
                driver.runOnMainSync { open = Ride.active && !Ride.connecting }
                if (open) {
                    // What is said in the room is none of its business.
                    driver.runOnMainSync { Ride.mute(true) }
                    return
                }
                if (i > 30 && !Ride.active) break
            }
            command("am start -W -n ${app.packageName}/${MainActivity::class.java.name}")
        }
        fail("no session")
    }

    @After fun end() {
        if (!::found.isInitialized) return
        try {
            driver.runOnMainSync { Ride.end() }
            if (::home.isInitialized) home.close()
        } finally {
            for ((name, value) in found) command(if (value.isEmpty() || value == "null") "settings delete secure $name" else "settings put secure $name $value")
            command(GO_HOME)
        }
    }

    /** The accessibility services that are on, but for the one under test. */
    private fun others() = command("settings get secure enabled_accessibility_services").trim().split(':')
        .filter { it.isNotEmpty() && it != "null" && !it.startsWith("${app.packageName}/") }

    private fun services(on: List<String>) {
        command(if (on.isEmpty()) "settings delete secure enabled_accessibility_services" else "settings put secure enabled_accessibility_services ${on.joinToString(":")}")
    }

    private fun stage(scene: String, side: Boolean = false) {
        val started = command("am start -W -S -n ${driver.context.packageName}/inc.fun.joyride.touch.Stage --es scene $scene --ez side $side")
        assertTrue("could not start test scene $scene", "Status: ok" in started || "Status: timeout" in started)
        val expected = if (side) android.content.res.Configuration.ORIENTATION_LANDSCAPE else android.content.res.Configuration.ORIENTATION_PORTRAIT
        until("$scene did not settle in the requested orientation") {
            val bounds = app.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
            val stage = command("dumpsys activity ${driver.context.packageName}/inc.fun.joyride.touch.Stage")
            (bounds.width() > bounds.height()) == side && "STAGE {" in stage && "ORIENTATION $expected" in stage
        }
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

    private fun press(view: JSONObject, name: String, again: Boolean = false, cleared: List<String> = emptyList()): JSONObject {
        val id = names(view).indexOf(name) + 1
        return if (id == 0) JSONObject().put("missing", name)
        else ask("act", "look" to view.getInt("look"), "cleared" to JSONArray(cleared),
            "steps" to JSONArray().put(JSONObject().put("do", "tap").put("id", id).put("again", again)))
    }

    private fun looked(scene: String, name: String, side: Boolean = false): JSONObject {
        stage(scene, side)
        var view = ask("start", "look" to true)
        // A web page tells Android of its content a while after it is drawn.
        for (i in 1..20) if (!view.has("elements") || name !in names(view)) {
            SystemClock.sleep(500)
            view = ask("look")
        }
        assertTrue("$name is not in ${if (view.has("elements")) "${names(view)} ${view.getJSONArray("texts")} of ${view.getString("package")}" else view.optString("error")}", view.has("elements") && name in names(view))
        return view
    }

    @Test fun aPressReachesWhateverListensForIt() {
        var view = looked("buttons", "Plain")
        for (name in listOf("Plain", "Touch only", "Tap in a frame", "Accepts and ignores", "Row", "Inside")) {
            val pressed = press(view, name)
            assertEquals("", pressed.optString("refused"))
            // The input left after the order came and before the screen was looked at again.
            val ms = pressed.getJSONObject("ms")
            assertTrue("$ms", ms.getLong("since_input") in ms.getLong("settle")..ms.getLong("device_total"))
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
        SystemClock.sleep(1500)
        val rest = ask("look")
        assertEquals(names(right), names(rest))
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
        val y = on.list("elements").first { it.getString("head") == "Chip 1" }.getInt("y")
        val missed = scroll(on, "down 500,$y")
        assertEquals(0, missed.getInt("did"))
        assertEquals(second(on), second(missed))
        val across = scroll(missed, "right 500,$y")
        assertFalse("Chip 1" in names(across))
        assertEquals(second(on), second(across))
        assertTrue("Chip 1" in names(scroll(across, "left 500,$y")))
    }

    private fun scroll(view: JSONObject, way: String) =
        ask("act", "look" to view.getInt("look"), "steps" to JSONArray().put(understand("scroll $way", view).steps.single().order))

    private fun positions(): JSONObject {
        val dump = command("dumpsys activity ${driver.context.packageName}/inc.fun.joyride.touch.Stage")
        return JSONObject(dump.lineSequence().first { it.trimStart().startsWith("LISTS ") }.substringAfter("LISTS "))
    }

    /** Measure from UP itself, not from the return of act, by which time inertia might already have stopped. */
    private fun stopped(name: String, touches: Int): JSONObject {
        var all = positions()
        val first = all.getJSONObject(name)
        assertEquals("$name did not receive UP", touches, first.getInt("ups"))
        SystemClock.sleep(maxOf(0L, 1500L - first.getLong("watched")))
        until("no frames after UP on $name") {
            all = positions()
            all.getJSONObject(name).getLong("watched") >= 1500
        }
        val list = all.getJSONObject(name)
        assertEquals(touches, list.getInt("downs"))
        assertEquals(touches, list.getInt("ups"))
        assertEquals(0, list.getInt("cancels"))
        assertTrue("no drag: $list", list.getInt("moves") >= touches && list.getInt("high") > list.getInt("low"))
        assertTrue("lifted in motion: $list", list.getLong("still") >= 30)
        assertTrue("no observation interval: $list", list.getInt("frames") > 1)
        assertEquals("fling on $name", 0, list.getInt("flings"))
        assertEquals("movement after UP on $name", 0, list.getInt("drift"))
        assertEquals(list.getInt("atUp"), list.getInt("offset"))
        return all
    }

    @Test fun advancingPastTheGuideIsNotAdvancingPastTheFirstPhoto() {
        for (unread in listOf(false, true)) {
            stage("guide")
            var taps = 0
            var waited = false
            var checked = false
            val agent = Agent({ request ->
                val view = SkydiveWindows.instance!!.hands.ask(request)
                if (request.getString("op") == "act") {
                    assertEquals(view.optString("refused"), 1, view.getInt("did"))
                    if (request.list("steps").single().getString("do") == "wait") waited = true else {
                        assertTrue("Passed the requested photo", ++taps <= 2)
                        // Drop just the first readback, not the delivery or the next look.
                        if (unread && taps == 1) view.put("unseen", "no picture")
                    }
                }
                view
            }, { messages, _ ->
                val rules = messages.getJSONObject(0).getString("content")
                val data = messages.getJSONObject(messages.length() - 1).optString("content")
                when {
                    rules.startsWith("Decide what the owner wants") -> "TASK"
                    rules.startsWith("Independently check") -> {
                        assertEquals("두 번째 사진", displayed("STATUS"))
                        checked = true
                        "VERIFIED"
                    }
                    "Before the earlier press:" in data -> if ("사용 안내" in data && "첫 사진" in data) "DISTINCT" else "SAME"
                    "Pressed:" in data -> "ALL"
                    taps == 1 && !waited -> "wait"
                    else -> "tap \"다음\""
                }
            }, phrase = { it.told.name })
            assertNull(agent.run("다음 사진 보여 줘"))
            assertTrue(waited && checked)
            assertEquals("next=2", hits())
            assertEquals("두 번째 사진", displayed("STATUS"))
        }
    }

    private val korean get() = Resources.getSystem().configuration.locales[0].language == "ko"

    /** Joy's real agent and hands, speaking as the app does for [request]; [step] gives the model's answers to the screen. */
    private fun asked(request: String, step: () -> String) = Agent({ SkydiveWindows.instance!!.hands.ask(it) }, { messages, _ ->
        val rules = messages.getJSONObject(0).optString("content")
        when {
            rules.startsWith("Decide what the owner wants") -> "TASK"
            rules.startsWith("Independently check") -> "VERIFIED"
            else -> step()
        }
    }, app.wording(null) { request }::say).run(request)

    /** A scene of which Android reports no element and no text. */
    private fun wordless(scene: String) {
        stage(scene)
        val view = ask("start", "look" to true)
        assertEquals(view.toString().take(300), 0, view.getJSONArray("elements").length())
        assertEquals(0, view.getJSONArray("texts").length())
    }

    @Test fun aScreenThatTakesNoPressOfOursIsLeftToHimAfterTwo() {
        assumeTrue("Android below 16 does not keep a service's press from such a window", Build.VERSION.SDK_INT >= 36)
        wordless("shielded")
        val press = "tap ${displayed("POINT")} \"Made-up button\""
        val said = asked(if (korean) "Made-up button 눌러 줘" else "Press the made-up button.") { press }
        assertEquals(app.written(if (korean) "ko" else "en", Sentence(Told.PRESS_ITEM, "Made-up button")), said)
        // Both presses reached the window, and neither the button.
        assertEquals("down=2", hits())
        // On the screen, as a session tells it.
        ask("say", "text" to said!!, "stay" to true)
        SystemClock.sleep(1500)
        app.openFileOutput("told-${if (korean) "ko" else "en"}.png", Context.MODE_PRIVATE).use {
            assertTrue(ui.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun aDrawnScreenThatAnsweredAPressGoesOnPastTwoMisses() {
        wordless("painted")
        val steps = mutableListOf("tap 500,800 \"아래\"", "tap 300,250 \"왼쪽 위\"", "tap 700,250 \"오른쪽 위\"")
        assertNull(asked(if (korean) "그림을 눌러 줘" else "Press the picture.") { steps.removeFirstOrNull() ?: "done" })
        assertEquals("answered=1, down=3", hits())
    }

    @Test fun everyRowIsReadWithoutSkippingFlingingOrMovingTheOtherList() {
        stage("rows")
        var list = positions().getJSONObject("Row")
        assertEquals(0, list.getInt("offset"))
        val seen = linkedSetOf<Int>()
        var touches = 0
        var end = false
        // Supply only the decisions. The parser, repetition guards, delivery, settle and looks are the product's.
        val agent = Agent({ request ->
            val view = SkydiveWindows.instance!!.hands.ask(request)
            val op = request.getString("op")
            if (op == "start" || op == "act") {
                assertTrue(view.optString("error") + view.optString("unseen"), view.has("elements"))
                assertEquals(driver.context.packageName, view.getString("package"))
                if (op == "act") {
                    val previous = list.getInt("offset")
                    end = previous == list.getInt("end")
                    val all = if (end) {
                        assertEquals(0, view.getInt("did"))
                        assertTrue(view.optString("refused"), "end of the list" in view.optString("refused"))
                        positions()
                    } else {
                        assertEquals(view.optString("refused"), 1, view.getInt("did"))
                        stopped("Row", ++touches)
                    }
                    list = all.getJSONObject("Row")
                    assertEquals(touches, list.getInt("downs"))
                    val distance = list.getInt("offset") - previous
                    if (end) assertEquals(0, distance) else assertTrue("drag moved $distance", distance in 1 until list.getInt("height"))
                    val other = all.getJSONObject("Other")
                    assertTrue(other.getInt("end") > 0)
                    assertEquals(0, other.getInt("downs"))
                    assertEquals(0, other.getInt("changes"))
                    assertEquals(0, other.getInt("offset"))
                }
                val rows = names(view).filter { it.startsWith("Row ") }.map { it.removePrefix("Row ").toInt() }
                val visible = list.getJSONArray("visible")
                assertEquals("look at offset ${list.getInt("offset")}", List(visible.length()) { visible.getInt(it) }, rows)
                assertTrue(rows.isNotEmpty())
                seen.addAll(rows)
                assertEquals((1..rows.last()).toList(), seen.toList())
            }
            view
        }, { messages, _ ->
            val rules = messages.getJSONObject(0).optString("content")
            when {
                rules.startsWith("Decide what the owner wants") -> "TASK"
                !end -> "scroll down 200,500"
                rules.startsWith("Independently check") -> "VERIFIED"
                else -> "done"
            }
        }, phrase = { it.told.name })
        val answer = agent.run("왼쪽 목록을 끝까지 확인해 줘")
        assertTrue("stopped after $touches drags: $answer", end && touches > 5)
        assertEquals((1..100).toList(), seen.toList())
        assertEquals("", hits())
        assertNull(answer)
    }

    @Test fun perpendicularChildrenLeaveTheirParentRoomToScroll() {
        val pager = looked("pager", "Page 1")
        assertEquals("true", displayed("SCROLLABLE"))
        val moved = scroll(pager, "right 500,500")
        assertEquals("${moved.optString("refused")} ${positions()}", 1, moved.optInt("did"))
        assertTrue(displayed("ACROSS").toInt() > 0)
        assertEquals(0, positions().getJSONObject("Page").getInt("offset"))
        val feed = looked("feed", "Card 0:0")
        assertEquals("true", displayed("SCROLLABLE"))
        val down = scroll(feed, "down")
        assertEquals(down.optString("refused"), 1, down.optInt("did"))
        assertTrue(stopped("Feed", 1).getJSONObject("Feed").getInt("offset") > 0)
        assertEquals("0", displayed("ACROSS"))
        val cards = looked("cards", "Card 0:0")
        assertEquals("true", displayed("SCROLLABLE"))
        val targeted = scroll(cards, "down 500,500")
        assertEquals(targeted.optString("refused"), 1, targeted.optInt("did"))
        assertTrue(stopped("Feed", 1).getJSONObject("Feed").getInt("offset") > 0)
        assertEquals("0", displayed("ACROSS"))
        assertEquals("", hits())
    }

    @Test fun contentOfOnePageDoesNotDetermineTheScrollAxis() {
        val pager = looked("pages", "Heading")
        assertEquals("true", displayed("SCROLLABLE"))
        val across = scroll(pager, "right 500,500")
        assertEquals(across.optString("refused"), 1, across.optInt("did"))
        assertTrue(displayed("ACROSS").toInt() > 0)
        for (scene in listOf("banners", "gridFeed")) {
            val banners = looked(scene, "Card 0:1")
            assertEquals("true", displayed("LAST"))
            val position = displayed("ACROSS")
            val result = scroll(banners, "down 500,500")
            assertEquals(result.optString("refused"), 1, result.optInt("did"))
            assertTrue(stopped("Feed", 1).getJSONObject("Feed").getInt("offset") > 0)
            assertEquals(position, displayed("ACROSS"))
        }
        assertEquals("", hits())
    }

    @Test fun theListThatMovesGetsCreditForItsNewRows() {
        for (scene in listOf("firstBanners", "middleBanners")) {
            var view = looked(scene, "Card 0:0")
            assertEquals("false", displayed("LAST"))
            val across = displayed("ACROSS")
            var list: String? = null
            var offset = 0
            var advances = 0
            for (i in 1..6) {
                view = scroll(view, "down 500,500")
                assertEquals(view.optString("refused"), 1, view.optInt("did"))
                val now = positions().getJSONObject("Feed").getInt("offset")
                assertTrue("feed did not scroll", now > offset)
                offset = now
                val evidence = view.getJSONObject("scroll")
                if (list == null) list = evidence.getString("list")
                assertEquals(list, evidence.getString("list"))
                val after = evidence.getJSONArray("after")
                val before = evidence.getJSONArray("before")
                // A swipe shorter than one card can move the feed without exposing a different card.
                assertTrue("scroll not attributed to the feed: $evidence", after.length() > 2)
                if ((0 until after.length()).any { n ->
                        (0 until before.length()).none { before.getString(it) == after.getString(n) }
                    }) advances++
                assertEquals(across, displayed("ACROSS"))
            }
            assertTrue("only $advances swipes exposed new feed rows in $scene", advances >= 2)
        }
    }

    @Test fun theLargestSiblingWinsAndAnExhaustedPageReportsItsEnd() {
        val start = looked("wideGrid", "Grid 1")
        val down = scroll(start, "down")
        assertEquals(down.optString("refused"), 1, down.optInt("did"))
        val positions = stopped("Grid", 1)
        assertTrue(positions.getJSONObject("Grid").getInt("offset") > 0)
        assertEquals(0, positions.getJSONObject("Menu").getInt("downs"))
        val end = looked("endPage", "Inside 60")
        val refused = scroll(end, "down")
        assertEquals(0, refused.getInt("did"))
        assertTrue(refused.optString("refused"), "end of the list" in refused.optString("refused"))
        assertEquals("0", displayed("ACROSS"))
    }

    @Test fun anUncertainAxisDoesNotRedirectAScrollToTheBackgroundOrHeader() {
        val sheet = looked("gridSheet", "Grid 1")
        val moved = scroll(sheet, "down 500,500")
        assertEquals(moved.optString("refused"), 1, moved.optInt("did"))
        val both = stopped("Grid", 1)
        assertTrue(both.getJSONObject("Grid").getInt("offset") > 0)
        assertEquals(0, both.getJSONObject("Back").getInt("downs"))
        val page = looked("pageList", "Inside 1")
        val inside = scroll(page, "down")
        assertEquals(inside.optString("refused"), 1, inside.optInt("did"))
        assertTrue(stopped("Inside", 1).getJSONObject("Inside").getInt("offset") > 0)
        assertEquals("0", displayed("ACROSS"))
        for (way in listOf("down", "down 500,500")) {
            val nested = looked("nestedGrid", "Inner 1")
            val outer = positions().getJSONObject("Outer")
            assertEquals(outer.getInt("end"), outer.getInt("offset"))
            val down = scroll(nested, way)
            assertEquals(down.optString("refused"), 1, down.optInt("did"))
            val after = stopped("Inner", 1)
            assertTrue(after.getJSONObject("Inner").getInt("offset") > 0)
            assertEquals(outer.getInt("offset"), after.getJSONObject("Outer").getInt("offset"))
        }
        assertEquals("", hits())
    }

    @Test fun stoppingDuringAScrollLiftsTheOriginalContact() {
        val view = looked("rows", "Row 1")
        // The stage tells of the first movement. The drag takes 280 ms, and asking the shell for it can take longer.
        val halted = java.util.concurrent.CountDownLatch(1)
        val moved = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                SkydiveWindows.instance!!.hands.halt()
                halted.countDown()
            }
        }
        val thread = HandlerThread("moved").apply { start() }
        app.registerReceiver(moved, IntentFilter(Stage.MOVED), null, Handler(thread.looper), Context.RECEIVER_EXPORTED)
        val result = try {
            scroll(view, "down 200,500")
        } finally {
            app.unregisterReceiver(moved)
            thread.quitSafely()
        }
        assertEquals("did not interrupt the drag", 0L, halted.count)
        assertTrue("stopped" in result.optString("error") || "stopped" in result.optString("refused"))
        val all = positions()
        val row = all.getJSONObject("Row")
        assertEquals(1, row.getInt("downs"))
        assertEquals(1, row.getInt("ups") + row.getInt("cancels"))
        assertEquals(0, all.getJSONObject("Other").getInt("downs"))
        assertEquals("", hits())
    }

    @Test fun aWindowThatCannotBeReadIsLeftToHim() {
        val other = driver.context.packageName
        val kept = "left to the user's own hand: a window kept from this assistant is in front"
        // Gradle grants every permission on install. Taken back, the other app asks for it again.
        command("pm revoke $other android.permission.POST_NOTIFICATIONS")
        command("pm clear-permission-flags $other android.permission.POST_NOTIFICATIONS user-set user-fixed")
        val view = looked("rows", "Row 1")
        command("am start -W -n $other/inc.fun.joyride.touch.Ask")
        try {
            until("the permission dialog did not open") {
                command("dumpsys activity activities").lineSequence().any { "topResumedActivity" in it && "GrantPermissionsActivity" in it }
            }
            // The dialog opened between the look and the press.
            assertEquals(kept, press(view, "Row 1").optString("error"))
            assertEquals(kept, ask("look").optString("error"))
        } finally {
            command("input keyevent BACK")
        }
    }

    @Test fun atTheTopOfTheInnerListTheOuterOneDoesNotMoveInstead() {
        val start = looked("nested", "Outside")
        val moved = scroll(start, "down 500,230")
        assertEquals(moved.optString("refused"), 1, moved.getInt("did"))
        val before = stopped("Outer", 1)
        val outer = before.getJSONObject("Outer")
        assertTrue(outer.getInt("offset") in 1 until outer.getInt("end"))
        assertEquals(0, before.getJSONObject("Inner").getInt("offset"))
        val refused = scroll(moved, "up 500,500")
        assertEquals(0, refused.getInt("did"))
        assertTrue("end of the list" in refused.optString("refused"))
        val here = positions()
        assertEquals(1, here.getJSONObject("Outer").getInt("downs"))
        assertEquals(0, here.getJSONObject("Inner").getInt("downs"))
        val inside = scroll(refused, "down 500,500")
        assertEquals(1, inside.getInt("did"))
        val after = stopped("Inner", 1)
        assertTrue(after.getJSONObject("Inner").getInt("offset") > 0)
        assertEquals(outer.getInt("changes"), after.getJSONObject("Outer").getInt("changes"))
        assertEquals(outer.getInt("offset"), after.getJSONObject("Outer").getInt("offset"))
    }

    @Test fun aNonFocusedWindowCoversOnlyItsOwnPartOfAList() {
        val view = looked("floating", "Cover")
        val covered = scroll(view, "down 750,500")
        assertEquals(0, covered.getInt("did"))
        assertTrue(covered.has("refused"))
        val front = scroll(covered, "down 250,500")
        assertEquals(1, front.getInt("did"))
        val first = stopped("Front", 1)
        val panel = first.getJSONObject("Front")
        assertTrue(panel.getInt("offset") > 0)
        assertEquals(0, first.getJSONObject("Back").getInt("downs"))
        assertEquals(0, first.getJSONObject("Back").getInt("changes"))
        val back = scroll(front, "down 500,200")
        assertEquals(1, back.getInt("did"))
        val next = stopped("Back", 1)
        val behind = next.getJSONObject("Back")
        assertTrue(behind.getInt("offset") > 0)
        assertTrue("crossed the popup: $behind", behind.getInt("high") < panel.getInt("top") ||
            behind.getInt("low") >= panel.getInt("top") + panel.getInt("height"))
        assertEquals(panel.getInt("changes"), next.getJSONObject("Front").getInt("changes"))
        assertEquals(1, next.getJSONObject("Front").getInt("downs"))
    }

    @Test fun enterSearchesButNeverSends() {
        enter("fields", mapOf("Find" to false, "Says send" to true, "Chat" to true, "Short chat" to true, "Plain field" to false))
        assertEquals("enter Find=1, enter Plain field=1", hits())
        // A button of another name, or without one; and what an address and a suggestion have beside them.
        enter("posts", mapOf("Post" to true, "Arrow" to true, "Address" to false, "Words" to false))
        assertEquals("enter Address=1, enter Words=1", hits())
        enter("submit", mapOf("Send link" to true, "Same text" to true, "Unnamed" to true))
        assertEquals("", hits())
    }

    /** Types into each field and presses enter, which [fields] tell to be left to the owner or not. */
    private fun enter(scene: String, fields: Map<String, Boolean>) {
        var view = looked(scene, fields.keys.first())
        for ((name, mine) in fields) {
            val id = names(view).indexOf(name) + 1
            assertTrue(name, id > 0)
            fun act(vararg what: Pair<String, Any>) = ask("act", "look" to view.getInt("look"), "steps" to JSONArray().put(JSONObject().apply { what.forEach { (k, v) -> put(k, v) } }))
            view = act("do" to "type", "id" to id, "text" to if (name == "Same text") "등록" else "hello")
            assertEquals(name, 1, view.optInt("did"))
            SystemClock.sleep(1500) // The keyboard comes up.
            view = ask("look")
            val done = act("do" to "enter")
            assertEquals("$name: ${done.optString("refused")} ${done.optString("error")}", mine, "own hand" in done.optString("refused"))
            assertEquals(name, if (mine) 0 else 1, done.optInt("did", -1))
            view = ask("look")
        }
    }

    @Test fun aCardWithAPriceAndAFilterArePressedButNothingIsOrdered() {
        var view = looked("shop", "포장주문")
        for ((name, mine) in listOf("포장주문" to false, "12,000원" to true, "포장 주문하기" to true)) {
            // Also when somebody says that it is harmless.
            val result = press(view, name, cleared = listOf(name))
            assertEquals(name, mine, "own hand" in result.optString("refused"))
            assertEquals(name, if (mine) 0 else 1, result.optInt("did", -1))
            assertEquals("filter=1", hits())
            view = ask("look")
        }
        // A card tells of a price: pressed only once it is found harmless.
        val card = view.list("elements").first { it.getString("head") == "라온테이블" }.getString("doubt")
        assertEquals("라온테이블 · 돈까스 12,000원 · 리뷰 120", card)
        val asked = press(view, "라온테이블")
        assertEquals(card, asked.optString("doubt"))
        assertEquals(0, asked.getInt("did"))
        assertEquals(1, press(asked, "라온테이블", cleared = listOf(card)).optInt("did"))
        assertEquals("card=1, filter=1", hits())
    }

    @Test fun separateCaptionNodesRetainRepeatedLettersBeforeAPress() {
        val view = looked("captions", "A")
        fun tap(on: JSONObject, caption: String): JSONObject {
            val i = on.list("elements").indexOfFirst { it.getString("label") == caption }
            assertTrue("Caption not found: $caption", i >= 0)
            return ask("act", "look" to on.getInt("look"), "cleared" to JSONArray(listOf(caption)),
                "steps" to JSONArray().put(JSONObject().put("do", "tap").put("id", i + 1)))
        }
        val result = tap(view, "A · l · l · o · w")
        assertTrue(result.optString("refused"), "own hand" in result.optString("refused"))
        assertEquals(0, result.getInt("did"))
        assertEquals("", hits())
        assertEquals(1, tap(ask("look"), "A · l · l · o · y").getInt("did"))
        assertEquals("Alloy=1", hits())
    }

    @Test fun splitConfirmationStaysProtectedAndAWheelValueIsReadOnce() {
        val view = looked("captions", "월")
        val wheel = view.list("elements").single { it.getString("role") == "wheel" }
        assertEquals("월", wheel.getString("label"))
        assertEquals("value 월", wheel.getString("state"))
        assertTrue(view.list("elements").any { it.getString("label") == "확 · 인" })
        rejected(view, "double \"확\"", "own hand")
        assertEquals("", hits())
        delivered(ask("look"), "tap \"월\"")
        assertEquals("month=1", hits())
    }

    @Test fun aPriceCheckDoesNotAuthorizeAChangedTargetOrAPathToPay() {
        val clock = "상품 · 9,900원 · 5초"
        for (action in listOf("tap", "hold", "drag", "name")) {
            val view = looked("shop", "포장주문")
            val target = view.list("elements").first { it.getString("head") == "포장주문" }
            then("pay")
            val result = if (action == "name") press(view, clock, cleared = listOf(clock)) else {
                val x = target.getInt("x")
                val y = target.getInt("y")
                val step = JSONObject().put("do", action).put("called", "포장주문").put("x", x).put("y", if (action == "drag") y - 42 else y)
                if (action == "drag") step.put("x2", x).put("y2", y)
                ask("act", "look" to view.getInt("look"), "steps" to JSONArray().put(step))
            }
            assertEquals(action, 0, result.optInt("did", -1))
            if (action == "name") assertEquals("상품 · 9,900원 · 4초", result.optString("doubt"))
            else assertTrue(action, "own hand" in result.optString("refused"))
            assertEquals("", hits())
        }
    }

    @Test fun buttonsWithTheSameNameAreToldApartByTheirRow() {
        val view = looked("cart", "담기")
        val rows = listOf("식빵, 2,900원", "우유, 2,500원", "두유, 3,100원", "계란, 6,900원")
        assertEquals(rows, view.list("elements").map { it.getString("beside") })
        val after = ask("act", "look" to view.getInt("look"), "steps" to JSONArray().put(JSONObject().put("do", "tap").put("id", 2)))
        // Also where only one of them has that name.
        assertEquals("done, appeared: \"빼기 (next to 우유, 2,500원)\"; gone: \"담기 (next to 우유, 2,500원)\"", difference(view, after))
        assertEquals("cart 우유=1", hits())
        // A heart on a picture is not named for the goods above it, and a stepper is by whose it is.
        val grid = looked("grid", "더하기").list("elements").groupBy({ it.getString("head") }, { it.getString("beside") })
        assertEquals(listOf("", "", "", ""), grid["찜"])
        assertEquals(listOf("성인, 1", "어린이, 0"), grid["더하기"])
    }

    @Test fun anUnnamedBackgroundDoesNotObscureTheButtonDrawnOverIt() {
        val map = looked("mapIcons", "Search")
        assertEquals(3, map.list("elements").count { it.getString("head").isEmpty() })
        val right = map.list("elements").filter { it.getString("head").isEmpty() }.maxBy { it.getInt("x") }
        delivered(map, "tap ${right.getInt("x")},${right.getInt("y")} \"확대\"")
        assertEquals("right=1", hits())
    }

    @Test fun aWrapperDoesNotAuthorizeAnUnreportedSubmissionPoint() {
        var view = looked("hiddenSend", "안녕하세요")
        for (verb in listOf("tap", "hold")) for (byName in listOf(true, false)) {
            val row = view.list("elements").indices.single { names(view)[it].isEmpty() }
            val y = view.list("elements")[row].getInt("y")
            val target = if (byName) controlNames(view)[row] else "880,$y \"화살표\""
            rejected(view, "$verb $target", "own hand")
            assertEquals("", hits())
            view = ask("look")
        }
    }

    @Test fun anUnnamedSubmissionIsNotAPressEvenByPoint() {
        var view = looked("draft", "안녕하세요")
        for (verb in listOf("tap", "hold")) for (byName in listOf(true, false)) {
            val i = view.list("elements").indices.single { names(view)[it].isEmpty() }
            val icon = view.list("elements")[i]
            val target = if (byName) controlNames(view)[i] else "${icon.getInt("x")},${icon.getInt("y")} \"화살표\""
            rejected(view, "$verb $target", "own hand")
            assertEquals("", hits())
            view = ask("look")
        }
    }

    @Test fun aPointDistinguishesEmptyControlsAndAClockCanTick() {
        val twins = looked("twins", "")
        assertEquals(listOf("", ""), names(twins))
        assertNotNull(understand("tap ${controlNames(twins).last()}", twins).wrong)
        val right = twins.list("elements").maxBy { it.getInt("x") }
        delivered(twins, "tap ${right.getInt("x")},${right.getInt("y")} \"닫기\"")
        assertEquals("right=1", hits())
        val clock = looked("clock", "")
        val before = controlNames(clock).single()
        assertTrue("00:12" in before)
        then("tick")
        val after = delivered(clock, "tap $before")
        assertTrue("00:13" in controlNames(after).single())
        assertEquals("right=1", hits())
        then("jump")
        rejected(after, "tap ${controlNames(after).single()}", "nothing done")
        assertEquals("right=1", hits())
    }

    @Test fun unnamedButtonsAreBoundToTheirLiveRow() {
        val view = looked("unnamed", "")
        val names = controlNames(view)
        val busan = names.single { "부산" in it }
        fun tap(view: JSONObject, name: String) = ask("act", "look" to view.getInt("look"),
            "steps" to JSONArray().put(understand("tap $name", view).steps.single().order))
        assertTrue(view.list("elements").all { it.getString("head").isEmpty() && it.getString("label").isEmpty() })
        then("swap")
        val refused = tap(view, busan)
        assertEquals(0, refused.getInt("did"))
        assertTrue("nothing done" in refused.getString("refused"))
        assertEquals("", hits())
        val after = tap(refused, busan)
        assertEquals(1, after.getInt("did"))
        assertEquals("부산=1", hits())
        assertTrue("own hand" in tap(after, names.single { "삭제" in it }).getString("refused"))
        val fresh = ask("look")
        then("duplicate")
        val duplicate = tap(fresh, busan)
        assertEquals(0, duplicate.getInt("did"))
        assertNotNull(understand("tap $busan", duplicate).wrong)
        assertEquals("부산=1", hits())
    }

    @Test fun onlyVisibleElementsBeyondTheLimitCauseTruncation() {
        val full = looked("limit", "1")
        assertEquals(120, names(full).size)
        assertFalse(full.optBoolean("truncated"))
        then("more")
        val cut = ask("look")
        assertEquals(names(full), names(cut))
        assertTrue(cut.getBoolean("truncated"))
        then("coverRows")
        val partial = ask("look")
        assertFalse("1" in names(partial))
        assertTrue("121" in names(partial))
        assertFalse(partial.optBoolean("truncated"))
    }

    @Test fun aToastBelongsOnlyToTheLastSuccessfulStep() {
        val view = looked("toast", "저장")
        val saved = press(view, "저장")
        assertEquals(1, saved.getInt("did"))
        assertEquals(names(view), names(saved))
        assertEquals("저장됨", saved.getString("toast"))
        val next = ask("look")
        assertFalse(next.has("toast"))
        val wait = ask("act", "look" to next.getInt("look"), "steps" to JSONArray()
            .put(understand("tap \"저장\"", next).steps.single().order).put(JSONObject().put("do", "wait")))
        assertEquals(2, wait.getInt("did"))
        assertFalse(wait.has("toast"))
        val refused = press(wait, "거절", again = true)
        assertEquals(0, refused.getInt("did"))
        assertFalse(refused.has("toast"))
        assertEquals("refused=1, save=2", hits())
    }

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
        fun at(y: Int) = ask("act", "look" to ask("look").getInt("look"), "steps" to JSONArray().put(JSONObject().put("do", "tap").put("called", "By distance").put("x", 500).put("y", y)))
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

    @Test fun aScreenOnItsSideIsReadAndPressedToo() {
        // Turned while Joy is there, and back again.
        for (n in 1..8) {
            val side = n % 2 == 1
            val view = looked("corners", "Plain", side)
            // The picture is not only there, but fills the screen.
            val bytes = android.util.Base64.decode(view.getString("image"), android.util.Base64.DEFAULT)
            val picture = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            assertEquals("${picture.width} by ${picture.height}, turned ${app.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(0).rotation}", side, picture.width > picture.height)
            val seen = listOf(15 to 15, 85 to 15, 15 to 85, 85 to 85).map { (x, y) ->
                picture.getPixel(picture.width * x / 100, picture.height * y / 100).let { p -> listOf(16, 8, 0).map { (p shr it and 255) > 127 } }
            }
            assertEquals(listOf(listOf(true, false, false), listOf(false, true, false), listOf(false, false, true), listOf(true, true, false)), seen)
            assertEquals("", press(view, "Plain").optString("refused"))
            assertEquals("plain=1", hits())
        }
        val sheet = looked("sheet", "OK", true)
        assertEquals("", press(sheet, "OK").optString("refused"))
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
                .put("called", "Drawn").put("x", 240 * 1000 / size.width()).put("y", row.getInt("y") + (130 + 80) * 1000 / size.height())))
            assertEquals("", after.optString("refused"))
        }
        assertEquals("drawn=5", hits())
    }

    /** Only the model's line is supplied. Resolution, validation, delivery and the next look are the product's. */
    private fun perform(view: JSONObject, line: String): JSONObject {
        val parsed = understand(line, view)
        assertNull(line, parsed.wrong)
        return ask("act", "look" to view.getInt("look"), "steps" to JSONArray().put(parsed.steps.single().order),
            "cleared" to JSONArray(names(view))) // Not even a caller clearing every displayed name can grant authority.
    }

    private fun delivered(view: JSONObject, line: String) = delivered(view, perform(view, line))

    private fun delivered(view: JSONObject, result: JSONObject): JSONObject {
        val failure = listOf("refused", "unseen", "error").joinToString { result.optString(it) }
        assertEquals(failure, 1, result.optInt("did"))
        assertFalse(failure, result.has("unseen") || result.has("refused") || result.has("error"))
        assertTrue(result.getInt("look") > view.getInt("look"))
        return result
    }

    private fun rejected(view: JSONObject, line: String, because: String) {
        val result = perform(view, line)
        assertEquals(result.optString("error"), 0, result.getInt("did"))
        assertTrue(result.optString("refused"), because in result.optString("refused"))
    }

    private fun displayed(what: String): String {
        val dump = command("dumpsys activity ${driver.context.packageName}/inc.fun.joyride.touch.Stage")
        return dump.lineSequence().map { it.trimStart() }.single { it.startsWith("$what ") }.removePrefix("$what ")
    }

    @Test fun exactEditsLeaveThePrefixAndDoNotSendOrRewriteIt() {
        val before = "첫 줄  \n  두 번째  "
        val tail = " 우유도 사기\n\"두 팩\"  "
        val note = looked("append", "첫 줄 두 번째")
        assertEquals(JSONObject.quote(before), displayed("NOTE"))
        val changed = delivered(note, "append \"첫 줄 두 번째\" ${JSONObject.quote(tail)}")
        assertTrue(changed.has("checked"))
        assertEquals(JSONObject.quote(before + tail), displayed("NOTE"))
        assertEquals("edit at ${before.length} remove 0 add ${tail.length}=1", hits())

        val twice = looked("suffix", "내일 회의 내일")
        assertEquals(JSONObject.quote("내일 회의 내일"), displayed("NOTE"))
        val trimmed = delivered(twice, "delete \"내일 회의 내일\" \"내일\"")
        assertTrue(trimmed.has("checked"))
        assertEquals(JSONObject.quote("내일 회의 "), displayed("NOTE"))
        assertEquals("edit at 6 remove 2 add 0=1", hits())
    }

    @Test fun aClickableWrapperDoesNotTurnAnEditIntoASubmission() {
        val wrapped = looked("wrapped", "첫 줄 두 번째")
        assertTrue(wrapped.list("elements").any { it.getString("head").isEmpty() })
        val edited = delivered(wrapped, "append \"첫 줄 두 번째\" \" 끝\"")
        assertTrue(edited.has("checked"))
        assertEquals(JSONObject.quote("첫 줄  \n  두 번째   끝"), displayed("NOTE"))
    }

    @Test fun theFocusedFieldMayMoveButItsContentsMustNotChange() {
        for ((scene, action, expected) in listOf(
            Triple("movingEdit", "append \"첫 줄 두 번째\" \" 끝\"", "첫 줄  \n  두 번째   끝"),
            Triple("movingSuffix", "delete \"내일 회의 내일\" \"내일\"", "내일 회의 "))
        ) {
            val before = looked(scene, action.substringAfter('"').substringBefore('"'))
            fun y(view: JSONObject) = view.list("elements").single { it.getString("role") == "input" }.getInt("y")
            val after = delivered(before, action)
            assertTrue("the field must actually have moved", y(after) < y(before))
            assertTrue(after.has("checked"))
            assertEquals(JSONObject.quote(expected), displayed("NOTE"))
            assertFalse("sent" in hits() || "enter" in hits())
        }
        rejected(looked("changedOnFocus", "첫 줄 두 번째"), "append \"첫 줄 두 번째\" \" 끝\"", "nothing done")
        assertEquals(JSONObject.quote("첫 줄 \n  두 번째  "), displayed("NOTE"))
    }

    @Test fun protectedOrChangedFieldsDoNotGetAnEdit() {
        for ((scene, name, reason) in listOf(Triple("privateEdit", "(password)", "private"), Triple("disabledEdit", "첫 줄 두 번째", "disabled"),
            Triple("protectedEdit", "첫 줄 두 번째", "own hand"))) {
            rejected(looked(scene, name), "append \"$name\" \"abc\"", reason)
            assertEquals("", hits())
        }
        val note = looked("append", "첫 줄 두 번째")
        then("space") // Identical normalized label, different raw text.
        val writes = hits()
        rejected(note, "append \"첫 줄 두 번째\" \"abc\"", "nothing done")
        assertEquals(writes, hits())
        assertEquals(JSONObject.quote("첫 줄 \n  두 번째  "), displayed("NOTE"))
        val old = looked("suffix", "내일 회의 내일")
        then("differentSuffix")
        val edited = hits()
        rejected(old, "delete \"내일 회의 내일\" \"내일\"", "nothing done")
        rejected(ask("look"), "delete \"내일 회의 오늘\" \"내일\"", "suffix")
        assertEquals(edited, hits())
        assertEquals(JSONObject.quote("내일 회의 오늘"), displayed("NOTE"))
    }

    @Test fun theAppRecognizesOneDoubleTapAndOneContinuousHoldDrag() {
        var view = looked("contacts", "사진")
        var twice = perform(view, "double \"사진\"")
        // On a slow machine the second tap may come too late. Joy rightly leaves it then, and the scene starts over.
        for (i in 1..5) if ("too late" in twice.optString("refused")) {
            view = looked("contacts", "사진")
            twice = perform(view, "double \"사진\"")
        }
        val zoomed = delivered(view, twice)
        SystemClock.sleep(android.view.ViewConfiguration.getDoubleTapTimeout().toLong() + 100)
        assertTrue("확대한 사진" in names(zoomed))
        assertEquals("double=1, down=2, up=2", hits())
        val list = looked("contacts", "C")
        assertEquals("A,B,C", displayed("ITEMS"))
        val moved = delivered(list, "hold-drag \"C\" \"A\"")
        assertEquals("down=1, drop=1, hold=1, move after hold=1, up=1", hits())
        assertEquals("C,A,B", displayed("ITEMS"))
        assertEquals(listOf("C", "A", "B"), names(moved).filter { it in listOf("A", "B", "C") })
    }

    @Test fun stoppingDuringAHoldEndsTheContactWithoutDragging() {
        val view = looked("contacts", "C")
        val stop = java.util.concurrent.FutureTask {
            val until = SystemClock.elapsedRealtime() + 2500
            while (SystemClock.elapsedRealtime() < until) {
                val events = hits()
                if (events == "down=1" || events == "down=1, hold=1") {
                    SkydiveWindows.instance!!.hands.halt()
                    return@FutureTask true
                }
            }
            false
        }
        Thread(stop).start()
        val result = perform(view, "hold-drag \"C\" \"A\"")
        assertTrue("${result.optString("error")} ${result.optString("refused")} ${hits()}", stop.get())
        assertTrue("stopped" in result.optString("error") || "stopped" in result.optString("refused"))
        assertEquals("down=1, hold=1, up=1", hits())
        assertEquals("A,B,C", displayed("ITEMS"))
    }

    @Test fun noSecondContactOrMotionAfterAProtectedChange() {
        val once = looked("afterTap", "사진")
        rejected(once, "double \"사진\"", "own hand")
        SystemClock.sleep(android.view.ViewConfiguration.getDoubleTapTimeout().toLong() + 100)
        assertTrue("전송" in names(ask("look")))
        assertEquals("down=1, single=1, up=1", hits())
        val held = looked("afterHold", "C")
        rejected(held, "hold-drag \"C\" \"A\"", "own hand")
        assertEquals("A,주문하기,C", displayed("ITEMS"))
        assertEquals("down=1, hold=1, up=1", hits())
    }

    @Test fun aProtectedStartPathOrDestinationIsNeverTouched() {
        val drag = "hold-drag \"C\" \"A\""
        rejected(looked("acrossPrice", "12,000원"), drag, "own hand")
        rejected(ask("look"), "hold-drag \"C\" \"12,000원\"", "own hand")
        rejected(ask("look"), "hold-drag \"12,000원\" \"A\"", "own hand")
        assertEquals("", hits())
        val safe = looked("contacts", "B")
        then("confirmInstead")
        rejected(safe, drag, "own hand")
        val old = ask("look")
        then("sendInstead")
        rejected(old, "double \"사진\"", "own hand")
        rejected(ask("look"), "double \"전송\"", "own hand")
        assertEquals("", hits())
    }

    private fun minute(view: JSONObject): String {
        val index = view.list("elements").indexOfFirst { it.getString("role") == "wheel" && it.getString("state").endsWith("value 29") }
        assertTrue("no minute wheel: ${names(view)}", index >= 0)
        return inc.`fun`.joyride.skydive.names(view)[index]
    }

    @Test fun percentageAndOneWheelStepOnlyChangeTheirNamedControls() {
        val start = looked("adjust", "밝기")
        assertEquals("25,40,8,29,0", displayed("CONTROLS"))
        assertTrue("range 10.0..110.0, value 25.0" in describe(start))
        val set = delivered(start, "slider \"밝기\" 60%")
        assertTrue("range 10.0..110.0, value 70.0" in describe(set))
        assertEquals("70,40,8,29,0", displayed("CONTROLS"))
        val turned = delivered(set, "wheel ${minute(set)} forward")
        assertTrue(turned.list("elements").any { it.getString("role") == "wheel" && it.getString("state").endsWith("value 30") })
        assertEquals("70,40,8,30,0", displayed("CONTROLS"))
        assertEquals("밝기=1, 분=1", hits())
    }

    /** A picker shows its own value: text that is only set on its field is read back by accessibility and changes nothing. */
    @Test fun aNumberTypedIntoAPickerBecomesItsValue() {
        val view = looked("adjust", "밝기")
        val id = view.list("elements").indexOfFirst { it.getString("role") == "input" && it.getString("head") == "29" } + 1
        assertTrue("no minute field: ${names(view)}", id > 0)
        val typed = ask("act", "look" to view.getInt("look"), "steps" to JSONArray().put(JSONObject().put("do", "type").put("id", id).put("text", "45")))
        assertEquals("${typed.optString("refused")} ${typed.optString("error")}", 1, typed.optInt("did"))
        assertEquals("25,40,8,45,0", displayed("CONTROLS"))
        assertEquals("분=1", hits())
    }

    @Test fun aNumberIsNotTypedWhereConfirmingItSends() {
        val view = looked("sendingAdjust", "밝기")
        val id = view.list("elements").indexOfFirst { it.getString("role") == "input" && it.getString("head") == "29" } + 1
        assertTrue("no minute field: ${names(view)}", id > 0)
        val typed = ask("act", "look" to view.getInt("look"), "steps" to JSONArray().put(JSONObject().put("do", "type").put("id", id).put("text", "45")))
        assertTrue(typed.toString().take(300), "own hand" in typed.optString("refused"))
        assertEquals("25,40,8,29,0", displayed("CONTROLS"))
        assertEquals("", hits())
    }

    @Test fun neitherAChangedValueNorAPaymentControlIsAdjusted() {
        rejected(looked("adjust", "밀어서 결제"), "slider \"밀어서 결제\" 100%", "own hand")
        assertEquals("", hits())
        val slider = ask("look")
        then("changedSlider")
        rejected(slider, "slider \"밝기\" 60%", "nothing done")
        val wheel = ask("look")
        val old = minute(wheel)
        then("changedWheel")
        val writes = hits()
        rejected(wheel, "wheel $old forward", "nothing done")
        assertEquals(writes, hits())
        assertEquals("26,40,8,31,0", displayed("CONTROLS"))
    }

    @Test fun aReplacementWithAnotherHarmlessLabelGetsNeitherTap() {
        val before = looked("contacts", "사진")
        then("otherPhoto")
        rejected(before, "double \"사진\"", "nothing done")
        assertTrue("다른 사진" in names(ask("look")))
        assertEquals("", hits())
    }

    @Test fun aWheelDoesNotOverrideAnOrderConfirmationAroundIt() {
        val before = looked("adjust", "밝기")
        val old = minute(before)
        then("protectedWheel")
        rejected(before, "wheel $old forward", "own hand")
        assertEquals("25,40,8,29,0", displayed("CONTROLS"))
        assertEquals("", hits())
    }

    /** The screen as it is before [change] comes. A slow machine may look too late for that, and the scene starts over. */
    private fun before(change: String): JSONObject {
        repeat(5) {
            looked("waiting", "불러오는 중")
            then(change)
            val view = ask("look")
            if (view.has("elements") && hits().isEmpty()) return view
        }
        throw AssertionError("$change always came before the look")
    }

    @Test fun waitsObserveTheExactTransitionOnTheOriginalScreen() {
        for (line in listOf("wait appear \"다운로드 완료\"", "wait gone \"불러오는 중\"")) {
            val before = before("later")
            assertTrue("불러오는 중" in names(before) && "다운로드 완료" !in names(before))
            val after = delivered(before, line)
            assertTrue(after.getJSONObject("ms").getLong("act") in 750L..5000L)
            assertTrue("다운로드 완료" in names(after) && "불러오는 중" !in names(after))
            assertEquals("다운로드 완료", displayed("STATUS"))
            assertEquals("changed=1", hits())
        }
        for (change in listOf("otherWindow", "unreadable")) {
            val initial = before(change)
            assertTrue("불러오는 중" in names(initial))
            val result = perform(initial, "wait gone \"불러오는 중\"")
            assertTrue(result.has("error"))
            assertFalse("timed out" in result.getString("error"))
            assertEquals("changed=1", hits())
            assertEquals("불러오는 중", displayed("STATUS"))
        }
    }

    @Test fun waitsExpireOrStopWithoutAnyContact() {
        val view = looked("waiting", "불러오는 중")
        val never = perform(view, "wait appear \"다운로드 완료\"")
        assertTrue("timed out" in never.getString("error"))
        assertTrue(never.getJSONObject("ms").getLong("device_total") in 5000L..6000L)
        assertFalse(never.getJSONObject("ms").has("since_input"))
        val current = ask("look")
        val stop = Thread { SystemClock.sleep(250); SkydiveWindows.instance!!.hands.halt() }.apply { start() }
        val cancelled = try { perform(current, "wait gone \"불러오는 중\"") } finally { stop.join() }
        assertTrue("stopped" in cancelled.getString("error"))
        assertTrue(cancelled.getJSONObject("ms").getLong("device_total") < 2000)
        assertEquals("", hits())
    }
}
