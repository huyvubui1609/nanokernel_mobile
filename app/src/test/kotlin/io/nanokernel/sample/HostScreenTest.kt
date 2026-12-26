package io.nanokernel.sample

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import io.nanokernel.sample.ui.ComposeConsentPrompter
import io.nanokernel.sample.ui.HostScreen
import io.nanokernel.sample.ui.NanoKernelTheme
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Verifies HostScreen clears transient messages before suspending so Activity recreation never replays them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HostScreenTest {

    private val compose = createComposeRule()

    private val hostActivity = object : ExternalResource() {
        override fun before() {
            val app = RuntimeEnvironment.getApplication()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(hostActivity).around(compose)

    @Test
    fun `host message is cleared as soon as the snackbar is shown`() {
        val context = RuntimeEnvironment.getApplication()
        lateinit var host: HostController
        val prompter = ComposeConsentPrompter { host.appName(it) }
        host = HostController(context, prompter, ActivityPermissionRequester())
        host.message = "Permissions reset"

        compose.mainClock.autoAdvance = false
        compose.setContent {
            NanoKernelTheme { HostScreen(host) }
        }
        compose.mainClock.advanceTimeBy(100)

        compose.onNodeWithText("Permissions reset").assertExists()
        assertNull("host.message must be cleared before showSnackbar finishes", host.message)
    }

    @Test
    fun `repeated identical host message is cleared and shown twice`() {
        val context = RuntimeEnvironment.getApplication()
        lateinit var host: HostController
        val prompter = ComposeConsentPrompter { host.appName(it) }
        host = HostController(context, prompter, ActivityPermissionRequester())
        host.message = "Permissions reset"

        compose.mainClock.autoAdvance = false
        compose.setContent {
            NanoKernelTheme { HostScreen(host) }
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("Permissions reset").assertExists()
        assertNull("first message must be cleared immediately", host.message)

        // Emit the exact same message while the first snackbar is still on screen.
        host.message = "Permissions reset"
        compose.mainClock.advanceTimeBy(100)
        assertNull("repeated identical message must be cleared immediately", host.message)

        // After the first Short snackbar (4s) ends, the queued second snackbar must still display.
        compose.mainClock.advanceTimeBy(4500)
        compose.onNodeWithText("Permissions reset").assertExists()

        // After the second Short snackbar ends, nothing remains on screen.
        compose.mainClock.advanceTimeBy(4500)
        compose.onNodeWithText("Permissions reset").assertDoesNotExist()
    }
}
