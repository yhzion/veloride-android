package inc.`fun`.joyride.skydive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** The main thread changes sources and notices. The frame worker also checks source identity. */
internal class CaptureFence {
    class Source
    class Notice

    @Volatile var source: Source? = null
        private set
    @Volatile private var notice: Notice? = null
    @Volatile var closed = false
        private set
    private var handoffWindow: Int? = null
    private var handoffVersion = 0

    fun close() { closed = true }
    fun newSource() = Source().also { source = it }
    fun drawn() = Notice().also { notice = it }

    /** A late callback from the previous window must never supply the first picture of this one. */
    fun enterHandoffWindow(window: Int, version: Int): Boolean {
        if (closed || handoffWindow == window && handoffVersion == version) return false
        source = null
        handoffWindow = window
        handoffVersion = version
        return true
    }

    fun cleared(ticket: Notice?): Boolean {
        if (ticket == null || ticket !== notice) return false
        // Invalidate the whole queue before allowing pictures again, including callbacks still in flight.
        source = null
        notice = null
        return true
    }

    fun accepts(from: Source?) = !closed && notice == null && from != null && from === source
}

/** Which frames a video may see: those from a source still usable, taken after its start. Frame worker only. */
internal class VideoGate(private val fence: CaptureFence) {
    /** Where the latest frame came from. */
    var source: CaptureFence.Source? = null
        private set
    private var count = 0L
    private var startedAt = 0L

    fun took(from: CaptureFence.Source) {
        source = from
        count++
    }

    /**
     * Starts a video once [drain] has taken what is queued from [queued]: all taken by then is for pictures only.
     * False if that fails while [queued] is still the source, since where its old frames end is then not known.
     */
    fun start(queued: CaptureFence.Source?, drain: () -> Unit): Boolean {
        try {
            drain()
        } catch (_: RuntimeException) {
            // A replaced source is rejected as a whole, so its end does not matter.
            if (fence.source === queued) return false
        }
        startedAt = count
        return true
    }

    fun admits() = count > startedAt && fence.accepts(source)
}

