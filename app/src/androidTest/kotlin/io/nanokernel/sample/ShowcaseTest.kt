package io.nanokernel.sample

import android.content.Context
import android.content.res.Configuration
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestName
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * The demo walked as a user would, with a screenshot per step (BrowserStack `sessionData` collects them from
 * [SHOTS_DIR]). Goes through all three permission stages, including the real Android runtime dialog.
 */
@RunWith(AndroidJUnit4::class)
class ShowcaseTest {

    private val compose = createAndroidComposeRule<SampleHostActivity>()
    private val testName = TestName()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** Tests named `dark*` run with the system in night mode. It is set before the Activity starts and put back after. */
    private val nightMode = object : ExternalResource() {
        private var previous: String? = null

        override fun before() {
            if (!testName.methodName.startsWith("dark")) return
            previous = shellOutput("cmd uimode night").substringAfter(":").trim().takeIf { it in setOf("yes", "no", "auto") } ?: "no"
            shell("cmd uimode night yes")
        }

        override fun after() {
            previous?.let { shell("cmd uimode night $it") }
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(testName).around(nightMode).around(compose)

    private val driver = HostDriver(compose)
    private val device = UiDevice.getInstance(instrumentation)
    private var step = 0

    @Before
    fun resetDemoState() {
        runBlocking {
            // Terminate first so onAppTerminate cannot write a previous cart back after we clear Storage prefs.
            driver.host.engine.terminateMiniApp(COFFEE_ID)
            driver.host.engine.permissionBroker.clearCache(COFFEE_ID)
            val ctx = compose.activity.applicationContext
            // StorageHandlers writes to nanokernel_storage_{appId} and nanokernel_secure_{appId}.
            ctx.getSharedPreferences("nanokernel_storage_$COFFEE_ID", Context.MODE_PRIVATE).edit().clear().commit()
            ctx.getSharedPreferences("nanokernel_secure_$COFFEE_ID", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        Thread.sleep(400)
        val file = "$SHOTS_DIR/${testName.methodName}-%02d-$name.png".format(++step)
        shell("mkdir -p $SHOTS_DIR")
        shell("screencap -p $file")
        Log.i(TAG, "screenshot $file")
    }

    private fun shell(cmd: String) {
        instrumentation.uiAutomation.executeShellCommand(cmd).close()
        Thread.sleep(300)
    }

    private fun shellOutput(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(cmd)).bufferedReader().use { it.readText() }

    private fun clickInPage(id: String) = driver.eval("document.getElementById('$id').click(); true")

    private fun pageText(id: String) = driver.eval("document.getElementById('$id').textContent") as String

    private fun waitInPage(timeoutMs: Long = 30_000, condition: String) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (driver.eval(condition) != true) {
            check(System.currentTimeMillis() < deadline) { "page never satisfied: $condition" }
            compose.waitForIdle()
            Thread.sleep(100)
        }
    }

    @Test
    fun orderCoffeeEndToEnd() {
        driver.waitForText("Coffee Express")
        if (!driver.host.online) driver.waitForText("You are offline")
        shot("launcher-with-blocked-package")

        driver.openCoffee()
        shot("coffee-menu-on-isolated-origin")

        driver.eval("document.querySelectorAll('.menu-row .btn')[1].click(); document.querySelectorAll('.menu-row .btn')[2].click(); true")
        waitInPage(condition = "document.querySelectorAll('.ticket-line').length >= 2")
        driver.eval("document.querySelector('.ticket').scrollIntoView(); true")
        shot("ticket-with-two-drinks")

        // Location: manifest declaration, consent sheet, then the Android runtime dialog.
        clickInPage("locate")
        driver.waitForText("use your precise location")
        shot("consent-sheet-settled-buttons-not-armed-yet")
        driver.waitForEnabled("Allow")
        shot("consent-sheet-location")
        driver.click("Allow")
        compose.waitForIdle()
        answerRuntimeDialog()
        waitInPage(condition = "document.getElementById('locate').disabled === false")
        val pickup = pageText("pickup-value")
        val status = pageText("pickup-status")
        Log.i(TAG, "pickup=$pickup status=$status")
        if (pickup == "Not chosen") {
            // No GPS fix on this device: the demo shows the -32003 message next to the control, then the manual fallback.
            assertTrue(status, status.contains("could not be used"))
            shot("location-unavailable-fallback")
            driver.eval("var s = document.getElementById('store-select'); s.value = 'thao-dien'; s.dispatchEvent(new Event('change')); true")
        }
        shot("pickup-store-chosen")

        clickInPage("save-card")
        driver.waitForText("store encrypted data on this device")
        shot("consent-sheet-secure-storage")
        driver.click("Allow")
        waitInPage(condition = "document.getElementById('payment-value').textContent.indexOf('encrypted') >= 0")
        shot("demo-card-saved-encrypted")

        clickInPage("checkout")
        waitInPage(condition = "!document.getElementById('done').hidden")
        driver.waitForText("Order placed")
        shot("order-placed-title-from-bridge")
        assertTrue(pageText("done-detail").contains("saved demo card"))

        clickInPage("close-app")
        compose.waitUntil(10_000) { driver.host.foreground == null }
        shot("closed-by-navigation-closeApp")
        assertEquals(null, driver.host.foreground)
    }

    @Test
    fun cartSurvivesHideAndRelaunch() {
        driver.openCoffee()
        driver.eval("document.querySelectorAll('.menu-row .btn')[0].click(); true")
        waitInPage(condition = "document.querySelectorAll('.ticket-line').length === 1")

        // Back with no page history hides the app (onAppHide persists the cart) and keeps it in the pool.
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(10_000) { driver.host.foreground == null }
        // The launcher marks the app as running and can close it from there.
        driver.waitForText("Version 1.0.8, running")
        shot("hidden-back-at-launcher")
        driver.click("Close")
        compose.waitUntil(10_000) { COFFEE_ID !in driver.host.running }

        driver.openCoffee()
        waitInPage(condition = "document.querySelectorAll('.ticket-line').length === 1")
        driver.eval("document.querySelector('.ticket').scrollIntoView(); true")
        shot("cart-restored-after-relaunch")
    }

    @Test
    fun declinedPermissionCanBeResetAndAskedAgain() {
        driver.openCoffee()
        clickInPage("save-card")
        driver.waitForText("store encrypted data on this device")
        driver.click("Deny")
        waitInPage(condition = "document.getElementById('payment-status').textContent.indexOf('choose Reset permissions in the top bar menu') > 0")
        driver.eval("document.getElementById('payment').scrollIntoView(); true")
        shot("declined-message-names-the-reset-step")

        compose.onNodeWithContentDescription("More options").performClick()
        driver.click("Reset permissions")
        driver.waitForText("Try the action again")
        // Reset emits a targeted onPermissionsReset event so the page clears its stale declined line immediately.
        waitInPage(condition = "document.getElementById('payment-status').textContent === ''")
        shot("after-reset-snackbar-and-cleared-message")

        clickInPage("save-card")
        driver.waitForText("store encrypted data on this device")
        assertEquals("", pageText("payment-status"))
        driver.click("Allow")
        waitInPage(condition = "document.getElementById('payment-value').textContent.indexOf('encrypted') >= 0")
        shot("asked-again-and-allowed-after-reset")

        clickInPage("remove-card")
        waitInPage(condition = "document.getElementById('payment-status').textContent.indexOf('Demo card removed') === 0")
        assertEquals("Pay at the counter", pageText("payment-value"))
        assertEquals(true, driver.eval("document.getElementById('remove-card').hidden"))
        assertEquals(false, driver.eval("document.getElementById('save-card').hidden"))
        assertEquals("Remove demo card", pageText("remove-card"))
        assertEquals(JSONObject.NULL, driver.eval("document.getElementById('remove-card').getAttribute('aria-busy')"))

        // Removing after Reset permissions prompts again; denying must warn that the encrypted copy remains and keep retry visible.
        clickInPage("save-card")
        waitInPage(condition = "document.getElementById('payment-value').textContent.indexOf('encrypted') >= 0")
        compose.onNodeWithContentDescription("More options").performClick()
        driver.click("Reset permissions")
        driver.waitForText("Try the action again")
        // Snackbar #1 may still be showing with the same text, so wait for PermissionBroker.clearCache to commit.
        val consentPrefs = compose.activity.applicationContext.getSharedPreferences("nanokernel_consent", Context.MODE_PRIVATE)
        compose.waitUntil(10_000) { !consentPrefs.contains("$COFFEE_ID|scope.storage.secure") }
        clickInPage("remove-card")
        driver.waitForText("store encrypted data on this device")
        driver.click("Deny")
        waitInPage(condition = "document.getElementById('payment-status').textContent.indexOf('could not be removed') > 0")
        assertTrue(pageText("payment-status").contains("Choose Reset permissions in the top bar menu, then tap Remove demo card again."))
        assertEquals("Pay at the counter", pageText("payment-value"))
        assertEquals(false, driver.eval("document.getElementById('remove-card').hidden"))
        assertEquals(false, driver.eval("document.getElementById('save-card').hidden"))
        assertEquals("Remove demo card", pageText("remove-card"))
        assertEquals(JSONObject.NULL, driver.eval("document.getElementById('remove-card').getAttribute('aria-busy')"))
        shot("remove-card-declined-warning")

        // Resetting with a leftover token keeps the warning actionable and lets the user retry removal.
        compose.onNodeWithContentDescription("More options").performClick()
        driver.click("Reset permissions")
        driver.waitForText("Try the action again")
        waitInPage(condition = "document.getElementById('payment-status').textContent.indexOf('Tap Remove demo card') > 0")
        assertEquals(false, driver.eval("document.getElementById('remove-card').hidden"))
        clickInPage("remove-card")
        driver.waitForText("store encrypted data on this device")
        driver.click("Allow")
        waitInPage(condition = "document.getElementById('payment-status').textContent.indexOf('Demo card removed') === 0")
        assertEquals(true, driver.eval("document.getElementById('remove-card').hidden"))
    }

    @Test
    fun darkThemeHostAndMiniApp() {
        driver.waitForText("Coffee Express")
        val night = compose.activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        assumeTrue("this device did not switch to night mode", night == Configuration.UI_MODE_NIGHT_YES)
        shot("dark-launcher")

        driver.openCoffee()
        // The engine themes the WebView from the system setting, so the page's own dark palette applies.
        assertEquals(true, driver.eval("matchMedia('(prefers-color-scheme: dark)').matches"))
        shot("dark-coffee-menu")

        driver.eval("document.querySelectorAll('.menu-row .btn')[1].click(); true")
        waitInPage(condition = "document.getElementById('menu-status').textContent.indexOf('1 in your order') > 0")
        shot("dark-add-feedback-on-the-button")
        driver.eval("document.querySelector('.ticket').scrollIntoView(); true")
        shot("dark-ticket")

        clickInPage("save-card")
        driver.waitForText("store encrypted data on this device")
        shot("dark-consent-sheet")
        driver.click("Deny")
        waitInPage(condition = "document.getElementById('payment-status').textContent.indexOf('You declined') === 0")
        driver.eval("document.getElementById('payment').scrollIntoView(); true")
        shot("dark-declined-message-next-to-the-control")

        compose.onNodeWithContentDescription("More options").performClick()
        driver.waitForText("Reset permissions")
        shot("dark-menu-reset-permissions")
        driver.click("Reset permissions")
        driver.waitForText("Coffee Express will ask again")
        shot("dark-permissions-reset")

        // UI-4: Hello Mini-App matches the host dark theme instead of flashing white.
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(10_000) { driver.host.foreground == null }
        driver.openHello()
        assertEquals(true, driver.eval("matchMedia('(prefers-color-scheme: dark)').matches"))
        shot("dark-hello-mini-app")
    }

    /** Taps the "allow" button of the Android runtime permission dialog if one is shown (OEM text varies). */
    private fun answerRuntimeDialog() {
        val allow = device.wait(
            Until.findObject(By.res(Pattern.compile(".*:id/permission_allow_(foreground_only_)?button"))),
            5_000
        ) ?: return
        shot("android-runtime-permission-dialog")
        allow.click()
    }

    private companion object {
        const val TAG = "NanoKernelShowcase"
        const val SHOTS_DIR = "/sdcard/Download/assets/session_data"

    }
}
