package com.dreamsofts.neodm.mcp

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Environment
import android.os.StatFs
import com.dreamsofts.neodm.automation.AutomationGate
import com.dreamsofts.neodm.automation.DownloadCommands
import com.dreamsofts.neodm.data.AuditLogDao
import com.dreamsofts.neodm.data.EngineSettings
import com.dreamsofts.neodm.data.PairedDeviceDao
import com.dreamsofts.neodm.runtime.CredentialStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient

/** Qualifier for the server's own scope (supervisor + Default dispatcher). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class McpScope

/**
 * Phase 7.3 (T056, contracts §8.3): the `:mcp` Hilt wiring.
 *
 * The module binds the server, the registry, the transport, and the
 * seams. Chunk 7 (Lane 7B) replaced the Chunk 6 placeholders:
 *
 * - [PermissionGate] is the real [SettingsPermissionGate] over the
 *   Settings AI-access toggles (three categories, all default OFF).
 * - [AuditLogger] is the [RoomAuditLogger] writing the `audit_log`
 *   Room table (500-row ring).
 *
 * The registry receives the [AutomationGate]-wrapped commands, so
 * the `mcp_enabled` master switch is enforced on every external
 * call even before the permission gate lands.
 */
@Module
@InstallIn(SingletonComponent::class)
object McpModule {

    @Provides
    @Singleton
    @McpScope
    fun provideMcpScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Phase 7.7 (T071, Lane 7B): the real permission gate over the
     * Settings AI-access toggles — replaces the Chunk 6 deny-all
     * placeholder. The gate reads the toggles live on every call.
     */
    @Provides
    @Singleton
    fun providePermissionGate(settings: EngineSettings): PermissionGate =
        SettingsPermissionGate(
            downloads = settings.aiPermDownloads,
            queue = settings.aiPermQueue,
            browser = settings.aiPermBrowser,
        )

    /**
     * Phase 7.8 (T073, Lane 7B): the `audit_log` Room writer —
     * replaces the Chunk 6 no-op placeholder. Writes fire-and-forget
     * on the MCP scope; a failed write is counted, never thrown.
     * Provided as the concrete type as well, so the audit-log
     * screen can read its write-failure counter (T074).
     */
    @Provides
    @Singleton
    fun provideRoomAuditLogger(
        dao: AuditLogDao,
        @McpScope scope: CoroutineScope,
    ): RoomAuditLogger = RoomAuditLogger(dao, scope)

    @Provides
    @Singleton
    fun provideAuditLogger(logger: RoomAuditLogger): AuditLogger = logger

    /**
     * Phase 7.5 (T064/T066, Lane 7B): the pairing manager — tokens
     * via the 3.6 Keystore+Tink [CredentialStore], never DataStore.
     * `onPaired` writes `mcp_last_pairing_at` for the screen.
     */
    @Provides
    @Singleton
    fun providePairingManager(
        devices: PairedDeviceDao,
        credentials: CredentialStore,
        settings: EngineSettings,
    ): PairingManager = PairingManager(
        devices = devices,
        credentials = credentials,
        onPaired = { settings.setMcpLastPairingAt(it) },
    )

    @Provides
    @Singleton
    fun provideAutomationGate(
        settings: EngineSettings,
        commands: DownloadCommands,
    ): AutomationGate = AutomationGate(settings.mcpEnabled, commands)

    @Provides
    @Singleton
    fun provideToolRegistry(
        gatedCommands: AutomationGate,
        permissionGate: PermissionGate,
        audit: AuditLogger,
        browserTools: BrowserTools,
        settings: EngineSettings,
    ): McpToolRegistry = McpToolRegistry(
        commands = gatedCommands,
        permissionGate = permissionGate,
        audit = audit,
        freeDiskBytes = ::freeDiskBytes,
        // Beta (Settings lane): ask-before-remove ON refuses MCP
        // removals — the user must confirm in the app.
        askBeforeRemove = { settings.askBeforeRemove.first() },
        extraTools = browserTools,
    )

    /**
     * Phase 7.6 (T084/T085): the browser tools. The engine is null
     * in this graph — no app-process `BrowserEngine` instance exists
     * to inject (the `SystemWebViewEngine` lives in the NeoBrowserHost,
     * which the MCP graph does not reach; `BrowserBridge` is only a
     * `CaptureSink`, not an engine provider). So the tools refuse
     * with "browser not ready" at runtime until a remote-engine
     * proxy lands (named follow-up, `compile-7-6.md` + T100
     * handoffs). The tool logic itself is proven by `McpBrowserTest`
     * against a fake engine.
     */
    @Provides
    @Singleton
    fun provideBrowserTools(): BrowserTools = BrowserTools(engine = null)

