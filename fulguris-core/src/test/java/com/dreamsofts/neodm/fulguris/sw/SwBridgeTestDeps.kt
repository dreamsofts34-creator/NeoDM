package com.dreamsofts.neodm.fulguris.sw

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.ServiceWorkerClientCompat
import org.junit.Assert.assertTrue
import org.robolectric.RuntimeEnvironment

/**
 * Shared fakes for the Batch E bridge tests (spec 025 Batch E, §4):
 * a manual timeout scheduler, a recording platform (so
 * `install`/`destroy` run without a real WebView provider), and a
 * fake [WebResourceRequest] for the probe matrix.
 *
 * Robolectric (sdk=35 pin, see robolectric.properties): the bridge
 * parses JSON through `org.json` and builds `WebResourceResponse`s
 * (Android-framework classes, stubbed in plain JVM tests).
 */

/** Manual [SwTimeoutScheduler]: tasks run only when the test fires them. */
class ManualScheduler : SwTimeoutScheduler {
    data class Task(val delayMs: Long, val task: () -> Unit, var cancelled: Boolean = false)

    val tasks = mutableListOf<Task>()

    override fun schedule(delayMs: Long, task: () -> Unit): SwCancellable {
        val t = Task(delayMs, task)
        tasks.add(t)
        return SwCancellable { t.cancelled = true }
    }

    fun pending(): List<Task> = tasks.filter { !it.cancelled }

    fun fireAll() {
        pending().forEach { it.cancelled = true; it.task() }
    }

    fun fireNext() {
        pending().firstOrNull()?.let { it.cancelled = true; it.task() }
    }
}

/** A [ScriptHandler] that records `remove()`. */
class FakeScriptHandler : ScriptHandler {
    var removed = false
    override fun remove() {
        removed = true
    }
}

/**
 * Records every platform call `install`/`destroy` make, so the
 * bridge tests run without a real WebView provider (Robolectric's
 * `WebViewCompat` refuses the calls — its internal feature check
 * fails under the shadow).
 */
class TestPlatform {
    var clientSet = false
    /** The `ServiceWorkerClientCompat` the bridge installed (VS step 5: the observer tests call it). */
    var installedClient: ServiceWorkerClientCompat? = null
    var listenerAdded: String? = null
    var listenerRemoved: String? = null
    var scriptAdded: String? = null
    val scriptHandler = FakeScriptHandler()

    /** What `addDocumentStartScript` returns (null = the platform refused the script). */
    var scriptToReturn: ScriptHandler? = scriptHandler

    /** When true, `addWebMessageListener` throws (the platform refused the listener). */
    var listenerThrows = false

    /** Every `evaluateJavascript` script, in order (the commands the bridge sends the page). */
    val evaluateScripts = mutableListOf<String>()

    fun deps(
        clock: () -> Long = { 1_000_000L },
        randomUuid: () -> String = { "fixeduuid" },
        featureSupported: (String) -> Boolean = { true },
        binarySupported: Boolean = true,
        isMainThread: () -> Boolean = { true },
        scheduler: SwTimeoutScheduler = ManualScheduler(),
        directContextFactory: ((ServiceWorkerDownloadBridge, SwPendingPrepare) -> DirectContext)? = null,
    ) = SwBridgeDeps(
        clock = clock,
        randomUuid = randomUuid,
        featureSupported = featureSupported,
        binarySupported = binarySupported,
        isMainThread = isMainThread,
        mainThreadRunner = { it.run() },
        timeoutScheduler = scheduler,
        evaluateJavascript = { evaluateScripts.add(it) },
        setServiceWorkerClient = { clientSet = true; installedClient = it },
        addWebMessageListener = { _, name, _, _ ->
            if (listenerThrows) throw UnsupportedOperationException("no listener")
            listenerAdded = name
        },
        removeWebMessageListener = { _, name -> listenerRemoved = name },
        addDocumentStartScript = { _, script, _ -> scriptAdded = script; scriptToReturn },
        removeDocumentStartScript = { it.remove() },
        directContextFactory = directContextFactory,
    )
}

/** A [WebResourceRequest] for the probe tests (url + headers only). */
fun fakeRequest(url: String, headers: Map<String, String> = emptyMap(), mainFrame: Boolean = true) =
    object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun getMethod(): String = "GET"
        override fun getRequestHeaders(): Map<String, String> = headers
        override fun isForMainFrame(): Boolean = mainFrame
        override fun hasGesture(): Boolean = false
        override fun isRedirect(): Boolean = false
    }

/**
 * Installs a bridge on a Robolectric WebView with the test
 * platform (all four feature flags present). Asserts the install
 * succeeded — a failed install fails the test loudly.
 */
fun installedBridge(platform: TestPlatform, deps: SwBridgeDeps): ServiceWorkerDownloadBridge {
    val bridge = ServiceWorkerDownloadBridge(deps)
    val view = WebView(RuntimeEnvironment.getApplication())
    assertTrue(bridge.install(view))
    return bridge
}
