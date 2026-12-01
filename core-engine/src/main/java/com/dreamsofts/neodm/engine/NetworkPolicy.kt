package com.dreamsofts.neodm.engine

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.dreamsofts.neodm.data.DownloadEntity
import com.dreamsofts.neodm.runtime.ThermalStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Phase 2.11 network policy (spec 008 US-11.1–US-11.4; contracts §7;
 * FR-1101–FR-1109; research Decisions 2.11-1/2.11-2/2.11-3).
 *
 * The policy is two halves. The pure half — [evaluateNetworkPolicy] —
 * decides, for one download row, the two global flags, and one
 * connectivity snapshot, whether the download may transfer and, when
 * not, which wait reason it parks with. It has no Android dependency
 * and no side effects, so the whole rule table is unit-testable
 * ([NetworkPolicyTest]). The live half — [NetworkPolicy] — is the
 * connectivity source: one `ConnectivityManager.NetworkCallback`
 * registration that turns the OS's view of the network into a
 * [StateFlow] of [ConnectivitySnapshot]s. The engine observes that flow
 * and re-evaluates every download on every change.
 *
 * The wait reason is stored in the row's existing `errorReason` column
 * (data-model §1.6): `WIFI_ONLY`, `METERED_NOT_ALLOWED`,
 * `CAPTIVE_PORTAL`, or null for a plain network loss. No new Room
 * column is needed.
 */

/** One reading of the device's connectivity (from the OS or a test fake). */
data class ConnectivitySnapshot(
    /** Any usable network is present. */
    val isConnected: Boolean,
    /** The active network is Wi-Fi (transport, not meteredness). */
    val isWifi: Boolean,
    /** The active network is metered (from `NET_CAPABILITY_NOT_METERED`). */
    val isMetered: Boolean,
    /** The active network reports a captive portal. */
    val isCaptivePortal: Boolean,
    /**
     * Beta (roaming policy, Settings-lane follow-up): the active
     * network is roaming (from `NET_CAPABILITY_NOT_ROAMING` — absent
     * means roaming). Default false — a snapshot built without it
     * never blocks a download on roaming, the same permissive
     * default as the power signals below.
     */
    val isRoaming: Boolean = false,
    /**
     * Phase 3.14 (T103): power + VPN signals, overlaid by the engine
     * from DeviceSignals (the network callback cannot see them).
     * Defaults are permissive — a snapshot built without them never
     * blocks a download on a power rule.
     */
    val isCharging: Boolean = true,
    val batteryPct: Int = 100,
    val thermalStatus: ThermalStatus = ThermalStatus.NONE,
    val isVpn: Boolean = false,
) {
    companion object {
        /** No network at all — the snapshot the engine starts from. */
        val NO_NETWORK = ConnectivitySnapshot(
            isConnected = false,
            isWifi = false,
            isMetered = false,
            isCaptivePortal = false,
        )
    }
}

/** Why a download waits for the network (stored verbatim as `errorReason`). */
enum class NetworkWaitReason {
    WIFI_ONLY,
    METERED_NOT_ALLOWED,
    CAPTIVE_PORTAL,
    /** Beta (roaming policy): the network is roaming and `stopOnRoaming` is ON. */
    ROAMING,
    /** Phase 3.14 (T103): the row requires charging and the device is not charging. */
    CHARGING_REQUIRED,
    /** Phase 3.14 (T103): the battery is below the row's minimum. */
    BATTERY_LOW,
    /** Phase 3.14 (T103): thermal status is SEVERE or worse. */
    THERMAL_LIMIT,
    /** Phase 3.14 (T103): the row requires a VPN and none is active. */
    VPN_REQUIRED,
}

/** The pure policy decision for one download on one snapshot. */
sealed interface NetworkDecision {
    /** The download may transfer on this network. */
    data object Allowed : NetworkDecision

    /**
     * The download must wait. [reason] is null for a plain network
     * loss and a [NetworkWaitReason] for a rule wait.
     */
    data class Wait(val reason: NetworkWaitReason?) : NetworkDecision
}

