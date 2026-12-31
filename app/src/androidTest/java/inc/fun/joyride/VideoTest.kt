package inc.`fun`.joyride.skydive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import inc.`fun`.joyride.GO_HOME
import inc.`fun`.joyride.MainActivity
import inc.`fun`.joyride.NotOnCi
import inc.`fun`.joyride.Recordings
import inc.`fun`.joyride.Tailnet
import inc.`fun`.joyride.TailnetState
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.Executors
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.abs

/**
 * What only a device shows of the videos of the recordings: Android's encoder and muxer, and a shared screen that
 * is filmed while pictures are taken of it. The second runs on an emulator only, and deletes only its own recording.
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
                // The encoder of a slow machine may still be busy with the frame before.
                var arrived = 0L
                until("the encoder stays busy") {
                    arrived = SystemClock.elapsedRealtime()
                    video.frame(it, arrived) == 0L
                }
                arrivals += arrived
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

    /** Android reads every sample, from memory: what was on the screen goes into no other file. */
    private fun assertWholeVideo(mp4: ByteArray, about: JSONObject) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(object : MediaDataSource() {
                override fun getSize() = mp4.size.toLong()

                override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                    if (position >= mp4.size) return -1
                    val from = position.toInt()
                    val count = minOf(size, mp4.size - from)
                    mp4.copyInto(buffer, offset, from, from + count)
                    return count
                }

                override fun close() {}
            })
            assertEquals(1, extractor.trackCount)
            val format = extractor.getTrackFormat(0)
            assertEquals(MediaFormat.MIMETYPE_VIDEO_AVC, format.getString(MediaFormat.KEY_MIME))
            assertTrue("$format", format.getInteger(MediaFormat.KEY_WIDTH) > 0 && format.getInteger(MediaFormat.KEY_HEIGHT) > 0)
            val length = format.getLong(MediaFormat.KEY_DURATION)
            assertTrue("$length for $about", length > 0 && abs(length - about.getLong("ms") * 1000) < 100_000)
            extractor.selectTrack(0)
            val buffer = ByteBuffer.allocate(mp4.size)
            var samples = 0
            var last = -1L
            while (extractor.sampleTime >= 0) {
                val time = extractor.sampleTime
                assertTrue("sample $samples at $time after $last of $length", time > last && time <= length)
                assertTrue("sample $samples is empty", extractor.readSampleData(buffer, 0) > 0)
                last = time
                samples++
                extractor.advance()
            }
            assertEquals(about.getInt("frames"), samples)
            assertTrue("$about", samples > 1)
        } finally {
            extractor.release()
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

    @After fun end() {
        val settings = found ?: return
        try {
            driver.runOnMainSync { Ride.end() }
            home?.close()
        } finally {
            for ((name, value) in settings) command(if (value.isEmpty() || value == "null") "settings delete secure $name" else "settings put secure $name $value")
            command(GO_HOME)
            Recordings.record(app, chosen == true)
        }
    }

    /** A number that keeps changing, and how often it was drawn. */
    private class Counter(val activity: Activity) : TextView(activity), Runnable {
        @Volatile var draws = 0
            private set
        private var count = 0

        override fun run() {
            text = "${count++}"
            postDelayed(this, 30)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            draws++
        }

        fun stop() {
            removeCallbacks(this)
            (parent as? ViewGroup)?.removeView(this)
        }
    }

    /** Runs [test] while a [Counter] is visibly drawn in front. The greeting of the session has gone home. */
    private fun counting(test: () -> Unit) {
        var counter: Counter? = null
        try {
            until("the counter is not visible") {
                var behind = false
                var visible = false
                driver.runOnMainSync {
                    val front = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .firstOrNull { it is MainActivity && it.hasWindowFocus() }
                    behind = front == null
                    if (front != null) {
                        if (counter?.activity !== front) {
                            counter?.stop()
                            counter = Counter(front).also {
                                it.textSize = 64f
                                (front.window.decorView as ViewGroup).addView(it, FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                                it.run()
                            }
                        }
                        visible = counter!!.let { it.isShown && it.draws >= 30 }
                    }
                }
                // Single top: the activity that is there, not another one.
                if (behind) command("am start -W -f 0x20000000 -n ${app.packageName}/${MainActivity::class.java.name}")
                visible
            }
            test()
        } finally {
            driver.runOnMainSync { counter?.stop() }
        }
    }

    @NotOnCi @Test fun picturesComeInTimeWhileTheScreenIsFilmed() {
        assumeTrue("an emulator only", Build.HARDWARE == "ranchu")
        session()
        Recordings.record(app, true)
        val replay = Recordings.of(app)
        // Tells the recording of this run from any that were there before.
        val path = "/video-test-${UUID.randomUUID()}"
        fun recorded() = replay.list().firstOrNull {
            JSONObject(it.second).optJSONArray("calls")?.optJSONObject(0)?.optString("path") == path
        }
        var trace: Replay.Trace? = null
        var recording = false
        fun release() = driver.runOnMainSync {
            trace?.release()
            trace = null
        }
        try {
            // Something that moves all the time, so that frames keep coming.
            counting {
                val screen = Ride.screen!!
                val bounds = SkydiveWindows.instance!!.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
                driver.runOnMainSync {
                    trace = replay.open()!!.apply {
                        recording = true
                        call("http://made-up.invalid$path", "{}".toByteArray(), 200, 1, "ok".toByteArray())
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
                release()
            }
            until("nothing was recorded") { recorded() != null }
            val (name, about) = recorded()!!
            val entries = ZipFile(replay.zip(name) ?: throw AssertionError("not kept: $about")).use { zip ->
                zip.entries().toList().associate { entry ->
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    assertEquals(entry.name, bytes.size.toLong(), entry.size)
                    assertEquals(entry.name, CRC32().apply { update(bytes, 0, bytes.size) }.value, entry.crc)
                    if (entry.name == "video.mp4") {
                        assertEquals(ZipEntry.STORED, entry.method)
                        assertEquals(entry.size, entry.compressedSize)
                    }
                    entry.name to bytes
                }
            }
            val mp4 = entries["video.mp4"] ?: throw AssertionError("no video: $about")
            assertWholeVideo(mp4, JSONObject(about).getJSONObject("video"))
        } finally {
            release()
            if (recording) {
                // Also after a failure it is written a moment later.
                for (i in 1..100) if (recorded() == null) SystemClock.sleep(100) else break
                recorded()?.let { (name, _) ->
                    replay.zip(name)?.let {
                        File(it.parentFile, "$name.json").delete()
                        it.delete()
                    }
                }
            }
        }
    }
}
