package inc.`fun`.joyride.skydive

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.math.BigInteger
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Starts the checks of one trace. What it returns ends them: it runs the closing check, then calls done once. */
internal typealias Checks = (spoil: (reason: String) -> Unit) -> ((done: () -> Unit) -> Unit)

private const val AGE_MS = 7 * 24 * 60 * 60 * 1000L
private const val RUN = 1024
private val SPOILS = setOf("password", "unchecked", "credential")
private val RESULT = arrayOf("did", "refused", "error", "unseen", "checked", "package", "look", "ms")
private val RECORDING = Regex("\\d+-\\d+")

/**
 * Keeps what requests sent and did, to send it again. One per process, off until [on]. [open] returns a
 * Trace held once: give it [Trace.server], then [Trace.call], [Trace.action], [Trace.taken], [Trace.outcome];
 * [Trace.link] it to a request it may be about; [Trace.hold] per further job and [Trace.release] by each.
 * While its request is carried out, [Trace.film] films the screen until [Trace.cut], for people to look at.
 * A running request stays in memory. It ends as <group>-<n>.json and, if every check of its group was
 * clean, <group>-<n>.zip. Menu and export: [list], [zip], [size], [failure], [deleteAll] (also the word
 * record). [clean] runs when the control service connects and in the update job.
 */
