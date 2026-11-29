package com.dreamsofts.neodm.runtime

/**
 * One byte range for a ranged transfer: `[start, endInclusive]`.
 * `endInclusive == null` is the open-ended form (`bytes=start-`), used
 * when the total length is unknown. (The data-model §2.9 spells this
 * parameter as a `LongRange`, which cannot express the open-ended form
 * the engine already uses today — this type keeps that case honest
 * instead of smuggling in a sentinel end.)
 *
 * Lives in `:core-runtime` beside [TransportConnection]: the range is
 * a parameter of the transport contract, and the `:core-network` FTP
 * clients take it without depending on `:core-engine`.
 */
data class TransportRange(val start: Long, val endInclusive: Long?)

/**
 * Resume validators for a ranged transfer: the stored strong ETag,
 * else Last-Modified. HTTP sends them as `If-Range`; transports
 * without a validator concept (FTP) ignore them — FTP resume safety
 * rests on the probe's `SIZE` check instead.
 *
 * Lives in `:core-runtime` for the same reason as [TransportRange].
 */
data class TransportValidators(val etag: String?, val lastModified: String?)
