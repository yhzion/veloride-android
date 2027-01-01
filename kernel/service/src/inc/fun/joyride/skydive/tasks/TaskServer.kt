package inc.`fun`.joyride.skydive

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import kotlin.concurrent.thread

private const val FRAME_LIMIT = 16_384
private const val PEERS = 3
private const val ALIAS = "veloride-task-tls-v1"

private fun SSLSocket.request(): String {
    val input = DataInputStream(inputStream)
    val size = input.readInt()
    if (size !in 1..FRAME_LIMIT) throw IOException()
    val bytes = ByteArray(size)
    input.readFully(bytes)
    return bytes.decodeToString(throwOnInvalidSequence = true)
}

private fun SSLSocket.respond(text: String) {
    if (text.length !in 1..FRAME_LIMIT) throw IOException()
    val bytes = text.encodeToByteArray(throwOnInvalidSequence = true)
    if (bytes.size > FRAME_LIMIT) throw IOException()
    DataOutputStream(outputStream).apply {
        writeInt(bytes.size)
        write(bytes)
        flush()
    }
}

internal fun taskPeer(bound: InetAddress, local: InetAddress, peer: InetAddress): Boolean =
    local == bound && if (bound == taskLoopback) peer == taskLoopback else taskTailnet(bound) && taskTailnet(peer)

private fun Closeable.disconnect() {
    try {
        close()
    } catch (_: IOException) {
        // One failed close must not strand the other sockets.
    }
}

