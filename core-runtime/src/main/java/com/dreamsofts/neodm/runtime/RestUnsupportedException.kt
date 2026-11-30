package com.dreamsofts.neodm.runtime

import java.io.IOException

/**
 * Phase 2.9 (FR-903, contracts §5.3): the FTP server rejected a `REST`
 * (restart-offset) request — it does not support resume. Thrown by a
 * transport's `openRange` instead of returning a connection, so the
 * engine can route it to the single-stream fallback (never a retryable
 * failure, never a pretend-resume). It MUST be caught before the
 * generic `IOException` catch in the engine: a `REST` rejection is a
 * capability fact about the server, not a transient failure, and must
 * never burn retry attempts.
 *
 * Lives in `:core-runtime` beside [TransportConnection]: it is thrown
 * by the `:core-network` FTP clients and caught by the `:core-engine`
 * workers, and neither side may depend on the other.
 */
class RestUnsupportedException(message: String) : IOException(message)
