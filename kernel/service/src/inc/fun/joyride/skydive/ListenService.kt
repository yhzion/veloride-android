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
import inc.`fun`.joyride.Told
import inc.`fun`.joyride.atOnce

/** Both an initial start and an unmute need this same live, unmuted voice session. */
internal fun microphoneAllowed(mine: Int, service: Int, ride: Int, voice: Boolean, muted: Boolean) =
    voice && !muted && mine != 0 && mine == ride && mine == service

internal fun projectionAllowed(mine: Int, ride: Int, voiceStart: Boolean, voice: Boolean, awaitingText: Boolean) =
    mine != 0 && mine == ride && voiceStart == voice && (voice || awaitingText)

/** Holds the microphone while a voice session lasts, unless he mutes it, and shows that it does. */
class ListenService : Service() {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var recorder: AudioRecord? = null
    /** The session this service is for, so that its end ends no other. */
    private var session = 0
    private var capture: SharedScreen? = null
    private val locked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = Ride.end(Told.ENDED_LOCKED)
    }
    /** Android silences this app when another one, such as a call, takes the microphone. */
    private val taken = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
            if (session != Ride.number || !Ride.voice) return
            val own = recorder?.audioSessionId ?: return
            if (configs.any { it.clientAudioSessionId == own && it.isClientSilenced }) Ride.end(Told.ENDED_TAKEN)
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        registerReceiver(locked, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val mine = intent?.getIntExtra(SESSION, 0) ?: 0
        when (intent?.action) {
            STOP -> if (mine != 0 && mine == session && mine == Ride.number) { Ride.end(); stopSelf(startId) }
            MUTE -> if (Ride.voice && mine == session && mine == Ride.number && Ride.muted) silence()
            UNMUTE -> if (microphoneAllowed(mine, session, Ride.number, Ride.voice, Ride.muted) &&
                capture?.isOpen() == true && recorder == null && !listen(mine))
                Ride.end(Told.ENDED_MICROPHONE)
            null, TEXT -> {
                val consent = intent?.getParcelableExtra(CONSENT, Intent::class.java)
                val voice = intent?.action == null
                if (consent == null || !projectionAllowed(mine, Ride.number, voice, Ride.voice, Ride.awaitingText(mine))) {
                    if (session == 0 || session != Ride.number) stopSelf(startId)
                    return START_NOT_STICKY
                }
                if (session == mine && capture?.isOpen() == true) return START_NOT_STICKY
                silence()
                capture?.close()
                capture = null
                session = mine
                try {
                    val projection = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    startForeground(NOTE, note(voice), if (voice) projection or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else projection)
                    if (voice) {
                        getSystemService(AudioManager::class.java).registerAudioRecordingCallback(taken, main)
                        voiceService = this
                    }
                    val screen = SharedScreen.open(this, consent) {
                        if (mine == Ride.number) Ride.end(Told.SHARE_ENDED)
                    }
                    capture = screen
                    if (voice && !Ride.muted && !listen(mine)) Ride.end(Told.ENDED_MICROPHONE)
                    else Ride.shared(mine, screen)
                    if (mine != Ride.number) screen.close()
                    else if (Ride.screen !== screen) { screen.close(); stopSelf(startId) }
                } catch (_: RuntimeException) {
                    if (mine == Ride.number) Ride.shareFailed()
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
    private fun listen(mine: Int): Boolean {
        if (!microphoneAllowed(mine, session, Ride.number, Ride.voice, Ride.muted)) return false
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
            try { read(source, echo, mine) } finally {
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

    private fun read(source: AudioRecord, echo: AudioEffect?, mine: Int) {
        val audio = getSystemService(AudioManager::class.java)
        val input = VoiceInput()
        val queue = SpeechQueue()
        val deliver = Runnable {
            while (true) {
                val event = queue.take() ?: break
                // Of a recorder or a session that is gone, nothing counts any more.
                if (recorder !== source || mine != Ride.number) continue
                if (event is Speech.Abort || event is Speech.Reset ||
                    !Ride.muted && (echo?.enabled == true || !audio.isMusicActive)) Ride.speech(event)
                // What cannot be passed on must not leave anything held.
                else if (event !is Speech.Partial) Ride.speech(Speech.Reset())
            }
        }
        var warned = false
        while (recorder === source) {
            val frame = ShortArray(Utterances.FRAME)
            var filled = 0
            while (filled < frame.size) {
                val n = source.read(frame, filled, frame.size - filled)
                if (n <= 0) {
                    main.post { if (recorder === source) Ride.end(Told.ENDED_MICROPHONE) }
                    return
                }
                filled += n
            }
            val blocked = echo?.enabled != true && audio.isMusicActive
            input.setBlocked(blocked)
            input.feed(frame) { if (queue.add(it)) main.post(deliver) }
            if (!blocked) warned = false
            if (blocked && !warned && !Ride.connecting) {
                warned = true
                main.post { if (recorder === source && !Ride.muted) Ride.echoUnavailable() }
            }
        }
    }

    private fun note(voice: Boolean): Notification {
        val channel = if (voice) CHANNEL else TEXT
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, if (voice) atOnce(Told.LISTENING_CHANNEL) else "Text tasks", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, session, Intent(this, javaClass).setAction(STOP)
            .putExtra(SESSION, session), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, channel).setSmallIcon(R.drawable.notification_cursor)
            .setContentTitle(if (voice) atOnce(Told.SESSION_ACTIVE) else "Veloride text session active")
            .setContentText(if (voice) atOnce(Told.LISTENING_STOP) else "Tap to stop this session.")
            .setContentIntent(stop).setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE).build()
    }

    override fun onDestroy() {
        silence()
        capture?.close()
        capture = null
        releaseMicrophone(session)
        unregisterReceiver(locked)
        // Ends the session only while it is still this service's: a newer one has its own.
        if (session != 0 && session == Ride.number) Ride.end()
        super.onDestroy()
    }

    /** The reading thread releases the recorder and its effects once its last read has returned. */
    private fun silence() {
        val source = recorder ?: return
        recorder = null
        if (source.recordingState == AudioRecord.RECORDSTATE_RECORDING) source.stop()
    }

    companion object {
        private var voiceService: ListenService? = null

        /** Stop now, not at asynchronous service destruction, which can race the next projection-only start. */
        internal fun releaseMicrophone(mine: Int) {
            val service = voiceService?.takeIf { it.session == mine } ?: return
            voiceService = null
            service.silence()
            service.getSystemService(AudioManager::class.java).unregisterAudioRecordingCallback(service.taken)
        }

        internal const val TEXT = "text task"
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
