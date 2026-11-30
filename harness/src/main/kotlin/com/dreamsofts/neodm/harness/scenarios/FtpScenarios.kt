package com.dreamsofts.neodm.harness.scenarios

import com.dreamsofts.neodm.harness.Certs
import com.dreamsofts.neodm.harness.DeterministicBytes
import com.dreamsofts.neodm.harness.HarnessConfig
import com.dreamsofts.neodm.harness.RequestLog
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * One FTP command-log entry (Phase 2.9, FR-908). The `PASS` argument
 * is recorded as `<redacted>` — never the password — and no other
 * entry carries a credential value.
 */
data class FtpCommandEntry(
    val sequence: Long,
    val timestamp: Instant,
    val connectionId: Long,
    val command: String,
    val argument: String?,
    val replyCode: Int,
    /** True once this control connection upgraded to TLS (`AUTH TLS`). */
    val tls: Boolean,
    /** Bytes written on the data connection (RETR only, else 0). */
    val bytesServed: Long,
)

/** In-memory FTP command log (same shape as [RequestLog]: capped queue, monotonic sequence). */
class FtpCommandLog {
    companion object {
        const val MAX_ENTRIES = 100_000
    }

    private val queue = ConcurrentLinkedQueue<FtpCommandEntry>()
    private val sequence = AtomicLong(0)

    fun add(
        connectionId: Long,
        command: String,
        argument: String?,
        replyCode: Int,
        tls: Boolean,
        bytesServed: Long = 0,
    ): FtpCommandEntry {
        val entry = FtpCommandEntry(
            sequence = sequence.incrementAndGet(),
            timestamp = Instant.now(),
            connectionId = connectionId,
            command = command,
            argument = if (command == "PASS") "<redacted>" else argument,
            replyCode = replyCode,
            tls = tls,
            bytesServed = bytesServed,
        )
        queue.add(entry)
        while (queue.size > MAX_ENTRIES) queue.poll()
        return entry
    }

    fun snapshot(): List<FtpCommandEntry> = queue.toList()

    fun toJson(): String {
        val sb = StringBuilder("[")
        var first = true
        for (e in queue) {
            if (!first) sb.append(',')
            first = false
            sb.append("""{"sequence":${e.sequence},"connectionId":${e.connectionId},""")
            sb.append(""""command":${RequestLog.jsonString(e.command)},""")
            sb.append(""""argument":${e.argument?.let { RequestLog.jsonString(it) } ?: "null"},""")
            sb.append(""""replyCode":${e.replyCode},"tls":${e.tls},"bytesServed":${e.bytesServed}}""")
        }
        sb.append(']')
        return sb.toString()
    }
}

/**
 * Minimal FTP/FTPS server scenario (Phase 2.9, FR-908, T046). Own
 * test-only code, no shipped dependency: `USER`/`PASS`, `REST`/`RETR`,
 * `PASV`, `SIZE`, `FEAT`; FTPS via the harness's existing runtime TLS
 * certificate generation (the same keystore as the HTTPS listeners —
 * explicit `AUTH TLS` upgrades the control connection, `PROT P`
 * wraps the data connection).
 *
 * Served file: the same deterministic bytes as the HTTP scenarios
 * (`DeterministicBytes`, generation 1), `SIZE` = the configured file
 * size. One control connection per transfer, like the engine's
 * workers; passive mode only — `PORT` is answered 502 and never
 * honoured.
 *
 * Modes, selected by the requested path:
 * - `/file.bin` — normal: `REST` supported, full serve.
 * - `/no-rest/file.bin` — `REST` unsupported: `REST` is answered 502.
 * - `/drop/file.bin` — the FIRST `RETR` of the run serves 50% of the
 *   requested range, then closes the data connection without the 226
 *   reply (a mid-download drop); later `RETR`s serve fully.
 *
 * The mode is latched per control connection from the most recent
 * `SIZE` path: the probe tests `REST` before any `RETR`, and both the
 * probe and the transfer sequences always issue `SIZE` before `REST`,
 * so the mode is known by the time `REST` arrives. (`FEAT` always
 * lists `REST STREAM` — the probe tests the capability directly and
 * never trusts the advertisement.)
 *
 * Credentials: anonymous login always succeeds; any other user must
 * be [VALID_USER] with [VALID_PASSWORD] (anything else → 530). The
 * engine tests hardcode the same pair (documented here and in
 * `SCENARIOS.md`); the server never logs a password.
 */
