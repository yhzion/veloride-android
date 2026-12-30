package inc.`fun`.joyride.skydive

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

/** Where a video stops: at a cancellation, during a copy, and when the encoder or its thread fails. */
class VideoBoundaryTest {
    @get:Rule val tmp = TemporaryFolder()

    private var uptime = 1000L

    private class FakeFilm : Film {
        var copying: () -> Unit = {}
        var encoding: (String) -> List<Encoded> = { listOf(Encoded(it.toByteArray(), true)) }
        var finishing: () -> List<Encoded> = { emptyList() }
        private var copy = ""
        var encodes = 0
        var finishes = 0
        var closes = 0

        override fun copy(frame: Any) {
            copying()
            copy = frame as String
        }

        override fun encode(): List<Encoded> {
            encodes++
            return encoding(copy)
        }

        override fun finish(): List<Encoded> {
            finishes++
            return finishing()
        }

        override fun mp4(samples: List<Sample>, end: Long) =
            samples.joinToString("") { "${it.us}=${String(it.data)};" }.toByteArray()

        override fun close() {
            closes++
        }
    }

    /** The encoder's thread, run by hand. */
    private class Queue : Executor {
        private val tasks = ArrayDeque<Runnable>()
        var refusing = false

        override fun execute(task: Runnable) {
            if (refusing) throw RejectedExecutionException("made up")
            tasks.add(task)
        }

        fun run() {
            while (tasks.isNotEmpty()) tasks.removeFirst().run()
        }
    }

    private class Screen : Filmed {
        @Volatile var watcher: Watcher? = null
        override fun watch(watcher: Watcher) {
            this.watcher = watcher
        }
    }

    private fun video(film: FakeFilm, thread: () -> Executor = { Executor { it.run() } }) =
        Video(Camera({ film }, { uptime }, thread), 0, { 0 }, 1L shl 20)

    private fun Watcher.show(content: String): Long {
        uptime += 300
        return frame(content, uptime)
    }

    private var checked = false

    private fun store(thread: () -> Executor = { Executor { it.run() } }) = Replay(
        File(tmp.root, "replay"), "1.0", { _ -> { done -> checked = true; done() } }, Record(tmp.root),
        background = { Executor { it.run() } },
        camera = Camera({ FakeFilm() }, { uptime }, thread),
    ).apply { on = true }

    private fun Replay.request() = open()!!.apply {
        call("http://server.example/v1/chat/completions", "asked".toByteArray(), 200, 7, "ok".toByteArray())
    }

    private fun Replay.entries(index: Int): Map<String, ByteArray> =
        ZipInputStream(zip(list()[index].first)!!.inputStream()).use { input ->
            generateSequence { input.nextEntry }.associate { it.name to input.readBytes() }
        }

    private fun Replay.video(index: Int) = String(entries(index).getValue("video.mp4"))