internal class Replay(
    private val folder: File,
    private val version: String,
    private val checks: Checks,
    private val words: Record,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxBytes: Long = 2_000_000_000,
    private val maxTrace: Long = minOf(64L shl 20, Runtime.getRuntime().maxMemory() / 4),
    background: () -> Executor = { Executors.newSingleThreadExecutor { Thread(it, "replay").apply { isDaemon = true } } },
    /** Called before each change of a file, where a failing disk shows. */
    private val changing: (File) -> Unit = {},
    /** Makes the videos; without one there are none. */
    private val camera: Camera? = null,
) {
    /** Turning it off also drops whatever is not published yet, also while it is written. Never waits for the disk. */
    @Volatile var on = false
        set(value) {
            field = value
            if (!value) forsake()
        }
    @Volatile var failure: String? = null
        private set
    /** Traces and groups are touched on this thread only; files only while holding the store's lock. */
    private val worker by lazy(background)
    private val lastGroup = AtomicLong()
    private val epoch = AtomicInteger()
    /** The videos of traces that have not ended, and the one that may still take frames: there is one encoder. */
    private val videos = ConcurrentHashMap.newKeySet<Video>()
    private val filming = AtomicReference<Video?>()
    /** Recordings revoked by this process: [zip] refuses them also when the disk won't let go of them. */
    private val revoked = HashSet<String>()

    private fun forsake() {
        epoch.incrementAndGet()
        videos.forEach { it.drop() }
    }

    /** Linked requests: what spoils one spoils all of them. */
    private class Group(val id: Long) {
        var parent: Group? = null
        var reason: String? = null
        var count = 0
        val open = HashSet<Trace>()
        val kept = ArrayList<String>()
        fun root(): Group = parent?.root() ?: this
    }

    fun open(): Trace? {
        // Read before anything else: whatever drops recordings from here on drops this one too.
        val born = epoch.get()
        if (!on) return null
        val id = lastGroup.updateAndGet { maxOf(clock(), it + 1) }
        // Not when switched off, even if on again, or all was deleted meanwhile.
        return if (on && born == epoch.get()) Trace(id, born) else null
    }

    /** Every finished recording, oldest first: its name and its JSON. */
    @Synchronized fun list(): List<Pair<String, String>> = recordings().map { it.first to it.second.toString() }

    /** The content of a recording that was kept; null for any other name. */
    @Synchronized fun zip(name: String): File? =
        if (RECORDING.matches(name) && name !in revoked && read(name)?.optBoolean("kept") == true)
            file("$name.zip").takeIf { it.isFile } else null

    @Synchronized fun size(): Long = folder.listFiles().orEmpty().sumOf { it.length() }

    /** Also drops every running trace: none of them writes anything afterwards. */
    @Synchronized fun deleteAll() {
        forsake()
        failure = null
        words.clear()
        // A description goes before its ZIP, which start-up then removes if this is cut short.
        folder.listFiles()?.sortedBy { it.name }?.forEach { attempt { delete(it) } }
        if (folder.exists()) attempt { delete(folder) }
    }

    /** What start-up owes to a crash, then both limits. */
    @Synchronized fun clean() {
        val files = folder.listFiles() ?: return
        for (file in files) if (file.name.endsWith(".part")) attempt { delete(file) }
        val all = recordings()
        // A spoiled group may have been left half rewritten, or a revocation cut short before its marker.
        val spoiled = HashMap<String, String>()
        for ((name, about) in all) {
            val group = name.substringBefore('-')
            if (!about.optBoolean("kept")) about.optString("reason").takeIf { it in SPOILS }?.let { spoiled[group] = it }
            // Kept, yet without its content. Why, nothing tells any more.
            else if (!file("$name.zip").isFile) spoiled.getOrPut(group) { "unchecked" }
        }
        for ((name, about) in all) if (about.optBoolean("kept")) spoiled[name.substringBefore('-')]?.let { revoke(name, it) }
        for (file in files) if (file.name.endsWith(".zip") && file.exists() &&
            read(file.name.removeSuffix(".zip"))?.optBoolean("kept") != true) attempt { delete(file) }
        attempt { room(0) }
    }

    private inline fun attempt(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            failure = e.message ?: e.javaClass.simpleName
        }
    }

    private fun post(block: () -> Unit) = worker.execute { attempt(block) }

    private fun file(name: String) = File(folder, name)

    private fun read(name: String): JSONObject? = try {
        JSONObject(file("$name.json").readText())
    } catch (_: Exception) {
        null
    }

    private fun recordings(): List<Pair<String, JSONObject>> = folder.list().orEmpty().filter { it.endsWith(".json") }
        .mapNotNull { val name = it.removeSuffix(".json"); read(name)?.let { about -> name to about } }
        .sortedWith(compareBy({ it.second.optLong("at") }, { it.first }))

    private fun delete(file: File) {
        changing(file)
        if (!file.delete() && file.exists()) throw IOException("Couldn't delete ${file.name}")
    }

    /** A file appears under its name only when it is complete. False, and no file, once it is not [wanted]. */
    private fun put(name: String, wanted: () -> Boolean = { true }, content: (OutputStream) -> Unit): Boolean {
        val part = file("$name.part")
        val target = file(name)
        try {
            changing(part)
            if (!wanted()) return false
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Couldn't make the recordings folder")
            FileOutputStream(part).use(content)
            changing(target)
            if (!wanted()) return false
            if (!part.renameTo(target)) throw IOException("Couldn't rename ${part.name}")
            // Switched off during the rename. Readers wait for the store's lock, so none has seen it.
            if (!wanted()) {
                delete(target)
                return false
            }
            return true
        } finally {
            if (part.exists()) attempt { delete(part) }
        }
    }

    /**
     * Makes room before [need] bytes are written: what is too old goes, then the oldest, if that can make enough.
     * Nothing more goes once it is not [wanted].
     */
    private fun room(need: Long, wanted: () -> Boolean = { true }) {
        val now = clock()
        for ((name, about) in recordings()) if (now - about.optLong("at") > AGE_MS) {
            if (!wanted()) return
            remove(name)
        }
        var total = size()
        if (total + need <= maxBytes) return
        val all = recordings()
        // Other files count too. When not even all recordings going would be enough, none goes.
        val removable = all.sumOf { file("${it.first}.json").length() + file("${it.first}.zip").length() }
        if (total - removable + need <= maxBytes) for ((name, _) in all) {
            if (total + need <= maxBytes || !wanted()) break
            total -= remove(name)
        }
        if (total + need > maxBytes && wanted()) throw IOException("No room for a recording")
    }

    /** How many bytes went. */
    private fun remove(name: String): Long {
        var gone = 0L
        for (file in listOf(file("$name.json"), file("$name.zip"))) {
            val length = file.length()
            if (file.exists()) delete(file)
            gone += length
        }
        return gone
    }

    private fun spoil(group: Group, reason: String) {
        if (group.reason != null) return
        group.reason = reason
        group.open.forEach { it.forget() }
        synchronized(this) {
            // Start-up knows a group by its number, and linked ones may have two: each gets a marker first.
            val numbers = HashSet<String>()
            val (first, others) = group.kept.partition { file("$it.json").exists() && numbers.add(it.substringBefore('-')) }
            (first + others).forEach { revoke(it, reason) }
        }
        group.kept.clear()
    }

    /**
     * A kept recording belongs to a spoiled group after all. The marker, a description that says so, is written
     * before the content goes. It never costs another recording: if it doesn't fit beside the content, the content
     * goes first. A description that says kept without content is then what [clean] goes by, also when the marker
     * can't be written. A crash before either change leaves nothing to go by: the recordings stay as they were.
     */
    private fun revoke(name: String, reason: String) {
        revoked += name
        val zip = file("$name.zip")
        val about = read(name)
        attempt {
            if (about != null) {
                about.remove("video")
                val bytes = about.put("kept", false).put("reason", reason).toString().toByteArray()
                if (size() + bytes.size > maxBytes && zip.exists()) attempt { delete(zip) }
                put("$name.json") { it.write(bytes) }
            }
        }
        if (zip.exists()) attempt { delete(zip) }
        // Content that won't go loses a description that would offer it after a restart.
        if (zip.exists() && read(name)?.optBoolean("kept") == true) attempt { delete(file("$name.json")) }
    }

    inner class Trace internal constructor(id: Long, private val born: Int) {
        private var group = Group(id)
        private val at = clock()
        private val holds = AtomicInteger(1)
        /** Neither switched off nor deleted since this began. */
        private val wanted = { born == epoch.get() }
        private var model = ""
        private var outcome = "ended"
        private val secrets = HashMap<String, ByteArray>()
        private val calls = JSONArray()
        private val events = StringBuilder()
        private val parts = LinkedHashMap<String, ByteArray>()
        private var held = 0L
        private var full = false
        private var actions = 0
        private var acted = false
        private var look = 0
        private val close: (done: () -> Unit) -> Unit
        @Volatile private var video: Video? = null
        /** On the frames' clock, when the checks had begun: no older frame is filmed. */
        private val opened: Long

        init {
            group.open += this
            close = checks { reason ->
                video?.drop()
                post { spoil(group.root(), reason) }
            }
            opened = camera?.uptime?.invoke() ?: 0
        }

        /** The request is being carried out: films [screen] until [cut], in place of any other request. */
        @Synchronized fun film(screen: Filmed?) {
            val camera = camera ?: return
            if (screen == null || video != null || holds.get() == 0 || born != epoch.get()) return
            val next = Video(camera, opened, clock, maxTrace / 4)
            filming.getAndSet(next)?.end("replaced")
            video = next
            videos += next
            // Deleted or switched off while this began.
            if (born != epoch.get()) next.drop()
            post { if (group.root().reason != null) next.drop() else next.keep(maxTrace - held) }
            screen.watch(next)
        }

        /** The request is over. */
        @Synchronized fun cut() {
            video?.end()
        }

        /** The model in use, and the credentials that must not turn up in anything stored. */
        fun server(model: String, vararg credentials: String) = post {
            this.model = model
            for (credential in credentials) if (credential.isNotEmpty()) {
                val escaped = credential.replace("\\", "\\\\").replace("\"", "\\\"")
                for (form in listOf(credential, escaped, credential.replace("/", "\\/"), escaped.replace("/", "\\/"))) {
                    secrets[form] = form.toByteArray()
                }
            }
        }

        /**
         * One request to a server. [body] is the very array that went out and must not change any more.
         * The answer starts at [from]; status 0 means there was none. Does not wait for anything.
         */
        fun call(url: String, body: ByteArray, status: Int, ms: Long, answer: ByteArray, from: Int = 0) {
            val now = clock()
            post {
                val summary = JSONObject().put("at", now).put("ms", ms).put("path", URI(url).rawPath)
                    .put("status", status).put("step", actions + 1).put("look", look)
                if (group.root().reason == null && (leaks(body, 0) || leaks(answer, from))) spoil(group.root(), "credential")
                val line = JSONObject(summary.toString()).put("type", "call")
                val stored = group.root().reason == null && !full && store(line, body, answer, from)
                calls.put(summary)
                record(line.put("replayable", stored).toString())
            }
        }

        /** An order to the hands and what came of it: of the result only the listed fields, never its picture. */
        fun action(order: JSONObject, result: JSONObject) {
            val got = JSONObject()
            for (field in RESULT) result.opt(field)?.let { got.put(field, it) }
            val line = JSONObject().put("type", "action").put("at", clock()).put("order", order).put("result", got).toString()
            val op = order.optString("op")
            val seen = result.optInt("look")
            post {
                acted = true
                if (op == "act" || op == "launch") actions++
                if (seen > 0) look = seen
                record(line)
            }
        }

        /** What a heard sentence was taken for. */
        fun taken(words: String, meaning: Heard) {
            val line = JSONObject().put("type", "taken").put("at", clock()).put("words", words).put("taken", meaning.name).toString()
            post { record(line) }
        }

        /** How the request ended. Only the first word is kept: the description outlives a spoiled request. */
        fun outcome(word: String) = post { outcome = word.takeWhile { it.isLetter() } }

        /** This sentence may have been sorted with the words of [other], so each may hold the other's text. */
        fun link(other: Trace) = post {
            var into = other.group.root()
            var from = group.root()
            if (into !== from) {
                // The one with recordings keeps its number, so that start-up still sees them together.
                if (from.count > into.count) into = from.also { from = into }
                val reason = into.reason ?: from.reason
                from.parent = into
                into.open += from.open
                into.kept += from.kept
                if (reason != null) {
                    into.reason = null
                    spoil(into, reason)
                }
            }
        }

        fun hold() {
            holds.incrementAndGet()
        }

        /** The last release ends the trace. */
        fun release() {
            if (holds.decrementAndGet() != 0) return
            // Before the last look is asked for: no frame is taken after it has begun.
            cut()
            close { post(::finish) }
        }

        internal fun forget() {
            video?.drop()
            parts.clear()
            events.setLength(0)
            held = 0
        }

        private fun leaks(bytes: ByteArray, from: Int): Boolean {
            for (secret in secrets.values) for (start in from..bytes.size - secret.size) {
                var i = 0
                while (i < secret.size && bytes[start + i] == secret[i]) i++
                if (i == secret.size) return true
            }
            return false
        }

        private fun record(line: String) {
            if (secrets.isNotEmpty() && leaks(line.toByteArray(), 0)) spoil(group.root(), "credential")
            if (group.root().reason != null) return
            events.append(line).append('\n')
            held += line.length
            // Calls, sound and events come first: the video gets what they leave.
            video?.keep(maxTrace - held)
        }

        /** Holds the parts of a body and its answer, each once; false when the trace has no room left. */
        private fun store(line: JSONObject, body: ByteArray, answer: ByteArray, from: Int): Boolean {
            val pieces = cuts(body).zipWithNext { start, end -> Triple(body, start, end) } + Triple(answer, from, answer.size)
            val names = pieces.map { (bytes, start, end) -> sha256(bytes, start, end) }
            var more = 0L
            val new = HashMap<String, Triple<ByteArray, Int, Int>>()
            for ((name, piece) in names.zip(pieces)) {
                if (name !in parts && new.put(name, piece) == null) more += piece.third - piece.second
            }
            if (held + more > maxTrace) {
                full = true
                return false
            }
            for ((name, piece) in new) {
                val (bytes, start, end) = piece
                parts[name] = if (start == 0 && end == bytes.size) bytes else bytes.copyOfRange(start, end)
            }
            held += more
            line.put("sha256", sha256(body, 0, body.size)).put("body", JSONArray(names.dropLast(1))).put("answer", names.last())
            return true
        }

        private fun finish() {
            val group = group.root()
            // Outside the store's lock, which the menu waits for: the encoder may take a moment.
            val clip = video?.takeIf { group.reason == null && born == epoch.get() && (calls.length() > 0 || acted) }?.clip()
            synchronized(this@Replay) {
                group.open -= this
                if (born == epoch.get()) attempt { write(group, clip) }
                // The next request keeps this trace to link with, which needs none of the content.
                forget()
                video?.let { videos -= it }
            }
        }

        private fun write(group: Group, clip: Pair<Any, ByteArray?>?) {
            // Nothing was sent or done. What spoiled the group has revoked its recordings by itself.
            if (calls.length() == 0 && !acted) return
            val name = "${group.id}-${++group.count}"
            val about = JSONObject().put("version", version).put("model", model).put("at", at).put("end", clock())
                .put("outcome", outcome).put("calls", calls)
            var reason = group.reason
            val content = if (reason == null) events.toString().toByteArray() else ByteArray(0)
            // No ZIP is larger than its entries with their headers.
            fun most(size: Int) = size + size / 1000 + 256L
            val need = if (reason == null) parts.values.sumOf { most(it.size) } + most(content.size) else 0
            fun described(video: Any?): ByteArray {
                about.remove("video")
                return about.putOpt("video", video).toString().toByteArray()
            }
            val mp4 = clip?.second
            // What the description says of the video when the ZIP has none.
            val word = if (mp4 == null) clip?.first else "size"
            about.put("kept", reason == null).putOpt("reason", reason)
            if (reason == null && need + described(null).size > maxBytes) reason = "size"
            if (reason != null) {
                about.put("kept", false).put("reason", reason)
                val bytes = described(null)
                room(bytes.size.toLong(), wanted)
                put("$name.json", wanted) { it.write(bytes) }
                return
            }
            // Older recordings go only for the rest. The video, and the word about it, get what room is left.
            room(need + described(null).size, wanted)
            val plain = described(word).takeIf { size() + need + it.size <= maxBytes } ?: described(null)
            if (mp4 != null) {
                val bytes = described(clip.first)
                if (size() + need + most(mp4.size) + most(clip.first.toString().length) + bytes.size <= maxBytes) try {
                    if (publish(name, bytes, content, clip)) group.kept += name
                    return
                } catch (_: Exception) {
                    // The disk may be fuller than the limit tells: once more, without the video.
                }
            }
            if (publish(name, plain, content, null)) group.kept += name
        }

        /** The ZIP, then the description that makes it a recording. Leaves neither unless both are there. */
        private fun publish(name: String, about: ByteArray, content: ByteArray, video: Pair<Any, ByteArray?>?): Boolean {
            var published = false
            try {
                published = put("$name.zip", wanted) { pack(it, content, video) } &&
                    put("$name.json", wanted) { it.write(about) }
            } finally {
                if (!published && file("$name.zip").exists()) attempt { delete(file("$name.zip")) }
            }
            return published
        }

        private fun pack(out: OutputStream, content: ByteArray, video: Pair<Any, ByteArray?>?) {
            val zip = ZipOutputStream(out)
            zip.setLevel(Deflater.BEST_SPEED)
            fun entry(name: String, bytes: ByteArray, prepare: ZipEntry.() -> Unit = {}) {
                zip.putNextEntry(ZipEntry(name).apply(prepare))
                zip.write(bytes)
                zip.closeEntry()
            }
            entry("events.jsonl", content)
            for ((name, part) in parts) entry("parts/$name", part)
            video?.second?.let { mp4 ->
                entry("video.json", video.first.toString().toByteArray())
                // Compressed already, so stored as it is, which needs its length and checksum first. Not deflated at
                // another level: after such a change within a ZIP, Android wrote an entry that could not be read.
                entry("video.mp4", mp4) {
                    method = ZipEntry.STORED
                    size = mp4.size.toLong()
                    compressedSize = mp4.size.toLong()
                    crc = CRC32().apply { update(mp4, 0, mp4.size) }.value
                }
            }
            zip.finish()
        }
    }
}

