package inc.`fun`.joyride

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties.*
import android.util.Base64
import inc.`fun`.joyride.skydive.ROUTE
import inc.`fun`.joyride.skydive.Replay
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.nio.ByteBuffer
import java.security.Key
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/** The scheme, host and port of an OpenCodeX server as somebody types it; null when it is none. */
internal fun serverOrigin(typed: String): String? {
    val text = typed.trim().removeSuffix("/").removeSuffix("/v1")
    val uri = runCatching { URI(if ("://" in text) text else "http://$text").parseServerAuthority() }.getOrNull() ?: return null
    val host = uri.host ?: return null
    if (uri.scheme != "http" && uri.scheme != "https" || uri.rawUserInfo != null || !uri.rawPath.isNullOrEmpty() ||
        uri.rawQuery != null || uri.rawFragment != null) return null
    val port = if (uri.port == -1 && uri.scheme == "http") 10100 else uri.port
    return "${uri.scheme}://$host" + if (port == -1) "" else ":$port"
}

/** Speech recognition runs on the same computer as the model server at [origin]. */
internal fun speechAddress(origin: String) = "http://${URI(origin).host}:8130/transcribe"

/** The models that can look at a screen, those served on the server itself first. */
internal fun screenModels(answer: String): List<String> {
    val all = JSONObject(answer).getJSONArray("data")
    return List(all.length()) { all.getJSONObject(it) }.filter { model ->
        val inputs = model.optJSONObject("capabilities")?.optJSONArray("input_modalities")
        inputs != null && (0 until inputs.length()).any { inputs.optString(it) == "image" }
    }.map { it.getString("id") }.filterNot { it.substringAfterLast('/') in setOf("clef-2", "clef-2-bf16") }
        .sortedWith(compareBy({ !it.startsWith("local/") }, { it }))
}

/** The models whose name contains [query], in the order given; an empty query keeps them all. */
internal fun filterModels(models: List<String>, query: String): List<String> {
    val needle = query.trim().lowercase()
    return if (needle.isEmpty()) models else models.filter { it.lowercase().contains(needle) }
}

/** The settings once the server at [origin] has answered. Another server inherits only the Clef bridge: the owner alone turns that off. */
internal fun connectedSettings(saved: JSONObject, origin: String, key: String): JSONObject =
    (if (origin == saved.optString("origin")) JSONObject(saved.toString())
    else JSONObject().putOpt("decision", saved.optJSONObject("decision")))
        .put("origin", origin).put("key", key)

/** A retry needs time to reason even when the selected model supports the direct-answer hint. */
internal fun modelRequest(model: String, supportsDirect: Boolean, messages: JSONArray, think: Boolean): JSONObject {
    val name = model.removePrefix("local/")
    // After the hint, the model that has this name since 2026-12-31 (Mistral 5 Nano) repeats its answer or copies the rule it goes by.
    val direct = supportsDirect && !think && name != "dmvm-flash"
    val all = if (!direct) messages else JSONArray(messages.toString()).put(JSONObject().put("role", "assistant").put("content", "")
        .put("reasoning_content", "Answer now.").put("reasoning", "Answer now."))
    // Keep the full cap on direct requests in case the model reasons past the prefill.
    val body = JSONObject().put("model", model).put("max_tokens", 3000).put("messages", all)
    when (name) {
        // Direct answers varied at temperature 1.0 and, on an earlier server, sometimes reasoned past the prefill for half a minute.
        "dmvm-nano" -> if (direct) body.put("temperature", 0) else body.put("temperature", 1.0).put("top_p", .95).put("top_k", 64)
        else -> body.put("temperature", 0)
    }
    // At "low" this model's server gives its reasoning back as the answer to some requests put to this question.
    val unsteady = name == "dmvm-flash" && messages.getJSONObject(0).opt("content") == ROUTE
    if (!direct) body.put("reasoning_effort", if (think || unsteady) "medium" else "low")
    return body
}

internal open class ServerFailure private constructor(message: String, val status: Int, val sentence: Sentence?) : Exception(message) {
    constructor(message: String, status: Int = 0) : this(message, status, null)
    /** One that may be told while a request is carried out, in the owner's language; its message only names it. */
    constructor(sentence: Sentence, status: Int = 0) : this(sentence.told.name, status, sentence)
}

internal class UnfinishedReply : ServerFailure(Sentence(Told.UNFINISHED_ANSWER), 200)

/** As the setup screens show it: they stay English. */
internal fun ServerFailure.inEnglish(context: Context) = sentence?.let { context.written("en", it) } ?: message.orEmpty()

