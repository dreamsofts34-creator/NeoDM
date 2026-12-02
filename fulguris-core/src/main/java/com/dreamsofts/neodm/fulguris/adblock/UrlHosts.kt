package com.dreamsofts.neodm.fulguris.adblock

/**
 * The validated host of an http(s) URL (spec 025 Batch C, §7): the
 * host extractor the pipeline's per-site checks use. Returns null for
 * non-http(s) URLs, empty hosts, and hosts with characters outside
 * letters/digits/`.`/`-` (a hostile URL never becomes a site key).
 */
fun hostOf(url: String): String? {
    val lower = url.lowercase()
    if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
    val afterScheme = lower.substringAfter("://")
    val hostPort = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
    val host = hostPort.substringBefore(':')
    if (host.isEmpty()) return null
    if (!host.all { it.isLetterOrDigit() || it == '.' || it == '-' }) return null
    if (host.startsWith('.') || host.endsWith('.') || host.contains("..")) return null
    return host
}
