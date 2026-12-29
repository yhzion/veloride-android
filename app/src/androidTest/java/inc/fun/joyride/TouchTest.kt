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
                if (Ride.active && !Ride.connecting) {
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
            command("input keyevent HOME")
        }
    }

    /** The accessibility services that are on, but for the one under test. */
    private fun others() = command("settings get secure enabled_accessibility_services").trim().split(':')
        .filter { it.isNotEmpty() && it != "null" && !it.startsWith("${app.packageName}/") }

    private fun services(on: List<String>) {
        command(if (on.isEmpty()) "settings delete secure enabled_accessibility_services" else "settings put secure enabled_accessibility_services ${on.joinToString(":")}")
    }

    private fun stage(scene: String, side: Boolean = false) {
        command("am start -W -S -n ${driver.context.packageName}/inc.fun.joyride.touch.Stage --es scene $scene --ez side $side")
        until("test stage did not settle in the requested orientation") {
            val bounds = app.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
            (bounds.width() > bounds.height()) == side && hits() != "?"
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
}
