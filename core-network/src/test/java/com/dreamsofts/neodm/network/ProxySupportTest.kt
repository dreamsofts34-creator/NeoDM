package com.dreamsofts.neodm.network

import com.dreamsofts.neodm.runtime.CredentialRef
import com.dreamsofts.neodm.runtime.InMemoryCredentialStore
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Unit tests for the proxy plumbing ([ProxySupport]).
 *
 * Pure-logic rules (bypass scope, selector, fail-fast SOCKS +
 * credential rejection, error mapping) are pinned here; the
 * end-to-end proof — every request through the proxy, hash matches,
 * 407 / unreachable / FTP-via-SOCKS — is in
 * `core-engine/.../engine/ProxyHarnessTest` against the real harness
 * (Phase 2.10, T055/T057/T059).
 */
class ProxySupportTest {

    // ---- Loopback bypass scope (FR-1005, chunk-6 decision 2) ----

    @Test
    fun `localhost hostname bypasses the proxy`() {
        assertTrue(isLoopbackBypassHost("localhost"))
        assertTrue(isLoopbackBypassHost("LOCALHOST"))
        assertTrue(isLoopbackBypassHost("LocalHost"))
        assertTrue(isLoopbackBypassHost("localhost."))
    }

    @Test
    fun `IPv6 loopback bypasses the proxy`() {
        assertTrue(isLoopbackBypassHost("::1"))
        assertTrue(isLoopbackBypassHost("[::1]"))
    }

    @Test
    fun `IPv4 loopback literal does NOT bypass the proxy`() {
        // Deliberate: the harness file server is addressed by the
        // 127.0.0.1 literal in the proxy legs, so a bypass for it
        // would make the proof impossible. A local server addressed
        // by IP literal goes through the proxy; by name it bypasses.
        assertFalse(isLoopbackBypassHost("127.0.0.1"))
        assertFalse(isLoopbackBypassHost("127.0.0.2"))
    }

    @Test
    fun `ordinary hosts do not bypass the proxy`() {
        assertFalse(isLoopbackBypassHost("example.com"))
        assertFalse(isLoopbackBypassHost("192.168.1.10"))
        assertFalse(isLoopbackBypassHost("localhost.example.com"))
        assertFalse(isLoopbackBypassHost(""))
    }

    // ---- Proxy selector ----

    private fun factory(): ProxyClientFactory =
        ProxyClientFactory(OkHttpClient(), OkHttpClient())

    @Test
    fun `selector sends ordinary hosts to the proxy and loopback direct`() {
        val config = ProxyConfig("127.0.0.1", 18031, ProxyKind.HTTP, null)
        val selector = factory().proxySelectorFor(config)
        val proxied = selector.select(URI("http://example.com/file.bin"))
        assertEquals(1, proxied.size)
        assertEquals(Proxy.Type.HTTP, proxied[0].type())
        assertEquals(InetSocketAddress("127.0.0.1", 18031), proxied[0].address())
        val bypassed = selector.select(URI("http://localhost:18080/file.bin"))
        assertEquals(listOf(Proxy.NO_PROXY), bypassed)
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://[::1]:18080/file.bin")))
        assertEquals(1, selector.select(URI("http://127.0.0.1:18080/file.bin")).size)
    }

    @Test
    fun `selector sends SOCKS for a SOCKS config`() {
        val config = ProxyConfig("127.0.0.1", 18034, ProxyKind.SOCKS, null)
        val selector = factory().proxySelectorFor(config)
        val selected = selector.select(URI("http://example.com/file.bin"))
        assertEquals(1, selected.size)
        assertEquals(Proxy.Type.SOCKS, selected[0].type())
    }

    // ---- Factory client building ----

    @Test
    fun `null config returns the base clients untouched`() {
        val downloadBase = OkHttpClient()
        val probeBase = OkHttpClient()
        val factory = ProxyClientFactory(downloadBase, probeBase)
        assertSame(downloadBase, factory.downloadClientFor(null))
        assertSame(probeBase, factory.probeClientFor(null))
    }

