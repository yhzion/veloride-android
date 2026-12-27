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
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import inc.`fun`.joyride.R

/** Holds the microphone while a voice session lasts, unless he mutes it, and shows that it does. */
class ListenService : Service() {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var recorder: AudioRecord? = null
    /** The session this service is for, so that its end ends no other. */
    private var session = 0
    private val locked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = Ride.end(getString(R.string.ended_locked))
    }
    /** Android silences this app when another one, such as a call, takes the microphone. */
    private val taken = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
            val own = recorder?.audioSessionId ?: return
            if (configs.any { it.clientAudioSessionId == own && it.isClientSilenced }) Ride.end(getString(R.string.ended_taken))
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        registerReceiver(locked, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
        getSystemService(AudioManager::class.java).registerAudioRecordingCallback(taken, main)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val mine = intent?.getIntExtra(SESSION, 0) ?: 0
        when (intent?.action) {
            STOP -> {
                Ride.end()
                stopSelf()
            }
            MUTE -> if (mine == Ride.number) silence()
            UNMUTE -> if (mine == Ride.number && recorder == null && !listen()) Ride.end(getString(R.string.ended_microphone))
            else -> {
                startForeground(NOTE, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                session = mine
                // Stopped before Android got round to starting this.
                if (mine != Ride.number) stopSelf()
                else if (recorder == null && !Ride.muted && !listen()) Ride.end(getString(R.string.ended_microphone))
            }
        }
        return START_NOT_STICKY
    }

    /** Set up like a call, so that Android takes the phone's own loudspeaker out of what the microphone hears. */
    @SuppressLint("MissingPermission")
    private fun listen(): Boolean {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        val least = AudioRecord.getMinBufferSize(Utterances.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val source = try {
            AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(Utterances.RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(least, Utterances.FRAME * 2 * 10))
                // Otherwise the app he is using could not listen itself.
                .setPrivacySensitive(false).build()
        } catch (_: UnsupportedOperationException) {
            return false
        }
        if (source.state != AudioRecord.STATE_INITIALIZED) {
            source.release()
            return false
        }
        val echo = AcousticEchoCanceler.create(source.audioSessionId)
        val effects = listOfNotNull(echo, NoiseSuppressor.create(source.audioSessionId)).onEach { it.enabled = true }
        Log.i("Ride", "echo cancellation ${if (echo?.enabled == true) "on" else "not available"}")
        recorder = source
        source.startRecording()
        Thread({
            try { read(source) } finally { effects.forEach(AudioEffect::release) }
        }, "Listen").start()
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
                        main.post { if (recorder === source) Ride.end(getString(R.string.ended_microphone)) }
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
            .setContentTitle(getString(R.string.session_active)).setContentText(getString(R.string.listening_stop))
            .setContentIntent(stop).setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE).build()
    }

    override fun onDestroy() {
        silence()
        getSystemService(AudioManager::class.java).unregisterAudioRecordingCallback(taken)
        unregisterReceiver(locked)
        // Ends the session only while it is still this service's: a newer one has its own.
        if (session == Ride.number) Ride.end()
        super.onDestroy()
    }

    /** The reading thread releases the recorder and its effects once its last read has returned. */
    private fun silence() {
        val source = recorder ?: return
        recorder = null
        if (source.recordingState == AudioRecord.RECORDSTATE_RECORDING) source.stop()
    }

    companion object {
        /** The number of the session an order is for. */
        const val SESSION = "session"
        const val MUTE = "mute"
        const val UNMUTE = "unmute"
        private const val STOP = "stop"
        private const val CHANNEL = "listening"
        private const val NOTE = 1
    }
}
