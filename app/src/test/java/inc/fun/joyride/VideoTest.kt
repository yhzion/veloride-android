package inc.`fun`.joyride.skydive

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random
import java.util.concurrent.Executor
import java.util.zip.ZipInputStream

/** The videos of the recordings, with a stand-in for the encoder: a frame is a string, encoded to its bytes. */
class VideoTest {
    @get:Rule val tmp = TemporaryFolder()

    private val start = 1_800_000_000_000L
    private var now = start
    private var uptime = 50_000L
    private val spoils = mutableListOf<(String) -> Unit>()
    /** What happens when a trace asks its checks for their last look. */
    private var lastLook = {}
    private val checks: Checks = { spoil -> spoils += spoil; { done -> lastLook(); done() } }
    private val folder by lazy { File(tmp.newFolder(), "replay") }

    private val films = mutableListOf<FakeFilm>()
    private var threads = 0
    private var copying: Throwable? = null
    private var encoding: Throwable? = null
    private var muxing: Throwable? = null

    private inner class FakeFilm : Film {
        private var copy = ""
        val encoded = mutableListOf<String>()
        var closed = false

        override fun copy(frame: Any) {
            copying?.let { throw it }
            copy = frame as String
        }

        override fun encode(): List<Encoded> {
            encoding?.let { throw it }
            encoded += copy
            return listOf(Encoded(copy.toByteArray(), encoded.size == 1))
        }

        override fun finish() = emptyList<Encoded>()

        override fun mp4(samples: List<Sample>, end: Long): ByteArray {
            muxing?.let { throw it }
            return (samples.joinToString("") { "${it.us}=${String(it.data)};" } + "end=$end").toByteArray()
        }

        override fun close() {
            closed = true
        }
    }

    private class FakeScreen : Filmed {
        var watcher: Watcher? = null
        override fun watch(watcher: Watcher) {
            this.watcher = watcher
        }
    }

    private val screen = FakeScreen()

    /** A frame that arrives now. */
    private fun show(frame: String, screen: FakeScreen = this.screen): Long {
        uptime += 1
        return screen.watcher!!.frame(frame, uptime)
    }

    private fun later(ms: Long) {
        uptime += ms
        now += ms
    }

    /** While the store is busy, what it is told waits. */
    private var busy = false
    private val waiting = mutableListOf<Runnable>()

    private fun store(maxBytes: Long = 2_000_000_000, maxTrace: Long = 64L shl 20) = Replay(
        folder, "1.0", checks, Record(folder.parentFile!!), { now }, maxBytes, maxTrace,
        { Executor { if (busy) waiting += it else it.run() } },
        camera = Camera({ FakeFilm().also { films += it } }, { uptime }) { threads++; Executor { it.run() } },
    ).apply { on = true }

    private fun Replay.Trace.say(text: String) =
        call("http://server.example/v1/chat/completions", text.toByteArray(), 200, 7, "ok".toByteArray())

    /** A request that is being carried out, with one call. */
    private fun Replay.request(screen: Filmed? = this@VideoTest.screen) = open()!!.apply { say("asked"); film(screen) }

    private fun Replay.about(index: Int = 0) = JSONObject(list()[index].second)

    private fun Replay.entries(index: Int = 0): Map<String, ByteArray> =
        ZipInputStream(zip(list()[index].first)!!.inputStream()).use { input ->
            generateSequence { input.nextEntry }.associate { it.name to input.readBytes() }
        }

    private fun Replay.video(index: Int = 0) = String(entries(index).getValue("video.mp4"))

    private fun assertNoVideo(replay: Replay, why: String, index: Int = 0) {
        assertEquals(why, replay.about(index).getString("video"))
        assertTrue(replay.about(index).getBoolean("kept"))
        assertEquals(setOf("events.jsonl"), replay.entries(index).keys.filterNot { it.startsWith("parts/") }.toSet())
    }

    @Test fun filmed() {
        val replay = store()
        val trace = replay.request()
        later(100)
        show("first")
        later(999)
        show("second")
        later(3000)
        trace.release()

        val about = replay.about().getJSONObject("video")
        // The first frame arrived 101 ms after the request began, and its video starts at that time.
        assertEquals(start + 100, about.getLong("at"))
        assertEquals(2, about.getInt("frames"))
        assertEquals(4000, about.getLong("ms"))
        assertFalse(about.has("cut"))
        assertEquals("0=first;1000000=second;end=4000000", replay.video())
        assertEquals(about.toString(), String(replay.entries().getValue("video.json")))
        assertTrue(films.single().closed)
    }

