package inc.`fun`.joyride.skydive

import inc.`fun`.joyride.exchange
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Base64
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

class ReplayTest {
    @get:Rule val tmp = TemporaryFolder()

    private val chat = "http://server.example:10100/v1/chat/completions"
    private val speech = "http://server.example:8130/transcribe"
    private var now = 1_800_000_000_000L
    /** What happens whenever the store reads the clock. */
    private var tick = {}
    private val spoils = mutableListOf<(String) -> Unit>()
    private var closed = 0
    private val checks: Checks = { spoil -> spoils += spoil; { done -> closed++; done() } }
    private val root by lazy { tmp.newFolder() }
    private val folder by lazy { File(root, "replay") }

    private fun store(
        maxBytes: Long = 2_000_000_000, maxTrace: Long = 64L shl 20,
        background: () -> Executor = { Executor { it.run() } }, changing: (File) -> Unit = {},
    ) = Replay(folder, "1.0", checks, Record(root), { tick(); now }, maxBytes, maxTrace, background, changing)
        .apply { on = true }

    private fun Replay.Trace.say(text: String, answer: String = "ok", url: String = chat, status: Int = 200) =
        call(url, text.toByteArray(), status, 7, answer.toByteArray())

    private fun Replay.finished(text: String): String {
        open()!!.apply { say(text) }.release()
        return list().last().first
    }

    private fun files() = folder.listFiles().orEmpty().sortedBy { it.name }

    private fun zips() = files().filter { it.name.endsWith(".zip") }.map { it.name.removeSuffix(".zip") }

    private fun about(name: String) = JSONObject(File(folder, "$name.json").readText())

    private fun entries(zip: File): Map<String, ByteArray> = ZipInputStream(zip.inputStream()).use { input ->
        generateSequence { input.nextEntry }.associate { it.name to input.readBytes() }
    }

    private fun events(entries: Map<String, ByteArray>) =
        String(entries.getValue("events.jsonl")).lines().filter { it.isNotEmpty() }.map(::JSONObject)

    private fun JSONArray.strings() = (0 until length()).map(::getString)

    private fun body(entries: Map<String, ByteArray>, call: JSONObject) =
        call.getJSONArray("body").strings().fold(ByteArray(0)) { all, part -> all + entries.getValue("parts/$part") }

    /** Every byte on disk, also inside the ZIPs, as one character each. */
    private fun everything() = files().joinToString("") { file ->
        val content = if (file.name.endsWith(".zip")) entries(file).values.toList() else listOf(file.readBytes())
        content.joinToString("") { String(it, Charsets.ISO_8859_1) }
    }

    private fun assertNowhere(text: String) = assertFalse(text, String(text.toByteArray(), Charsets.ISO_8859_1) in everything())

    private fun picture(seed: Long, size: Int = 3000) =
        Base64.getEncoder().encodeToString(ByteArray(size).also { Random(seed).nextBytes(it) })

    /** As Android writes JSON. */
    private fun String.escaped() = replace("/", "\\/")

    @Test fun off() {
        var threads = 0
        val replay = Replay(folder, "1.0", checks, Record(root), background = { threads++; Executor { it.run() } })
        assertNull(replay.open())
        replay.clean()
        assertEquals(0L, replay.size())
        assertTrue(replay.list().isEmpty())
        assertEquals(0, threads)
        assertTrue(spoils.isEmpty())
        assertFalse(folder.exists())
    }

