package io.nanokernel.core.lifecycle

import io.nanokernel.core.EngineError
import io.nanokernel.core.lifecycle.LifecycleEvent.HIDE
import io.nanokernel.core.lifecycle.LifecycleEvent.LAUNCH
import io.nanokernel.core.lifecycle.LifecycleEvent.PAGE_FINISHED
import io.nanokernel.core.lifecycle.LifecycleEvent.RELEASED
import io.nanokernel.core.lifecycle.LifecycleEvent.SHOW
import io.nanokernel.core.lifecycle.LifecycleEvent.TERMINATE
import io.nanokernel.core.lifecycle.MiniAppState.Background
import io.nanokernel.core.lifecycle.MiniAppState.Destroyed
import io.nanokernel.core.lifecycle.MiniAppState.Launching
import io.nanokernel.core.lifecycle.MiniAppState.Terminating
import io.nanokernel.core.lifecycle.MiniAppState.Uninitialized
import io.nanokernel.core.lifecycle.MiniAppState.Visible
import io.nanokernel.security.model.NanoResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniAppStateTest {

    private val legal = mapOf(
        (Uninitialized to LAUNCH) to Launching,
        (Launching to PAGE_FINISHED) to Visible,
        (Visible to HIDE) to Background,
        (Background to SHOW) to Visible,
        (Background to TERMINATE) to Terminating,
        (Visible to TERMINATE) to Terminating,
        (Launching to TERMINATE) to Terminating,
        (Terminating to RELEASED) to Destroyed
    )

    @Test
    fun `every legal transition succeeds`() {
        legal.forEach { (from, to) -> assertEquals("$from", NanoResult.Success(to), transition(from.first, from.second)) }
    }

    @Test
    fun `every other transition is an error and never throws`() {
        val states = listOf(Uninitialized, Launching, Visible, Background, Terminating, Destroyed)
        val illegal = states.flatMap { s -> LifecycleEvent.entries.map { s to it } } - legal.keys

        illegal.forEach { (state, event) ->
            assertEquals(NanoResult.Error(EngineError.IllegalTransition(state, event)), transition(state, event))
        }
        // Spot-check the ones the brief calls out.
        listOf(Uninitialized to SHOW, Uninitialized to PAGE_FINISHED, Visible to SHOW, Background to HIDE)
            .forEach { assertTrue("$it", it in illegal) }
        assertEquals(LifecycleEvent.entries.size, illegal.count { it.first == Destroyed })
    }
}
