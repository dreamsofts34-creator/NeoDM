package com.dreamsofts.neodm.mcp

/**
 * Phase 7.3 (FR-726, contracts §8.6): the mDNS advertisement seam.
 *
 * The server advertises `_neodm-mcp._tcp.` so LAN clients can
 * resolve it without typing the IP. The seam keeps the server
 * unit-testable without `NsdManager`; the real implementation
 * ([McpModule], `NsdManagerMdnsAdvertiser`) registers with the
 * framework `NsdManager`.
 *
 * mDNS is best-effort: a registration failure must never fail the
 * server — the URL + fingerprint are always shown in Settings, so
 * the user can connect by IP. (A plain interface, not a `fun`
 * interface — it has two methods.)
 */
interface MdnsAdvertiser {
    fun start(serviceType: String, serviceName: String, port: Int)
    fun stop()
}
