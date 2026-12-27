package inc.`fun`.joyride.skydive

import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * What was heard, and why each step was taken, to explain afterwards what went wrong. It holds words and screens, so it
 * never goes into Android's log: it stays in [folder], the app's own, and only the interface for other programs reads it.
 */
internal class Record(folder: File, private val most: Long = 1_000_000) {
    private val now = File(folder, "record.jsonl")
    private val before = File(folder, "record.old.jsonl")

    fun add(what: String, vararg details: Pair<String, Any?>) = synchronized(Record) {
        val line = JSONObject().put("at", System.currentTimeMillis()).put("what", what)
        for ((name, value) in details) if (value != null) line.put(name, value)
        try {
            if (now.length() > most) now.renameTo(before)
            now.appendText("$line\n")
        } catch (_: IOException) {
            // A full disk must not end a request.
        }
    }

    /** Up to [length] characters, which end [skip] characters before the latest. */
    fun read(length: Int, skip: Int = 0): String = synchronized(Record) {
        listOf(before, now).filter(File::exists).joinToString("") { it.readText() }.dropLast(skip).takeLast(length)
    }

    fun clear() = synchronized(Record) {
        now.delete()
        before.delete()
    }

    private companion object
}
