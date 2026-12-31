package inc.`fun`.joyride.skydive

import android.Manifest
import android.app.UiAutomation
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import inc.`fun`.joyride.GO_HOME
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.NotOnCi
import inc.`fun`.joyride.R
import inc.`fun`.joyride.Recordings
import inc.`fun`.joyride.Sentence
import inc.`fun`.joyride.Told
import inc.`fun`.joyride.wording
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * What only a device shows of the recordings of issue #65, with made-up requests. On an emulator, or on a phone that
 * its owner has lent for it: `-e lent MODEL`, and only while it holds no recording and no word record, since the
 * tests delete them. `-e keep true` leaves what [export] records, to pull and send again with scripts/replay.py.
 */
class ReplayTest {
    private val driver = InstrumentationRegistry.getInstrumentation()
    private val app get() = driver.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val ui = driver.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val folder get() = File(app.noBackupFilesDir, "replay")
    private val words get() = Record(app.noBackupFilesDir)
    private val choice get() = app.getSharedPreferences("replay", Context.MODE_PRIVATE)
    private val authority get() = "content://${app.packageName}.replay"

    /** Whether this phone may be changed at all, and what was found on it. */
    private var allowed = false
    private var found: List<Pair<String, String>>? = null
    private var chosen: Boolean? = null

