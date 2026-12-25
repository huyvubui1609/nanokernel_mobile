package io.nanokernel.core.pool

import android.content.ComponentCallbacks2
import android.view.View
import io.mockk.mockk
import io.nanokernel.core.EngineError
import io.nanokernel.core.MiniAppContainer
import io.nanokernel.core.lifecycle.MiniAppState
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LruContainerPoolTest {

    private class FakeContainer(override val appId: String, override var currentState: MiniAppState) : MiniAppContainer {
        override val containerId = "c-$appId"
        override val containerView: View = mockk()
        override val isForeground get() = currentState == MiniAppState.Visible
        override suspend fun show() = NanoResult.Success(Unit).also { currentState = MiniAppState.Visible }
        override suspend fun hide() = NanoResult.Success(Unit).also { currentState = MiniAppState.Background }
        override suspend fun terminate() = NanoResult.Success(Unit).also { currentState = MiniAppState.Destroyed }
    }

    private val pool = LruContainerPool(maxConcurrentInstances = 3)

    private suspend fun admit(appId: String, state: MiniAppState = MiniAppState.Background) =
        (pool.admit { FakeContainer(appId, state) } as NanoResult.Success).data as FakeContainer

    @Test
    fun `fourth launch evicts the least recently used background container`() = runTest {
        val a = admit("a")
        admit("b")
        admit("c")

        val d = admit("d", MiniAppState.Visible)

        assertEquals(MiniAppState.Destroyed, a.currentState)
        assertNull(pool.get("a"))
        assertEquals(listOf("b", "c", "d"), pool.lruOrder.map { it.appId })
        assertSame(d, pool.get("d"))
    }

    @Test
    fun `access on show moves a container to most recently used`() = runTest {
        admit("a")
        val b = admit("b")
        admit("c")

        pool.get("a")?.show() // what the engine does when relaunching a pooled app
        pool.get("a")?.hide()
        admit("d")

        assertEquals(MiniAppState.Destroyed, b.currentState)
        assertEquals(listOf("c", "a", "d"), pool.lruOrder.map { it.appId })
    }

    @Test
    fun `visible containers are never evicted`() = runTest {
        val a = admit("a", MiniAppState.Visible)
        admit("b", MiniAppState.Visible)
        admit("c", MiniAppState.Visible)
        var created = false

        val result = pool.admit { created = true; FakeContainer("d", MiniAppState.Launching) }

        assertEquals(NanoResult.Error(EngineError.PoolFull(3)), result)
        assertEquals(false, created)
        assertEquals(MiniAppState.Visible, a.currentState)
        pool.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(3, pool.lruOrder.size)
    }

    @Test
    fun `TRIM_MEMORY_BACKGROUND evicts every background container, UI_HIDDEN evicts none`() = runTest {
        val a = admit("a")
        val b = admit("b")
        val c = admit("c", MiniAppState.Visible)

        pool.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(3, pool.lruOrder.size)

        pool.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(MiniAppState.Destroyed, a.currentState)
        assertEquals(MiniAppState.Destroyed, b.currentState)
        assertEquals(MiniAppState.Visible, c.currentState)
        assertEquals(listOf("c"), pool.lruOrder.map { it.appId })
    }

    @Test
    fun `container destroyed outside the pool is pruned`() = runTest {
        val a = admit("a")
        a.terminate()

        assertNull(pool.get("a"))
        assertEquals(0, pool.lruOrder.size)
    }
}