internal class SharedScreen private constructor(
    private val projection: MediaProjection,
    private val context: Context,
    private val stopped: () -> Unit,
) : Closeable, Filmed {
    private class Feed(val reader: ImageReader, val source: CaptureFence.Source)

    private val main = Handler(Looper.getMainLooper())
    private val worker = HandlerThread("Shared display").apply { start() }
    private val frames = Handler(worker.looper)
    private val fence = CaptureFence()
    private val closed get() = fence.closed
    private var display: VirtualDisplay? = null
    @Volatile private var feed: Feed? = null
    private var latest: Image? = null
    /** What films this screen for a recording; known on the frame worker only. */
    private var watcher: Watcher? = null
    private val gate = VideoGate(fence)
    private val offerAgain = Runnable { offer() }
    /** Android may still ask a surface for its size while the next one takes its place. Closed by then, it says 0, and no picture comes until the screen is turned again. */
    private val replaced = mutableListOf<ImageReader>()
    private var arrivedAt = 0L
    private var width = 0
    private var height = 0

    fun coveredByNotice() = fence.drawn()

    /** Main thread, after reading the destination window. Reuse the projection, not the old reader. */
    fun enterHandoffWindow(window: Int, version: Int) {
        if (fence.enterHandoffWindow(window, version)) changeSize(width, height)
    }

    fun noticeCleared(ticket: CaptureFence.Notice?) {
        // Image timestamps have a producer-specific time base. Start a fresh queue on the same display.
        if (!fence.cleared(ticket) || closed) return
        // Detach can run inside removeViewImmediate. Let that removal finish before attaching a surface.
        main.post { if (fence.source == null) changeSize(width, height) }
    }

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (closed) return
            close()
            stopped()
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            changeSize(width, height)
        }
    }

    fun updateDisplaySize() {
        if (closed || Build.VERSION.SDK_INT >= 34) return
        val bounds = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        changeSize(bounds.width(), bounds.height())
    }

    private fun changeSize(width: Int, height: Int) {
        if (closed) return
        try {
            resize(width, height)
        } catch (_: RuntimeException) {
            close()
            stopped()
        }
    }

    private fun resize(w: Int, h: Int) {
        val sameSize = w == width && h == height
        if (sameSize && fence.source != null) return
        width = w
        height = h
        val source = fence.newSource()
        val next = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 4)
        val old = feed?.reader
        feed = Feed(next, source)
        frames.post {
            latest?.close()
            latest = null
            if (old != null) replaced += old
        }
        next.setOnImageAvailableListener({ input -> if (take(input, source)) offer() }, frames)
        val density = context.resources.configuration.densityDpi
        val live = display
        if (live == null) {
            display = checkNotNull(projection.createVirtualDisplay("Veloride", w, h, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, next.surface, null, main))
        } else {
            // In this order: at the new size Android asks the surface for its own, to scale by it.
            live.surface = next.surface
            if (!sameSize) live.resize(w, h, density)
        }
    }

    private fun closeReplaced() {
        replaced.forEach { it.close() }
        replaced.clear()
    }

    /** Keeps the newest frame queued in [input], on the frame worker; false if there is none of the current [source]. */
    private fun take(input: ImageReader, source: CaptureFence.Source): Boolean {
        if (closed || fence.source !== source) return false
        val image = input.acquireLatestImage() ?: return false
        latest?.close()
        latest = image
        arrivedAt = SystemClock.elapsedRealtime()
        gate.took(source)
        closeReplaced()
        return true
    }

    override fun watch(watcher: Watcher) {
        // Read once, so that the reader and its source belong together.
        val queued = feed
        frames.post {
            // What is queued or kept by now was on the screen before the watcher came: it is for pictures only.
            // A queued frame may be delivered late, and its own timestamp is on a clock of the producer's.
            if (!gate.start(queued?.source) { queued?.let { take(it.reader, it.source) } }) return@post
            frames.removeCallbacks(offerAgain)
            this.watcher = watcher
        }
    }

    /** Shows the watcher the latest frame, which stays here for the pictures. */
    private fun offer() {
        val watching = watcher ?: return
        frames.removeCallbacks(offerAgain)
        // A retry may come after its frame has been replaced, covered or closed; the watcher stays for the next one.
        val image = latest?.takeIf { gate.admits() } ?: return
        val wait = watching.frame(image, arrivedAt)
        if (wait < 0) watcher = null else if (wait > 0) frames.postDelayed(offerAgain, wait)
    }

    fun isOpen() = !closed

    fun picture(width: Int, height: Int, notBefore: Long): Bitmap? {
        val deadline = SystemClock.elapsedRealtime() + 1200
        while (!closed) {
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return null
            val source = fence.source
            val result = CompletableFuture<Bitmap?>()
            if (!frames.post {
                if (result.isCancelled) return@post
                val image = latest?.takeIf {
                    gate.source === source && fence.accepts(source) &&
                        it.width == width && it.height == height && arrivedAt >= notBefore
                }
                try {
                    val bitmap = image?.let {
                        val plane = it.planes.single()
                        val rowWidth = plane.rowStride / plane.pixelStride
                        val pixels = Bitmap.createBitmap(rowWidth, height, Bitmap.Config.ARGB_8888)
                        try {
                            plane.buffer.rewind()
                            val buffer = plane.buffer
                            val size = pixels.byteCount
                            val input = if (buffer.remaining() >= size) buffer else ByteBuffer.allocate(size).apply {
                                put(buffer)
                                rewind()
                            }
                            pixels.copyPixelsFromBuffer(input)
                            Bitmap.createBitmap(pixels, 0, 0, width, height)
                        } finally {
                            if (rowWidth != width) pixels.recycle()
                        }
                    }
                    if (!result.complete(bitmap)) bitmap?.recycle()
                } catch (e: RuntimeException) {
                    result.completeExceptionally(e)
                }
            }) return null
            val bitmap = try {
                result.get(left, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                result.thenAccept { it?.recycle() }
                return null
            }
            if (bitmap != null) {
                if (!closed && fence.accepts(source)) return bitmap
                bitmap.recycle()
                continue
            }
            SystemClock.sleep(25)
        }
        return null
    }

    override fun close() {
        if (closed) return
        fence.close()
        projection.unregisterCallback(callback)
        display?.release()
        val old = feed?.reader
        feed = null
        frames.post {
            watcher = null
            latest?.close()
            latest = null
            closeReplaced()
            old?.close()
            worker.quitSafely()
        }
        projection.stop()
    }

    companion object {
        fun open(context: Context, consent: Intent, stopped: () -> Unit): SharedScreen {
            val projection = checkNotNull(context.getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, consent))
            val screen = SharedScreen(projection, context, stopped)
            try {
                projection.registerCallback(screen.callback, screen.main)
                val bounds = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
                screen.resize(bounds.width(), bounds.height())
                return screen
            } catch (e: RuntimeException) {
                screen.close()
                throw e
            }
        }
    }
}
