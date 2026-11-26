package com.dreamsofts.neodm.harness

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.main
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.long
import java.util.concurrent.CountDownLatch

/**
 * Clikt entry point (plan §6, FR-019): all per-run parameters with
 * documented defaults; `--help` lists them. Startup prints the cleartext,
 * TLS, and TLS HTTP/2-only URLs (localhost + LAN address) plus the cert
 * PEM path, then blocks until Ctrl-C with a graceful stop.
 */
class HarnessCommand : CliktCommand(name = "neodm-harness") {

    // Clikt 5.x has no `help` constructor parameter (verified against the
    // clikt-core 5.1.0 sources): the help text is an open function.
    override fun help(context: Context): String =
        "NeoDM fault-injection harness: a local Ktor server that serves " +
            "21 deterministic download-fault scenarios for desktop tests and " +
            "phones on the LAN."

    private val host by option(
        "--host",
        help = "Bind host (default 0.0.0.0 so LAN phones can reach it; " +
            "127.0.0.1 for loopback-only)",
    ).default("0.0.0.0")

    private val httpPort by option("--http-port", help = "Cleartext HTTP port")
        .int().default(18080)

    private val httpsPort by option("--https-port", help = "TLS port (HTTP/1.1 + HTTP/2)")
        .int().default(18443)

    private val h2Port by option("--h2-port", help = "TLS HTTP/2-only port")
        .int().default(18444)

    private val fileSize by option(
        "--file-size",
        help = "Served file size: bytes (10485760) or a size (10MiB)",
    ).default("10MiB")

    private val faultOffset by option(
        "--fault-offset",
        help = "Fault byte offset: a percent (50%) or a byte count (default 50% of --file-size)",
    ).default("50%")

    private val slowRate by option(
        "--slow-rate",
        help = "Slow-scenario rate: bytes/s (262144) or a rate (256 KiB/s)",
    ).default("256 KiB/s")

    private val connectionLimit by option(
        "--connection-limit",
        help = "Max concurrent connections for the connection-limit scenario",
    ).int().default(2)

    private val signedUrlTtl by option(
        "--signed-url-ttl",
        help = "Seconds a signed URL stays valid",
    ).long().default(30)

    private val retryAfter by option(
        "--retry-after",
        help = "Retry-After value in seconds for 429/503",
    ).long().default(5)

    private val keystore: String? by option(
        "--keystore",
        help = "Reuse a developer-supplied keystore instead of generating one " +
            "(must use alias 'neodm-harness' and password 'harness-changeit')",
    )

    private val certOut by option(
        "--cert-out",
        help = "Where the exported test-certificate PEM is written",
    ).default("harness-cert.pem")

    override fun run() {
        val config = try {
            val size = HarnessConfig.parseBytes(fileSize)
            HarnessConfig(
                host = host,
                httpPort = httpPort,
                httpsPort = httpsPort,
                h2Port = h2Port,
                fileSize = size,
                faultOffset = HarnessConfig.parseOffset(faultOffset, size),
                slowRate = HarnessConfig.parseRate(slowRate),
                connectionLimit = connectionLimit,
                signedUrlTtl = signedUrlTtl,
                retryAfter = retryAfter,
                keystorePath = keystore,
                certOut = certOut,
            ).also { it.validate() }
        } catch (e: IllegalArgumentException) {
            echo("Error: ${e.message}", err = true)
            throw ProgramResult(1)
        }
        val server = try {
            HarnessServer.start(config)
        } catch (e: IllegalStateException) {
            echo("Error: ${e.message}", err = true)
            throw ProgramResult(1)
        }
        val latch = CountDownLatch(1)
        Runtime.getRuntime().addShutdownHook(Thread {
            server.stop()
            latch.countDown()
        })
        val lan = LanAddress.firstLanIpv4()
        echo("NeoDM fault-injection harness")
        echo(
            "  cleartext : http://localhost:${server.urls.httpPort}/" +
                (lan?.let { "  (LAN: http://$it:${server.urls.httpPort}/)" } ?: ""),
        )
        echo(
            "  TLS       : https://localhost:${server.urls.httpsPort}/" +
                (lan?.let { " (LAN: https://$it:${server.urls.httpsPort}/)" } ?: ""),
        )
        echo("  HTTP/2-only: https://localhost:${server.urls.h2Port}/")
        echo("  test cert : ${config.certOut}  (install on test phones — see harness/README.md)")
        latch.await()
    }
}

fun main(args: Array<String>) = HarnessCommand().main(args)