    @Test fun nothingIsMadeWithoutRecordingOrScreen() {
        val replay = store()
        replay.on = false
        assertNull(replay.open())
        replay.on = true
        // Recording without sharing, and a trace that only hears a sentence.
        replay.request(null).release()
        replay.open()!!.apply { say("sentence") }.release()
        assertNull(screen.watcher)
        assertEquals(0, films.size)
        assertEquals(0, threads)
        for (index in 0..1) assertFalse(replay.about(index).has("video"))
        // Sharing, and not one frame: no film and no thread either.
        replay.request().release()
        assertEquals("still", replay.about(2).getString("video"))
        assertEquals(0, films.size)
        assertEquals(0, threads)
    }

    @Test fun aSpoiledRequestDropsItsVideoAtOnce() {
        for (reason in listOf("password", "unchecked")) {
            folder.deleteRecursively()
            val replay = store()
            val trace = replay.request()
            show("secret-screen")
            later(300)
            // At once, also while the store is writing something else.
            busy = true
            spoils.last()(reason)
            assertTrue("the encoder is still open", films.last().closed)
            assertEquals(-1, show("more"))
            trace.release()
            busy = false
            waiting.forEach { it.run() }
            waiting.clear()
            assertEquals(reason, replay.about().getString("reason"))
            assertFalse(replay.about().has("video"))
            assertTrue(folder.listFiles()!!.none { it.name.endsWith(".zip") })
        }
    }

    @Test fun linkedAndSpoiled() {
        val replay = store()
        val first = replay.request()
        show("secret-screen")
        first.release()
        val filmed = replay.request()
        show("other-screen")
        val sentence = replay.open()!!.apply { say("about that") }
        sentence.link(first)
        sentence.link(filmed)
        spoils.last()("password")
        assertEquals(-1, show("more"))
        // Also one that begins after its group was spoiled.
        val late = replay.open()!!.apply { say("late"); link(sentence) }
        val other = FakeScreen()
        late.film(other)
        assertEquals(-1, show("too late", other))
        listOf(filmed, sentence, late).forEach { it.release() }
        // The first one had been written with its video.
        assertTrue(folder.listFiles()!!.none { it.name.endsWith(".zip") })
        for (index in 0..3) assertFalse(replay.about(index).has("video"))
    }

    @Test fun noFrameOutsideTheCheckedTime() {
        val replay = store()
        val before = uptime
        later(10)
        val trace = replay.request()
        assertEquals(0, screen.watcher!!.frame("from before the checks", before))
        later(300)
        show("checked")
        later(300)
        lastLook = { assertEquals(-1, show("while the last look runs")) }
        trace.release()
        assertEquals(-1, show("after"))
        assertEquals(listOf("checked"), films.single().encoded)
    }

    @Test fun theVideoEndsWithItsRequest() {
        val replay = store()
        val trace = replay.request()
        show("working")
        later(500)
        trace.cut()
        assertEquals(-1, show("request over"))
        later(5000)
        trace.release()
        assertEquals(500, replay.about().getJSONObject("video").getLong("ms"))
    }

    @Test fun fourFramesASecond() {
        val replay = store()
        val trace = replay.request()
        assertEquals(0, show("a"))
        later(9)
        assertEquals(240, show("b"))
        later(240)
        assertEquals(0, show("c"))
        // The same frame offered again is not a new one.
        later(400)
        assertEquals(0, screen.watcher!!.frame("c", uptime - 400))
        trace.release()
        assertEquals("0=a;251000=c;end=651000", replay.video())
    }

    @Test fun itsShareOfTheMemory() {
        val replay = store(maxTrace = 4000)
        val trace = replay.request()
        repeat(5) {
            show("$it".repeat(300))
            later(300)
        }
        trace.release()
        val about = replay.about().getJSONObject("video")
        assertEquals("size", about.getString("cut"))
        assertEquals(3, about.getInt("frames"))
        // It ends where the first frame that did not fit came.
        assertEquals(903, about.getLong("ms"))
        assertTrue(replay.video().endsWith("end=903000"))
    }

    @Test fun callsComeBeforeTheVideo() {
        val replay = store(maxTrace = 4000)
        val trace = replay.request()
        repeat(3) {
            show("$it".repeat(300))
            later(300)
        }
        trace.say("x".repeat(2500))
        trace.say("y".repeat(500))
        trace.release()
        val calls = replay.about().getJSONArray("calls")
        val events = String(replay.entries().getValue("events.jsonl")).lines().filter { it.isNotEmpty() }.map(::JSONObject)
        assertEquals(3, calls.length())
        assertTrue(events.all { it.getBoolean("replayable") })
        assertEquals("size", replay.about().opt("video").let { if (it is JSONObject) it.getString("cut") else it })
        val frames = replay.entries()["video.mp4"]?.let { String(it).count { c -> c == ';' } } ?: 0
        assertTrue("$frames frames left", frames < 2)
    }