    @Test fun calls() {
        val replay = store()
        val trace = replay.open()!!
        trace.server("local/model", "made-up-key")
        val raw = "\u0000\u0000\u0000\u00c8{\"choices\":[]}".toByteArray(Charsets.ISO_8859_1)
        trace.call(chat, "first".toByteArray(), 200, 12, raw, 4)
        trace.action(JSONObject().put("op", "start"), JSONObject().put("look", 3))
        trace.action(JSONObject().put("op", "act"), JSONObject().put("did", 1).put("look", 7))
        now += 30_000
        trace.say("second", "timeout", status = 0)
        trace.say("third", "<html>broken")
        trace.outcome("done")
        trace.release()

        val name = replay.list().single().first
        val zip = entries(replay.zip(name)!!)
        val calls = events(zip).filter { it.getString("type") == "call" }
        assertEquals(listOf("first", "second", "third"), calls.map { String(body(zip, it)) })
        assertEquals(listOf("{\"choices\":[]}", "timeout", "<html>broken"),
            calls.map { String(zip.getValue("parts/" + it.getString("answer"))) })
        assertEquals(listOf(200, 0, 200), calls.map { it.getInt("status") })
        assertEquals(listOf(12L, 7L, 7L), calls.map { it.getLong("ms") })
        assertEquals(listOf(1, 2, 2), calls.map { it.getInt("step") })
        assertEquals(listOf(0, 7, 7), calls.map { it.getInt("look") })
        assertEquals(30_000, calls[1].getLong("at") - calls[0].getLong("at"))
        assertEquals("/v1/chat/completions", calls[0].getString("path"))
        val about = about(name)
        assertTrue(about.getBoolean("kept"))
        assertEquals("local/model", about.getString("model"))
        assertEquals("1.0", about.getString("version"))
        assertEquals("done", about.getString("outcome"))
        assertEquals(3, about.getJSONArray("calls").length())
        assertFalse("server.example" in everything())
        assertNull(replay.failure)
    }

    @Test fun fullTrace() {
        val replay = store(maxTrace = 5000)
        val trace = replay.open()!!
        val large = "가".repeat(600)
        trace.say(large)
        trace.say(large)
        trace.say("나".repeat(1500), status = 500)
        trace.say(large)
        trace.release()

        val calls = events(entries(replay.zip(replay.list().single().first)!!))
        assertEquals(listOf(true, true, false, false), calls.map { it.getBoolean("replayable") })
        assertEquals(500, calls[2].getInt("status"))
        assertFalse(calls[2].has("body") || calls[2].has("answer"))
    }

    @Test fun speech() {
        val replay = store()
        val sound = wav(ShortArray(2000) { (it * 137).toShort() })
        val sent = JSONObject().put("audio_wav_b64", Base64.getEncoder().encodeToString(sound)).put("private", true)
            .toString().escaped()
        val trace = replay.open()!!
        trace.call(speech, sent.toByteArray(), 200, 80, """{"text":"감사합니다."}""".toByteArray())
        trace.taken("감사합니다.", Heard.NONE)
        trace.release()

        val zip = entries(replay.zip(replay.list().single().first)!!)
        val events = events(zip)
        val kept = JSONObject(String(body(zip, events[0]))).getString("audio_wav_b64")
        assertArrayEquals(sound, Base64.getDecoder().decode(kept))
        assertEquals("감사합니다.", JSONObject(String(zip.getValue("parts/" + events[0].getString("answer")))).getString("text"))
        assertEquals("감사합니다." to "NONE", events[1].getString("words") to events[1].getString("taken"))
    }

    @Test fun actions() {
        val replay = store()
        val image = picture(5)
        val trace = replay.open()!!
        trace.action(JSONObject().put("op", "act").put("look", 1), JSONObject().put("did", 1).put("checked", "done")
            .put("package", "sample").put("look", 2).put("ms", 40).put("image", image).put("app", "견본")
            .put("elements", JSONArray().put("button")))
        now += 1000
        trace.action(JSONObject().put("op", "act").put("look", 2), JSONObject().put("refused", "not there").put("unseen", "u").put("error", "e"))
        trace.release()

        val zip = entries(replay.zip(replay.list().single().first)!!)
        val actions = events(zip)
        assertEquals(listOf(1, 2), actions.map { it.getJSONObject("order").getInt("look") })
        assertEquals(setOf("did", "checked", "package", "look", "ms"), actions[0].getJSONObject("result").keys().asSequence().toSet())
        assertEquals("not there", actions[1].getJSONObject("result").getString("refused"))
        assertEquals(setOf("refused", "unseen", "error"), actions[1].getJSONObject("result").keys().asSequence().toSet())
        assertEquals(1000, actions[1].getLong("at") - actions[0].getLong("at"))
        assertNowhere(image.take(40))
    }