object FtpScenarios {

    /** The only accepted non-anonymous login (tests hardcode the same pair). */
    const val VALID_USER = "neodm"

    /** The only accepted password for [VALID_USER] (tests hardcode the same value). */
    const val VALID_PASSWORD = "neodm-ftp-test"

    const val MODE_NORMAL = "normal"
    const val MODE_NO_REST = "no-rest"
    const val MODE_DROP = "drop"

    /** Path prefix → mode. */
    fun modeForPath(path: String): String = when {
        path.startsWith("/no-rest/") -> MODE_NO_REST
        path.startsWith("/drop/") -> MODE_DROP
        else -> MODE_NORMAL
    }
}

/**
 * The FTP server: one control listener, one thread per control
 * connection, passive data connections. Started by [HarnessServer]
 * alongside the HTTP listeners; `stop()` is idempotent.
 */
class FtpServer private constructor(
    private val config: HarnessConfig,
    private val log: FtpCommandLog,
    private val sslContext: SSLContext,
    private val listener: ServerSocket,
) {
    /** Actual bound control port (OS-assigned when the config uses port 0). */
    val actualPort: Int get() = listener.localPort

    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "neodm-ftp-session").apply { isDaemon = true }
    }
    private val sessions = ConcurrentHashMap<Long, Socket>()
    private val connectionIds = AtomicLong(0)
    private val stopped = AtomicBoolean(false)
    private val dropFired = AtomicBoolean(false)

    init {
        Thread({
            while (!stopped.get()) {
                try {
                    val socket = listener.accept()
                    val id = connectionIds.incrementAndGet()
                    sessions[id] = socket
                    executor.execute {
                        try {
                            FtpSession(id, socket, this).run()
                        } finally {
                            sessions.remove(id)
                            try {
                                socket.close()
                            } catch (_: Exception) {
                            }
                        }
                    }
                } catch (_: Exception) {
                    if (stopped.get()) return@Thread
                }
            }
        }, "neodm-ftp-accept").apply { isDaemon = true }.start()
    }

    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        try {
            listener.close()
        } catch (_: Exception) {
        }
        for (socket in sessions.values) {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
        executor.shutdownNow()
    }

    companion object {
        fun start(
            config: HarnessConfig,
            keyStore: KeyStore,
            log: FtpCommandLog,
        ): FtpServer {
            val sslContext = run {
                val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
                kmf.init(keyStore, Certs.STORE_PASSWORD.toCharArray())
                SSLContext.getInstance("TLS").apply {
                    init(kmf.keyManagers, null, null)
                }
            }
            val listener = ServerSocket(config.ftpPort, 50, InetAddress.getByName(config.host))
            return FtpServer(config, log, sslContext, listener)
        }
    }

    /**
     * One control connection: a strict line reader, one command at a
     * time. The data connection is accepted on `RETR` from the PASV
     * listener opened by the preceding `PASV` command.
     */
    private inner class FtpSession(
        private val connectionId: Long,
        private var socket: Socket,
        private val server: FtpServer,
    ) {
        private var loggedIn = false
        private var username: String? = null
        private var restOffset: Long = 0
        private var tls = false
        private var protP = false
        private var mode = FtpScenarios.MODE_NORMAL
        private var pasvListener: ServerSocket? = null

        fun run() {
            var reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            var writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
            reply(writer, 220, "NeoDM harness FTP ready")
            try {
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    val space = line.indexOf(' ')
                    val command = (if (space < 0) line else line.substring(0, space)).trim().uppercase()
                    val argument = if (space < 0) null else line.substring(space + 1).trim()
                    when (command) {
                        "USER" -> {
                            username = argument
                            log(command, argument, 331)
                            reply(writer, 331, "Password required")
                        }
                        "PASS" -> {
                            val code = if (username == "anonymous" ||
                                (username == FtpScenarios.VALID_USER && argument == FtpScenarios.VALID_PASSWORD)
                            ) {
                                loggedIn = true
                                230
                            } else {
                                530
                            }
                            // The argument is redacted by the log itself.
                            log(command, argument, code)
                            reply(writer, code, if (code == 230) "Login successful" else "Login incorrect")
                        }
                        "SYST" -> {
                            log(command, argument, 215)
                            reply(writer, 215, "UNIX Type: L8")
                        }
                        "FEAT" -> {
                            log(command, argument, 211)
                            sendMultiline(
                                writer, 211,
                                listOf(
                                    "Extensions supported:",
                                    " AUTH TLS",
                                    " REST STREAM",
                                    " SIZE",
                                    " PASV",
                                    " UTF8",
                                ),
                            )
                        }
                        "AUTH" -> {
                            if (argument?.uppercase() != "TLS") {
                                log(command, argument, 504)
                                reply(writer, 504, "Unknown AUTH type")
                            } else if (tls) {
                                log(command, argument, 503)
                                reply(writer, 503, "Already using TLS")
                            } else {
                                log(command, argument, 234)
                                reply(writer, 234, "AUTH TLS successful")
                                // Upgrade the control connection in
                                // place; the old plain socket is closed
                                // by the wrapper (autoClose = true).
                                val tlsSocket = sslContext.socketFactory.createSocket(
                                    socket, socket.inetAddress.hostAddress, socket.port, true,
                                ) as SSLSocket
                                tlsSocket.useClientMode = false
                                tlsSocket.startHandshake()
                                socket = tlsSocket
                                tls = true
                                reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                                writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
                            }
                        }
                        "PBSZ" -> {
                            if (!tls) {
                                log(command, argument, 503)
                                reply(writer, 503, "PBSZ requires TLS")
                            } else {
                                log(command, argument, 200)
                                reply(writer, 200, "PBSZ 0 successful")
                            }
                        }
                        "PROT" -> {
                            if (!tls) {
                                log(command, argument, 503)
                                reply(writer, 503, "PROT requires TLS")
                            } else if (argument?.uppercase() == "P") {
                                protP = true
                                log(command, argument, 200)
                                reply(writer, 200, "PROT P successful")
                            } else {
                                log(command, argument, 200)
                                reply(writer, 200, "PROT ${argument ?: "C"} successful")
                            }
                        }
                        "TYPE" -> {
                            if (!loggedIn) {
                                log(command, argument, 530)
                                reply(writer, 530, "Please login first")
                            } else {
                                log(command, argument, 200)
                                reply(writer, 200, "Type set to ${argument ?: "I"}")
                            }
                        }
                        "PASV" -> {
                            if (!loggedIn) {
                                log(command, argument, 530)
                                reply(writer, 530, "Please login first")
                            } else {
                                try {
                                    pasvListener?.close()
                                } catch (_: Exception) {
                                }
                                val dataListener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
                                pasvListener = dataListener
                                val port = dataListener.localPort
                                log(command, argument, 227)
                                reply(
                                    writer, 227,
                                    "Entering Passive Mode (127,0,0,1,${port / 256},${port % 256})",
                                )
                            }
                        }
                        "PORT" -> {
                            // Active mode is never honoured (FR-902).
                            log(command, argument, 502)
                            reply(writer, 502, "Active mode not supported")
                        }
                        "SIZE" -> {
                            if (!loggedIn) {
                                log(command, argument, 530)
                                reply(writer, 530, "Please login first")
                            } else if (argument == null) {
                                log(command, argument, 501)
                                reply(writer, 501, "SIZE requires a path")
                            } else {
                                // The session mode follows the file being
                                // accessed (see the class doc).
                                mode = FtpScenarios.modeForPath(argument)
                                log(command, argument, 213)
                                reply(writer, 213, config.fileSize.toString())
                            }
                        }
                        "REST" -> {
                            if (!loggedIn) {
                                log(command, argument, 530)
                                reply(writer, 530, "Please login first")
                            } else if (mode == FtpScenarios.MODE_NO_REST) {
                                log(command, argument, 502)
                                reply(writer, 502, "REST not supported")
                            } else {
                                val offset = argument?.toLongOrNull()
                                if (offset == null || offset < 0 || offset > config.fileSize) {
                                    log(command, argument, 501)
                                    reply(writer, 501, "Invalid REST offset")
                                } else {
                                    restOffset = offset
                                    log(command, argument, 350)
                                    reply(writer, 350, "Restart position accepted ($offset)")
                                }
                            }
                        }
                        "RETR" -> {
                            if (!loggedIn) {
                                log(command, argument, 530)
                                reply(writer, 530, "Please login first")
                            } else if (argument == null) {
                                log(command, argument, 501)
                                reply(writer, 501, "RETR requires a path")
                            } else {
                                mode = FtpScenarios.modeForPath(argument)
                                serveFile(writer, argument)
                            }
                        }
                        "NOOP" -> {
                            log(command, argument, 200)
                            reply(writer, 200, "OK")
                        }
                        "QUIT" -> {
                            log(command, argument, 221)
                            reply(writer, 221, "Goodbye")
                            return
                        }
                        else -> {
                            log(command, argument, 502)
                            reply(writer, 502, "Command not implemented")
                        }
                    }
                }
            } catch (_: Exception) {
                // Client went away; the session ends.
            } finally {
                try {
                    pasvListener?.close()
                } catch (_: Exception) {
                }
            }
        }

        private fun log(command: String, argument: String?, replyCode: Int, bytesServed: Long = 0) {
            this@FtpServer.log.add(connectionId, command, argument, replyCode, tls, bytesServed)
        }

        private fun reply(writer: BufferedWriter, code: Int, message: String) {
            writer.write("$code $message\r\n")
            writer.flush()
        }

        private fun sendMultiline(writer: BufferedWriter, code: Int, lines: List<String>) {
            for ((index, line) in lines.withIndex()) {
                val sep = if (index == lines.size - 1) " " else "-"
                writer.write("$code$sep$line\r\n")
            }
            writer.flush()
        }

        /**
         * Serves `[restOffset, fileSize)` of the deterministic file on
         * the PASV data connection. 150 first, then the bytes, then
         * 226 — except the drop mode's first `RETR`, which writes half
         * the range and closes the data socket without a 226.
         */
        private fun serveFile(writer: BufferedWriter, path: String) {
            val listener = pasvListener
            if (listener == null) {
                log("RETR", path, 425)
                reply(writer, 425, "Use PASV first")
                return
            }
            pasvListener = null
            val start = restOffset.coerceIn(0, config.fileSize)
            restOffset = 0
            val total = config.fileSize - start
            val drop = mode == FtpScenarios.MODE_DROP && !dropFired.getAndSet(true)
            val toServe = if (drop) total / 2 else total
            // One log entry per RETR, with the final outcome: the 150
            // reply is sent first, but the entry records the transfer's
            // end state (226 + bytes served, or 150 + half the bytes
            // for a drop — the 226 never arrives there).
            reply(writer, 150, "Opening data connection")
            var served = 0L
            try {
                listener.soTimeout = 10_000
                val rawData = listener.accept()
                val dataSocket = if (protP) {
                    val tlsData = sslContext.socketFactory.createSocket(
                        rawData, rawData.inetAddress.hostAddress, rawData.port, true,
                    ) as SSLSocket
                    tlsData.useClientMode = false
                    tlsData.startHandshake()
                    tlsData
                } else {
                    rawData
                }
                dataSocket.use { socket ->
                    socket.getOutputStream().use { out ->
                        var offset = start
                        var remaining = toServe
                        val chunk = ByteArray(8192)
                        while (remaining > 0) {
                            val n = minOf(remaining, chunk.size.toLong()).toInt()
                            val bytes = DeterministicBytes.chunk(offset, n, generation = 1)
                            out.write(bytes)
                            offset += n
                            remaining -= n
                            served += n
                        }
                        out.flush()
                    }
                }
            } catch (_: Exception) {
                // Accept/write failed — the client sees a short read.
            } finally {
                try {
                    listener.close()
                } catch (_: Exception) {
                }
            }
            if (drop) {
                // No 226: the client must treat this as a dropped
                // transfer and resume from its durable offset.
                log("RETR", path, 150, served)
            } else {
                log("RETR", path, 226, served)
                reply(writer, 226, "Transfer complete")
            }
        }
    }
}
