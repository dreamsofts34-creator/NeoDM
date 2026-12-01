package android.webkit

/**
 * Test-only [SslErrorHandler]. Its no-arg constructor is
 * package-private, so a fake must live in the `android.webkit`
 * package to call it. Records whether the load was proceeded or
 * cancelled (spec 021 A-07).
 */
class TestSslErrorHandler : SslErrorHandler() {
    var proceeded = false
    var cancelled = false

    override fun proceed() {
        proceeded = true
    }

    override fun cancel() {
        cancelled = true
    }
}