    @Provides
    @Singleton
    fun provideNetworkSnapshotProvider(
        @ApplicationContext context: Context,
    ): NetworkSnapshotProvider {
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return NetworkSnapshotProvider {
            val network = connectivityManager.activeNetwork
                ?: return@NetworkSnapshotProvider NetworkSnapshot(false, false, emptyList())
            val capabilities = connectivityManager.getNetworkCapabilities(network)
                ?: return@NetworkSnapshotProvider NetworkSnapshot(false, false, emptyList())
            val addresses = runCatching {
                connectivityManager.getLinkProperties(network)?.linkAddresses
                    ?.map { it.address } ?: emptyList()
            }.getOrDefault(emptyList())
            NetworkSnapshot(
                wifiTransport = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                captivePortal = capabilities.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL,
                ),
                addresses = addresses,
            )
        }
    }

    @Provides
    @Singleton
    fun provideLocalNetworkAccess(): LocalNetworkAccess =
        // targetSdk 36: the ACCESS_LOCAL_NETWORK permission does not
        // exist yet (Android 17, targetSdk 37) — inbound LAN is
        // always allowed at this target; the fail-closed leg is
        // asserted via the seam in McpLanTest.
        LocalNetworkAccess { true }

    @Provides
    @Singleton
    fun provideLanTransport(
        @ApplicationContext context: Context,
        snapshotProvider: NetworkSnapshotProvider,
        localNetworkAccess: LocalNetworkAccess,
    ): LanTransport = LanTransport(
        keystoreFile = File(context.filesDir, "mcp-keystore.jks"),
        snapshotProvider = snapshotProvider,
        localNetworkAccess = localNetworkAccess,
    )

    @Provides
    @Singleton
    fun provideMdnsAdvertiser(
        @ApplicationContext context: Context,
    ): MdnsAdvertiser {
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
        return object : MdnsAdvertiser {
            private var listener: NsdManager.RegistrationListener? = null

            override fun start(serviceType: String, serviceName: String, port: Int) {
                val info = NsdServiceInfo().apply {
                    this.serviceType = serviceType
                    this.serviceName = serviceName
                    this.port = port
                }
                val registrationListener = object : NsdManager.RegistrationListener {
                    override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
                    override fun onRegistrationFailed(
                        serviceInfo: NsdServiceInfo,
                        errorCode: Int,
                    ) {}
                    override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
                    override fun onUnregistrationFailed(
                        serviceInfo: NsdServiceInfo,
                        errorCode: Int,
                    ) {}
                }
                listener = registrationListener
                // Best-effort (FR-726): a registration failure must
                // never fail the server — the URL is in Settings.
                runCatching {
                    nsdManager.registerService(
                        info,
                        NsdManager.PROTOCOL_DNS_SD,
                        registrationListener,
                    )
                }
            }

            override fun stop() {
                listener?.let { registered ->
                    runCatching { nsdManager.unregisterService(registered) }
                }
                listener = null
            }
        }
    }

    @Provides
    @Singleton
    fun provideMcpServer(
        settings: EngineSettings,
        registry: McpToolRegistry,
        pairing: PairingManager,
        transport: LanTransport,
        snapshotProvider: NetworkSnapshotProvider,
        mdnsAdvertiser: MdnsAdvertiser,
        relayTransport: RelayTransport,
        @McpScope scope: CoroutineScope,
    ): McpServer = McpServer(
        mcpEnabled = settings.mcpEnabled,
        autoOffMinutes = settings.mcpAutoOffMinutes,
        registry = registry,
        pairing = pairing,
        transport = transport,
        snapshotProvider = snapshotProvider,
        mdnsAdvertiser = mdnsAdvertiser,
        relayTransport = relayTransport,
        scope = scope,
    )

    /**
     * Phase 7.4 (T079/T080): the relay's own OkHttp client. A
     * WebSocket must never die on an idle read timeout, so the read
     * timeout is 0 (infinite); the 30s ping keeps NAT mappings alive
     * and the 10s connect timeout bounds a dead relay. Qualified —
     * the download/probe clients in `:core-network` are different
     * clients with different timeouts.
     */
    @Provides
    @Singleton
    @RelayOkHttp
    fun provideRelayOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .build()

    /**
     * Phase 7.4 (T080): the relay transport — the phone's outbound
     * WSS to the own Cloudflare relay. The base URL is null until
     * FR-738 (relay ownership/hostname) is decided; until then the
     * transport never connects (start() is a no-op) and the LAN
     * server runs alone. Dispatch is the registry's name-based entry
     * point, so relay calls pass the same permission gate + audit as
     * LAN calls, with the authenticated device id as caller id.
     */
    @Provides
    @Singleton
    fun provideRelayTransport(
        pairing: PairingManager,
        registry: McpToolRegistry,
        @RelayOkHttp client: OkHttpClient,
        @McpScope scope: CoroutineScope,
    ): RelayTransport = RelayTransport(
        pairing = pairing,
        relayBaseUrl = RelayTransport.RELAY_BASE_URL,
        clientFactory = { url, onMessage ->
            RelayClient(
                factory = RelayWebSocketFactory { request, listener ->
                    client.newWebSocket(request, listener)
                },
                relayUrl = url,
                scope = scope,
                onMessage = onMessage,
            )
        },
        dispatch = { toolName, args, callerId ->
            registry.callByName(toolName, args, callerId)
        },
        scope = scope,
    )

    /**
     * Free bytes on the primary shared storage (contracts §7.6).
     * The deprecated `getExternalStorageDirectory` is the only API
     * that answers "the storage downloads land on" at this target;
     * `StatFs.availableBytes` is the current, non-deprecated call.
     */
    @Suppress("DEPRECATION")
    private fun freeDiskBytes(): Long = runCatching {
        StatFs(Environment.getExternalStorageDirectory().path).availableBytes
    }.getOrDefault(0L)
}
