package inc.`fun`.joyride.skydive

import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.roundToInt

/** A shared screen, as far as a recording films it. */
internal interface Filmed {
    fun watch(watcher: Watcher)
}

/** Sees the frames of a [Filmed] screen, on its frame worker. */
internal fun interface Watcher {
    /** A frame that [arrived] then: 0 to see the next one, a number of ms to be offered the latest after them, -1 for no more. */
    fun frame(frame: Any, arrived: Long): Long
}

internal class Encoded(val data: ByteArray, val key: Boolean)

/** An encoded frame, [us] after the first one of its video. */
internal class Sample(val data: ByteArray, val us: Long, val key: Boolean)

/** The encoder and muxer of one video: [CodecFilm] on Android. */
internal interface Film {
    /** Copies [frame], on the frame worker. Never while [encode] runs, and [close] waits for it. */
    fun copy(frame: Any)
    /** Encodes the copy and returns what the encoder has given out by now, one entry a frame, in their order. */
    fun encode(): List<Encoded>
    /** What it has not given out yet. No frame follows. */
    fun finish(): List<Encoded>
    /** An MP4 of [samples], made in memory, the last one shown until [end] µs. Also after [close]. */
    fun mp4(samples: List<Sample>, end: Long): ByteArray
    fun close()
}

/** How videos are made. [uptime] is the clock of the frames' arrival; the encoder's thread starts with the first frame. */
internal class Camera(val film: () -> Film, val uptime: () -> Long, thread: () -> Executor) {
    val thread by lazy(thread)
}

/** Width and height of a video whose first frame has this size: at most [SIDE] long, in the blocks of 16 that encoders take. */
internal fun videoSize(width: Int, height: Int): Pair<Int, Int> {
    val scale = min(1.0, SIDE.toDouble() / maxOf(width, height))
    fun blocks(side: Int) = maxOf(16, (side * scale).toInt() / 16 * 16)
    return blocks(width) to blocks(height)
}

/** Where a frame goes in a video of another shape, after a turn or a fold: whole and centred, as left, top, right, bottom. */
internal fun letterbox(width: Int, height: Int, into: Pair<Int, Int>): IntArray {
    val (wide, high) = into
    val scale = min(wide.toDouble() / width, high.toDouble() / height)
    val w = (width * scale).roundToInt()
    val h = (height * scale).roundToInt()
    val left = (wide - w) / 2
    val top = (high - h) / 2
    return intArrayOf(left, top, left + w, top + h)
}

private const val SIDE = 1280
private const val INTERVAL_MS = 250L
private const val BUSY_MS = 50L
private const val LONG_MS = 5 * 60_000L
private const val DRAIN_MS = 2000L

/**
 * The video of one trace: encoded frames in memory until [Replay] writes them, at most [most] bytes. It takes a
 * frame only if that arrived after [since], when the checks of the trace had begun, and takes none after
 * [end], which [Replay] calls before it asks them for their last look.
 */
internal class Video(private val camera: Camera, private val since: Long, private val wall: () -> Long, private val most: Long) : Watcher {
    private var taking = true
    private var busy = false
    /** A frame is being copied into the film; an encoding was accepted by the thread and has not returned. */
    private var copying = false
    private var encoding = false
    /** The thread took no more work while it was encoding: that encoding closes the film. */
    private var orphaned = false
    private var film: Film? = null
    /** The arrival of each frame that the encoder still holds. */
    private val pending = ArrayDeque<Long>()
    private val samples = ArrayList<Sample>()
    private var bytes = 0L
    private var limit = most
    /** Arrival of the first and of the latest frame taken, when that was taken, and the wall clock at the first. */
    private var first = 0L
    private var last = -1L
    private var taken = -INTERVAL_MS
    private var start = 0L
    /** Until when the last frame kept was on screen. */
    private var until = 0L
    /** Why it ended before its request, and why there is none. */
    private var cut: String? = null
    private var failed: String? = null
    private var dropped = false
    private val finished = CountDownLatch(1)

    override fun frame(frame: Any, arrived: Long): Long {
        try {
            val film = synchronized(this) {
                if (!taking) return -1
                if (arrived <= since || arrived <= last) return 0
                val now = camera.uptime()
                if (last >= 0 && now - first > LONG_MS) {
                    end()
                    return -1
                }
                // The encoder holds the one copy while it is busy, so that nothing ever waits for it.
                val wait = if (busy) BUSY_MS else taken + INTERVAL_MS - now
                if (wait > 0) return wait
                busy = true
                taken = now
                (film ?: camera.film().also { film = it }).also { copying = true }
            }
            var failure: Throwable? = null
            try {
                film.copy(frame)
            } catch (e: Throwable) {
                failure = e
            }
            synchronized(this) {
                copying = false
                // It ended meanwhile and left the film to this thread, which was writing into it.
                if (!taking) {
                    shut()
                    return -1
                }
                failure?.let { throw it }
                if (last < 0) {
                    first = arrived
                    start = wall() - (camera.uptime() - arrived)
                }
                last = arrived
                pending.addLast(arrived)
                encoding = true
                try {
                    camera.thread.execute { encode(film) }
                } catch (e: Throwable) {
                    encoding = false
                    throw e
                }
            }
            return 0
        } catch (e: Throwable) {
            // Also out of memory: the request and the rest of its recording go on.
            fail(e)
            return -1
        }
    }