/**
 * The pure 2.11 rule evaluation (contracts §7.4, FR-1103–FR-1105).
 *
 * Precedence — loss first, then portal, then roaming, then Wi-Fi-only,
 * then metered: a download that cannot transfer at all waits for the
 * network itself (null reason), never for a rule about a network that
 * is not there.
 *
 * - Roaming (Beta): the network is roaming and `stopOnRoaming` is ON —
 *   the download waits with ROAMING. Roaming is a cost rule like
 *   metered, and it names the wait before the Wi-Fi-only / metered
 *   rules so the user sees "roaming" (not the less specific
 *   WIFI_ONLY / METERED_NOT_ALLOWED a roaming cellular network would
 *   otherwise produce). With `stopOnRoaming` OFF, roaming never
 *   blocks — the download transfers on the roaming network.
 * - Wi-Fi-only: the row's `wifiOnly` flag OR the global rule (FR-1103);
 *   a Wi-Fi-only download waits on any non-Wi-Fi network.
 * - Metered: the row's `allowMetered` flag wins where set (non-null);
 *   a null row flag inherits the global `allowMeteredGlobal` rule
 *   (FR-1104, research Decision 2.11-3 — the global rule would be
 *   unreachable otherwise). A disallowed download waits on a metered
 *   network.
 * - Meteredness comes from the snapshot, never from the transport
 *   (research Decision 2.11-1): a metered Wi-Fi waits a
 *   metered-disallowed download, and a free (unmetered) cellular
 *   connection runs it.
 */
fun evaluateNetworkPolicy(
    row: DownloadEntity,
    wifiOnlyGlobal: Boolean,
    allowMeteredGlobal: Boolean,
    snapshot: ConnectivitySnapshot,
    stopOnRoaming: Boolean = true,
): NetworkDecision {
    if (!snapshot.isConnected) return NetworkDecision.Wait(null)
    if (snapshot.isCaptivePortal) return NetworkDecision.Wait(NetworkWaitReason.CAPTIVE_PORTAL)
    if (stopOnRoaming && snapshot.isRoaming) return NetworkDecision.Wait(NetworkWaitReason.ROAMING)
    val wifiOnly = row.wifiOnly || wifiOnlyGlobal
    if (wifiOnly && !snapshot.isWifi) return NetworkDecision.Wait(NetworkWaitReason.WIFI_ONLY)
    val allowMetered = row.allowMetered ?: allowMeteredGlobal
    if (!allowMetered && snapshot.isMetered) {
        return NetworkDecision.Wait(NetworkWaitReason.METERED_NOT_ALLOWED)
    }
    // Phase 3.14 (T103): power + VPN rules, after the network rules.
    // Precedence inside this group is charging, then battery, then
    // thermal, then VPN — the first violated rule names the wait.
    if (row.requiresCharging && !snapshot.isCharging) {
        return NetworkDecision.Wait(NetworkWaitReason.CHARGING_REQUIRED)
    }
    val minBattery = row.minBatteryPct
    if (minBattery != null && snapshot.batteryPct < minBattery) {
        return NetworkDecision.Wait(NetworkWaitReason.BATTERY_LOW)
    }
    if (snapshot.thermalStatus == ThermalStatus.SEVERE ||
        snapshot.thermalStatus == ThermalStatus.CRITICAL ||
        snapshot.thermalStatus == ThermalStatus.SHUTDOWN ||
        snapshot.thermalStatus == ThermalStatus.EMERGENCY
    ) {
        return NetworkDecision.Wait(NetworkWaitReason.THERMAL_LIMIT)
    }
    if (row.requiresVpn && !snapshot.isVpn) {
        return NetworkDecision.Wait(NetworkWaitReason.VPN_REQUIRED)
    }
    return NetworkDecision.Allowed
}