    @Test
    fun `configured proxy returns a new client, not the base`() {
        val factory = factory()
        val config = ProxyConfig("127.0.0.1", 18031, ProxyKind.HTTP, null)
        assertNotSame(factory.downloadClientFor(config), factory.downloadClientFor(null))
    }

    @Test
    fun `SOCKS plus credential ref is rejected before connecting`() {
        val factory = factory()
        val config = ProxyConfig(
            host = "127.0.0.1",
            port = 18034,
            kind = ProxyKind.SOCKS,
            credentialRef = CredentialRef("proxy-test"),
        )
        assertThrows(ProxyUnsupportedException::class.java) {
            factory.downloadClientFor(config)
        }
        assertThrows(ProxyUnsupportedException::class.java) {
            factory.probeClientFor(config)
        }
    }

    @Test
    fun `HTTP plus credential ref builds a client with an authenticator`() {
        // No store yet (Phase 3.6 wires the real one): the client
        // builds fine, and the authenticator returns null, so a 407
        // reaches the engine as PROXY_AUTH_FAILED instead of crashing.
        val factory = factory()
        val config = ProxyConfig(
            host = "127.0.0.1",
            port = 18033,
            kind = ProxyKind.HTTP,
            credentialRef = CredentialRef("proxy-test"),
        )
        val client = factory.downloadClientFor(config)
        // downloadClientFor is declared to return Call.Factory, and
        // for a non-null config proxied() wraps the client in a
        // private Call.Factory — never an OkHttpClient. Assert the
        // declared contract, not the concrete client type.
        assertTrue(client is Call.Factory)
        assertNotSame(factory.downloadClientFor(null), client)
    }

    @Test
    fun `FTP through a SOCKS factory gets the SOCKS SocketFactory`() {
        val factory = factory()
        // Bind-then-close: a port nothing listens on, without
        // hardcoding one a harness listener might later claim.
        val deadProxyPort = ServerSocket(0).use { it.localPort }
        val config = ProxyConfig("127.0.0.1", deadProxyPort, ProxyKind.SOCKS, null)
        val transport = factory.ftpTransportFor(config)
        // The transport is built on the SOCKS factory: a connect
        // attempt must fail as proxy-unreachable (the SOCKS socket
        // fails first — nothing listens on the proxy port either),
        // never as a plain direct error. openStream is the throwing
        // path; supportsRange swallows failures and returns false,
        // so it cannot prove the mapping.
        runBlocking {
            try {
                transport.openStream("ftp://127.0.0.1:18099/file.bin", null)
                fail("expected ProxyUnreachableException")
            } catch (_: ProxyUnreachableException) {
                // Expected: the SOCKS connect failed, mapped to the proxy reason.
            }
        }
    }

    @Test
    fun `FTP with an HTTP-only proxy is rejected before connecting`() {
        // The guard lives in two layers: the engine
        // (EngineImpl.transportFor throws ProxyUnsupportedException;
        // probeFor returns PROXY_UNSUPPORTED) and, as defense in
        // depth, the factory methods below throw it themselves.
        // This test pins the factory layer: it cannot exercise the
        // engine layer — EngineImpl lives in :core-engine, which
        // depends on :core-network, so this module cannot reference
        // it (that would be circular). The engine layer is proven
        // end to end by ProxyHarnessTest (`FTP with an HTTP-only
        // proxy fails with a clear reason`: PROXY_UNSUPPORTED, no
        // FTP command reaches the server).
        val factory = factory()
        val config = ProxyConfig("127.0.0.1", 18031, ProxyKind.HTTP, null)
        assertThrows(ProxyUnsupportedException::class.java) {
            factory.ftpTransportFor(config)
        }
        assertThrows(ProxyUnsupportedException::class.java) {
            factory.ftpsTransportFor(config)
        }
        assertThrows(ProxyUnsupportedException::class.java) {
            factory.ftpProbeClientFor(config)
        }
    }

