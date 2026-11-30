package com.dreamsofts.neodm.harness

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.main
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.long
import com.dreamsofts.neodm.harness.scenarios.ManifestScenarios
import com.dreamsofts.neodm.harness.scenarios.NiaScenarios
import com.dreamsofts.neodm.harness.scenarios.RelayScenarios
import com.dreamsofts.neodm.harness.scenarios.SignedPlaylistScenarios
import com.dreamsofts.neodm.harness.scenarios.MediaScenarios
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

    private val ftpPort by option("--ftp-port", help = "FTP control port (explicit FTPS upgrades on this same port)")
        .int().default(18021)

    private val httpProxyPort by option("--http-proxy-port", help = "HTTP proxy port, no auth (Phase 2.10)")
        .int().default(18031)

    private val httpProxyPort2 by option("--http-proxy-port2", help = "Second HTTP proxy port, no auth (Phase 2.10, per-download override leg)")
        .int().default(18032)

    private val httpProxyAuthPort by option("--http-proxy-auth-port", help = "HTTP proxy port requiring Basic auth (Phase 2.10)")
        .int().default(18033)

    private val socksProxyPort by option("--socks-proxy-port", help = "SOCKS5 proxy port, no auth (Phase 2.10)")
        .int().default(18034)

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
                ftpPort = ftpPort,
                httpProxyPort = httpProxyPort,
                httpProxyPort2 = httpProxyPort2,
                httpProxyAuthPort = httpProxyAuthPort,
                socksProxyPort = socksProxyPort,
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
            // Phase 4.2 (T035): the cookie-gated page is an extra
            // scenario — registered here, never in FIRST_LIST, so
            // EXPECTED_COUNT stays 28. Phase 4.3 (T038) appends the
            // media pages the same way (SC-4.5). Phase 5.2 (T110)
            // appends the manifest scenarios the same way (SC-5.2/SC-5.3).
            // Phase 5.5 (T131) appends the signed playlist the same way
            // (SC-5.5). Phase 6.1/6.4 (T038) appends the NIA scenarios
            // the same way (SC-6.1/SC-6.4). Phase 7.4 (T077) appends
            // the relay scenarios the same way (SC-7.4).
            HarnessServer.start(
                config,
                extraScenarios = listOf(
                    MediaScenarios.cookieGatedPage(),
                    MediaScenarios.directMp4Page(),
                    MediaScenarios.hlsPage(),
                    MediaScenarios.mseBlobPage(),
                    ManifestScenarios.hlsManifests(),
                    ManifestScenarios.dashManifests(),
                    SignedPlaylistScenarios.signedPlaylist(),
                    NiaScenarios.weakHost(),
                    NiaScenarios.fastHost(),
                    NiaScenarios.killedLink(),
                    RelayScenarios.dropped(),
                    RelayScenarios.reset(),
                    RelayScenarios.slow(),
                ),
            )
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
        echo("  TLS-both  : https://localhost:${server.urls.tlsBothPort}/  (h2 + http/1.1)")
        echo(
            "  FTP       : ftp://localhost:${server.urls.ftpPort}/" +
                (lan?.let { "  (LAN: ftp://$it:${server.urls.ftpPort}/)" } ?: "") +
                "  (FTPS via AUTH TLS on the same port)",
        )
        echo(
            "  HTTP proxy: http://localhost:${server.urls.httpProxyPort}/" +
                "  (2nd: ${server.urls.httpProxyPort2}, auth: ${server.urls.httpProxyAuthPort}, SOCKS5: ${server.urls.socksProxyPort})",
        )
        echo("  test cert : ${config.certOut}  (install on test phones — see harness/README.md)")
        latch.await()
    }
}

fun main(args: Array<String>) = HarnessCommand().main(args)
