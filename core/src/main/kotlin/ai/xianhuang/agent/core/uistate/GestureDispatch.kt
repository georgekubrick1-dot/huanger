package ai.xianhuang.agent.core.uistate

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Accepted native input cannot safely be resent after cancellation or a lost callback. */
enum class GestureDispatch { Completed, NotDispatched, Cancelled, Unknown }

/** A node action's false return does not prove absence of a remote side effect. */
suspend fun dispatchNodeClickOnce(action: (() -> Boolean)?, coordinate: suspend () -> Boolean): Boolean {
    currentCoroutineContext().ensureActive()
    return if (action != null) action() else coordinate()
}

/** Shared by the real Android touch path and its deterministic counting tests. */
suspend fun dispatchGestureOnce(native: suspend () -> GestureDispatch, fallback: suspend () -> Boolean): Boolean {
    currentCoroutineContext().ensureActive()
    return when (native()) {
        GestureDispatch.Completed -> true
        GestureDispatch.NotDispatched -> {
            currentCoroutineContext().ensureActive()
            fallback()
        }
        GestureDispatch.Cancelled, GestureDispatch.Unknown -> false
    }
}
