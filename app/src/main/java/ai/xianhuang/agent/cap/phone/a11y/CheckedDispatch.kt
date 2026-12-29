package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.action.DispatchStopped
import kotlinx.coroutines.CancellationException

/** Shared by the real node/Binder/native send seams. A stop must escape best-effort fallbacks. */
internal inline fun <T> checkedDispatch(check: () -> Unit = { AndroidDispatchBoundary.check() }, send: () -> T): T {
    check()
    return send()
}

internal inline fun <T> dispatchCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: DispatchStopped) {
    throw e
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}
