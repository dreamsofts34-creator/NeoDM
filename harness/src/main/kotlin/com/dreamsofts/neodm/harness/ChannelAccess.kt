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
        // Ktor 3.x wraps the engine call in a RoutingCall when the request
        // goes through routing (verified at runtime: the call is
        // io.ktor.server.routing.RoutingCall) — the wrapper has no
        // `context` of its own. Unwrap first: RoutingCall ->
        // RoutingPipelineCall -> engine call (NettyApplicationCall),
        // which owns the ChannelHandlerContext.
        val engineCall = unwrapToEngineCall(call)
        var lastFailure: Exception? = null
        for (target in listOf(engineCall.request, engineCall)) {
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
            } catch (e: Exception) {
                lastFailure = e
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
                    } catch (e: Exception) {
                        lastFailure = e
                    }
                }
                clazz = clazz.superclass
            }
        }
        // Diagnostic, not just a null: the caller prints a generic warning,
        // so the actual cause (which reflective step failed, on which
        // runtime classes) must be visible here.
        System.err.println(
            "harness: channelFor: could not reach the Netty channel " +
                "(${call.javaClass.name} / ${call.request.javaClass.name})" +
                (lastFailure?.let { "; last failure: $it" } ?: "; no exception captured"),
        )
        return null
    }

    /**
     * Unwraps Ktor 3.x routing wrappers to the engine call:
     * RoutingCall.getPipelineCall() -> RoutingPipelineCall.getEngineCall()
     * -> NettyApplicationCall. Returns the call unchanged when it is not
     * wrapped (or a step fails). Reflective on purpose, like the rest of
     * this object — a Ktor upgrade changes the wrapper, not the build.
     */
    private fun unwrapToEngineCall(call: ApplicationCall): ApplicationCall {
        var current: Any = call
        for (methodName in listOf("getPipelineCall", "getEngineCall")) {
            val next = try {
                val method = current.javaClass.methods.firstOrNull {
                    it.name == methodName && it.parameterCount == 0
                } ?: break
                method.isAccessible = true
                method.invoke(current)
            } catch (_: Exception) {
                break
            } ?: break
            current = next
        }
        return current as? ApplicationCall ?: call
    }

    /**
     * The `Channel` of a `ChannelHandlerContext`. The `channel()` method
     * is declared on `AbstractChannelHandlerContext`, which is
     * package-private — so the method must be made accessible first, or
     * the invoke throws IllegalAccessException (verified at runtime).
     */
    private fun channelFromContext(context: Any): Any? {
        val method = context.javaClass.getMethod("channel")
        method.isAccessible = true
        return method.invoke(context)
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
        if (channel == null) {
            System.err.println("harness: closeWithReset: no channel (channelFor returned null)")
            return false
        }
        return try {
            val config = channel.javaClass.getMethod("config").invoke(channel)
            val setSoLinger = config.javaClass.getMethod(
                "setSoLinger", Int::class.javaPrimitiveType,
            )
            setSoLinger.invoke(config, 0)
            channel.javaClass.getMethod("close").invoke(channel)
            true
        } catch (e: Exception) {
            // The caller prints a generic warning, so the actual cause
            // must be visible here.
            System.err.println("harness: closeWithReset failed: $e")
            false
        }
    }
}