    @Test fun parts() {
        val replay = store()
        val escaped = picture(1).escaped()
        val plain = picture(2)
        assertTrue("\\/" in escaped && "/" in plain)
        val first = """{"content":"한국어 \/ 경로","url":"data:image\/jpeg;base64,$escaped","tiny":"data:image\/png;base64,iVBORw0KGgo="}"""
        val second = """{"b":"$plain","url":"data:image\/jpeg;base64,$escaped"  , "n":1.50}"""
        val trace = replay.open()!!
        trace.say(first)
        trace.say(second)
        trace.release()

        val zip = entries(replay.zip(replay.list().single().first)!!)
        val calls = events(zip)
        assertArrayEquals(first.toByteArray(), body(zip, calls[0]))
        assertArrayEquals(second.toByteArray(), body(zip, calls[1]))
        val shared = calls[0].getJSONArray("body").strings().intersect(calls[1].getJSONArray("body").strings().toSet())
        assertEquals(listOf(escaped), shared.map { String(zip.getValue("parts/$it")) })
        assertEquals(1, zip.values.count { escaped in String(it) })
        assertTrue(zip.values.any { String(it) == plain })
    }

    @Test fun unfinished() {
        val replay = store()
        val trace = replay.open()!!
        val events = listOf<() -> Unit>(
            { trace.server("model") }, { trace.say(picture(3)) }, { trace.action(JSONObject().put("op", "act"), JSONObject()) },
            { trace.taken("노래 꺼 줘.", Heard.NEW) }, { trace.hold() }, { trace.release() }, { trace.say("last") },
        )
        for (event in events) {
            event()
            assertTrue(files().isEmpty())
            assertTrue(replay.list().isEmpty())
        }
        assertEquals(0, closed)
        trace.release()
        assertEquals(1, closed)
        assertEquals(1, zips().size)
    }

    @Test fun password() {
        val replay = store()
        val word = "made-up-sesame"
        val seen = picture(4)
        val trace = replay.open()!!
        trace.say("""{"text":"$word","url":"$seen"}""", "answer $word")
        trace.action(JSONObject().put("op", "act").put("text", word), JSONObject().put("did", 1))
        trace.taken(word, Heard.NEW)
        spoils.single()("password")
        trace.say("after $word", status = 503)
        trace.action(JSONObject().put("op", "act").put("text", word), JSONObject())
        trace.outcome("said: $word")
        trace.release()

        assertTrue(zips().isEmpty())
        val name = replay.list().single().first
        val about = about(name)
        assertFalse(about.getBoolean("kept"))
        assertEquals("password", about.getString("reason"))
        assertEquals("said", about.getString("outcome"))
        val calls = about.getJSONArray("calls")
        assertEquals(listOf(200, 503), (0 until calls.length()).map { calls.getJSONObject(it).getInt("status") })
        assertNowhere(word)
        assertNowhere(seen.take(40))
        assertNull(replay.zip(name))
        assertNull(replay.zip("../replay/$name"))
    }

    @Test fun linked() {
        val replay = store()
        val first = replay.open()!!.apply { say("first words") }
        first.release()
        assertEquals(1, zips().size)
        val open = replay.open()!!.apply { say("first words, open"); link(first) }
        val follow = replay.open()!!.apply { link(first); say("first words, follow") }
        spoils.last()("unchecked")
        assertTrue(zips().isEmpty())
        follow.release()
        val third = replay.open()!!.apply { say("first words, third"); link(follow) }
        third.release()
        open.release()

        assertTrue(zips().isEmpty())
        assertEquals(4, replay.list().size)
        assertEquals(List(4) { "unchecked" }, replay.list().map { JSONObject(it.second).getString("reason") })
        assertNowhere("first words")
        assertEquals(1, replay.list().map { it.first.substringBefore('-') }.toSet().size)

        val other = replay.finished("unrelated")
        assertEquals(listOf(other), zips())
    }

    @Test fun overlap() {
        val replay = store()
        val old = replay.open()!!
        val next = replay.open()!!
        next.say("new request")
        old.say("old request, answered late")
        old.release()
        assertEquals(1, closed)
        next.say("new request goes on")
        next.release()
        val bodies = replay.list().map { (name, _) ->
            val zip = entries(replay.zip(name)!!)
            events(zip).map { String(body(zip, it)) }
        }
        assertEquals(setOf(listOf("old request, answered late"), listOf("new request", "new request goes on")), bodies.toSet())

        val stopped = replay.open()!!
        val after = replay.open()!!.apply { say("still checked") }
        stopped.release()
        spoils.last()("password")
        after.release()
        assertNowhere("still checked")
    }