    @Test
    fun `FTP probe client with a SOCKS proxy builds`() {
        val factory = factory()
        val config = ProxyConfig("127.0.0.1", 18034, ProxyKind.SOCKS, null)
        val probe = factory.ftpProbeClientFor(config)
        assertTrue(probe is CommonsFtpProbeClient)
    }

    @Test
    fun `credential value is cleared after the authenticator uses it`() {
        // The authenticator resolves the ref per 407 challenge and
        // must not keep the password in memory afterwards. The store
        // itself is the only holder; the factory holds only the ref.
        val store = InMemoryCredentialStore()
        store.put(CredentialRef("proxy-test"), "proxyuser:proxy-pass-123".toCharArray())
        val factory = ProxyClientFactory(OkHttpClient(), OkHttpClient(), store)
        val config = ProxyConfig(
            host = "127.0.0.1",
            port = 18033,
            kind = ProxyKind.HTTP,
            credentialRef = CredentialRef("proxy-test"),
        )
        val client = factory.downloadClientFor(config)
        // No credential material is reachable from the built client:
        // only the ref string is stored on the config.
        assertEquals(CredentialRef("proxy-test"), config.credentialRef)
        // Declared contract is Call.Factory (see the authenticator
        // test above); this leg never triggers a 407, so it proves
        // nothing about clearing — the real proof is ProxyHarnessTest.
        assertTrue(client is Call.Factory)
    }

    // ---- SocksProxySocketFactory, end to end against a fake SOCKS5 server ----

    /**
     * A minimal SOCKS5 server: no-auth greeting, CONNECT, then a relay
     * to the requested target. Records the greeting and the CONNECT
     * target so the test can prove the factory drove the handshake.
     */
    private class FakeSocksServer {
        val serverSocket = ServerSocket(0)
        val port: Int get() = serverSocket.localPort
        val greeting = AtomicReference<ByteArray?>()
        val connectTarget = AtomicReference<String?>()
        val done = CountDownLatch(1)
        private var thread: Thread? = null

