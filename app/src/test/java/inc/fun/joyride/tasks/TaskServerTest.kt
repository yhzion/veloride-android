package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.security.auth.x500.X500Principal

class TaskServerTest {
    private fun ip(a: Int, b: Int, c: Int, d: Int): InetAddress =
        InetAddress.getByAddress(byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte()))

    @Test fun bothEndsMustBelongToTheSelectedTransport() {
        val local = ip(127, 0, 0, 1)
        val low = ip(100, 64, 0, 0)
        val high = ip(100, 127, 255, 255)
        assertTrue(taskPeer(local, local, local))
        assertFalse(taskPeer(local, local, ip(127, 0, 0, 2)))
        assertFalse(taskPeer(local, local, low))
        assertFalse(taskPeer(low, low, local))
        assertTrue(taskPeer(low, low, high))
        assertTrue(taskPeer(high, high, low))
        assertFalse(taskPeer(low, high, high))
        val ipv6 = InetAddress.getByAddress(ByteArray(16).apply { this[0] = 100; this[1] = 64 })
        for (other in listOf(ip(0, 0, 0, 0), ip(100, 63, 255, 255), ip(100, 128, 0, 0), ip(101, 64, 0, 1), ipv6)) {
            assertFalse(taskPeer(other, other, low))
            assertFalse(taskPeer(low, low, other))
        }
    }

    @Test fun onlyAnUnambiguousActiveVpnInterfaceCanKeepTheBinding() {
        val host = ip(100, 64, 0, 7)
        val next = ip(100, 64, 0, 8)
        val v6 = InetAddress.getByAddress(ByteArray(16).apply { this[15] = 1 })
        fun link(vpn: Boolean = true, name: String? = "tun0", index: Int = 4, up: Boolean = true,
                 addresses: List<InetAddress> = listOf(v6, host), assigned: List<InetAddress> = addresses) =
            TaskLink.select(vpn, name, addresses, index, up, assigned)
        val selected = requireNotNull(link())
        assertEquals(host, selected.address)
        assertTrue(selected.matches(link(addresses = listOf(host, v6))))
        assertNull(link(vpn = false))
        assertNull(link(name = null))
        assertNull(link(name = " "))
        assertNull(link(index = 0))
        assertNull(link(up = false))
        assertNull(link(addresses = listOf(ip(192, 0, 2, 1))))
        assertNull(link(addresses = listOf(host, next), assigned = listOf(host)))
        assertNull(link(assigned = listOf(next)))
        assertNull(link(assigned = listOf(host, next)))
        assertFalse(selected.matches(null))
        assertFalse(selected.matches(requireNotNull(link(name = "tun1"))))
        assertFalse(selected.matches(requireNotNull(link(index = 5))))
        assertFalse(selected.matches(requireNotNull(link(addresses = listOf(next)))))
    }

    @Test fun oneFullByteBoundedExchangeThenServerEofWithoutClientHalfClose() {
        fun full(json: String) = json + " ".repeat(16_384 - json.toByteArray().size)
        val request = full("""{"text":"  확인 é  "}""")
        val response = full("""{"text":"답변"}""")
        val seen = ConcurrentLinkedQueue<String>()
        server().use { server ->
            assertEquals("127.0.0.1", server.address)
            assertTrue(server.port in 1024..65535)
            server.serve({ seen.add(it); response }) { seen.add("lost") }
            for (version in listOf("TLSv1.2", "TLSv1.3")) {
                server.peer(version) { socket ->
                    val leaf = socket.session.peerCertificates.first()
                    val digest = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
                    assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(digest), server.pin)
                    socket.send(request.toByteArray())
                    socket.expectReply(response)
                }
            }
            assertEquals(listOf(request, request), seen.toList())
        }
    }

    @Test fun badFramesAreConnectionLocalAndNeverReachTheHandler() {
        val seen = ConcurrentLinkedQueue<String>()
        server().use { server ->
            server.serve({ seen.add(it); """{"ok":true}""" }) { seen.add("lost") }
            // No body or EOF: an out-of-range header must be rejected before a read or allocation.
            for (size in listOf(-1, 0, 16_385)) server.peer { socket ->
                socket.send(byteArrayOf(), size)
                socket.expectDisconnect()
            }
            // Modified UTF NUL, a truncated code point and an encoded surrogate, all complete frames.
            for (bytes in listOf(byteArrayOf(-64, -128), byteArrayOf(-30, -126), byteArrayOf(-19, -96, -128))) {
                server.peer { socket ->
                    socket.send(bytes)
                    socket.expectDisconnect()
                }
            }
            for (part in listOf(byteArrayOf(0, 0, 0), byteArrayOf(0, 0, 0, 2, 123))) server.peer { socket ->
                socket.outputStream.write(part)
                socket.shutdownOutput()
                socket.expectDisconnect()
            }
            server.peer { socket ->
                socket.send("{}".toByteArray())
                socket.expectReply("""{"ok":true}""")
            }
            assertEquals(listOf("{}"), seen.toList())
        }
    }

    @Test fun invalidResponsesNeverWriteEvenAPartialFrame() {
        val invalid = listOf("", "한".repeat(5_462), "\uD800")
        val index = AtomicInteger()
        server().use { server ->
            server.serve({ invalid[index.getAndIncrement()] }) { index.set(-1) }
            repeat(invalid.size) {
                server.peer { socket ->
                    socket.send("{}".toByteArray())
                    socket.expectDisconnect()
                }
            }
            assertEquals(invalid.size, index.get())
        }
    }

    @Test fun explicitCloseCannotWaitForAnExchangeThatNeedsTheClosingThread() {
        val monitor = Monitor()
        val entered = CountDownLatch(1)
        val reply = CompletableFuture<String>()
        val losses = AtomicInteger()
        server(monitor).use { server ->
            server.serve({ entered.countDown(); reply.join() }) { losses.incrementAndGet() }
            try {
                server.peer { socket ->
                    socket.send("{}".toByteArray())
                    assertTrue(entered.await(2, SECONDS))
                    val caller = CompletableFuture.supplyAsync { server.close(); Thread.currentThread() }.get(2, SECONDS)
                    assertNotSame(caller, monitor.released.get(2, SECONDS))
                    socket.expectDisconnect()
                    server.expectRefused()
                    assertEquals(0, losses.get())
                }
            } finally {
                reply.complete("{}")
            }
        }
    }

    @Test fun networkLossClosesListenerAndEveryOutstandingTlsReaderOnce() {
        val monitor = Monitor()
        val losses = AtomicInteger()
        val requests = AtomicInteger()
        server(monitor).use { server ->
            server.serve({ requests.incrementAndGet(); "{}" }) { losses.incrementAndGet() }
            server.peer { first ->
                first.send(byteArrayOf(123), 2)
                server.peer { second ->
                    monitor.invalidate()
                    monitor.invalidate()
                    monitor.released.get(2, SECONDS)
                    first.expectDisconnect()
                    second.expectDisconnect()
                    server.expectRefused()
                    assertEquals(1, losses.get())
                    assertEquals(0, requests.get())
                }
            }
        }
    }

    @Test fun silentInterfaceReplacementDuringExchangeWithholdsTheReply() {
        val monitor = Monitor()
        val losses = AtomicInteger()
        server(monitor).use { server ->
            server.serve({ monitor.valid = false; """{"text":"private"}""" }) { losses.incrementAndGet() }
            server.peer { socket ->
                socket.send("{}".toByteArray())
                socket.expectDisconnect()
                monitor.released.get(2, SECONDS)
                assertFalse(monitor.valid)
                assertEquals(1, losses.get())
                server.expectRefused()
            }
        }
    }

    @Test fun idleLossBeforeApprovalReleasesThePortAndCannotBeRevived() {
        val monitor = Monitor()
        val lost = CountDownLatch(1)
        server(monitor).use { server ->
            monitor.valid = false
            monitor.released.get(3, SECONDS)
            monitor.valid = true
            server.serve({ "{}" }) { lost.countDown() }
            assertTrue(lost.await(2, SECONDS))
            server.expectRefused()
        }
    }

    private class Monitor : TaskNetwork {
        @Volatile var valid = true
        lateinit var invalidate: () -> Unit
        val released = CompletableFuture<Thread>()
        override fun current() = valid
        override fun watch(invalidate: () -> Unit): Closeable {
            this.invalidate = invalidate
            return Closeable { released.complete(Thread.currentThread()) }
        }
    }

    private fun server(monitor: Monitor? = null) = TaskServer.loopback(Tls.server, Tls.pin, monitor)

    private fun TaskServer.peer(version: String = "TLSv1.3", action: (SSLSocket) -> Unit) {
        Socket(Proxy.NO_PROXY).use { raw ->
            raw.connect(InetSocketAddress(taskLoopback, port), 2_000)
            (Tls.client.socketFactory.createSocket(raw, address, port, true) as SSLSocket).use { socket ->
                socket.enabledProtocols = arrayOf(version)
                socket.soTimeout = 5_000
                socket.startHandshake()
                socket.soTimeout = 2_000 // Shorter than the server read timeout: a stalled handler must fail the test.
                action(socket)
            }
        }
    }

    private fun SSLSocket.send(bytes: ByteArray, size: Int = bytes.size) {
        DataOutputStream(outputStream).apply {
            writeInt(size)
            if (bytes.isNotEmpty()) write(bytes)
            flush()
        }
    }

    private fun SSLSocket.expectReply(expected: String) {
        val input = DataInputStream(inputStream)
        val bytes = expected.toByteArray()
        assertEquals(bytes.size, input.readInt())
        val actual = ByteArray(bytes.size)
        input.readFully(actual)
        assertArrayEquals(bytes, actual)
        assertEquals(-1, input.read())
    }

    private fun SSLSocket.expectDisconnect() {
        try {
            assertEquals(-1, inputStream.read())
        } catch (_: SocketException) {
            // Aborting the underlying socket can reset TCP instead of sending close_notify.
        } catch (_: SSLException) {
            // JSSE can report an abrupt TLS close. SocketTimeoutException is NOT a success.
        }
    }

    private fun TaskServer.expectRefused() {
        assertThrows(ConnectException::class.java) {
            Socket(Proxy.NO_PROXY).use { it.connect(InetSocketAddress(taskLoopback, port), 1_000) }
        }
    }

    /** An in-memory, self-signed X.509 v1 leaf. No key files, external programs or internal JDK APIs. */
    private object Tls {
        private fun der(tag: Int, body: ByteArray): ByteArray {
            val size = body.size
            val length = when {
                size < 128 -> byteArrayOf(size.toByte())
                size < 256 -> byteArrayOf(-127, size.toByte())
                else -> byteArrayOf(-126, (size ushr 8).toByte(), size.toByte())
            }
            return byteArrayOf(tag.toByte()) + length + body
        }

        private val pair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        private val leaf = run {
            val name = X500Principal("CN=Test").encoded
            val validity = der(48, der(23, "200101000000Z".toByteArray()) + der(23, "491231235959Z".toByteArray()))
            // AlgorithmIdentifier: ecdsa-with-SHA256 (1.2.840.10045.4.3.2).
            val algorithm = byteArrayOf(48, 10, 6, 8, 42, -122, 72, -50, 61, 4, 3, 2)
            val tbs = der(48, byteArrayOf(2, 1, 1) + algorithm + name + validity + name + pair.public.encoded)
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(pair.private)
                update(tbs)
                sign()
            }
            val cert = der(48, tbs + algorithm + der(3, byteArrayOf(0) + signature))
            CertificateFactory.getInstance("X.509").generateCertificate(cert.inputStream())
        }
        private val identity = TaskIdentity(KeyStore.PrivateKeyEntry(pair.private, arrayOf(leaf)))
        val pin = identity.pin
        val server = identity.context()
        val client = SSLContext.getInstance("TLS").apply {
            val trusted = KeyStore.getInstance("JKS").apply {
                load(null)
                setCertificateEntry("test", leaf)
            }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
            init(null, trust.trustManagers, null)
        }
    }
}