    @Test fun credentials() {
        val replay = store()
        val key = "made/up-chat\"key"
        val token = "made/up-bridge-token"
        val escapedKey = "made\\/up-chat\\\"key"
        val leaks = listOf<Replay.Trace.() -> Unit>(
            // The speech call has no key itself.
            { say("sound", """{"error":"bad key $key"}""", url = speech) },
            { say("question", """{"error":"bad key $escapedKey"}""") },
            { say("question", "bad token $token") },
            { say("""{"echo":"${token.escaped()}"}""") },
            { action(JSONObject().put("op", "act").put("text", token), JSONObject()) },
        )
        for (leak in leaks) {
            val trace = replay.open()!!
            trace.server("model", key, token)
            trace.say("clean call before")
            trace.leak()
            trace.release()
            val about = JSONObject(replay.list().last().second)
            assertEquals("credential", about.getString("reason"))
            assertTrue(zips().isEmpty())
        }
        for (form in listOf(key, escapedKey, token, token.escaped(), "clean call before")) assertNowhere(form)

        replay.open()!!.apply { server("model", "", ""); say("nothing to look for") }.release()
        assertEquals(1, zips().size)
    }

    @Test fun sevenDays() {
        val replay = store()
        val start = now
        val day = 24 * 60 * 60 * 1000L
        now = start - 7 * day - 60_000
        val old = replay.finished("old")
        now = start - 7 * day + 60 * 60 * 1000
        val young = replay.finished("young")
        now = start
        replay.clean()
        assertEquals(listOf(young), replay.list().map { it.first })
        assertEquals(listOf(young), zips())
        assertFalse(File(folder, "$old.json").exists())
        now += 2 * 60 * 60 * 1000
        replay.finished("new")
        assertFalse(young in zips())
    }

    @Test fun twoGigabytes() {
        val limit = 7000L
        var most = 0L
        val measure = { most = maxOf(most, files().sumOf { it.length() }) }
        val replay = store(maxBytes = limit, changing = { measure() })
        val random = Random(7)
        val names = List(8) { index ->
            now += 1000
            val text = String(ByteArray(1500) { (' '.code + random.nextInt(90)).toByte() })
            val name = replay.finished("$index $text")
            measure()
            name
        }
        assertTrue("$most", most <= limit)
        val left = zips()
        assertTrue(left.size in 2..7)
        assertEquals(names.takeLast(left.size), left)

        replay.open()!!.apply { say("x".repeat(100) + "가".repeat(3000)) }.release()
        assertEquals("size", JSONObject(replay.list().last().second).getString("reason"))
        assertEquals(left.takeLast(zips().size), zips())
        assertTrue(files().sumOf { it.length() } <= limit)
        assertNull(replay.failure)
    }

    @Test fun deleteAll() {
        val replay = store()
        val words = Record(root)
        words.add("heard", "words" to "노래 꺼 줘.")
        val kept = replay.open()!!.apply { say("kept") }
        kept.release()
        val waiting = replay.open()!!.apply { say("stopped, still waiting") }
        replay.deleteAll()
        assertFalse(folder.exists())
        assertEquals("", words.read(1000))
        waiting.say("late answer")
        spoils.last()("password")
        waiting.release()
        assertFalse(folder.exists())
        assertNull(replay.failure)

        replay.finished("recorded again")
        assertEquals(1, zips().size)
    }

    private class Crash : Error()

    /** Two linked recordings are kept, then a third of the group turns out to be spoiled. */
    private fun scenario(replay: Replay) {
        val first = replay.open()!!.apply { say("first") }
        first.release()
        val second = replay.open()!!.apply { link(first); say("second") }
        second.release()
        val spoiled = replay.open()!!.apply { link(second); say("spoiled-content") }
        spoils.last()("password")
        spoiled.release()
    }

    private fun assertOnlyKeptContent() {
        val spoiled = files().filter { it.name.endsWith(".json") }.map { it.name.removeSuffix(".json") }
            .filter { !about(it).getBoolean("kept") }.map { it.substringBefore('-') }.toSet()
        for (zip in zips()) {
            assertTrue(zip, about(zip).getBoolean("kept"))
            assertFalse(zip, zip.substringBefore('-') in spoiled)
        }
        assertTrue(files().none { it.name.endsWith(".part") })
        assertNowhere("spoiled-content")
    }