    private fun command(cmd: String) =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes() }

    private fun shell(cmd: String) = command(cmd).decodeToString()

    private fun until(what: String, test: () -> Boolean) {
        repeat(300) {
            if (test()) return
            SystemClock.sleep(100)
        }
        fail(what)
    }

    @Before fun begin() {
        assumeTrue("neither an emulator nor lent", Build.HARDWARE == "ranchu" || arguments.getString("lent") == Build.MODEL)
        assumeTrue("recordings or a word record are here", Build.HARDWARE == "ranchu" ||
            !folder.exists() && words.read(1).isEmpty())
        chosen = if (choice.contains("on")) choice.getBoolean("on", false) else null
        allowed = true
    }

    @After fun end() {
        // Also run after a refused start: then nothing here may be touched.
        if (!allowed) return
        val settings = found
        if (settings != null) {
            for ((name, value) in settings) shell(if (value.isEmpty() || value == "null") "settings delete secure $name" else "settings put secure $name $value")
            shell(GO_HOME)
        }
        if (settings != null && arguments.getString("keep") != "true") Recordings.of(app).deleteAll()
        Recordings.record(app, chosen == true)
        if (chosen == null) choice.edit().remove("on").commit()
    }

    /** Recording is on and app control runs, whose checks decide what is kept. */
    private fun recording() {
        found = listOf("enabled_accessibility_services", "accessibility_enabled").map { it to shell("settings get secure $it").trim() }
        shell("input keyevent WAKEUP")
        shell("wm dismiss-keyguard")
        val others = shell("settings get secure enabled_accessibility_services").trim().split(':')
            .filter { it.isNotEmpty() && it != "null" && !it.startsWith("${app.packageName}/") }
        // The same value again would not bind a service whose process has ended.
        shell(if (others.isEmpty()) "settings delete secure enabled_accessibility_services"
            else "settings put secure enabled_accessibility_services ${others.joinToString(":")}")
        SystemClock.sleep(500)
        shell("settings put secure enabled_accessibility_services ${(others + "${app.packageName}/${SkydiveWindows::class.java.name}").joinToString(":")}")
        shell("settings put secure accessibility_enabled 1")
        until("app control is off") { SkydiveWindows.instance != null }
        shell(GO_HOME)
        SystemClock.sleep(1500)
        Recordings.record(app, true)
    }

    private fun open(): Replay.Trace {
        var trace: Replay.Trace? = null
        driver.runOnMainSync { trace = Recordings.of(app).open() }
        return trace!!
    }

    private val url = "http://made-up.invalid/v1/chat/completions"
    private val answer = """{"choices":[{"message":{"content":"made up"},"finish_reason":"stop"}]}""".toByteArray()
    private val body = ("""{"model":"made-up","messages":[{"role":"user","content":"만든 요청 \/ """ +
        """data:image\/jpeg;base64,${"QUJD\\/".repeat(600)}"}]}""").toByteArray()

    /** A made-up request through the app's own store; returns its name. */
    private fun made(during: (Replay.Trace) -> Unit = {}): String {
        val store = Recordings.of(app)
        val before = store.list().map { it.first }.toSet()
        open().apply {
            call(url, body, 200, 1, answer)
            during(this)
            release()
        }
        until("nothing was written") { store.list().any { it.first !in before } }
        return store.list().first { it.first !in before }.first
    }

    @Test fun off() {
        assumeTrue("not a fresh install", chosen == null && !folder.exists())
        val store = Recordings.of(app)
        assertFalse(store.on)
        assertNull(store.open())
        store.clean()
        assertFalse(folder.exists())
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
    }

    private inline fun <reified T : View> shown(crossinline match: (T) -> Boolean): T {
        var view: T? = null
        until("no ${T::class.java.simpleName}") {
            driver.runOnMainSync {
                view = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.descendants() }
                    .filterIsInstance<T>().firstOrNull { it.isShown && match(it) }
            }
            view != null
        }
        return view!!
    }

    @Test fun deleteFromMenu() {
        recording()
        words.add("heard", "words" to "만든 말")
        made()
        // A stopped request that still waits for its answer.
        val waiting = open().apply { call(url, body, 200, 1, answer) }
        val setup = app.getSharedPreferences("setup", Context.MODE_PRIVATE)
        val before = listOf("welcomed", "finished").map { it to setup.all[it] }
        setup.edit().putBoolean("welcomed", true).putBoolean("finished", true).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val more = shown<View> { it.contentDescription == app.getString(R.string.more_options) }
                driver.runOnMainSync { more.performClick() }
                val list = shown<ListView> { true }
                driver.runOnMainSync {
                    val at = (0 until list.count).first { (list.getItemAtPosition(it) as MenuItem).title == app.getString(R.string.recordings) }
                    list.performItemClick(list.getChildAt(at), at, list.getItemIdAtPosition(at))
                }
                shown<TextView> { "PIN pad" in it.text }
                val delete = shown<Button> { it.text.toString() == app.getString(R.string.recordings_delete) }
                driver.runOnMainSync { delete.performClick() }
                until("the recordings stayed") { !folder.exists() }
            }
        } finally {
            val editor = setup.edit()
            for ((name, value) in before) if (value is Boolean) editor.putBoolean(name, value) else editor.remove(name)
            editor.commit()
        }
        assertEquals("", words.read(1000))
        waiting.call(url, body, 200, 1, answer)
        waiting.release()
        SystemClock.sleep(4000)
        assertFalse("the late request wrote", folder.exists())
    }

    private fun read(name: String) = app.contentResolver.openInputStream(Uri.parse("$authority/$name"))!!.use { it.readBytes() }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** The app's own wording for a request in another language than the phone's: with no server here, the call still goes in. */
    @NotOnCi @Test fun aTranslationGoesIntoItsRequest() {
        // The model call really goes to the native node, and a Go library crashes an x86 emulator that translates ARM.
        assumeTrue("the native node would run translated",
            !Build.SUPPORTED_ABIS[0].startsWith("x86") || "x86" in app.applicationInfo.nativeLibraryDir)
        recording()
        val name = made { trace -> app.wording(trace) { "アラームを止めて、今日の天気を教えてください" }.say(Sentence(Told.WHICH_APP)) }
        val parts = ZipInputStream(File(folder, "$name.zip").inputStream()).use { zip ->
            generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() }
        }
        val bodies = String(parts.getValue("events.jsonl")).lines().filter { it.isNotBlank() }.map { line ->
            val names = org.json.JSONObject(line).getJSONArray("body")
            (0 until names.length()).joinToString("") { String(parts.getValue("parts/${names.getString(it)}")) }
        }
        assertEquals(2, bodies.size)
        assertTrue(bodies[1], "Language: Japanese" in bodies[1] && "Which app should I open?" in bodies[1])
    }

    @Test fun export() {
        recording()
        val kept = made()
        val spoiled = made { SkydiveWindows.instance!!.clean.password() }

        // Only holders of DUMP, which another app, such as the one of these tests, is not.
        val provider = app.packageManager.resolveContentProvider("${app.packageName}.replay", 0)!!
        assertTrue(provider.exported)
        assertFalse(provider.grantUriPermissions)
        assertEquals(Manifest.permission.DUMP, provider.readPermission)
        assertEquals(Manifest.permission.DUMP, provider.writePermission)
        assertEquals(PackageManager.PERMISSION_DENIED,
            app.packageManager.checkPermission(Manifest.permission.DUMP, driver.context.packageName))

        // What adb's shell gets: the list, and the very bytes of the file.
        val listed = shell("content query --uri $authority")
        assertTrue(listed, "name=$kept, json=" in listed && "name=$spoiled, json=" in listed)
        val file = File(folder, "$kept.zip").readBytes()
        assertArrayEquals(file, command("content read --uri $authority/$kept"))

        for (name in listOf(spoiled, "1-1", "$kept.zip", "$kept.json", "$kept.zip.part", "..%2Freplay%2F$kept", "..%2Frecord.jsonl")) {
            assertThrows(name, FileNotFoundException::class.java) { read(name) }
        }
        val uri = Uri.parse("$authority/$kept")
        assertThrows(SecurityException::class.java) { app.contentResolver.openFileDescriptor(uri, "w") }
        assertThrows(UnsupportedOperationException::class.java) { app.contentResolver.delete(uri, null, null) }
        assertArrayEquals(file, File(folder, "$kept.zip").readBytes())

        // The parts put together are the body that went out, to the byte.
        val parts = ZipInputStream(read(kept).inputStream()).use { zip ->
            generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() }
        }
        val call = org.json.JSONObject(String(parts.getValue("events.jsonl")).lines().first())
        val names = call.getJSONArray("body")
        val whole = (0 until names.length()).fold(ByteArray(0)) { all, i -> all + parts.getValue("parts/${names.getString(i)}") }
        assertArrayEquals(body, whole)
        Log.i("ReplayTest", "kept $kept, body sha256 ${sha256(body)}")
    }
}
