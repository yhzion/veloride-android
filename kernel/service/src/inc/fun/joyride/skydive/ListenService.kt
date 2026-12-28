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
import android.content.res.Configuration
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
    private var capture: SharedScreen? = null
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
            STOP -> if (mine != 0 && mine == session && mine == Ride.number) { Ride.end(); stopSelf(startId) }
            MUTE -> if (mine == session && mine == Ride.number) silence()
            UNMUTE -> if (mine == session && mine == Ride.number && capture != null && recorder == null && !listen())
                Ride.end(getString(R.string.ended_microphone))
            else -> {
                val consent = intent?.getParcelableExtra(CONSENT, Intent::class.java)
                if (mine == 0 || mine != Ride.number || consent == null) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                if (session == mine && capture?.isOpen() == true) return START_NOT_STICKY
                silence()
                capture?.close()
                capture = null
                session = mine
                try {
                    startForeground(NOTE, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
                    val screen = SharedScreen.open(this, consent) {
                        if (mine == Ride.number) Ride.end(getString(R.string.share_ended))
                    }
                    capture = screen
                    if (!Ride.muted && !listen()) Ride.end(getString(R.string.ended_microphone))
                    else Ride.shared(mine, screen)
                    if (mine != Ride.number) screen.close()
                    else if (Ride.screen !== screen) { screen.close(); stopSelf(startId) }
                } catch (_: RuntimeException) {
                    if (mine == Ride.number) Ride.end(getString(R.string.share_failed))
                    stopSelf(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        capture?.updateDisplaySize()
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
        val echo = enabledEffect { AcousticEchoCanceler.create(source.audioSessionId) }
        val noise = enabledEffect { NoiseSuppressor.create(source.audioSessionId) }
        Log.i("Ride", "echo cancellation ${if (echo != null) "on" else "not available"}")
        try {
            source.startRecording()
        } catch (_: RuntimeException) {
            echo?.release()
            noise?.release()
            source.release()
            return false
        }
        if (source.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            echo?.release()
            noise?.release()
            source.release()
            return false
        }
        recorder = source
        Thread({
            try { read(source, echo) } finally {
                echo?.release()
                noise?.release()
                source.release()
            }
        }, "Listen").start()
        return true
    }

    private fun enabledEffect(create: () -> AudioEffect?): AudioEffect? {
        val effect = try { create() } catch (_: RuntimeException) { null } ?: return null
        if (runCatching { effect.enabled || (effect.setEnabled(true) == AudioEffect.SUCCESS && effect.enabled) }.getOrDefault(false)) return effect
        effect.release()
        return null
    }

    private fun read(source: AudioRecord, echo: AudioEffect?) {
        val audio = getSystemService(AudioManager::class.java)
        val input = VoiceInput()
        var warned = false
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
            val blocked = echo?.enabled != true && audio.isMusicActive
            input.setBlocked(blocked)
            if (!blocked) warned = false
            if (blocked && !warned && !Ride.connecting) {
                warned = true
                main.post { if (recorder === source && !Ride.muted) Ride.echoUnavailable() }
            }
            input.add(frame)?.let { sound -> main.post {
                if (recorder === source && !Ride.muted && (echo?.enabled == true || !audio.isMusicActive)) Ride.heard(sound)
            } }
        }
    }

    private fun note(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.listening_channel), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, session, Intent(this, javaClass).setAction(STOP)
            .putExtra(SESSION, session), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.notification_cursor)
            .setContentTitle(getString(R.string.session_active)).setContentText(getString(R.string.listening_stop))
            .setContentIntent(stop).setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE).build()
    }

    override fun onDestroy() {
        silence()
        capture?.close()
        capture = null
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
        const val CONSENT = "screen consent"
        const val MUTE = "mute"
        const val UNMUTE = "unmute"
        private const val STOP = "stop"
        private const val CHANNEL = "listening"
        private const val NOTE = 1
    }
}
