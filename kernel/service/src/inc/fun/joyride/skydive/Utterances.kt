package inc.`fun`.joyride.skydive

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Cuts the sound of the microphone into utterances. Speech recognition makes up words for silence and
 * for a steady hum, so only sound that stands out from the room and ends again is passed on.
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

    /** Takes [FRAME] samples, which the caller no longer changes. The whole utterance once it has ended, else null. */
    fun add(frame: ShortArray): ShortArray? {
        val level = level(frame)
        if (++heard <= ROOM) {
            // The room as it is when listening begins.
            floor += (level - floor) / heard
            keep(frame)
            return null
        }
        val stands = level > maxOf(LEAST, floor * ABOVE)
        floor += (level - floor) * if (level < floor) .2 else if (taken.isEmpty()) .02 else .004
        if (taken.isEmpty()) {
            keep(frame)
            loudInRow = if (stands) loudInRow + 1 else 0
            if (loudInRow < BEGIN) return null
            taken += before
            before.clear()
            loud = loudInRow
            loudSum = level * loud
            return null
        }
        taken += frame
        if (stands) {
            loud++
            loudSum += level
            quiet = 0
            quietSum = 0.0
        } else {
            quiet++
            quietSum += level
        }
        if (quiet < END && taken.size < LONGEST) return null
        // A hum ends only because the room has got used to it: its end is as loud as the rest. Long before the
        // longest utterance, so whoever is loud then is still speaking.
        val speech = loud >= FEWEST && (quiet == 0 || loudSum / loud >= 2 * quietSum / quiet)
        val all = if (speech) ShortArray(taken.size * FRAME).also { all ->
            taken.forEachIndexed { i, part -> part.copyInto(all, i * FRAME) }
        } else null
        taken.clear()
        loudInRow = 0
        quiet = 0
        quietSum = 0.0
        return all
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
        private const val LONGEST = 500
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