    /** A sentence for him may still be on its way to the model when the request's own job is over. */
    @Test fun worded() = runBlocking {
        for (password in listOf(false, true)) {
            folder.deleteRecursively()
            val replay = store()
            val trace = replay.open()!!.apply { say("made-up request") }
            val answered = CompletableDeferred<Unit>()
            val wording = holding(trace) {
                answered.await()
                trace.say("made-up sentence", "made-up translation")
            }
            trace.release()
            assertTrue("written before the translation came", files().isEmpty())
            if (password) spoils.last()("password")
            answered.complete(Unit)
            wording.join()
            val about = about(files().first { it.name.endsWith(".json") }.name.removeSuffix(".json"))
            if (password) {
                assertEquals("password", about.getString("reason"))
                assertTrue(zips().isEmpty())
                assertNowhere("made-up request")
                assertNowhere("made-up sentence")
            } else {
                val entries = entries(File(folder, "${zips().single()}.zip"))
                assertEquals(listOf("made-up request", "made-up sentence"), events(entries).map { String(body(entries, it)) })
            }
        }
    }

    @Test fun disk() {
        var operations = 0
        scenario(store(changing = { operations++ }))
        assertTrue(operations > 10)
        for (broken in 0 until operations) {
            folder.deleteRecursively()
            var at = 0
            val failing = store(changing = { if (at++ == broken) throw IOException("made-up disk failure") })
            scenario(failing)
            assertNotNull("$broken", failing.failure)
            // Nothing of the spoiled group can be exported, even before the next start.
            val spoiled = failing.list().filter { !JSONObject(it.second).getBoolean("kept") }.map { it.first.substringBefore('-') }
            for ((name, _) in failing.list()) if (name.substringBefore('-') in spoiled) assertNull("$broken", failing.zip(name))
            now += 1000
            val next = failing.finished("next one")
            assertNotNull("$broken", failing.zip(next))

            folder.deleteRecursively()
            var done = 0
            try {
                scenario(store(changing = { if (done++ >= broken) throw Crash() }))
            } catch (_: Crash) {
            }
            store().clean()
            assertOnlyKeptContent()
        }
    }

    @Test fun halfRewrittenGroup() {
        val replay = store()
        val first = replay.open()!!.apply { say("first") }
        first.release()
        val second = replay.open()!!.apply { link(first); say("second") }
        second.release()
        val name = replay.list().first().first
        File(folder, "$name.json").writeText(about(name).put("kept", false).put("reason", "password").toString())
        File(folder, "1-1.zip").writeText("no description")
        File(folder, "1-2.json.part").writeText("half written")
        store().clean()
        assertTrue(zips().isEmpty())
        assertEquals(2, files().size)
        assertOnlyKeptContent()
    }

    @Test fun neverWaits() {
        val held = CountDownLatch(1)
        val background = Executors.newSingleThreadExecutor()
        background.execute { held.await() }
        val replay = store(background = { background })
        replay.open()!!.say("warm up")
        val bodies = List(40) { index -> ByteArray(1 shl 20) { 'x'.code.toByte() }.also { it[0] = index.toByte() } }
        val answer = "ok".toByteArray()
        val trace = replay.open()!!
        val times = bodies.map {
            val began = System.nanoTime()
            trace.call(chat, it, 200, 1, answer)
            System.nanoTime() - began
        }.sorted()
        trace.release()
        println("Trace.call added ${times[20] / 1000} us in the median, ${times.last() / 1000} us at most")
        assertTrue("${times.last()} ns", times.last() < 5_000_000)
        assertFalse(folder.exists())
        held.countDown()
        background.shutdown()
        assertTrue(background.awaitTermination(30, TimeUnit.SECONDS))
        assertEquals(1, zips().size)
        assertEquals(40, events(entries(replay.zip(zips().single())!!)).size)
    }

    @Test fun untouched() {
        val replay = store()
        val sent = """{"url":"data:image\/jpeg;base64,${picture(8).escaped()}","text":"made-up-key"}""".toByteArray()
        val before = sent.copyOf()
        val trace = replay.open()!!
        trace.call(chat, sent, 200, 1, "ok".toByteArray())
        trace.release()
        val spoiled = replay.open()!!
        spoils.last()("password")
        spoiled.call(chat, sent, 200, 1, "ok".toByteArray())
        spoiled.release()
        replay.open()!!.apply { server("model", "made-up-key"); call(chat, sent, 200, 1, "ok".toByteArray()) }.release()
        assertArrayEquals(before, sent)
    }

