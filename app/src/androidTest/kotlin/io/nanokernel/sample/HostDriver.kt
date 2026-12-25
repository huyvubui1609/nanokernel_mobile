package io.nanokernel.sample

import android.webkit.WebView
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

typealias HostRule = AndroidComposeTestRule<ActivityScenarioRule<SampleHostActivity>, SampleHostActivity>

const val COFFEE_ID = "com.nanokernel.coffeeshop"
const val HELLO_ID = "com.nanokernel.hello"

/** Drives the real host: launcher taps through Compose semantics, bridge calls through JS inside the Mini-App. */
class HostDriver(private val rule: HostRule) {
    val host: HostController get() = (rule.activity.application as SampleApplication).host

    fun waitForText(text: String, timeoutMs: Long = 20_000) {
        rule.waitUntil(timeoutMs) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    fun openApp(appId: String, name: String) {
        waitForText(name)
        rule.onNodeWithTag("open-$appId").performClick()
        rule.waitUntil(20_000) { host.foreground?.appId == appId }
        waitForPage()
    }

    fun openCoffee() = openApp(COFFEE_ID, "Coffee Express")

    fun openHello() = openApp(HELLO_ID, "Hello Mini-App")

    fun waitForEnabled(text: String, timeoutMs: Long = 10_000) {
        rule.waitUntil(timeoutMs) { rule.onAllNodes(hasText(text) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    }

    /** Waits for the control to be enabled first: the consent sheet arms Allow and Deny only once it has settled. */
    fun click(text: String) {
        waitForEnabled(text)
        rule.onNodeWithText(text).performClick()
    }

    val webView: WebView get() = host.foreground!!.containerView as WebView

    /** Evaluates [script] on the main thread and returns its JSON-decoded value. [view] defaults to the foreground Mini-App. */
    fun eval(script: String, view: WebView = webView): Any? {
        val result = AtomicReference<String>()
        val done = CountDownLatch(1)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            view.evaluateJavascript(script) { result.set(it); done.countDown() }
        }
        check(done.await(10, TimeUnit.SECONDS)) { "evaluateJavascript timed out" }
        return JSONArray("[${result.get()}]").get(0)
    }

    fun waitForPage(timeoutMs: Long = 20_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (eval("!!(window.NanoKernel && document.readyState === 'complete')") != true) {
            check(System.currentTimeMillis() < deadline) { "Mini-App page never became ready" }
            Thread.sleep(100)
        }
    }

    /**
     * Starts `NanoKernel.invoke(action, params)` and returns immediately; [awaitInvoke] collects the outcome.
     * Split so a test can answer the consent sheet in between. [slot] keeps concurrent calls apart.
     */
    fun startInvoke(action: String, params: JSONObject = JSONObject(), slot: String = "__nk", view: WebView = webView) {
        eval(
            """window.$slot = null; NanoKernel.invoke(${JSONObject.quote(action)}, $params).then(
                 function (r) { window.$slot = JSON.stringify({ result: r }); },
                 function (e) { window.$slot = JSON.stringify({ error: e }); }); true""",
            view
        )
    }

    fun awaitInvoke(timeoutMs: Long = 20_000, slot: String = "__nk", view: WebView = webView): JSONObject {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            (eval("window.$slot", view) as? String)?.let { return JSONObject(it) }
            check(System.currentTimeMillis() < deadline) { "bridge call did not settle" }
            // Compose's test clock only advances inside waitForIdle; the consent sheet's hide animation needs it.
            rule.waitForIdle()
            Thread.sleep(50)
        }
    }

    fun invoke(action: String, params: JSONObject = JSONObject()): JSONObject {
        startInvoke(action, params)
        return awaitInvoke()
    }
}
