package inc.`fun`.joyride

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.util.Log
import inc.`fun`.joyride.skydive.Ride
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

private const val REPOSITORY = "https://github.com/yhzion/veloride-android"

/** A version as the manifest of its release describes it. Its address follows from the version, so a manifest can't name another. */
internal class Release(val version: String, val code: Long, val sha256: String, val notes: String) {
    val url get() = "$REPOSITORY/releases/download/v$version/veloride-$version.apk"
}

private val versions = Regex("\\d{1,4}\\.\\d{1,4}\\.\\d{1,4}")
private val digests = Regex("[0-9a-f]{64}")

/** Null when [manifest] isn't one. */
internal fun release(manifest: String): Release? = try {
    JSONObject(manifest).run { Release(getString("version"), getLong("code"), getString("sha256"), optString("notes").trim().take(4000)) }
        .takeIf { versions.matches(it.version) && it.code > 0 && digests.matches(it.sha256) }
} catch (_: JSONException) { null }

internal class Untrusted(why: String) : Exception(why)

/** Copies [input], and fails unless it is the file with this [sha256]. [read] is told how many bytes have come. */
internal fun copyChecked(input: InputStream, output: OutputStream, sha256: String, most: Long, read: (Long) -> Unit) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var all = 0L
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        all += n
        if (all > most) throw Untrusted("larger than any version")
        digest.update(buffer, 0, n)
        output.write(buffer, 0, n)
        read(all)
    }
    if (digest.digest().joinToString("") { "%02x".format(it) } != sha256) throw Untrusted("another checksum")
}

internal sealed interface UpdateState {
    data object Unknown : UpdateState
    data object Checking : UpdateState
    data object Newest : UpdateState
    class CheckFailed : UpdateState
    /** [problem]: why the last attempt to install it came to nothing. */
    class Found(val release: Release, val problem: Int? = null) : UpdateState
    class Loading(val release: Release, val percent: Int) : UpdateState
    class Installing(val release: Release) : UpdateState
}

/** Finds, downloads and installs newer versions. It outlives the activity, which folding the phone recreates. Main thread only. */
internal object Updates {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val current = MutableStateFlow<UpdateState>(UpdateState.Unknown)
    private var work: Job? = null
    private var opened = false
    private var asked = false
    /** The latest package session; a word on an earlier one says nothing about it. */
    @Volatile private var session = -1
    val state = current.asStateFlow()

    val newer: Release? get() = when (val now = current.value) {
        is UpdateState.Found -> now.release
        is UpdateState.Loading -> now.release
        is UpdateState.Installing -> now.release
        else -> null
    }

    /** A build for testing has another id and signature: no release can replace it. */
    fun possible(context: Context) = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0

    /** Checks once each time the app is started, and says nothing if that fails. */
    fun appOpened(context: Context) {
        if (opened || !possible(context)) return
        opened = true
        UpdateCheck.schedule(context)
        look(context.applicationContext, byUser = false)
    }

    fun check(context: Context) = look(context.applicationContext, byUser = true)

    private fun look(app: Context, byUser: Boolean) {
        asked = byUser || asked && work?.isActive == true
        if (work?.isActive == true) return
        current.value = UpdateState.Checking
        work = scope.launch {
            current.value = try {
                fetch(app)?.let { UpdateState.Found(it) } ?: UpdateState.Newest
            } catch (e: IOException) {
                Log.i(TAG, "check failed: ${e.javaClass.simpleName}")
                if (asked) UpdateState.CheckFailed() else UpdateState.Unknown
            }
        }
    }

    /** The newest version, or null if the installed one is. */
    suspend fun fetch(context: Context): Release? = withContext(Dispatchers.IO) {
        val connection = open("$REPOSITORY/releases/latest/download/veloride-update.json")
        try {
            val text = connection.inputStream.use { String(it.readNBytes(MOST_MANIFEST)) }
            val found = release(text) ?: throw IOException("no manifest")
            found.takeIf { it.code > installed(context).longVersionCode }
        } finally {
            connection.disconnect()
        }
    }

    /** What the background check has found, for the next time the app is looked at. */
    fun found(release: Release) {
        if (work?.isActive != true && current.value !is UpdateState.Installing && newer?.code != release.code) current.value = UpdateState.Found(release)
    }

    /** The user has seen to it that this app may install packages. */
    fun install(context: Context) {
        val app = context.applicationContext
        val release = (current.value as? UpdateState.Found)?.release ?: return
        if (work?.isActive == true) return
        work = scope.launch {
            current.value = UpdateState.Loading(release, 0)
            try {
                val file = load(app, release)
                current.value = UpdateState.Installing(release)
                withContext(Dispatchers.IO) { hand(app, file) }
            } catch (e: Untrusted) {
                Log.w(TAG, "refused: ${e.message}")
                current.value = UpdateState.Found(release, R.string.update_untrusted)
            } catch (e: IOException) {
                Log.i(TAG, "download failed: ${e.javaClass.simpleName}")
                current.value = UpdateState.Found(release, R.string.update_failed)
            }
        }
    }