    /** As the native client answers. */
    private fun reply(status: Int, text: String) =
        ByteBuffer.allocate(4 + text.toByteArray().size).putInt(status).put(text.toByteArray()).array()

    @Test fun exchanged() {
        val replay = store()
        val body = """{"url":"data:image\/jpeg;base64,${picture(9).escaped()}"}""".toByteArray()
        val before = body.copyOf()
        val sent = mutableListOf<ByteArray?>()
        val http = { _: String, _: String, bytes: ByteArray?, _: Int -> sent.add(bytes); reply(0, "timeout") }
        val on = replay.open()!!
        assertEquals(0, ByteBuffer.wrap(exchange(chat, "", body, 100, on, http)).getInt())
        exchange("http://server.example:10100/v1/models", "", null, 100, on, http)
        on.release()
        exchange(chat, "", body, 100, null, http)
        val spoiled = replay.open()!!
        spoils.last()("password")
        exchange(chat, "", body, 100, spoiled, http)
        spoiled.release()

        // The very array, unchanged, with recording off, on and on a password screen.
        assertEquals(4, sent.size)
        for (bytes in sent.filterNotNull()) assertSame(body, bytes)
        assertArrayEquals(before, body)
        val zip = entries(replay.zip(zips().single())!!)
        val call = events(zip).single()
        assertArrayEquals(before, body(zip, call))
        assertEquals(0, call.getInt("status"))
        assertEquals("timeout", String(zip.getValue("parts/" + call.getString("answer"))))
    }

    private fun bodies() = zips().map { name ->
        val zip = entries(File(folder, "$name.zip"))
        events(zip).map { String(body(zip, it)) }
    }.toSet()

    @Test fun jobs(): Unit = runBlocking {
        val replay = store()
        // What hears a sentence and what then carries it out use one trace.
        val trace = replay.open()!!
        val heard = Job().also { it.releasing(trace) }
        trace.hold()
        val carried = Job().also { it.releasing(trace) }
        heard.complete()
        assertEquals(0, closed)
        trace.say("carried out")
        carried.cancel()
        assertEquals(1, closed)

        // A session may end before a job has begun.
        launch(start = CoroutineStart.LAZY) { fail("began") }.releasing(replay.open()).cancel()
        assertEquals(2, closed)
        launch {}.releasing(null).join()
    }

