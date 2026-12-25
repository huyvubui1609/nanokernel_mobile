package io.nanokernel.security.permission

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PermissionBrokerTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val declared = mapOf("app.a" to setOf(PermissionScopes.CAMERA, PermissionScopes.SECURE_STORAGE))

    private val prompts = mutableListOf<ConsentRequest>()
    private var decision = ConsentDecision.ALLOW
    private var osRequests = 0
    private var osGrants = false

    private fun broker(prompter: ConsentPrompter = ConsentPrompter { prompts += it; decision }) = PermissionBroker(
        app,
        declaredScopes = { declared[it].orEmpty() },
        prompter = prompter,
        osRequester = { osRequests++; osGrants },
        io = Dispatchers.Unconfined
    )

    @Test
    fun `undeclared scope is rejected without a prompt`() = runTest {
        val result = broker().checkOrRequestPermission("app.a", PermissionScopes.LOCATION)

        assertEquals(PermissionError.NotDeclared(PermissionScopes.LOCATION), (result as NanoResult.Error).error)
        assertEquals(0, prompts.size)
    }

    @Test
    fun `first call prompts once and caches the answer`() = runTest {
        val broker = broker()
        decision = ConsentDecision.DENY

        val first = broker.checkOrRequestPermission("app.a", PermissionScopes.SECURE_STORAGE, "Save your card")
        decision = ConsentDecision.ALLOW
        val second = broker.checkOrRequestPermission("app.a", PermissionScopes.SECURE_STORAGE)

        assertEquals(listOf(ConsentRequest("app.a", PermissionScopes.SECURE_STORAGE, "Save your card")), prompts)
        assertEquals(PermissionError.ConsentDenied(PermissionScopes.SECURE_STORAGE), (first as NanoResult.Error).error)
        assertEquals(first, second)
    }

    @Test
    fun `cached deny survives a new broker and shows no prompt`() = runTest {
        decision = ConsentDecision.DENY
        broker().checkOrRequestPermission("app.a", PermissionScopes.SECURE_STORAGE)
        prompts.clear()

        val result = broker().checkOrRequestPermission("app.a", PermissionScopes.SECURE_STORAGE)

        assertEquals(PermissionError.ConsentDenied(PermissionScopes.SECURE_STORAGE), (result as NanoResult.Error).error)
        assertEquals(0, prompts.size)
    }

    @Test
    fun `dismissal denies this request but is not cached`() = runTest {
        val broker = broker()
        decision = ConsentDecision.DISMISS
        val dismissed = broker.checkOrRequestPermission("app.a", PermissionScopes.SECURE_STORAGE)
        decision = ConsentDecision.ALLOW
        val allowed = broker.checkOrRequestPermission("app.a", PermissionScopes.SECURE_STORAGE)

        assertEquals(PermissionError.ConsentDenied(PermissionScopes.SECURE_STORAGE), (dismissed as NanoResult.Error).error)
        assertEquals(NanoResult.Success(Unit), allowed)
        assertEquals(2, prompts.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `two concurrent first calls show exactly one prompt`() = runTest {
        val answer = CompletableDeferred<ConsentDecision>()
        val broker = broker { prompts += it; answer.await() }

        val first = async { broker.checkOrRequestPermission("app.a", PermissionScopes.SECURE_STORAGE) }
        val second = async { broker.checkOrRequestPermission("app.a", PermissionScopes.SECURE_STORAGE) }
        runCurrent()
        answer.complete(ConsentDecision.ALLOW)

        assertEquals(NanoResult.Success(Unit), first.await())
        assertEquals(NanoResult.Success(Unit), second.await())
        assertEquals(1, prompts.size)
    }

    @Test
    fun `granted consent with OS permission denied returns OsPermissionDenied`() = runTest {
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)

        val result = broker().checkOrRequestPermission("app.a", PermissionScopes.CAMERA)

        assertEquals(PermissionError.OsPermissionDenied(PermissionScopes.CAMERA), (result as NanoResult.Error).error)
        assertEquals(1, osRequests)
    }

    @Test
    fun `OS permission is requested only when not already granted`() = runTest {
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        osGrants = true
        assertEquals(NanoResult.Success(Unit), broker().checkOrRequestPermission("app.a", PermissionScopes.CAMERA))

        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        assertEquals(NanoResult.Success(Unit), broker().checkOrRequestPermission("app.a", PermissionScopes.CAMERA))
        assertEquals(1, osRequests)
    }

    @Test
    fun `scope without an OS permission skips the OS check`() = runTest {
        assertEquals(NanoResult.Success(Unit), broker().checkOrRequestPermission("app.a", PermissionScopes.SECURE_STORAGE))
        assertEquals(0, osRequests)
    }

    @Test
    fun `revokePermission and clearCache force a re-prompt`() = runTest {
        val broker = broker()
        broker.checkOrRequestPermission("app.a", PermissionScopes.SECURE_STORAGE)
        broker.revokePermission("app.a", PermissionScopes.SECURE_STORAGE)
        broker.checkOrRequestPermission("app.a", PermissionScopes.SECURE_STORAGE)
        broker.clearCache("app.a")
        broker.checkOrRequestPermission("app.a", PermissionScopes.SECURE_STORAGE)

        assertEquals(3, prompts.size)
    }
}