/**
 * Beta Bug 3: roaming from the active network's capability facts.
 *
 * `notRoamingDeclared` is whether the active network declares
 * `NET_CAPABILITY_NOT_ROAMING` (null = the capabilities are unknown).
 * `roamingPositivelyReported` is whether a positive roaming signal
 * exists (today: none — the capabilities API cannot prove roaming,
 * and the telephony signal needs READ_PHONE_STATE, an owner
 * decision not taken here).
 *
 * Rule (fail-open): roaming blocks only on positive evidence.
 * `NET_CAPABILITY_NOT_ROAMING` is a positive attestation ("this
 * network is not roaming"); its absence is NOT evidence of roaming —
 * several carriers and OEM ROMs do not report it on a home network,
 * it is absent for VPN transports, and it is transiently absent
 * during network setup. Treating absence as roaming strands
 * home-network users behind the stop-on-roaming gate (default ON):
 * every mobile download parks in WAITING_NETWORK with ROAMING, and
 * the UI mislabels it "Waiting for Wi-Fi". The warn-before-data
 * dialog (default ON) remains the cellular cost guard.
 */
fun resolveRoaming(
    notRoamingDeclared: Boolean?,
    roamingPositivelyReported: Boolean = false,
): Boolean = roamingPositivelyReported

/** True when the file name is an HTML file (`.html` / `.htm`, any case). */
fun isHtmlFileName(fileName: String?): Boolean {
    if (fileName == null) return false
    val lower = fileName.lowercase()
    return lower.endsWith(".html") || lower.endsWith(".htm")
}

/**
 * True when the row's file is genuinely HTML — by the file name the
 * probe derived, or by the MIME type the probe reported — so a
 * `text/html` answer for it is the file itself, never a captive portal
 * (contracts §7.5). A name that merely contains "html" is not an HTML
 * file.
 */
fun isHtmlExpected(row: DownloadEntity): Boolean =
    isHtmlFileName(row.fileName) || row.mimeType == "text/html"

/** The connectivity source the engine observes (one registration, behind an interface). */
interface NetworkPolicy {
    /** The current connectivity, re-emitted on every network change. */
    val snapshot: StateFlow<ConnectivitySnapshot>
}

/**
 * The production [NetworkPolicy]: one `registerDefaultNetworkCallback`
 * registration (API 24+), refreshed from the active network on every
 * callback. Callbacks arrive on the connectivity thread by default, so
 * the snapshot is rebuilt from `activeNetwork` + its capabilities on
 * every event rather than trusting the callback's arguments.
 *
 * Meteredness is judged by the ABSENCE of
 * `NET_CAPABILITY_NOT_METERED` (research Decision 2.11-1) — never by
 * transport: a metered Wi-Fi is metered, a free cellular connection is
 * not. Null capabilities (no active network, or a network whose
 * capabilities are not yet known) are treated as metered — the safe
 * default: a download that disallows metered data never starts on an
 * unknown network. `NET_CAPABILITY_CAPTIVE_PORTAL` is read the same way.
 *
 * Requires `ACCESS_NETWORK_STATE` (declared in the manifest, T063).
 */
class ConnectivityManagerNetworkPolicy(
    private val connectivityManager: ConnectivityManager,
) : NetworkPolicy {

    private val _snapshot = MutableStateFlow(ConnectivitySnapshot.NO_NETWORK)
    override val snapshot: StateFlow<ConnectivitySnapshot> = _snapshot.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refresh()
        override fun onLost(network: Network) = refresh()
        override fun onCapabilitiesChanged(
            network: Network,
            capabilities: NetworkCapabilities,
        ) = refresh()

        override fun onUnavailable() = refresh()
    }

    init {
        connectivityManager.registerDefaultNetworkCallback(callback)
        refresh()
    }

    private fun refresh() {
        val network = connectivityManager.activeNetwork
        if (network == null) {
            _snapshot.value = ConnectivitySnapshot.NO_NETWORK
            return
        }
        val capabilities = connectivityManager.getNetworkCapabilities(network)
        _snapshot.value = ConnectivitySnapshot(
            isConnected = true,
            isWifi = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true,
            // Metered unless the network declares itself unmetered; null
            // capabilities are metered (safe default — see class doc).
            isMetered = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true,
            isCaptivePortal = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true,
            // Beta Bug 3: roaming resolves through [resolveRoaming] —
            // absence of the NOT_ROAMING attestation is not roaming.
            isRoaming = resolveRoaming(
                capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING),
            ),
            isVpn = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true,
        )
    }
}
