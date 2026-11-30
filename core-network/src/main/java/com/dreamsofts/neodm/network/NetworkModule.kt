package com.dreamsofts.neodm.network

import com.dreamsofts.neodm.runtime.CredentialStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import javax.inject.Qualifier
import javax.inject.Singleton
import okhttp3.Dns
import okhttp3.OkHttpClient

/** Qualifier for the probe/general OkHttp client (default protocols). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ProbeOkHttp

/** Qualifier for the HTTP/1.1-only download client. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DownloadOkHttp

/**
 * Hilt bindings for `:core-network` (Phase 1.1, T024): the two OkHttp
 * clients (probe with default protocols, download HTTP/1.1-only) and the
 * probe client. Replaces the Phase 0 placeholder object.
 */
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    /** Package marker for the module shell. */
    const val MODULE_NAME: String = "core-network"

    /**
     * Phase 3.14 (T105): the optional [Dns] binding is the DoH
     * resolver when :app provides it, empty otherwise (unit tests,
     * engines built without the app graph) — the clients then keep
     * the system resolver exactly as before.
     */
    @Provides
    @Singleton
    @ProbeOkHttp
    fun provideProbeClient(dns: Optional<Dns>): OkHttpClient =
        DownloadHttpClient.createProbeClient(dns = dns.orElse(null))

    @Provides
    @Singleton
    @DownloadOkHttp
    fun provideDownloadClient(dns: Optional<Dns>): OkHttpClient =
        DownloadHttpClient.create(dns = dns.orElse(null))

    @Provides
    @Singleton
    fun provideProbeClientImpl(@ProbeOkHttp client: OkHttpClient): ProbeClient =
        OkHttpProbeClient(client)

    /**
     * Phase 6.4 (T042, FR-642): the dead-link health probe client —
     * `GET Range: bytes=0-0` only, never HEAD. Built on the probe
     * OkHttp client (followRedirects(false) — the manual redirect
     * loop enforces the hop cap).
     */
    @Provides
    @Singleton
    fun provideHealthProbeClient(@ProbeOkHttp client: OkHttpClient): HealthProbeClient =
        HealthProbeClient(client)

    /**
     * Phase 2.10 (T056/T058, contracts §6.1/§6.3/§6.4): the proxy
     * factory — one instance built from the two base clients. The
     * credential store is absent until Phase 3.6 (Keystore+Tink), so
     * production proxy auth is unavailable until then; a credential
     * reference with no store fails the challenge (the authenticator
     * returns null → the 407 reaches the engine as
     * `PROXY_AUTH_FAILED`). The engine builds per-download clients
     * from this factory; the base clients themselves are never
     * proxied, so downloads without a proxy configured behave exactly
     * as before 2.10.
     */
    @Provides
    @Singleton
    fun provideProxyClientFactory(
        @DownloadOkHttp downloadClient: OkHttpClient,
        @ProbeOkHttp probeClient: OkHttpClient,
        credentialStore: Optional<CredentialStore>,
    ): ProxyClientFactory = ProxyClientFactory(
        baseDownloadClient = downloadClient,
        baseProbeClient = probeClient,
        credentialStore = if (credentialStore.isPresent) credentialStore.get() else null,
    )
}
