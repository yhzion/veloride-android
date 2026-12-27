package inc.`fun`.joyride.skydive

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import inc.`fun`.joyride.R

/** Holds the microphone while a voice session lasts, and shows that it does. */
class ListenService : Service() {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var recorder: AudioRecord? = null
    private val locked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = Ride.end()
    }
    /** Android silences this app when another one, such as a call, takes the microphone. */
    private val taken = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
            val own = recorder?.audioSessionId ?: return
            if (configs.any { it.clientAudioSessionId == own && it.isClientSilenced }) Ride.end()
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        registerReceiver(locked, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
        getSystemService(AudioManager::class.java).registerAudioRecordingCallback(taken, main)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            Ride.end()
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTE, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        // Stopped before Android got round to starting this.
        if (!Ride.voice) stopSelf() else if (recorder == null && !listen()) Ride.end()
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun listen(): Boolean {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        val least = AudioRecord.getMinBufferSize(Utterances.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val source = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, Utterances.RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(least, Utterances.FRAME * 2 * 10))
        if (source.state != AudioRecord.STATE_INITIALIZED) {
            source.release()
            return false
        }
        recorder = source
        source.startRecording()
        Thread({ read(source) }, "Listen").start()
        return true
    }

    private fun read(source: AudioRecord) {
        val utterances = Utterances()
        try {
            while (recorder === source) {
                val frame = ShortArray(Utterances.FRAME)
                var filled = 0
                while (filled < frame.size) {
                    val n = source.read(frame, filled, frame.size - filled)
                    if (n <= 0) {
                        main.post { if (recorder === source) Ride.end() }
                        return
                    }
                    filled += n
                }
                utterances.add(frame)?.let { sound -> main.post { if (recorder === source) Ride.heard(sound) } }
            }
        } finally {
            source.release()
        }
    }

    private fun note(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.listening_channel), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.notification_cursor)
            .setContentTitle(getString(R.string.listening)).setContentText(getString(R.string.listening_stop))
            .setContentIntent(stop).setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE).build()
    }

    override fun onDestroy() {
        // The reading thread releases the recorder once its last read has returned.
        val source = recorder
        recorder = null
        if (source?.recordingState == AudioRecord.RECORDSTATE_RECORDING) source.stop()
        getSystemService(AudioManager::class.java).unregisterAudioRecordingCallback(taken)
        unregisterReceiver(locked)
        Ride.end()
        super.onDestroy()
    }

    private companion object {
        const val STOP = "stop"
        const val CHANNEL = "listening"
        const val NOTE = 1
    }
}