    private fun encode(film: Film) {
        try {
            if (!synchronized(this) { dropped || failed != null }) add(film.encode(), false)
        } catch (e: Throwable) {
            fail(e)
        } finally {
            val closing = synchronized(this) {
                busy = false
                encoding = false
                orphaned
            }
            if (closing) close(film)
        }
    }

    /**
     * Frames come out in the order they went in, one each, which is all that tells their times: with one too many, or
     * one missing when the [rest] is out, there is no video.
     */
    @Synchronized private fun add(encoded: List<Encoded>, rest: Boolean) {
        if (dropped || failed != null) return
        var over: Long? = null
        for (frame in encoded) {
            val arrived = pending.removeFirstOrNull() ?: return fail(IllegalStateException("A frame too many"))
            // Past the size limit they are still counted.
            if (over != null || cut == "size") continue
            if (bytes + frame.data.size > limit) {
                over = arrived
                continue
            }
            samples.add(Sample(frame.data, (arrived - first) * 1000, frame.key))
            bytes += frame.data.size
        }
        over?.let(::full)
        if (rest && pending.isNotEmpty()) fail(IllegalStateException("A frame is missing"))
    }

    /** The trace has room for [room] bytes of video from now on: what is beyond that goes, from the end. */
    @Synchronized fun keep(room: Long) {
        limit = minOf(most, room)
        var from = -1L
        while (bytes > limit && samples.isNotEmpty()) {
            val sample = samples.removeAt(samples.lastIndex)
            bytes -= sample.data.size
            from = first + sample.us / 1000
        }
        if (from >= 0) full(from)
    }

    /** What is left is a whole video, since no frame builds on a later one. */
    private fun full(from: Long) {
        cut = "size"
        until = from
        end()
    }

    /** No frame is taken from now on. [word] says why, if the request goes on. */
    @Synchronized fun end(word: String? = null) {
        if (!taking) return
        taking = false
        if (cut != "size") {
            cut = word
            until = camera.uptime()
            if (last >= 0 && until - first > LONG_MS) {
                cut = "long"
                until = first + LONG_MS
            }
        }
        // Not while a frame is being copied into the film: [frame] does it when that returns.
        if (!copying) shut()
    }

    /** Lets the thread finish and close the film. Called once, after [end], with the lock held. */
    private fun shut() {
        val film = film ?: return finished.countDown()
        try {
            camera.thread.execute { finish(film) }
        } catch (e: Throwable) {
            // No thread to finish it on: there is no video, and the film still has to be closed.
            fail(e)
            if (encoding) orphaned = true else close(film)
        }
    }

    private fun finish(film: Film) {
        try {
            if (!synchronized(this) { dropped || failed != null }) add(film.finish(), true)
        } catch (e: Throwable) {
            fail(e)
        } finally {
            close(film)
        }
    }

    private fun close(film: Film) {
        try {
            film.close()
        } catch (e: Throwable) {
            fail(e)
        } finally {
            finished.countDown()
        }
    }

    /** Nothing of it will be written: its frames go at once. */
    @Synchronized fun drop() {
        dropped = true
        forget()
        end()
    }

    @Synchronized private fun fail(e: Throwable) {
        if (failed == null) failed = if (e is OutOfMemoryError) "memory" else "encoder"
        forget()
        end()
    }

    private fun forget() {
        samples.clear()
        pending.clear()
        bytes = 0
    }

    /** The description of the MP4 and the MP4, or one word for why there is none. Waits for the encoder. */
    fun clip(): Pair<Any, ByteArray?> {
        end()
        if (!finished.await(DRAIN_MS, TimeUnit.MILLISECONDS)) return "encoder" to null
        val film: Film
        val frames: List<Sample>
        val end: Long
        val about: JSONObject
        synchronized(this) {
            failed?.let { return it to null }
            // Without a frame: the screen did not change, or the encoder gave none out.
            if (samples.isEmpty()) return (cut ?: if (last < 0) "still" else "encoder") to null
            film = this.film!!
            frames = ArrayList(samples)
            end = maxOf((until - first) * 1000, frames.last().us + 1)
            about = JSONObject().put("at", start).put("ms", end / 1000).put("frames", frames.size).putOpt("cut", cut)
        }
        return try {
            about to film.mp4(frames, end)
        } catch (e: Throwable) {
            (if (e is OutOfMemoryError) "memory" else "muxer") to null
        }
    }
}
