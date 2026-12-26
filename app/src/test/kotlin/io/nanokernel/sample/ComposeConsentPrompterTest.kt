package io.nanokernel.sample

import io.nanokernel.sample.ui.ComposeConsentPrompter
import io.nanokernel.security.permission.ConsentDecision
import io.nanokernel.security.permission.ConsentRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** The consent sheet's answer must reach the request it was shown for, and only that one. */
@OptIn(ExperimentalCoroutinesApi::class)
class ComposeConsentPrompterTest {

    private val prompter = ComposeConsentPrompter { it }

    @Before
    fun mainOnTestScheduler() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun resetMain() = Dispatchers.resetMain()

    @Test
    fun `a late answer from the previous sheet never answers the next queued prompt`() = runTest {
        val location = async { prompter.prompt(ConsentRequest("app.a", "scope.location", null)) }
        val secure = async { prompter.prompt(ConsentRequest("app.a", "scope.storage.secure", null)) }
        runCurrent()
        val firstSheet = prompter.pending!!
        assertEquals("scope.location", firstSheet.request.scope)

        firstSheet.decide(ConsentDecision.ALLOW)
        assertEquals(ConsentDecision.ALLOW, location.await())
        runCurrent()
        val secondSheet = prompter.pending!!
        assertEquals("scope.storage.secure", secondSheet.request.scope)

        // The first sheet's hide animation ends after the second prompt is up and reports its Allow again.
        firstSheet.decide(ConsentDecision.ALLOW)
        runCurrent()
        assertFalse(secure.isCompleted)

        secondSheet.decide(ConsentDecision.DISMISS)
        assertEquals(ConsentDecision.DISMISS, secure.await())
        assertNull(prompter.pending)
    }

    @Test
    fun `prompts for equal requests are still different prompts so each gets a fresh sheet`() = runTest {
        val request = ConsentRequest("app.a", "scope.location", null)
        val first = async { prompter.prompt(request) }
        runCurrent()
        val firstSheet = prompter.pending!!
        firstSheet.decide(ConsentDecision.DISMISS)
        first.await()

        val second = async { prompter.prompt(request) }
        runCurrent()

        // ConsentPromptHost keys the sheet on the prompt; equal keys would reuse the dismissed sheet's state.
        assertNotEquals(firstSheet, prompter.pending)
        prompter.pending!!.decide(ConsentDecision.DENY)
        assertEquals(ConsentDecision.DENY, second.await())
    }

    @Test
    fun `dismiss answers only the matching app prompt with DISMISS`() = runTest {
        val deferred = async { prompter.prompt(ConsentRequest("app.a", "scope.location", null)) }
        runCurrent()

        prompter.dismiss("app.b")
        assertFalse(deferred.isCompleted)

        prompter.dismiss("app.a")
        assertEquals(ConsentDecision.DISMISS, deferred.await())
        assertNull(prompter.pending)
    }
}