internal fun modelReply(answer: String): String {
    val choice = try { JSONObject(answer).getJSONArray("choices").getJSONObject(0) } catch (_: JSONException) {
        throw ServerFailure(Sentence(Told.UNREADABLE_ANSWER))
    }
    val text = choice.optJSONObject("message")?.opt("content") as? String
    if (text.isNullOrBlank() || choice.has("finish_reason") && choice.opt("finish_reason") != "stop")
        throw UnfinishedReply()
    return text.trim()
}

/** One request. [trace] gets the very array that went out and what came back, also when nothing did. */
internal fun exchange(url: String, key: String, body: ByteArray?, timeoutMs: Int, trace: Replay.Trace?,
                      http: (String, String, ByteArray?, Int) -> ByteArray): ByteArray {
    val began = System.nanoTime()
    val answer = http(url, key, body, timeoutMs)
    if (trace != null && body != null)
        trace.call(url, body, ByteBuffer.wrap(answer).getInt(), (System.nanoTime() - began) / 1_000_000, answer, 4)
    return answer
}

/**
 * The OpenCodeX server and the model that decides. The address, the API key and the model are kept
 * encrypted, and requests go through the app's own tailnet node only. [trace] keeps what goes to it for replay;
 * whoever carries out or hears nothing for the owner passes null. Once [calls] is cancelled, what is asked of a server
 * here ends in [VoiceInterrupted].
 */
internal class ModelServer(context: Context, private val trace: Replay.Trace?, private val calls: VoiceCall? = null) {
    private val store = context.getSharedPreferences("server", Context.MODE_PRIVATE)
    private var snapshot = synchronized(store) { store.getString("settings", null) }
    private var saved = runCatching { snapshot?.let(::read) }.getOrNull() ?: JSONObject()

    init {
        trace?.server(saved.optString("model"), saved.optString("key"),
            saved.optJSONObject("decision")?.optString("token").orEmpty())
    }

    val origin: String get() = saved.optString("origin")
    val hasKey get() = saved.optString("key").isNotEmpty()
    val model: String get() = saved.optString("model")
    val ready get() = origin.isNotEmpty() && model.isNotEmpty()
    val decisionServer get() = DecisionServer.configured(saved)
    val decisions: ((JSONObject) -> String)? get() = decisionServer?.let { server ->
        val bound = snapshot
        { body ->
            calls.guarded {
                if (bound == null || bound != store.getString("settings", null)) throw ServerFailure("Decision settings changed.")
                server.send(body, ::request)
            }
        }
    }

    fun bridge(address: String, token: String) = DecisionServer.create(saved, address, token)

    fun testBridge(server: DecisionServer, active: () -> Unit) = server.test { url, key, body, timeout ->
        active()
        request(url, key, body, timeout)
    }

    fun setBridge(server: DecisionServer?) {
        val updated = JSONObject(saved.toString())
        if (server == null) updated.remove("decision") else updated.put("decision", server.settings())
        save(updated)
    }

    /** Blocks. The models of the server at [origin], which is saved once it has answered; an empty [key] keeps the saved one. */
    fun connect(origin: String, key: String, active: () -> Unit): List<String> {
        val used = key.ifEmpty { if (origin == this.origin) saved.optString("key") else "" }
        val models = screenModels(request("$origin/v1/models", used, null, 15_000))
        save(connectedSettings(saved, origin, used), active)
        return models
    }

    /** Blocks. Saves [model] after it has shown that it can read a picture; returns how long that took in ms. */
    fun choose(model: String, active: () -> Unit): Long {
        val test = PictureTest()
        var failure: ServerFailure? = null
        // Some models take the hint to answer at once, others refuse a request that ends with it.
        for (direct in listOf(true, false)) {
            active()
            val began = System.nanoTime()
            val reply = try { ask(model, direct, test.messages(), 60_000) } catch (e: ServerFailure) {
                if (e.status == 401 || e.status == 0) throw e
                failure = e
                continue
            }
            if (!test.passed(reply)) {
                failure = ServerFailure("This model couldn’t read a test picture. Choose another one.")
                continue
            }
            save(JSONObject(saved.toString()).put("model", model).put("direct", direct), active)
            return (System.nanoTime() - began) / 1_000_000
        }
        throw checkNotNull(failure)
    }

    /** Blocks. What the chosen model replies to [messages]. */
    fun ask(messages: JSONArray, think: Boolean): String = ask(model, saved.optBoolean("direct"), messages, 30_000, think)