    @Test fun aVeryLongRequest() {
        val replay = store()
        val trace = replay.request()
        show("a")
        later(5 * 60_000L + 1)
        assertEquals(-1, show("b"))
        trace.release()
        val about = replay.about().getJSONObject("video")
        assertEquals("long", about.getString("cut"))
        assertEquals(5 * 60_000L, about.getLong("ms"))

        // Also when nothing moved after that.
        val still = replay.request()
        show("c")
        later(6 * 60_000L)
        still.release()
        assertEquals("long", replay.about(1).getJSONObject("video").getString("cut"))
    }

    @Test fun failuresCostOnlyTheVideo() {
        val cases = listOf<Pair<String, () -> Unit>>(
            "encoder" to { encoding = IllegalStateException("made up") },
            "encoder" to { copying = IllegalArgumentException("made up") },
            "memory" to { copying = OutOfMemoryError("made up") },
            "muxer" to { muxing = IllegalStateException("made up") },
            "memory" to { muxing = OutOfMemoryError("made up") },
        )
        for ((word, fail) in cases) {
            folder.deleteRecursively()
            copying = null
            encoding = null
            muxing = null
            fail()
            val replay = store()
            val trace = replay.request()
            show("frame")
            trace.say("after the failure")
            trace.release()
            assertNoVideo(replay, word)
            assertEquals(2, replay.about().getJSONArray("calls").length())
            assertTrue(films.last().closed)
            assertNull(replay.failure)
        }
    }

    @Test fun oneEncoderForTheLatestRequest() {
        val replay = store()
        val old = replay.request()
        show("old")
        later(300)
        val other = FakeScreen()
        val next = replay.request(other)
        assertTrue("two encoders", films.single().closed)
        assertEquals(-1, show("no longer its"))
        show("new", other)
        old.release()
        next.release()
        val first = replay.about(0).getJSONObject("video")
        assertEquals("replaced", first.getString("cut"))
        assertTrue(replay.video(0).startsWith("0=old;"))
        assertTrue(replay.video(1).startsWith("0=new;"))
    }

    @Test fun deletedOrSwitchedOffDuringARequest() {
        for (drop in listOf<Replay.() -> Unit>({ deleteAll() }, { on = false })) {
            folder.deleteRecursively()
            val replay = store()
            val trace = replay.request()
            show("frame")
            later(300)
            replay.drop()
            assertTrue("the encoder is still open", films.last().closed)
            assertEquals(-1, show("more"))
            trace.film(screen)
            trace.release()
            assertTrue(replay.list().isEmpty())
        }
    }

    @Test fun twoGigabytesTakeVideosFirst() {
        val random = Random(3)
        fun text(size: Int) = String(CharArray(size) { (' ' + random.nextInt(90)) })
        val replay = store(maxBytes = 30_000)
        fun record(call: Int, video: Int) {
            later(1000)
            val trace = replay.open()!!.apply { say(text(call)) }
            if (video > 0) {
                trace.film(screen)
                show(text(video))
            }
            trace.release()
            assertTrue(folder.listFiles()!!.sumOf { it.length() } <= 30_000)
        }
        record(2000, 9000)
        record(2000, 9000)
        assertEquals(listOf(true, true), replay.list().indices.map { "video.mp4" in replay.entries(it) })
        // Calls that need the room: the older video goes, and no recording.
        record(12_000, 0)
        assertEquals(3, replay.list().size)
        assertEquals(listOf(false, true, false), replay.list().indices.map { "video.mp4" in replay.entries(it) })
        assertEquals("size", replay.about(0).getString("video"))
        assertTrue(replay.entries(0).keys.any { it.startsWith("parts/") })
        assertFalse("video.json" in replay.entries(0))
        // A video that would not fit without a whole recording going is left out.
        val names = replay.list().map { it.first }
        record(100, 20_000)
        assertEquals(names, replay.list().map { it.first }.take(3))
        assertEquals("size", replay.about(3).getString("video"))
        assertNull(replay.failure)
    }

    @Test fun shapes() {
        assertEquals(576 to 1280, videoSize(1080, 2400))
        assertEquals(1280 to 1056, videoSize(2208, 1840))
        assertEquals(800 to 592, videoSize(801, 601))
        // The same shape fills it; a turned one is whole, in the middle.
        assertArrayEquals(intArrayOf(0, 0, 576, 1280), letterbox(1080, 2400, 576 to 1280))
        assertArrayEquals(intArrayOf(0, 510, 576, 769), letterbox(2400, 1080, 576 to 1280))
        assertArrayEquals(intArrayOf(0, 160, 576, 1120), letterbox(1200, 2000, 576 to 1280))
    }

    @Test fun framesOfAnotherSizeGoIntoTheSameVideo() {
        val replay = store()
        val trace = replay.request()
        show("upright")
        later(300)
        show("turned")
        trace.release()
        assertEquals(listOf("upright", "turned"), films.single().encoded)
    }
}
