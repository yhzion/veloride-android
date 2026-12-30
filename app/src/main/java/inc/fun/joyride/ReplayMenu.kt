package inc.`fun`.joyride

import android.app.AlertDialog
import android.content.Context
import android.os.SystemClock
import android.text.format.Formatter
import inc.`fun`.joyride.skydive.Camera
import inc.`fun`.joyride.skydive.CodecFilm
import inc.`fun`.joyride.skydive.Record
import inc.`fun`.joyride.skydive.Replay
import inc.`fun`.joyride.skydive.SkydiveWindows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/**
 * The one [Replay] of this process and its owner's choice to record, which is off until made. Whatever touches its
 * files runs off the main thread.
 */
internal object Recordings {
    private val files = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var store: Replay? = null

    /** Touches no recording, so it may be called on any thread. */
    @Synchronized fun of(context: Context): Replay = store ?: context.applicationContext.let { app ->
        Replay(File(app.noBackupFilesDir, "replay"), app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty(),
            // A trace is opened only by a request, which the control service carries out.
            { spoil -> SkydiveWindows.instance!!.clean.begin(spoil) }, Record(app.noBackupFilesDir),
            camera = Camera(::CodecFilm, SystemClock::elapsedRealtime) {
                Executors.newSingleThreadExecutor { Thread(it, "video").apply { isDaemon = true } }
            })
            .also { it.on = choice(app).getBoolean("on", false); store = it }
    }

    private fun choice(context: Context) = context.getSharedPreferences("replay", Context.MODE_PRIVATE)

    fun record(context: Context, on: Boolean) {
        of(context).on = on
        choice(context).edit().putBoolean("on", on).apply()
    }

    fun clean(context: Context) = files.launch { of(context).clean() }

    fun deleteAll(context: Context) = files.launch { of(context).deleteAll() }

    /** What the menu entry shows. */
    suspend fun dialog(context: Context): AlertDialog.Builder {
        val replay = of(context)
        val size = withContext(Dispatchers.IO) { replay.size() }
        val on = replay.on
        return AlertDialog.Builder(context).setTitle(R.string.recordings)
            .setMessage(listOfNotNull(context.getString(R.string.recordings_detail),
                context.getString(R.string.recordings_size, Formatter.formatShortFileSize(context, size)),
                replay.failure?.let { context.getString(R.string.recordings_failure, it) }).joinToString("\n\n"))
            .setPositiveButton(if (on) R.string.recordings_turn_off else R.string.recordings_turn_on) { _, _ -> record(context, !on) }
            .setNeutralButton(R.string.recordings_delete) { _, _ -> deleteAll(context) }
            .setNegativeButton(android.R.string.cancel, null)
    }
}
