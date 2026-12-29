package ai.xianhuang.agent.account

import ai.xianhuang.agent.realtime.RealtimeEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 旧手机安全中心的「有新手机请求授权」卡片要实时出现(0.7.0.3):
 * 打开安全中心就一直盯着,三路任何一路到了都重新问一次服务端:
 * - 实时事件 `sync.handoff`(新机发起、已批准、已拒绝);
 * - WebSocket 重连(`Resync`:断线期间错过的事件在这里补上);
 * - 每 [pollMs] 兜底轮询一次(推送丢了、页面开着时也不用退出再进)。
 * 取失败(网络波动)时保留当前卡片,不闪没;已批准或已拒绝的这一条马上摘掉。
 */
class HandoffWatch(
    private val fetch: suspend () -> Result<E2eSync.PendingHandoff?>,
    private val pollMs: Long = POLL_MS,
) {
    private val _pending = MutableStateFlow<E2eSync.PendingHandoff?>(null)
    val pending: StateFlow<E2eSync.PendingHandoff?> = _pending.asStateFlow()

    /** 手动清掉(本机批准或拒绝完成后)。 */
    fun clear() { _pending.value = null }

    suspend fun refresh() {
        try {
            fetch().onSuccess { _pending.value = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // 保留当前卡片
        }
    }

    /** 一直跑到被取消;[events] 是实时事件流。 */
    suspend fun run(events: Flow<RealtimeEvent>) = coroutineScope {
        launch {
            events.collect { e ->
                when {
                    e is RealtimeEvent.SyncHandoff && (e.action == "approved" || e.action == "rejected") -> {
                        if (_pending.value?.id == e.id) _pending.value = null
                        refresh()
                    }
                    e is RealtimeEvent.SyncHandoff || e is RealtimeEvent.Resync -> refresh()
                }
            }
        }
        while (true) {
            refresh()
            delay(pollMs)
        }
    }

    companion object { const val POLL_MS = 5_000L }
}
