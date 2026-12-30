package inc.`fun`.joyride.skydive

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.system.Os
import android.system.OsConstants
import android.view.Surface
import java.io.FileInputStream
import java.nio.ByteBuffer

private const val TYPE = MediaFormat.MIMETYPE_VIDEO_AVC
/** Keeps small print readable at a few frames a second; a request that moves all the time fills its 16 MB in two minutes. */
private const val BITS = 1_000_000
private const val DEQUEUE_US = 10_000L
private const val END_MS = 1000L

/** H.264 in MP4 by Android's own encoder and muxer. A frame is drawn on the encoder's surface, which scales it. */
internal class CodecFilm : Film {
    /** The copy of the latest frame taken, as wide as its rows, of which [width] is the picture. */
    private var copy: Bitmap? = null
    private var width = 0
    private var padded: ByteBuffer? = null
    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var size = 0 to 0
    private var format: MediaFormat? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    override fun copy(frame: Any) {
        val image = frame as Image
        val plane = image.planes.single()
        val rowWidth = plane.rowStride / plane.pixelStride
        val bitmap = copy?.takeIf { it.width == rowWidth && it.height == image.height }
            ?: Bitmap.createBitmap(rowWidth, image.height, Bitmap.Config.ARGB_8888).also { copy = it }
        width = image.width
        val buffer = plane.buffer
        buffer.rewind()
        // The last row may end with the picture, short of the bitmap's row.
        if (buffer.remaining() >= bitmap.byteCount) bitmap.copyPixelsFromBuffer(buffer) else {
            val whole = padded?.takeIf { it.capacity() == bitmap.byteCount }
                ?: ByteBuffer.allocateDirect(bitmap.byteCount).also { padded = it }
            whole.clear()
            whole.put(buffer)
            whole.rewind()
            bitmap.copyPixelsFromBuffer(whole)
        }
    }

    override fun encode(): List<Encoded> {
        val bitmap = copy!!
        if (codec == null) start(bitmap.height)
        val target = surface!!
        val canvas = target.lockHardwareCanvas()
        try {
            canvas.drawColor(Color.BLACK)
            val (left, top, right, bottom) = letterbox(width, bitmap.height, size)
            canvas.drawBitmap(bitmap, Rect(0, 0, width, bitmap.height), Rect(left, top, right, bottom), paint)
        } finally {
            target.unlockCanvasAndPost(canvas)
        }
        return drain(false)
    }

    private fun start(height: Int) {
        size = videoSize(width, height)
        val wanted = MediaFormat.createVideoFormat(TYPE, size.first, size.second).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, BITS)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            setInteger(MediaFormat.KEY_FRAME_RATE, 4)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
            // Frames come out in the order they went in, which is how their times are matched.
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        val made = MediaCodec.createEncoderByType(TYPE)
        codec = made
        made.configure(wanted, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = made.createInputSurface()
        made.start()
    }

    override fun finish(): List<Encoded> {
        val encoder = codec ?: return emptyList()
        encoder.signalEndOfInputStream()
        return drain(true)
    }

    private fun drain(toEnd: Boolean): List<Encoded> {
        val encoder = codec!!
        val info = MediaCodec.BufferInfo()
        val frames = ArrayList<Encoded>()
        val deadline = System.nanoTime() + END_MS * 1_000_000
        while (true) {
            val index = encoder.dequeueOutputBuffer(info, DEQUEUE_US)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format = encoder.outputFormat
            else if (index >= 0) {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val data = ByteArray(info.size)
                    encoder.getOutputBuffer(index)!!.apply { position(info.offset) }.get(data)
                    frames.add(Encoded(data, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0))
                }
                encoder.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return frames
            } else if (index == MediaCodec.INFO_TRY_AGAIN_LATER && !toEnd) return frames
            if (System.nanoTime() > deadline) return frames
        }
    }

    override fun mp4(samples: List<Sample>, end: Long): ByteArray {
        // The muxer has to seek: this file is in memory and has no name.
        val file = Os.memfd_create("video", 0)
        try {
            val muxer = MediaMuxer(file, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val track = muxer.addTrack(format!!)
                muxer.start()
                val info = MediaCodec.BufferInfo()
                for (sample in samples) {
                    info.set(0, sample.data.size, sample.us, if (sample.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(track, ByteBuffer.wrap(sample.data), info)
                }
                // An empty last entry says how long the last frame stayed.
                info.set(0, 0, end, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                muxer.writeSampleData(track, ByteBuffer.allocate(0), info)
                muxer.stop()
            } finally {
                muxer.release()
            }
            Os.lseek(file, 0, OsConstants.SEEK_SET)
            // On Android a stream leaves a descriptor it was given open: it is closed below.
            return FileInputStream(file).use { it.readBytes() }
        } finally {
            Os.close(file)
        }
    }

    override fun close() {
        copy = null
        padded = null
        val encoder = codec ?: return
        codec = null
        try {
            encoder.release()
        } finally {
            surface?.release()
            surface = null
        }
    }
}
