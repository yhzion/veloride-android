package inc.`fun`.joyride.skydive

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.Recordings
import inc.`fun`.joyride.Tailnet
import inc.`fun`.joyride.TailnetState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.Executors
import java.util.zip.ZipFile
import kotlin.math.abs

/**
 * What only a device shows of the videos of the recordings: Android's encoder and muxer, and a shared screen that
 * is filmed while pictures are taken of it. The second runs on an emulator only, whose recordings it deletes.
 */
class VideoTest {
    private val driver = InstrumentationRegistry.getInstrumentation()
    private val app get() = driver.targetContext
    private val ui = driver.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    /** The settings as they were found, once a session was started. */
    private var found: List<Pair<String, String>>? = null
    private var chosen: Boolean? = null
    private var home: ActivityScenario<MainActivity>? = null

    private fun command(cmd: String) =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes().decodeToString() }

    private fun until(what: String, test: () -> Boolean) {
        repeat(100) {
            if (test()) return
            SystemClock.sleep(100)
        }
        fail(what)
    }

    /** A frame as a shared screen gives it: an image of an ImageReader. */
    private fun image(width: Int, height: Int, color: Int, use: (Image) -> Unit) {
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        try {
            val canvas = reader.surface.lockCanvas(null)
            canvas.drawColor(color)
            reader.surface.unlockCanvasAndPost(canvas)
            var image: Image? = null
            until("no image") { reader.acquireLatestImage()?.also { image = it } != null }
            image!!.use(use)
        } finally {
            reader.close()
        }
    }

    @Test fun framesOfChangingSizesMakeOneVideoWithRealTimes() {
        val video = Video(Camera(::CodecFilm, SystemClock::elapsedRealtime) { Executors.newSingleThreadExecutor() },
            0, System::currentTimeMillis, 16L shl 20)
        val arrivals = mutableListOf<Long>()
        for ((index, size) in listOf(1080 to 2400, 2400 to 1080, 720 to 720, 1080 to 2400).withIndex()) {
            image(size.first, size.second, listOf(Color.RED, Color.GREEN, Color.BLUE, Color.WHITE)[index]) {
                arrivals += SystemClock.elapsedRealtime()
                assertEquals(0L, video.frame(it, arrivals.last()))
            }
            SystemClock.sleep(if (index == 1) 1200 else 400)
        }
        video.end()
        val stopped = SystemClock.elapsedRealtime()
        val (about, mp4) = video.clip()
        assertNotNull("$about", mp4)

        val file = File(app.cacheDir, "video-test.mp4")
        val extractor = MediaExtractor()
        try {
            file.writeBytes(mp4!!)
            extractor.setDataSource(file.path)
            assertEquals(1, extractor.trackCount)
            val format = extractor.getTrackFormat(0)
            assertEquals(MediaFormat.MIMETYPE_VIDEO_AVC, format.getString(MediaFormat.KEY_MIME))
            assertEquals(576, format.getInteger(MediaFormat.KEY_WIDTH))
            assertEquals(1280, format.getInteger(MediaFormat.KEY_HEIGHT))
            extractor.selectTrack(0)
            val times = mutableListOf<Long>()
            while (extractor.sampleTime >= 0) {
                times += extractor.sampleTime
                extractor.advance()
            }
            assertEquals(arrivals.size, times.size)
            for ((time, arrived) in times.zip(arrivals)) assertTrue("$times for $arrivals", abs(time - (arrived - arrivals[0]) * 1000) < 2000)
            // The last frame stays until the video ended.
            val length = format.getLong(MediaFormat.KEY_DURATION)
            assertTrue("$length", abs(length - (stopped - arrivals[0]) * 1000) < 100_000)
        } finally {
            extractor.release()
            file.delete()
        }
    }

    /** A session as its user starts it, but without a server. */
    private fun session() {
        chosen = app.getSharedPreferences("replay", Context.MODE_PRIVATE).getBoolean("on", false)
        found = listOf("enabled_accessibility_services", "accessibility_enabled").map { it to command("settings get secure $it").trim() }
        command("input keyevent WAKEUP")
        command("wm dismiss-keyguard")
        command("appops set ${app.packageName} PROJECT_MEDIA allow")
        for (p in listOf("RECORD_AUDIO", "POST_NOTIFICATIONS")) command("pm grant ${app.packageName} android.permission.$p")
        val others = command("settings get secure enabled_accessibility_services").trim().split(':')
            .filter { it.isNotEmpty() && it != "null" && !it.startsWith("${app.packageName}/") }
        // The same value again would not bind a service whose process has ended.
        command(if (others.isEmpty()) "settings delete secure enabled_accessibility_services"
            else "settings put secure enabled_accessibility_services ${others.joinToString(":")}")
        SystemClock.sleep(500)
        command("settings put secure enabled_accessibility_services ${(others + "${app.packageName}/${SkydiveWindows::class.java.name}").joinToString(":")}")
        command("settings put secure accessibility_enabled 1")
        until("app control is off") { SkydiveWindows.instance != null }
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
                if (Ride.active && !Ride.connecting) {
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
        val settings = found ?: return
        try {
            driver.runOnMainSync { Ride.end() }
            home?.close()
        } finally {
            for ((name, value) in settings) command(if (value.isEmpty() || value == "null") "settings delete secure $name" else "settings put secure $name $value")
            command("input keyevent HOME")
            Recordings.of(app).deleteAll()
            Recordings.record(app, chosen == true)
        }
    }

    @Test fun picturesComeInTimeWhileTheScreenIsFilmed() {
        assumeTrue("an emulator only", Build.HARDWARE == "ranchu")
        session()
        Recordings.record(app, true)
        // Something that moves all the time, so that frames keep coming.
        home!!.onActivity { activity ->
            val counter = TextView(activity).apply { textSize = 64f }
            activity.addContentView(counter, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            var count = 0
            fun tick() {
                counter.text = "${count++}"
                counter.postDelayed({ tick() }, 30)
            }
            tick()
        }
        val screen = Ride.screen!!
        val bounds = SkydiveWindows.instance!!.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        var trace: Replay.Trace? = null
        driver.runOnMainSync {
            trace = Recordings.of(app).open()!!.apply {
                call("http://made-up.invalid/v1/chat/completions", "{}".toByteArray(), 200, 1, "ok".toByteArray())
                film(screen)
            }
        }
        val took = List(30) {
            val began = SystemClock.elapsedRealtime()
            val picture = screen.picture(bounds.width(), bounds.height(), began)
            assertNotNull("no picture", picture)
            picture!!.recycle()
            val ms = SystemClock.elapsedRealtime() - began
            SystemClock.sleep(100)
            ms
        }
        Log.i("VideoTest", "pictures while filmed took ${took.sorted()} ms")
        assertTrue("$took", took.max() < 600)
        driver.runOnMainSync { trace!!.release() }
        val replay = Recordings.of(app)
        until("nothing was recorded") { replay.list().isNotEmpty() }
        val (name, about) = replay.list().last()
        ZipFile(replay.zip(name) ?: throw AssertionError("not kept: $about")).use {
            assertNotNull("no video: $about", it.getEntry("video.mp4"))
        }
    }
}