internal class TaskServer private constructor(
    private val tls: SSLContext,
    val pin: String,
    private val host: InetAddress,
    private val network: TaskNetwork?,
) : Closeable {
    val address: String = requireNotNull(host.hostAddress)
    private val listener = ServerSocket()
    val port get() = listener.localPort
    private var acceptor: Thread? = null
    private val workers = Executors.newFixedThreadPool(PEERS) { Thread(it, "Task TLS").apply { isDaemon = true } }
    private val timers = ScheduledThreadPoolExecutor(if (network == null) 1 else 2) { task: Runnable ->
        Thread(task, "Task deadline").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private val sockets = mutableSetOf<Socket>()
    private var watch: Closeable? = null
    private var onLost: (() -> Unit)? = null
    private var lost = false
    @Volatile private var closed = false

    private fun bind(): TaskServer {
        var ready = false
        try {
            if (network != null) {
                val registration = network.watch { stop(lost = true) }
                // A callback may have arrived even before registration returned.
                synchronized(this) {
                    if (closed) {
                        registration.close()
                        throw IOException()
                    }
                    watch = registration
                    timers.scheduleWithFixedDelay({ live() }, 1, 1, TimeUnit.SECONDS)
                }
                if (!live()) throw IOException()
            }
            listener.soTimeout = 1_000
            listener.bind(InetSocketAddress(host, 0), PEERS)
            if (port !in 1024..65535 || !live()) throw IOException()
            ready = true
            return this
        } finally {
            if (!ready) close()
        }
    }

    @Synchronized fun serve(exchange: (String) -> String, onLost: () -> Unit): Boolean {
        check(this.onLost == null)
        this.onLost = onLost
        if (!closed) acceptor = thread(isDaemon = true, name = "Task listener") { accept(exchange) }
        else if (lost) thread(isDaemon = true, name = "Task lost", block = onLost)
        return !closed
    }

    private fun live(): Boolean {
        if (closed) return false
        val valid = try {
            network?.current() != false
        } catch (_: IOException) {
            false
        } catch (_: RuntimeException) {
            // Android may revoke access or fail a connectivity service query.
            false
        }
        if (!valid) stop(lost = true)
        return !closed
    }

    private fun accept(exchange: (String) -> String) {
        try {
            while (!closed) {
                val raw = try {
                    listener.accept()
                } catch (_: SocketTimeoutException) {
                    continue
                }
                var dispatched = false
                try {
                    if (!taskPeer(host, raw.localAddress, raw.inetAddress)) continue
                    synchronized(this) {
                        if (!closed && sockets.size < PEERS) {
                            sockets.add(raw)
                            workers.execute { handle(raw, exchange) }
                            dispatched = true
                        }
                    }
                } finally {
                    if (!dispatched) raw.disconnect()
                }
            }
        } catch (_: IOException) {
            stop(lost = true)
        } catch (_: RuntimeException) {
            stop(lost = true)
        }
    }

    private fun handle(raw: Socket, exchange: (String) -> String) {
        try {
            // Close the underlying TCP socket, not an SSLSocket that could be waiting on a TLS lock.
            // Unlike SO_TIMEOUT, this also bounds a trickle of input, a blocked write and close_notify.
            val deadline = timers.schedule({ raw.disconnect() }, 12, TimeUnit.SECONDS)
            try {
                if (!live()) return
                val peer = raw.inetAddress.hostAddress ?: throw IOException()
                val socket = tls.socketFactory.createSocket(raw, peer, raw.port, true) as SSLSocket
                socket.use {
                    it.useClientMode = false
                    it.enabledProtocols = it.supportedProtocols.filter { p -> p == "TLSv1.2" || p == "TLSv1.3" }.toTypedArray()
                    it.soTimeout = 5_000
                    it.startHandshake()
                    // The length delimits the request. Flush once and leave use to send TLS close_notify;
                    // the client waits for our EOF without first closing its own output.
                    val request = it.request()
                    if (!live() || raw.isClosed) return
                    val response = exchange(request)
                    if (live() && !raw.isClosed) it.respond(response)
                }
            } finally {
                deadline.cancel(false)
            }
        } catch (_: IOException) {
            // Bad handshakes, incomplete/invalid frames and disconnected peers end this exchange only.
        } catch (_: InterruptedException) {
            stop(lost = true)
        } catch (_: RuntimeException) {
            stop(lost = true)
        } finally {
            raw.disconnect()
            synchronized(this) { sockets.remove(raw) }
        }
    }

    override fun close() = stop(lost = false)

    @Synchronized private fun stop(lost: Boolean) {
        if (closed) return
        closed = true
        this.lost = lost
        val notify = if (lost) onLost else null
        val peers = sockets.toList()
        // Main can be the very thread a running exchange is waiting for. Never join it or do I/O here.
        thread(isDaemon = true, name = "Task shutdown") {
            listener.disconnect()
            for (peer in peers) peer.disconnect()
            workers.shutdownNow()
            timers.shutdownNow()
            // A close can wake accept before the kernel has released the port. Never wait for an exchange here.
            acceptor?.join()
            try {
                notify?.invoke()
            } finally {
                watch?.close()
            }
        }
    }

    companion object {
        fun open(context: Context, remote: Boolean): TaskServer {
            val vpn = if (remote) TaskVpn.active(context) else null
            val identity = taskIdentity()
            return TaskServer(identity.context(), identity.pin, vpn?.address ?: taskLoopback, vpn).bind()
        }

        /** JVM interop uses its own certificate. It cannot supply a bind address. */
        @JvmStatic @JvmOverloads
        fun loopback(tls: SSLContext, pin: String, monitor: TaskNetwork? = null) =
            TaskServer(tls, pin, taskLoopback, monitor).bind()
    }
}

@Synchronized private fun taskIdentity(): TaskIdentity {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    if (!store.containsAlias(ALIAS)) {
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            // Conscrypt can supply an already digested message for ECDSA.
            .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(spec)
            generateKeyPair()
        }
    }
    return TaskIdentity(store.getEntry(ALIAS, null) as? KeyStore.PrivateKeyEntry ?: throw IOException())
}

/** Never offer another application key or copy the non-exportable private key out of AndroidKeyStore. */
internal class TaskIdentity(private val entry: KeyStore.PrivateKeyEntry) : X509ExtendedKeyManager() {
    private val leaf = entry.certificate as X509Certificate
    val pin: String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(leaf.encoded))

    fun context(): SSLContext = SSLContext.getInstance("TLS").apply {
        init(arrayOf(this@TaskIdentity), null, null)
    }

    private fun alias(type: String?) = ALIAS.takeIf { type == entry.privateKey.algorithm }
    override fun getPrivateKey(alias: String?) = entry.privateKey.takeIf { alias == ALIAS }
    override fun getCertificateChain(alias: String?) = if (alias == ALIAS) arrayOf(leaf) else null
    override fun getServerAliases(type: String?, issuers: Array<out Principal>?) = alias(type)?.let { arrayOf(it) }
    override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) = alias(type)
    override fun chooseEngineServerAlias(type: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = alias(type)
    override fun getClientAliases(type: String?, issuers: Array<out Principal>?): Array<String>? = null
    override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null
}
