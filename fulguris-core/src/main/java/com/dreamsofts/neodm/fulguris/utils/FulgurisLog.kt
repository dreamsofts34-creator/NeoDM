package com.dreamsofts.neodm.fulguris.utils

import android.util.Log

/**
 * Minimal structured logger for the forked Fulguris core.
 *
 * NeoDM does not use Timber (the logger Fulguris was written against),
 * so the fork routes its log calls here instead of adding a new
 * logging dependency. The call shape mirrors Timber's
 * (`d/i/w/e(message)`, `w/e(throwable, message, args)`) so the forked
 * call sites stay close to the originals.
 *
 * NeoDM code; not forked from Fulguris.
 */
object FulgurisLog {
    private const val TAG = "Fulguris"

    fun v(message: String, vararg args: Any?) = Log.v(TAG, format(message, args))
    fun d(message: String, vararg args: Any?) = Log.d(TAG, format(message, args))
    fun i(message: String, vararg args: Any?) = Log.i(TAG, format(message, args))
    fun w(message: String, vararg args: Any?) = Log.w(TAG, format(message, args))
    fun w(throwable: Throwable, message: String, vararg args: Any?) =
        Log.w(TAG, format(message, args), throwable)
    fun e(message: String, vararg args: Any?) = Log.e(TAG, format(message, args))
    fun e(throwable: Throwable, message: String, vararg args: Any?) =
        Log.e(TAG, format(message, args), throwable)

    /** A logger writing under [tag] instead of the default tag. */
    fun tag(tag: String): TaggedLog = TaggedLog(tag)

    class TaggedLog(private val tag: String) {
        fun v(message: String, vararg args: Any?) = Log.v(tag, format(message, args))
        fun d(message: String, vararg args: Any?) = Log.d(tag, format(message, args))
        fun i(message: String, vararg args: Any?) = Log.i(tag, format(message, args))
        fun w(message: String, vararg args: Any?) = Log.w(tag, format(message, args))
        fun e(message: String, vararg args: Any?) = Log.e(tag, format(message, args))
    }

    private fun format(message: String, args: Array<out Any?>): String =
        if (args.isEmpty()) message else try {
            String.format(message, *args)
        } catch (_: Exception) {
            message
        }
}
