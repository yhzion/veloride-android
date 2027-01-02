package inc.`fun`.joyride.skydive

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

/**
 * Cuts the sound of the microphone into utterances. Speech recognition makes up words for silence and
 * for a steady hum, so only sound that stands out from the room and ends again counts as one.
 */
internal class Utterances {
    private val before = ArrayDeque<ShortArray>()
    private val taken = mutableListOf<ShortArray>()
    private var heard = 0
    private var floor = 0.0
    private var loudInRow = 0
    private var loud = 0
    private var loudSum = 0.0
    private var quiet = 0
    private var quietSum = 0.0
    /** Frames since anything stood out. */
    private var still = 0
    /**
     * [feed] cut the longest utterance and he has not stopped since: what follows is no utterance of its own,
     * and none of it is kept.
     */
    private var cut = false
    /** The number of the utterance [feed] has announced and not yet ended, else 0. */
    var announced = 0L
        private set
    /** Frames since the voice began, and how many there were at the latest partial, 0 before the first. */
    private var length = 0
    private var sent = 0
    /** Something stood out since the latest partial. */
    private var fresh = false
    /** The levels of the frames that stood out, since the first of them. */
    private val envelope = mutableListOf<Double>()
    /** It dropped well away and came back. */
    private var broken = false

    /** A fresh start after the microphone was blocked. A cut utterance is still not over: nothing was heard of its end. */
    fun restarted() = Utterances().also {
        if (cut) {
            it.cut = true
            it.floor = floor
            it.heard = ROOM
        }
    }

    /** Takes [FRAME] samples, which the caller no longer changes. The whole utterance once it has ended, else null. */
    fun add(frame: ShortArray): ShortArray? = hear(frame, null)

    /** [add] for live use: tells [emit] what becomes of an utterance from the time it is being spoken. */
    fun feed(frame: ShortArray, emit: (Speech) -> Unit) {
        hear(frame, emit)
    }

    private fun hear(frame: ShortArray, emit: ((Speech) -> Unit)?): ShortArray? {
        val level = level(frame)
        if (++heard <= ROOM) {
            // The room as it is when listening begins.
            floor += (level - floor) / heard
            keep(frame)
            return null
        }
        val stands = level > maxOf(LEAST, floor * ABOVE)
        // A cut tail is still speech: the room is not learnt from it any faster than from an utterance.
        floor += (level - floor) * if (level < floor) .2 else if (taken.isEmpty() && !cut) .02 else .004
        still = if (stands) 0 else still + 1
        if (cut) {
            if (stands) before.clear() else keep(frame)
            if (still >= END) cut = false
            return null
        }
        if (taken.isEmpty()) {
            keep(frame)
            loudInRow = if (stands) loudInRow + 1 else 0
            if (stands) envelope += level else envelope.clear()
            if (loudInRow < BEGIN) return null
            taken += before
            before.clear()
            loud = loudInRow
            loudSum = level * loud
            length = loud
            sent = 0
            fresh = true
            broken = false
            return null
        }
        taken += frame
        length++
        if (stands) {
            // Against the pause, so that a hum which barely stops standing out does not count.
            if (quiet > 0 && level >= CHANGES * quietSum / quiet) broken = true
            envelope += level
            loud++
            loudSum += level
            quiet = 0
            quietSum = 0.0
            fresh = true
        } else {
            quiet++
            quietSum += level
        }
        if (emit != null && announced == 0L && loud >= FEWEST) {
            announced = ids.incrementAndGet()
            emit(Speech.Onset(announced))
        }
        if (quiet < END && taken.size < LONGEST) {
            if (emit != null && announced != 0L && partialDue()) {
                sent = length
                fresh = false
                emit(Speech.Partial(announced, joined()))
            }
            return null
        }
        val forced = quiet < END
        // A hum ends only because the room has got used to it: its end is as loud as the rest. Long before the
        // longest utterance, so whoever is loud then is still speaking. Live, a short burst of hum is not sent either.
        val speech = loud >= FEWEST && (quiet == 0 || loudSum / loud >= 2 * quietSum / quiet) &&
            (emit == null || changes())
        val all = if (speech) joined() else null
        taken.clear()
        envelope.clear()
        loudInRow = 0
        quiet = 0
        quietSum = 0.0
        if (emit != null && announced != 0L) {
            val id = announced
            announced = 0
            emit(if (all != null) Speech.Final(id, all, forced) else Speech.Abort(id))
        }
        cut = forced && emit != null
        return all
    }

    /** A voice keeps changing, a hum does not. The ends of a longer sound may fill only part of their frames. */
    private fun changes(): Boolean {
        if (broken) return true
        val inner = if (envelope.size > EDGED) envelope.subList(1, envelope.size - 1) else envelope
        return inner.max() >= CHANGES * inner.min()
    }

    /** One while he is still in his first words, then now and again, and one as soon as he pauses. */
    private fun partialDue(): Boolean {
        // A steady sound may be loud and yet no speech: none of it goes out before it has changed.
        if (!fresh || taken.size > PREVIEWED || !changes()) return false
        if (quiet >= PAUSE) return sent == 0 || length - sent >= APART
        return length >= if (sent == 0) FIRST else sent + EVERY
    }

    private fun joined() = ShortArray(taken.size * FRAME).also { all ->
        taken.forEachIndexed { i, part -> part.copyInto(all, i * FRAME) }
    }

    private fun keep(frame: ShortArray) {
        before += frame
        if (before.size > LEAD) before.removeFirst()
    }

    private fun level(frame: ShortArray): Double {
        var sum = 0.0
        for (s in frame) sum += s.toDouble() * s
        return sqrt(sum / frame.size) / 32768
    }

    companion object {
        const val RATE = 16_000
        /** 40 ms. All lengths below are in frames. */
        const val FRAME = RATE / 25
        private const val ROOM = 5
        /** A quiet first syllable may come well before the sound that is sure to be speech. */
        private const val LEAD = 15
        private const val BEGIN = 3
        private const val FEWEST = 4
        private const val END = 13
        /** The silence after which an utterance is over. */
        const val SILENCE_MS = END * FRAME * 1000L / RATE
        private const val LONGEST = 500
        private const val FIRST = 14
        private const val EVERY = 15
        private const val PAUSE = 6
        /** The least between a partial and the one for a pause. */
        private const val APART = 8
        /** A longer clip is not copied and sent over and over: only its end counts. */
        private const val PREVIEWED = 250
        private const val CHANGES = 1.5
        /** With more frames than this, the first and last can be left out of the envelope. */
        private const val EDGED = 7
        /** Numbers are not used again, whichever recording an utterance is from. */
        private val ids = AtomicLong()
        /** The recognition source of Android is quiet: normal speech may stay below 0.01. */
        private const val LEAST = .002
        private const val ABOVE = 3
    }
}

/** [samples] as a WAV file: 16 kHz, mono, 16 bit. */
internal fun wav(samples: ShortArray): ByteArray {
    val size = samples.size * 2
    val out = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
    out.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
        .putShort(1).putShort(1).putInt(Utterances.RATE).putInt(Utterances.RATE * 2).putShort(2).putShort(16)
        .put("data".toByteArray()).putInt(size)
    out.asShortBuffer().put(samples)
    return out.array()
}