    /** [id]: the package session that came to nothing, if there was one. */
    fun notInstalled(problem: Int?, id: Int = session) {
        if (id != session) return
        val release = newer ?: return
        current.value = UpdateState.Found(release, problem)
    }

    private suspend fun load(app: Context, release: Release): File = withContext(Dispatchers.IO) {
        val dir = File(app.cacheDir, "updates")
        dir.deleteRecursively()
        if (!dir.mkdirs()) throw IOException("no place for the file")
        val file = File(dir, "veloride.apk")
        val connection = open(release.url)
        try {
            val size = connection.contentLengthLong
            var shown = 0
            connection.inputStream.use { input -> file.outputStream().use { output ->
                copyChecked(input, output, release.sha256, MOST_APK) { read ->
                    ensureActive()
                    val percent = if (size > 0) (read * 100 / size).toInt().coerceAtMost(100) else 0
                    if (percent > shown) {
                        shown = percent
                        current.value = UpdateState.Loading(release, percent)
                    }
                }
            } }
        } finally {
            connection.disconnect()
        }
        val own = installed(app)
        val new = app.packageManager.getPackageArchiveInfo(file.path, signedFile) ?: throw Untrusted("not a package")
        if (new.packageName != own.packageName || new.longVersionCode != release.code || new.longVersionCode <= own.longVersionCode)
            throw Untrusted("another app or version")
        if (signers(new).isEmpty() || signers(new) != signers(own)) throw Untrusted("another signature")
        file
    }

    /** Gives [file] to Android, which checks the signature again and may ask the user. The result comes to [InstallResult]. */
    private fun hand(app: Context, file: File) {
        val installer = app.packageManager.packageInstaller
        val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        })
        session = id
        // A question of Android's that was left open is out of date now.
        for (old in installer.mySessions) if (old.sessionId != id) installer.abandonSession(old.sessionId)
        var handed = false
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { output ->
                    file.inputStream().use { it.copyTo(output) }
                    session.fsync(output)
                }
                // Android adds the result to this intent.
                session.commit(PendingIntent.getBroadcast(app, 0, Intent(app, InstallResult::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE).intentSender)
                handed = true
            }
        } finally {
            if (!handed) installer.abandonSession(id)
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 15_000
        useCaches = false
        setRequestProperty("Accept-Encoding", "identity")
    }

    private val signed = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
    /** By its published source, Android 13 reads the certificates of a file only when asked in the old way too. */
    @Suppress("DEPRECATION")
    private val signedFile = PackageManager.PackageInfoFlags.of((PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES).toLong())
    private fun installed(context: Context) = context.packageManager.getPackageInfo(context.packageName, signed)
    private fun signers(info: PackageInfo) = info.signingInfo?.apkContentsSigners.orEmpty().toSet()

    private const val TAG = "Updates"
    private const val MOST_MANIFEST = 64 * 1024
    private const val MOST_APK = 200L * 1024 * 1024
}

/** What became of the package that was handed to Android. After a success this process no longer exists. */
class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val question = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) ?: return Updates.notInstalled(R.string.update_failed, id)
                context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                // Android says nothing when its question is left without an answer, so the button must be back by then.
                Updates.notInstalled(null, id)
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updates.notInstalled(null, id)
            else -> Updates.notInstalled(R.string.update_refused, id)
        }
    }
}

/** Looks for a newer version while the app is closed, and tells about each one once. */
@SuppressLint("SpecifyJobSchedulerIdRange") // The app has no other job.
class UpdateCheck : JobService() {
    private val scope = MainScope()

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            // The app's only job also puts away old recordings.
            Recordings.clean(this@UpdateCheck).join()
            val found = try { Updates.fetch(this@UpdateCheck) } catch (_: IOException) { null }
            if (found != null) {
                Updates.found(found)
                tell(found)
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        scope.coroutineContext.cancelChildren()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun tell(release: Release) {
        val told = getSharedPreferences("updates", MODE_PRIVATE)
        // During a request it would be in the way, and with the app open Home shows it: the next check comes.
        if (told.getLong("told", 0) >= release.code || Ride.active || MainActivity.open ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.updates), NotificationManager.IMPORTANCE_DEFAULT))
        manager.notify(NOTE, Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.notification_cursor)
            .setContentTitle(getString(R.string.update_title, release.version)).setContentText(getString(R.string.update_tap))
            .setContentIntent(PendingIntent.getActivity(this, 1, MainActivity.updates(this), PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true).build())
        told.edit().putLong("told", release.code).apply()
    }

    companion object {
        private const val CHANNEL = "updates"
        private const val NOTE = 3
        private const val JOB = 1

        internal fun schedule(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (jobs.getPendingJob(JOB) != null) return
            jobs.schedule(JobInfo.Builder(JOB, ComponentName(context, UpdateCheck::class.java))
                .setPeriodic(12 * 60 * 60 * 1000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
        }

        internal fun forget(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(NOTE)
    }
}