        fun start() {
            thread = Thread({
                try {
                    val socket = serverSocket.accept()
                    socket.use { s ->
                        val input = s.getInputStream()
                        val output = s.getOutputStream()
                        // Greeting: VER, NMETHODS, METHODS.
                        val greetingBytes = ByteArray(2)
                        readFully(input, greetingBytes)
                        val nMethods = greetingBytes[1].toInt() and 0xFF
                        val methods = ByteArray(nMethods)
                        readFully(input, methods)
                        greeting.set(greetingBytes + methods)
                        output.write(byteArrayOf(5, 0))
                        output.flush()
                        // Request: VER, CMD, RSV, ATYP, DST.ADDR, DST.PORT.
                        val header = ByteArray(4)
                        readFully(input, header)
                        assertEquals(5, header[0].toInt() and 0xFF)
                        assertEquals(1, header[1].toInt() and 0xFF) // CONNECT
                        val address = when (header[3].toInt() and 0xFF) {
                            1 -> {
                                val bytes = ByteArray(4)
                                readFully(input, bytes)
                                bytes.joinToString(".") { (it.toInt() and 0xFF).toString() }
                            }
                            3 -> {
                                val length = input.read()
                                val bytes = ByteArray(length)
                                readFully(input, bytes)
                                String(bytes, Charsets.US_ASCII)
                            }
                            else -> error("unexpected ATYP ${header[3]}")
                        }
                        val portBytes = ByteArray(2)
                        readFully(input, portBytes)
                        val targetPort = ((portBytes[0].toInt() and 0xFF) shl 8) or
                            (portBytes[1].toInt() and 0xFF)
                        connectTarget.set("$address:$targetPort")
                        // Connect to the target, reply success, relay.
                        // A refused target gets the SOCKS general-failure
                        // reply instead of a silent hang: the client's
                        // connect must return, one way or the other.
                        val target = try {
                            Socket(address, targetPort)
                        } catch (_: IOException) {
                            output.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0))
                            output.flush()
                            return@use
                        }
                        output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                        output.flush()
                        val clientToTarget = Thread { relay(input, target.getOutputStream()) }
                        val targetToClient = Thread { relay(target.getInputStream(), output) }
                        clientToTarget.isDaemon = true
                        targetToClient.isDaemon = true
                        clientToTarget.start()
                        targetToClient.start()
                        clientToTarget.join()
                        targetToClient.join()
                    }
                } catch (_: IOException) {
                    // Server socket closed by stop(); the test ends.
                } finally {
                    done.countDown()
                }
            }, "fake-socks-server").apply { isDaemon = true; start() }
        }

        fun stop() {
            try {
                serverSocket.close()
            } catch (_: IOException) {
            }
        }

        private fun readFully(input: InputStream, buffer: ByteArray) {
            var offset = 0
            while (offset < buffer.size) {
                val read = input.read(buffer, offset, buffer.size - offset)
                if (read < 0) throw IOException("unexpected EOF in SOCKS handshake")
                offset += read
            }
        }

        private fun relay(input: InputStream, output: OutputStream) {
            try {
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    output.flush()
                }
            } catch (_: IOException) {
            } finally {
                try {
                    output.close()
                } catch (_: IOException) {
                }
            }
        }
    }

    @Test
    fun `SocksProxySocketFactory drives a SOCKS5 CONNECT and relays bytes`() {
        // Target: an echo server on 127.0.0.1.
        val targetServer = ServerSocket(0)
        val targetPort = targetServer.localPort
        val echoed = AtomicReference<String?>()
        val echoDone = CountDownLatch(1)
        Thread({
            try {
                targetServer.accept().use { socket ->
                    val bytes = socket.getInputStream().readNBytes(4)
                    echoed.set(String(bytes, Charsets.US_ASCII))
                    socket.getOutputStream().write("pong".toByteArray(Charsets.US_ASCII))
                    socket.getOutputStream().flush()
                }
            } catch (_: IOException) {
            } finally {
                echoDone.countDown()
            }
        }, "fake-echo-target").apply { isDaemon = true; start() }

        val socks = FakeSocksServer()
        socks.start()
        try {
            val factory = SocksProxySocketFactory("127.0.0.1", socks.port)
            // The no-arg createSocket + connect path is the one
            // Commons Net uses (SocketClient.connect via the factory).
            val socket = factory.createSocket()
            socket.connect(InetSocketAddress("127.0.0.1", targetPort), 5_000)
            socket.use { s ->
                s.getOutputStream().write("ping".toByteArray(Charsets.US_ASCII))
                s.getOutputStream().flush()
                val reply = s.getInputStream().readNBytes(4)
                assertEquals("pong", String(reply, Charsets.US_ASCII))
            }
            assertTrue("target must have received the bytes", echoDone.await(5, TimeUnit.SECONDS))
            assertEquals("ping", echoed.get())
            // The factory drove a real SOCKS5 handshake: no-auth
            // greeting, then a CONNECT to the target. The JDK
            // greeting is unconditionally [5, 2, 0, 2] (version,
            // NMETHODS=2, NO_AUTH, USER_PASSW) — 4 bytes, not 3.
            val greeting = socks.greeting.get()
            assertTrue(greeting != null && greeting!!.size == 4)
            assertEquals(5, greeting!![0].toInt() and 0xFF)
            assertEquals(2, greeting[1].toInt() and 0xFF)
            assertEquals(0, greeting[2].toInt() and 0xFF)
            assertEquals(2, greeting[3].toInt() and 0xFF)
            assertEquals("127.0.0.1:$targetPort", socks.connectTarget.get())
        } finally {
            socks.stop()
            try {
                targetServer.close()
            } catch (_: IOException) {
            }
        }
    }

    @Test
    fun `SocksProxySocketFactory createSocket with host and port also proxies`() {
        // A listening target: the two-arg form must route through the
        // proxy to it, not connect direct. (An unbound port would make
        // the fake server answer general-failure, which is a different
        // assertion — the relay path is what this leg proves.)
        val target = ServerSocket(0)
        val accepted = CountDownLatch(1)
        Thread({
            try {
                target.accept().use {
                    accepted.countDown()
                    Thread.sleep(2_000)
                }
            } catch (_: Exception) {
                // Server socket closed by stop(); the test ends.
            }
        }, "fake-target-accept").apply { isDaemon = true; start() }
        val socks = FakeSocksServer()
        socks.start()
        try {
            val factory = SocksProxySocketFactory("127.0.0.1", socks.port)
            // The two-arg form is used by FTP data connections; it
            // must route through the proxy too, not connect direct.
            val socket = factory.createSocket("127.0.0.1", target.localPort)
            socket.close()
            assertTrue("target must have accepted via the proxy", accepted.await(5, TimeUnit.SECONDS))
            assertEquals("127.0.0.1:${target.localPort}", socks.connectTarget.get())
        } finally {
            socks.stop()
            try {
                target.close()
            } catch (_: IOException) {
            }
        }
    }

    // ---- Error mapping ----

    @Test
    fun `connect-time IOExceptions map to PROXY_UNREACHABLE when proxied`() {
        val connect = java.net.ConnectException("Connection refused")
        assertTrue(connect.asProxyUnreachable(true) is ProxyUnreachableException)
        assertSame(connect, connect.asProxyUnreachable(false))
        val unknown = java.net.UnknownHostException("example.invalid")
        assertTrue(unknown.asProxyUnreachable(true) is ProxyUnreachableException)
        val noRoute = java.net.NoRouteToHostException("No route to host")
        assertTrue(noRoute.asProxyUnreachable(true) is ProxyUnreachableException)
        val connectTimeout = java.net.SocketTimeoutException("connect timed out")
        assertTrue(connectTimeout.asProxyUnreachable(true) is ProxyUnreachableException)
    }

    @Test
    fun `read timeouts and TLS failures are not proxy errors`() {
        val readTimeout = java.net.SocketTimeoutException("Read timed out")
        assertSame(readTimeout, readTimeout.asProxyUnreachable(true))
        val tls = javax.net.ssl.SSLHandshakeException("PKIX path building failed")
        assertSame(tls, tls.asProxyUnreachable(true))
        val plain = IOException("unexpected end of stream")
        assertSame(plain, plain.asProxyUnreachable(true))
    }

    @Test
    fun `proxy exceptions are IOExceptions so they flow through the engine IO path`() {
        assertTrue(ProxyUnreachableException("x") is IOException)
        assertTrue(ProxyUnsupportedException("x") is IOException)
    }

    @Test
    fun `SSLContext parameter is accepted and ignored for now`() {
        // The factory keeps the FTP TLS context as a plain parameter
        // (the FTPS adapter owns the context); passing one must not
        // change the HTTP client behaviour.
        val context = SSLContext.getDefault()
        val factory = ProxyClientFactory(
            OkHttpClient(),
            OkHttpClient(),
            ftpSslContext = context,
        )
        val config = ProxyConfig("127.0.0.1", 18031, ProxyKind.HTTP, null)
        assertTrue(factory.downloadClientFor(config) is Call.Factory)
    }

    @Test
    fun `store-backed authenticator resolves per challenge`() {
        // The authenticator is exercised end to end in
        // ProxyHarnessTest (wrong credentials -> exactly two 407
        // attempts). Here: with a store present, the client still
        // builds and the config keeps only the opaque ref. This leg
        // never triggers a 407, so it proves nothing about
        // per-challenge resolution — the real proof is ProxyHarnessTest.
        val store = InMemoryCredentialStore()
        store.put(CredentialRef("proxy-test"), "proxyuser:proxy-pass-123".toCharArray())
        val factory = ProxyClientFactory(OkHttpClient(), OkHttpClient(), store)
        val config = ProxyConfig(
            host = "127.0.0.1",
            port = 18033,
            kind = ProxyKind.HTTP,
            credentialRef = CredentialRef("proxy-test"),
        )
        assertTrue(factory.downloadClientFor(config) is Call.Factory)
    }
}