    @Test(timeout = 10_000) fun aCancelledJobStopsFilmingWhileItsWorkStillBlocks() {
        val replay = store()
        val trace = replay.request()
        val screen = Screen()
        val entered = CountDownLatch(1)
        val leave = CountDownLatch(1)
        val job = CoroutineScope(Dispatchers.Default).launch {
            whileFilmed(trace, screen) {
                withContext(Dispatchers.IO) {
                    entered.countDown()
                    leave.await()
                }
            }
        }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertEquals(0L, screen.watcher!!.show("before"))
            job.cancel()
            assertEquals(-1L, screen.watcher!!.show("after"))
            assertFalse(job.isCompleted)
            assertFalse("the checks ended early", checked)

            val next = replay.request()
            val other = Screen()
            next.film(other)
            assertEquals(0L, other.watcher!!.show("new"))
            leave.countDown()
            runBlocking { job.join() }
            // The old job came back and left the new video alone.
            assertEquals(0L, other.watcher!!.show("newer"))
            trace.release()
            next.release()
            assertTrue(checked)
            assertEquals("0=before;", replay.video(0))
            assertEquals("0=new;300000=newer;", replay.video(1))
        } finally {
            leave.countDown()
        }
    }

    @Test fun filmingGoesOnWhileTheWorkDoesAndEndsWithIt() {
        val trace = store().request()
        val screen = Screen()
        runBlocking {
            whileFilmed(trace, screen) {
                assertEquals(0L, screen.watcher!!.show("asked"))
                withContext(Dispatchers.IO) {}
                assertEquals(0L, screen.watcher!!.show("corrected"))
            }
        }
        assertEquals(-1L, screen.watcher!!.show("after"))
        trace.release()
    }

    @Test(timeout = 20_000) fun theFilmIsClosedOnceAndOnlyAfterACopyReturns() {
        for (drop in listOf(false, true)) for (throws in listOf(false, true)) {
            val film = FakeFilm()
            val entered = CountDownLatch(1)
            val leave = CountDownLatch(1)
            film.copying = {
                entered.countDown()
                leave.await()
                if (throws) throw IllegalStateException("made up")
            }
            val video = video(film)
            var next = 0L
            val frames = thread { next = video.show("late") }
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                // Returns although the copy has not.
                if (drop) video.drop() else video.end()
                video.end()
                assertEquals(0, film.closes)
            } finally {
                leave.countDown()
            }
            frames.join()
            assertEquals(-1L, next)
            video.drop()
            assertEquals(1, film.closes)
            assertEquals(0, film.encodes)
            assertNull(video.clip().second)
        }
    }

    @Test fun framesThatComeOutLateAreAllKept() {
        val film = FakeFilm().apply {
            encoding = { emptyList() }
            finishing = { listOf("a", "b", "c").map { Encoded(it.toByteArray(), true) } }
        }
        val queue = Queue()
        val video = video(film) { queue }
        for (content in listOf("a", "b")) {
            assertEquals(0L, video.show(content))
            queue.run()
        }
        // The last one still waits for the thread when the video ends.
        assertEquals(0L, video.show("c"))
        video.end()
        queue.run()
        assertEquals("0=a;300000=b;600000=c;", String(video.clip().second!!))
        assertEquals(1, film.closes)
    }

    @Test fun aFrameMissingOrTooManyMakesNoVideo() {
        val extra = Encoded(byteArrayOf(1), true)
        val cases = listOf<FakeFilm.() -> Unit>(
            {
                encoding = { emptyList() }
                finishing = { listOf(extra) }
            },
            { encoding = { listOf(extra, extra) } },
            { finishing = { listOf(extra) } },
        )
        for (case in cases) {
            val film = FakeFilm().apply(case)
            val video = video(film)
            video.show("a")
            video.show("b")
            video.end()
            val (why, mp4) = video.clip()
            assertEquals("encoder", why)
            assertNull(mp4)
            assertEquals(1, film.closes)
        }
    }

    @Test fun aDroppedVideoEncodesNoMore() {
        val film = FakeFilm()
        val queue = Queue()
        val video = video(film) { queue }
        video.show("a")
        video.drop()
        queue.run()
        assertEquals(0, film.encodes)
        assertEquals(0, film.finishes)
        assertEquals(1, film.closes)
    }

    @Test fun aThreadThatCannotBeMadeClosesTheFilm() {
        val film = FakeFilm()
        val video = video(film) { throw OutOfMemoryError("made up") }
        assertEquals(-1L, video.show("a"))
        video.end()
        video.drop()
        assertEquals("memory", video.clip().first)
        assertEquals(1, film.closes)
    }

    @Test fun aThreadThatRefusesWorkClosesTheFilmOnce() {
        // From the first frame, and only when the video ends.
        for (early in listOf(true, false)) {
            val film = FakeFilm()
            val queue = Queue().apply { refusing = early }
            val video = video(film) { queue }
            assertEquals(if (early) -1L else 0L, video.show("a"))
            queue.run()
            queue.refusing = true
            video.end()
            video.drop()
            assertEquals("encoder", video.clip().first)
            assertEquals(1, film.closes)
        }
    }

    @Test fun anAcceptedEncodingClosesTheFilmItIsStillToUse() {
        val film = FakeFilm()
        val queue = Queue()
        val video = video(film) { queue }
        video.show("a")
        queue.refusing = true
        video.end()
        assertEquals(0, film.closes)
        queue.run()
        assertEquals(1, film.closes)
        assertEquals("encoder", video.clip().first)
    }

    @Test fun withoutAThreadTheRestOfTheRecordingIsKept() {
        val replay = store { throw OutOfMemoryError("made up") }
        val trace = replay.request()
        val screen = Screen()
        trace.film(screen)
        assertEquals(-1L, screen.watcher!!.show("a"))
        trace.cut()
        trace.release()
        val about = JSONObject(replay.list().single().second)
        assertEquals("memory", about.getString("video"))
        assertTrue(about.getBoolean("kept"))
        assertEquals(1, about.getJSONArray("calls").length())
        assertNull(replay.failure)
    }
}
