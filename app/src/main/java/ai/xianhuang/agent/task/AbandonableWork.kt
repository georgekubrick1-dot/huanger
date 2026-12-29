package ai.xianhuang.agent.task

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 停止要停得下来(0.7.2.1 backlog,run5 20261121-212718-b5nowt):运行卡在不响应取消的阻塞调用里(同步读屏、无障碍、锁)时,
 * 协程取消送不进去,App 里点停止一直停不下,名额也不交回。
 *
 * 这里把运行放在 [scope] 里另起一份来跑,外层只「等」它:外层被取消时先取消运行,再至多等 [graceMs] 让它自己收尾
 * (正常情况下取消能送达,收尾照旧在结局之前做完);到时还没完就不再等,外层照常按停止收尾、交回名额,
 * 卡住的那份留给它自己醒来时结束(醒来时已是取消状态,不会再做动作)。
 */
internal suspend fun <T> awaitAbandoning(scope: CoroutineScope, graceMs: Long, onAbandoned: () -> Unit = {}, block: suspend () -> T): T {
    val work = scope.async { block() }
    try {
        return work.await()
    } catch (e: CancellationException) {
        work.cancel()
        val done = withContext(NonCancellable) { withTimeoutOrNull(graceMs) { work.join(); true } } ?: false
        if (!done) onAbandoned()
        throw e
    }
}