/** A job that opened or holds [trace] lets go of it when it is over, also one cancelled before it began. */
internal fun Job.releasing(trace: Replay.Trace?): Job = apply { if (trace != null) invokeOnCompletion { trace.release() } }

/** Runs [work] for the request of [trace] beside its job. Until it is over, what it sends and what a check finds still count. */
internal fun CoroutineScope.holding(trace: Replay.Trace?, work: suspend CoroutineScope.() -> Unit): Job {
    trace?.hold()
    return launch(block = work).releasing(trace)
}

private fun sha256(bytes: ByteArray, start: Int, end: Int): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(bytes, start, end - start)
    return "%064x".format(BigInteger(1, digest.digest()))
}

/** Where a body is cut: around every long base64 run, in which JSON may write "/" as "\/". */
private fun cuts(body: ByteArray): List<Int> {
    val cuts = mutableListOf(0)
    var i = 0
    while (i < body.size) {
        val start = i
        var length = 0
        while (i < body.size) {
            val c = body[i].toInt().toChar()
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '+' || c == '/' || c == '=') i++
            else if (c == '\\' && i + 1 < body.size && body[i + 1] == '/'.code.toByte()) i += 2
            else break
            length++
        }
        if (length >= RUN) {
            if (start > cuts.last()) cuts += start
            cuts += i
        }
        if (i == start) i++
    }
    if (body.size > cuts.last() || body.isEmpty()) cuts += body.size
    return cuts
}
