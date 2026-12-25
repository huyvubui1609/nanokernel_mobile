package io.nanokernel.sample

import android.Manifest
import android.util.Log
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import io.nanokernel.bridge.transport.MiniAppOrigin
import io.nanokernel.core.lifecycle.MiniAppState
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * End-to-end on a real device: bundled-package install and Ed25519 verification, the per-app virtual origin,
 * the native bridge (Device, Storage, Navigation, SecureStorage, Location) and the consent sheet.
 */
@RunWith(AndroidJUnit4::class)
class HostEndToEndTest {

    private val compose = createAndroidComposeRule<SampleHostActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(GrantPermissionRule.grant(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        .around(compose)

    private val driver = HostDriver(compose)

    @Before
    fun resetConsent() = runBlocking { driver.host.engine.permissionBroker.clearCache(COFFEE_ID) }

    @Test
    fun signedPackageInstallsAndUntrustedOneIsBlocked() {
        driver.waitForText("Coffee Express")
        driver.waitForText("untrusted-coffee.nap")
        driver.waitForText("Signature does not match the trusted publisher key.")
        assertEquals(listOf(COFFEE_ID, HELLO_ID), driver.host.apps.map { it.appId })
    }

    @Test
    fun miniAppRunsOnItsOwnOriginAndTheBridgeAnswers() {
        driver.openCoffee()
        // The indicator is readable; the origin host (a hash) is in its content description only.
        driver.waitForText("Isolated origin")
        compose.onNodeWithContentDescription(MiniAppOrigin.host(COFFEE_ID), substring = true).assertExists()

        assertEquals("https://${MiniAppOrigin.host(COFFEE_ID)}", driver.eval("location.origin"))
        val info = driver.invoke("Device.getInfo").getJSONObject("result")
        assertEquals("0.4.0", info.getString("kernelVersion"))

        val stored = driver.invoke("Storage.setItem", JSONObject().put("key", "e2e").put("value", "kept"))
        assertTrue(stored.has("result"))
        assertEquals("kept", driver.invoke("Storage.getItem", JSONObject().put("key", "e2e")).getJSONObject("result").getString("value"))

        driver.invoke("Navigation.setTitle", JSONObject().put("title", "E2E title"))
        driver.waitForText("E2E title")
        // A page-set title never replaces the verified manifest name in the chrome.
        driver.waitForText("Coffee Express, isolated origin")
    }

    @Test
    fun consentDenyReturns32002AndAllowLetsSecureStorageRun() {
        driver.openCoffee()

        driver.startInvoke("SecureStorage.setItem", JSONObject().put("key", "token").put("value", "tok_demo"))
        driver.waitForText("store encrypted data on this device")
        driver.waitForText("Allow or Deny is remembered for Coffee Express", 5_000)
        driver.click("Deny")
        assertEquals(-32002, driver.awaitInvoke().getJSONObject("error").getInt("code"))

        // The Deny is remembered; the user undoes it from the top-bar menu.
        compose.onNodeWithContentDescription("More options").performClick()
        driver.click("Reset permissions")
        driver.waitForText("Coffee Express will ask again")
        driver.startInvoke("SecureStorage.setItem", JSONObject().put("key", "token").put("value", "tok_demo"))
        driver.waitForText("store encrypted data on this device")
        driver.click("Allow")
        assertTrue(driver.awaitInvoke().has("result"))
        assertEquals("tok_demo", driver.invoke("SecureStorage.getItem", JSONObject().put("key", "token")).getJSONObject("result").getString("value"))
    }

    @Test
    fun consentButtonsIgnoreTapsUntilTheSheetHasSettled() {
        driver.openCoffee()
        driver.startInvoke("SecureStorage.setItem", JSONObject().put("key", "token").put("value", "tok_demo"))
        driver.waitForText("store encrypted data on this device")

        // The page picks the moment the sheet opens, so a tap that lands on Allow as it arrives must not grant.
        compose.onNodeWithText("Deny").assertIsNotEnabled()
        compose.onNodeWithText("Allow").assertIsNotEnabled().performClick()
        compose.waitForIdle()
        assertTrue("the early tap answered the prompt", driver.eval("window.__nk") !is String)
        compose.onNodeWithText("Allow").assertIsDisplayed()

        driver.click("Allow") // waits until the buttons are armed
        assertTrue(driver.awaitInvoke().has("result"))
    }

    @Test
    fun locationPassesAllThreeStages() {
        driver.openCoffee()

        driver.startInvoke("Location.getCurrentPosition")
        driver.waitForText("use your precise location")
        driver.click("Allow")
        val outcome = driver.awaitInvoke(30_000)
        Log.i(TAG, "Location.getCurrentPosition -> $outcome")

        // The runner sets a GPS position, so a real fix is required: an error here means the location source is broken.
        assertTrue("expected a position, got $outcome", outcome.has("result"))
        val position = outcome.getJSONObject("result")
        assertTrue(position.getDouble("latitude") in -90.0..90.0)
        assertTrue(position.getDouble("longitude") in -180.0..180.0)
    }

    @Test
    fun queuedConsentPromptsEachGetTheirOwnSheet() {
        driver.openCoffee()
        val prompts = listOf("store encrypted data on this device" to "__secure", "use your precise location" to "__location")
        fun shown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

        // Two scopes requested at once queue behind one sheet. Either may come first.
        driver.startInvoke("SecureStorage.setItem", JSONObject().put("key", "queued").put("value", "v"), slot = "__secure")
        driver.startInvoke("Location.getCurrentPosition", slot = "__location")
        compose.waitUntil(20_000) { prompts.any { shown(it.first) } }
        val (first, second) = if (shown(prompts[0].first)) prompts else prompts.reversed()
        driver.click("Allow")
        assertTrue(driver.awaitInvoke(30_000, slot = first.second).optJSONObject("error")?.optInt("code") != -32002)

        // The second prompt is a new, visible sheet. Dismissing it denies that request only; it must not reuse the Allow.
        driver.waitForText(second.first)
        compose.onNodeWithText("Deny").assertIsDisplayed()
        Espresso.pressBack()
        assertEquals(-32002, driver.awaitInvoke(slot = second.second).getJSONObject("error").getInt("code"))

        // A dismissal is not remembered, so the same call asks again.
        driver.startInvoke(if (second.second == "__secure") "SecureStorage.getItem" else "Location.getCurrentPosition", JSONObject().put("key", "queued"))
        driver.waitForText(second.first)
        driver.click("Deny")
        assertEquals(-32002, driver.awaitInvoke().getJSONObject("error").getInt("code"))
    }

    @Test
    fun hiddenMiniAppCannotUseScopedActions() {
        driver.openCoffee()
        driver.startInvoke("SecureStorage.setItem", JSONObject().put("key", "token").put("value", "tok_demo"))
        driver.waitForText("store encrypted data on this device")
        driver.click("Allow")
        assertTrue(driver.awaitInvoke().has("result"))
        val container = driver.host.foreground!!
        val page = driver.webView

        // Back keeps the app warm in the pool. Its page keeps running, but the consent it holds is not usable there.
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(10_000) { container.currentState == MiniAppState.Background }
        driver.startInvoke("SecureStorage.getItem", JSONObject().put("key", "token"), view = page)
        assertEquals(-32003, driver.awaitInvoke(view = page).getJSONObject("error").getInt("code"))
        driver.startInvoke("Storage.getItem", JSONObject().put("key", "cart"), view = page)
        assertTrue(driver.awaitInvoke(view = page).has("result"))
    }

    @Test
    fun closeFromTheTopBarTerminatesAndReturnsToTheLauncher() {
        driver.openCoffee()
        compose.onNodeWithContentDescription("Close Mini-App").performClick()
        compose.waitUntil(10_000) { driver.host.foreground == null }
        assertNull(driver.host.foreground)
        driver.waitForText("Open")
    }

    private companion object {
        const val TAG = "NanoKernelE2E"
    }
}
