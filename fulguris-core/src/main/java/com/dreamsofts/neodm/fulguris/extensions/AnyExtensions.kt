package com.dreamsofts.neodm.fulguris.extensions

/**
 * Forked from Fulguris into NeoDM (spec 019): re-packaged to
 * com.dreamsofts.neodm.fulguris.extensions; only the identity-hash
 * helpers the core's logging uses are carried over.
 */

/**
 * Identity Hash Code
 */
val Any.ihc: Int
    get() = System.identityHashCode(this)

/**
 * Identity Hash Code as hexadecimal encoded string.
 * Notably useful to use in logs for objects with multiple instances.
 */
val Any.ihs: String
    get() = "%08X".format(ihc)
