package com.dreamsofts.neodm.harness

import io.ktor.server.application.ApplicationCall

/**
 * Reflective access to the Netty channel behind a Ktor call (spike S-2,
 * research.md "Spike outcomes"). Ktor exposes no public API to close a
 * connection with a TCP RST; the only mechanism is Netty-level
 * (`SocketChannelConfig.setSoLinger(0)` + close).
 *
 * All access here is reflective on purpose: the harness must not take a
 * compile-time dependency on Ktor internals, so a Ktor upgrade cannot
 * break the harness build — only the runtime RST path. When the channel
 * cannot be reached, the caller falls back to a plain close and the gap
 * is visible in the contract test (never silently relabeled as a reset).
 */
object ChannelAccess {

    /** The Netty `Channel` object for this call, or null if unreachable. */
    fun channelFor(call: ApplicationCall): Any? {
        for (target in listOf(call.request, call)) {
            // Kotlin property `context` (ChannelHandlerContext) on
            // NettyApplicationRequest / NettyApplicationCall.
            try {
                val getter = target.javaClass.methods.firstOrNull {
                    it.name == "getContext" && it.parameterCount == 0
                }
                if (getter != null) {
                    getter.isAccessible = true
                    val context = getter.invoke(target)
                    if (context != null) return channelFromContext(context)
                }
            } catch (_: Exception) {
                // Fall through to the field scan.
            }
            var clazz: Class<*>? = target.javaClass
            while (clazz != null) {
                for (field in clazz.declaredFields) {
                    if (field.name != "context" && field.name != "channel") continue
                    try {
                        field.isAccessible = true
                        val value = field.get(target) ?: continue
                        if (field.name == "channel") return value
                        return channelFromContext(value)
                    } catch (_: Exception) {
                        // Try the next candidate.
                    }
                }
                clazz = clazz.superclass
            }
        }
        return null
    }

    private fun channelFromContext(context: Any): Any? = try {
        context.javaClass.getMethod("channel").invoke(context)
    } catch (_: Exception) {
        null
    }

    /** Flushes nothing; closes the channel — the peer sees a clean FIN. */
    fun close(channel: Any?) {
        if (channel == null) return
        try {
            channel.javaClass.getMethod("close").invoke(channel)
        } catch (_: Exception) {
            // Nothing left to try; the connection will close with the response.
        }
    }

    /**
     * Closes the channel with a TCP RST: `SO_LINGER 0` + close. Returns
     * true when the RST path was taken, false when the channel could not
     * be reached or the socket option could not be set (caller falls back
     * to [close] and reports the gap).
     */
    fun closeWithReset(channel: Any?): Boolean {
        if (channel == null) return false
        return try {
            val config = channel.javaClass.getMethod("config").invoke(channel)
            val setSoLinger = config.javaClass.getMethod(
                "setSoLinger", Int::class.javaPrimitiveType,
            )
            setSoLinger.invoke(config, 0)
            channel.javaClass.getMethod("close").invoke(channel)
            true
        } catch (_: Exception) {
            false
        }
    }
}
