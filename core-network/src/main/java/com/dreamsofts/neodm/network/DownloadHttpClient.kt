package com.dreamsofts.neodm.network

import java.util.concurrent.TimeUnit
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol

/**
 * OkHttp client factories (research Decisions 1, 2, 9, 10).
 *
 * - [download]: HTTP/1.1-only, no OkHttp retry (the engine owns retry),
 *   `Accept-Encoding: identity` is set per request, `readTimeout = 0`
 *   (the stall watchdog owns the 20 s rule — OkHttp's default 10 s read
 *   timeout would fire before it and misclassify stalls as timeouts).
 *   Dispatcher and connection pool are sized to the worker pool
 *   (research Decision 10): `maxRequests = 512`, `maxRequestsPerHost =
 *   128`, pool 128 idle connections / 5 min keep-alive — the defaults
 *   (64 / 5 / 5 idle) would silently serialize parallel workers.
 * - [probe]: HTTP/1.1-only like [download] (CI-fix-30, F09 — the
 *   probe used the default protocols incl. HTTP/2 and threw
 *   `IOException` / NETWORK_ERROR against hosts the HTTP/1.1-only
 *   download client reaches; 1DM has no probe gate at all, so the
 *   probe must at least share the download client's proven-working
 *   transport config), 10 s connect/read timeouts (the probe is one
 *   small request). Both clients have `followRedirects = false` — the
 *   probe and the worker implement their own redirect loop (max 20 hops,
 *   trail recorded, cross-host credential stripping).
 */
object DownloadHttpClient {

    /**
     * Phase 3.14 (T105): [dns] overrides the resolver (DoH when the
     * app wires it); null keeps OkHttp's system resolver.
     */
    fun create(dns: Dns? = null): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 512
                maxRequestsPerHost = 128
            },
        )
        .connectionPool(ConnectionPool(128, 5, TimeUnit.MINUTES))
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .apply { if (dns != null) dns(dns) }
        .build()
        // Lane 4A compile unblock (2026-11-28 ~02:05 PKT): `create()` built
        // the client into `builder` but never returned it, so core-network
        // did not compile ("Missing return statement"). The sibling
        // `createProbeClient` below returns its builder the same way.
        // Phase 3 lane: please review — one line, no behaviour change.
        return builder
    }

    fun createProbeClient(dns: Dns? = null): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
        if (dns != null) builder.dns(dns)
        return builder.build()
    }
}
