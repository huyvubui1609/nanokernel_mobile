package io.nanokernel.core.pool

import android.content.ComponentCallbacks2
import androidx.annotation.MainThread
import io.nanokernel.core.EngineError
import io.nanokernel.core.MiniAppContainer
import io.nanokernel.core.lifecycle.MiniAppState
import io.nanokernel.security.model.NanoResult

/**
 * Bounded pool of running containers in access order (least recently used first). Main thread only.
 * Only Background containers are ever evicted; Visible ones never are.
 */
@MainThread
class LruContainerPool(private val maxConcurrentInstances: Int = 3) {

    init {
        require(maxConcurrentInstances > 0) { "maxConcurrentInstances must be positive" }
    }

    private val containers = LinkedHashMap<String, MiniAppContainer>(maxConcurrentInstances + 1, 0.75f, true)

    /** Snapshot, least recently used first. Does not change access order. */
    val lruOrder: List<MiniAppContainer>
        get() = pruned().values.toList()

    /** Returns the running container for [appId] and marks it most recently used. */
    fun get(appId: String): MiniAppContainer? = pruned()[appId]

    fun remove(appId: String): MiniAppContainer? = containers.remove(appId)

    /**
     * Adds the container built by [create], first terminating the least recently used Background container
     * when the pool is full. Returns [EngineError.PoolFull] without creating anything if nothing can be evicted.
     */
    suspend fun admit(create: () -> MiniAppContainer): NanoResult<MiniAppContainer, EngineError> {
        if (pruned().size >= maxConcurrentInstances) {
            val victim = containers.values.firstOrNull { it.currentState == MiniAppState.Background }
                ?: return NanoResult.Error(EngineError.PoolFull(maxConcurrentInstances))
            containers.remove(victim.appId)
            victim.terminate()
        }
        val container = create()
        containers[container.appId] = container
        return NanoResult.Success(container)
    }

    /**
     * Android 14+ only delivers UI_HIDDEN and BACKGROUND. BACKGROUND (and above) or RUNNING_CRITICAL on older
     * releases evict every Background container; UI_HIDDEN alone evicts nothing.
     */
    @Suppress("DEPRECATION") // RUNNING_CRITICAL is deprecated on API 34+ but still delivered on API 26-33.
    suspend fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            evictBackground()
        }
    }

    /** Terminates every Background container in LRU order. Also the `onLowMemory` path. */
    suspend fun evictBackground() {
        pruned().values.filter { it.currentState == MiniAppState.Background }.forEach {
            containers.remove(it.appId)
            it.terminate()
        }
    }

    // A container terminated directly (e.g. by the lifecycle observer) leaves the pool here.
    private fun pruned(): Map<String, MiniAppContainer> =
        containers.apply { values.removeAll { it.currentState == MiniAppState.Destroyed } }
}
