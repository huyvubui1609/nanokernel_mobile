package io.nanokernel.sample

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import io.nanokernel.sample.ui.CONSENT_ARM_DELAY_MS
import io.nanokernel.sample.ui.ConsentBottomSheet
import io.nanokernel.sample.ui.NanoKernelTheme
import io.nanokernel.security.permission.ConsentDecision
import io.nanokernel.security.permission.PermissionScopes
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A Mini-App chooses when the sheet opens, so a tap already on its way to the page must not answer it.
 * Robolectric does not deliver injected touches to the sheet's dialog window, so this checks the enabled state;
 * `HostEndToEndTest.consentButtonsIgnoreTapsUntilTheSheetHasSettled` taps the real buttons on a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConsentBottomSheetTest {

    private val compose = createComposeRule()

    /** The rule's host Activity is declared by ui-test-manifest in debug builds only; register it for release tests too. */
    private val hostActivity = object : ExternalResource() {
        override fun before() {
            val app = RuntimeEnvironment.getApplication()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(hostActivity).around(compose)

    @Test
    fun `Allow and Deny are disabled until the open sheet has been on screen for the arming delay`() {
        var decision: ConsentDecision? = null
        compose.mainClock.autoAdvance = false
        compose.setContent {
            NanoKernelTheme { ConsentBottomSheet("Coffee Express", PermissionScopes.LOCATION, null) { decision = it } }
        }

        // The delay starts when the sheet has settled, not at its first frame, so it has not run out yet.
        compose.mainClock.advanceTimeBy(CONSENT_ARM_DELAY_MS)
        compose.onNodeWithText("Allow").assertIsNotEnabled()
        compose.onNodeWithText("Deny").assertIsNotEnabled()

        compose.mainClock.advanceTimeBy(CONSENT_ARM_DELAY_MS)
        compose.onNodeWithText("Deny").assertIsEnabled()
        compose.onNodeWithText("Allow").assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(2_000) // the answer is reported when the hide animation ends
        assertEquals(ConsentDecision.ALLOW, decision)
    }
}