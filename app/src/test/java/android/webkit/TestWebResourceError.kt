package android.webkit

/**
 * Test-only [WebResourceError]. Its no-arg constructor is
 * package-private, so a fake must live in the `android.webkit`
 * package to call it. Used by the browser error-card tests
 * (spec 021 A-05) to drive the modern
 * `WebViewClient.onReceivedError(view, request, error)` path.
 */
class TestWebResourceError(
    private val code: Int,
    private val desc: String,
) : WebResourceError() {
    override fun getErrorCode(): Int = code
    override fun getDescription(): CharSequence = desc
}