    /** Blocks. The words in [wav]. The service gets no API key, and is asked to keep the words out of its log. */
    fun hear(wav: ByteArray): String = recognize(wav, 15_000, trace)

    /** Blocks, for a second at most. The words so far, while he is still speaking; never kept for replay. */
    fun preview(wav: ByteArray): String = recognize(wav, PREVIEW_MS, null)

    private fun recognize(wav: ByteArray, timeoutMs: Int, kept: Replay.Trace?): String = calls.guarded {
        val body = JSONObject().put("audio_wav_b64", Base64.encodeToString(wav, Base64.NO_WRAP)).put("private", true)
        val answer = traced(speechAddress(origin), "", body, timeoutMs, kept)
        try { JSONObject(answer).optString("text").trim() } catch (_: JSONException) {
            throw ServerFailure(Sentence(Told.UNREADABLE_SPEECH))
        }
    }

    /** Blocks. [english] in [language], which the app has no words in; null when the model can't be had for it in time. */
    fun translate(english: String, language: String): String? = calls.guarded {
        // The guard is outside: a cancelled translation is not one that could not be had.
        runCatching { ask(model, saved.optBoolean("direct"), translation(english, language), TRANSLATE_MS) }.getOrNull()
    }

    private fun ask(model: String, direct: Boolean, messages: JSONArray, timeoutMs: Int, think: Boolean = false): String = calls.guarded {
        val body = modelRequest(model, direct, messages, think)
        val answer = request("$origin/v1/chat/completions", saved.optString("key"), body, timeoutMs)
        modelReply(answer)
    }

    private fun request(url: String, key: String, body: JSONObject?, timeoutMs: Int): String =
        traced(url, key, body, timeoutMs, trace)

    private fun traced(url: String, key: String, body: JSONObject?, timeoutMs: Int, kept: Replay.Trace?): String = calls.guarded {
        val answer = ByteBuffer.wrap(exchange(url, key, body?.toString()?.toByteArray(), timeoutMs, kept, ::transport))
        val status = answer.getInt()
        val text = String(answer.array(), 4, answer.array().size - 4)
        if (status == 200) return@guarded text
        throw ServerFailure(when {
            status == 0 -> Sentence(when (text) {
                "offline" -> Told.SERVER_OFFLINE
                "outside" -> Told.SERVER_OUTSIDE
                "timeout" -> Told.SERVER_TIMEOUT
                else -> Told.SERVER_UNREACHABLE
            })
            status == 401 || status == 403 -> Sentence(Told.SERVER_KEY)
            else -> Sentence(Told.SERVER_ERROR, status)
        }, status)
    }

    private fun transport(url: String, key: String, body: ByteArray?, timeoutMs: Int): ByteArray {
        val group = calls ?: return TailnetNative.http(url, key, body, timeoutMs)
        return group.request(TailnetNative::reserve, TailnetNative::cancel, TailnetNative::release) {
            TailnetNative.send(it, url, key, body, timeoutMs)
        }
    }

    private fun key(): Key {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return keys.getKey(ALIAS, null) ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, PURPOSE_ENCRYPT or PURPOSE_DECRYPT)
                .setBlockModes(BLOCK_MODE_GCM).setEncryptionPaddings(ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private fun read(encoded: String): JSONObject {
        val data = Base64.decode(encoded, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOf(12)))
        return JSONObject(String(cipher.doFinal(data, 12, data.size - 12)))
    }

    private fun save(settings: JSONObject, active: () -> Unit = {}) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.iv + cipher.doFinal(settings.toString().toByteArray())
        val encoded = Base64.encodeToString(data, Base64.NO_WRAP)
        synchronized(store) {
            active()
            val current = store.getString("settings", null)
            if (snapshot != current) {
                snapshot = current
                saved = runCatching { current?.let(::read) }.getOrNull() ?: JSONObject()
                throw ServerFailure("Settings changed. Try again.")
            }
            if (!store.edit().putString("settings", encoded).commit()) {
                store.edit().putString("settings", snapshot).apply()
                throw ServerFailure("Couldn’t save the server settings.")
            }
            snapshot = encoded
            saved = settings
        }
    }

    private companion object {
        const val ALIAS = "veloride.server"
        /** A translation is a courtesy: the owner is not kept waiting for it. */
        const val TRANSLATE_MS = 8_000
        /** Words that come later than this have been overtaken by what he said since. */
        const val PREVIEW_MS = 1_000
    }
}