    @Test fun stoppedRequest(): Unit = runBlocking {
        val replay = store()
        val answer = CompletableDeferred<Unit>()
        val old = replay.open()!!
        // Like the network call, which cancelling does not break off.
        val stopped = launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) { answer.await() }
            old.say("old request, answered late")
        }.releasing(old)
        stopped.cancel()
        try {
            val next = replay.open()!!
            val running = launch(start = CoroutineStart.UNDISPATCHED) {
                next.say("new request")
                awaitCancellation()
            }.releasing(next)
            assertEquals(0, closed)
            answer.complete(Unit)
            stopped.join()
            assertEquals(1, closed)
            running.cancelAndJoin()
            assertEquals(2, closed)
            assertEquals(setOf(listOf("old request, answered late"), listOf("new request")), bodies())
        } finally {
            // A failed check must end the test, not leave it waiting.
            answer.complete(Unit)
            coroutineContext.cancelChildren()
        }
    }

    @Test fun nothingSentOrDone() {
        val replay = store()
        replay.open()!!.apply { server("model"); taken("노래 꺼 줘.", Heard.NONE); outcome("stopped") }.release()
        assertFalse(folder.exists())
        val first = replay.open()!!.apply { say("first words") }
        first.release()
        val empty = replay.open()!!.apply { link(first) }
        spoils.last()("password")
        empty.release()
        assertEquals(listOf("password"), replay.list().map { JSONObject(it.second).getString("reason") })
        assertTrue(zips().isEmpty())
    }

    @Test fun turnedOff() {
        val replay = store()
        val running = replay.open()!!.apply { say("before") }
        replay.on = false
        running.say("after")
        running.release()
        assertNull(replay.open())
        replay.on = true
        assertTrue(files().isEmpty())
        replay.finished("again")
        assertEquals(1, zips().size)
    }

    @Test fun droppedWhileOpening() {
        val drops = listOf<Replay.() -> Unit>({ on = false }, { on = false; on = true }, { deleteAll() })
        // The clock is read for the number of a trace, then for its time.
        for (drop in drops) for (read in 1..2) {
            folder.deleteRecursively()
            val replay = store()
            var reads = 0
            tick = { if (++reads == read) replay.drop() }
            val trace = replay.open()
            tick = {}
            if (read == 1) assertNull(trace)
            trace?.apply { say("stale") }?.release()
            assertTrue("$read", files().isEmpty())
            replay.on = true
            replay.finished("fresh")
            assertEquals(1, zips().size)
        }
    }

    @Test fun noRecordingGoesWhenThatCannotMakeRoom() {
        val older = store().finished("older")
        File(folder, "stray").writeBytes(ByteArray(20_000))
        now += 1000
        val replay = store(maxBytes = 20_000)
        replay.open()!!.apply { say("newer") }.release()
        assertEquals(listOf(older), zips())
        assertEquals(listOf(older), replay.list().map { it.first })
        assertNotNull(replay.failure)
    }

    @Test fun switchedOffWhileRoomIsMade() {
        val before = store()
        val names = List(5) { now += 1000; before.finished("number $it") }
        now += 1000
        lateinit var replay: Replay
        replay = store(maxBytes = before.size(), changing = { replay.on = false })
        replay.open()!!.apply { say("x".repeat(1000)) }.release()
        // The one that had begun to go is gone as a whole, and no other.
        assertEquals(names.drop(1), zips())
        assertEquals(8, files().size)
        assertNull(replay.failure)
    }

    /** Nothing but the revoked content itself makes room for the marker. */
    @Test fun revocationTakesNoOtherRecording() {
        val replay = store(maxBytes = 100_000)
        val other = replay.finished("unrelated")
        now += 1000
        val first = replay.open()!!.apply { say("made-up words") }
        first.release()
        val name = replay.list().last().first
        File(folder, "stray").writeBytes(ByteArray((100_000 - replay.size()).toInt()))
        val next = replay.open()!!.apply { link(first) }
        spoils.last()("password")
        next.release()
        assertNull(replay.zip(name))
        assertNotNull(replay.zip(other))
        assertEquals(listOf(other), zips())
        assertFalse(about(name).getBoolean("kept"))
        assertTrue(replay.size() <= 100_000)
        assertNull(replay.failure)
    }

    @Test fun crashWhileRevoking() {
        for (full in listOf(false, true)) for (step in 0..8) {
            folder.deleteRecursively()
            var left = Int.MAX_VALUE
            val replay = store(maxBytes = 100_000, changing = { if (left-- <= 0) throw Crash() })
            val other = replay.finished("unrelated")
            now += 1000
            val first = replay.open()!!.apply { say("first") }
            first.release()
            replay.open()!!.apply { link(first); say("second") }.release()
            if (full) File(folder, "stray").writeBytes(ByteArray((100_000 - replay.size()).toInt()))
            replay.open()!!.link(first)
            left = step
            try {
                spoils.last()("password")
            } catch (_: Crash) {
            }
            val after = store(maxBytes = 100_000)
            after.clean()
            // The first change that lasts: the marker's new name, or in a full store the content going.
            if (step >= if (full) 1 else 2) {
                assertEquals("$full $step", listOf(other), zips())
                assertEquals(1, after.list().count { JSONObject(it.second).getBoolean("kept") })
            } else {
                // Unavoidable: it died before anything on disk told of the revocation.
                assertEquals("$full $step", 3, zips().size)
            }
            assertNotNull(after.zip(other))
        }
    }

    @Test fun revokedIsNotOfferedWhenTheDiskFails() {
        var broken = false
        val replay = store(changing = { if (broken) throw IOException("made-up disk failure") })
        val first = replay.open()!!.apply { say("first") }
        first.release()
        val name = replay.list().single().first
        val next = replay.open()!!.apply { link(first) }
        broken = true
        spoils.last()("password")
        next.release()
        assertNull(replay.zip(name))
        assertNotNull(replay.failure)
    }
}
