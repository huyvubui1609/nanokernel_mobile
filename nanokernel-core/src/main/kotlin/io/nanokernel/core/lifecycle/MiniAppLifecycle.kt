package io.nanokernel.core.lifecycle

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import io.nanokernel.core.EngineError
import io.nanokernel.core.MiniAppContainer
import io.nanokernel.security.model.NanoResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

sealed interface MiniAppState {
    data object Uninitialized : MiniAppState
    data object Launching : MiniAppState
    data object Visible : MiniAppState
    data object Background : MiniAppState
    data object Terminating : MiniAppState
    data object Destroyed : MiniAppState
}

enum class LifecycleEvent { LAUNCH, PAGE_FINISHED, SHOW, HIDE, TERMINATE, RELEASED }

/** SDD 5.2 transition table. Illegal transitions return [EngineError.IllegalTransition]; this never throws. */
fun transition(state: MiniAppState, event: LifecycleEvent): NanoResult<MiniAppState, EngineError> {
    val next = when (state to event) {
        MiniAppState.Uninitialized to LifecycleEvent.LAUNCH -> MiniAppState.Launching
        MiniAppState.Launching to LifecycleEvent.PAGE_FINISHED -> MiniAppState.Visible
        MiniAppState.Visible to LifecycleEvent.HIDE -> MiniAppState.Background
        MiniAppState.Background to LifecycleEvent.SHOW -> MiniAppState.Visible
        MiniAppState.Visible to LifecycleEvent.TERMINATE,
        MiniAppState.Background to LifecycleEvent.TERMINATE,
        // Not in the original diagram: the host may close or be destroyed before the entry page finishes loading.
        MiniAppState.Launching to LifecycleEvent.TERMINATE -> MiniAppState.Terminating
        MiniAppState.Terminating to LifecycleEvent.RELEASED -> MiniAppState.Destroyed
        else -> null
    }
    return if (next != null) NanoResult.Success(next) else NanoResult.Error(EngineError.IllegalTransition(state, event))
}

/**
 * Binds the host Activity/Fragment lifecycle to the foreground [container]: onResume -> show, onPause -> hide,
 * onDestroy -> terminate. [scope] must outlive the host (not its lifecycleScope, which is cancelled on destroy).
 * Calls that are illegal in the current state (e.g. onResume while still Launching) are ignored.
 */
class MiniAppLifecycleObserver(
    private val container: MiniAppContainer,
    private val scope: CoroutineScope
) : DefaultLifecycleObserver {
    override fun onResume(owner: LifecycleOwner) {
        scope.launch { container.show() }
    }

    override fun onPause(owner: LifecycleOwner) {
        scope.launch { container.hide() }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        scope.launch { container.terminate() }
    }
}
