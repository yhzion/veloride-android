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

internal class SharedScreen private constructor(
    private val projection: MediaProjection,
    private val context: Context,
    private val stopped: () -> Unit,
) : Closeable {
    private val main = Handler(Looper.getMainLooper())
    private val worker = HandlerThread("Shared display").apply { start() }
    private val frames = Handler(worker.looper)
    @Volatile private var generation = 0
    @Volatile private var closed = false
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var latest: Image? = null
    private var imageGeneration = 0
    /** Android may still ask a surface for its size while the next one takes its place. Closed by then, it says 0, and no picture comes until the screen is turned again. */
    private val replaced = mutableListOf<ImageReader>()
    private var arrivedAt = 0L
    private var width = 0
    private var height = 0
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
        if (w == width && h == height) return
        width = w
        height = h
        val epoch = ++generation
        val next = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 4)
        val old = reader
        reader = next
        frames.post {
            latest?.close()
            latest = null
            if (old != null) replaced += old
        }
        next.setOnImageAvailableListener({ input ->
            if (!closed && generation == epoch) {
                input.acquireLatestImage()?.let {
                    latest?.close()
                    latest = it
                    arrivedAt = SystemClock.elapsedRealtime()
                    imageGeneration = epoch
                    closeReplaced()
                }
            }
        }, frames)
        val density = context.resources.configuration.densityDpi
        val live = display
        if (live == null) {
            display = checkNotNull(projection.createVirtualDisplay("Veloride", w, h, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, next.surface, null, main))
        } else {
            // In this order: at the new size Android asks the surface for its own, to scale by it.
            live.surface = next.surface
            live.resize(w, h, density)
        }
    }

    private fun closeReplaced() {
        replaced.forEach { it.close() }
        replaced.clear()
    }

    fun isOpen() = !closed

    fun picture(width: Int, height: Int, notBefore: Long): Bitmap? {
        val deadline = SystemClock.elapsedRealtime() + 1200
        while (!closed) {
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return null
            val result = CompletableFuture<Bitmap?>()
            if (!frames.post {
                if (result.isCancelled) return@post
                val image = latest?.takeIf {
                    !closed && imageGeneration == generation && it.width == width && it.height == height && arrivedAt >= notBefore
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
                if (!closed) return bitmap
                bitmap.recycle()
                return null
            }
            SystemClock.sleep(25)
        }
        return null
    }

    override fun close() {
        if (closed) return
        closed = true
        projection.unregisterCallback(callback)
        display?.release()
        val old = reader
        reader = null
        frames.post {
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
