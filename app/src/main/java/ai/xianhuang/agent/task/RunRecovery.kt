package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.model.takeWhole
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.StopSummary
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.record.RunRecords
import ai.xianhuang.agent.core.run.Channel
import ai.xianhuang.agent.core.run.ChannelPeer
import ai.xianhuang.agent.core.run.Delivery
import ai.xianhuang.agent.core.run.DeliveryState
import ai.xianhuang.agent.core.run.Outbox
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunPhase
import ai.xianhuang.agent.core.run.RunStore
import ai.xianhuang.agent.core.run.StoredRun
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/** 恢复时要告诉定时触发的几件事;产品里转给 [TriggerRuntime]。 */
interface TriggerOutcomes {
    fun interrupted(key: String, reason: String)
    fun delivered(key: String)
    fun actionFailed(key: String, reason: String)
}

/**
 * 对「中断了的运行」的善后:补送已有的回复、状态不明的不重发、否则告知「运行中断」并写进对话。
 * 两个入口:进程重启后的 [recover](App 启动和任务服务启动都会调,进程里只做一次,后到的什么都不做;
 * App 先于进程里任何服务起来,所以第一次调用时不会有本进程新开的运行被误判),
 * 以及任务服务被销毁、进程还在时的 [settleInterrupted]。**从不从中间续跑**:屏幕状态回不去。
 *
 * 「已告知」不另设字段,看送达账本:没有回复的运行记着 `interrupted:<运行>` 的提示,状态不明或送达失败的记着对应的提示;
 * 有记录就不再处理。回复送达了的运行直接转为 Ended。所以两个入口、多次调用都只告知一次。
 */
class RunRecovery(
    private val store: RunStore,
    private val outbox: Outbox,
    private val channel: Channel,
    private val triggers: TriggerOutcomes,
    private val conversations: ConversationStore,
    private val scope: CoroutineScope,
    private val records: RunRecords? = null,
    private val label: (String) -> String = { it },
    private val appLabel: (String) -> String = { it },
) {
    private val done = AtomicBoolean(false)
    private val lock = Mutex()

    /** 标记在这里同步做完(之后新开的运行不会被碰);善后在 [scope] 里慢慢做。返回这次标为中断的运行,不是第一次调用则为空。 */
    fun recover(live: Set<RunId> = emptySet()): List<StoredRun> {
        if (!done.compareAndSet(false, true)) return emptyList()
        val interrupted = store.interruptUnfinished(live)
        settleInterrupted()
        return interrupted
    }

    /**
     * 把所有中断了、还没告知过的运行善后一次。任务服务被销毁时当场调(进程还在,用户不必等到下次启动才知道),
     * 启动时的 [recover] 也会扫一遍,接住当场没做完就被杀的。
     */
    fun settleInterrupted() {
        scope.launch {
            lock.withLock {
                store.all().filter { it.phase == RunPhase.Interrupted && !told(it) }
                    .forEach { run -> runCatching { settle(run) } }
            }
        }
    }

    private fun noticeIds(run: StoredRun): List<String> {
        val result = run.deliveryId
        return if (run.reply != null && result != null) listOf(uncertainNotice(result), failedNotice(result))
        else listOf(interruptedNotice(run.id.value))
    }

    private fun told(run: StoredRun) = noticeIds(run).any { outbox.get(it) != null }

    private suspend fun settle(run: StoredRun) {
        run.triggerWindowKey?.let { triggers.interrupted(it, "run interrupted before the result was confirmed") }
        val peer = ChannelPeer(LocalChannel.ID, "phone-owner", run.threadId)
        val deliveryId = run.deliveryId
        val reply = run.reply
        if (reply != null && deliveryId != null) {
            val prior = outbox.get(deliveryId)
            val state = when (prior?.state) {
                null, DeliveryState.Pending -> outbox.deliver(channel, peer,
                    prior?.delivery ?: Delivery.Result(deliveryId, run.threadId, reply, restored = true, title = tr(R.string.recovered_result))).state
                DeliveryState.Attempting -> outbox.deliver(channel, peer, prior.delivery).state
                else -> prior.state
            }
            // 回复记下之前这一轮就已经写成结局了;万一还留着进行中的那条,按中断收掉,不让它一直藏在文件里
            closeRunning(run)
            when (state) {
                DeliveryState.Delivered -> finish(run, reply)
                DeliveryState.Failed -> outbox.deliver(channel, peer, Delivery.Notice(failedNotice(deliveryId), run.threadId,
                    tr(R.string.recover_delivery_failed)))
                else -> outbox.deliver(channel, peer, Delivery.Notice(uncertainNotice(deliveryId), run.threadId,
                    tr(R.string.recover_maybe_delivered)))
            }
        } else {
            val noticeId = interruptedNotice(run.id.value)
            // 对话里这一轮记详细运行记录的编号,「查看过程」才打得开中断前做过的步骤(云端备份也据此带上记录);
            // 记录还没开起来就中断的才退回中断提示的编号(打开时说明原因)。两种编号都算「已经补过」
            val turnId = run.recordId ?: noticeId
            // 用户发出这一轮时已经先存了一条进行中的轮(0.6.8 起):改成中断,原话、插话、来回都留着,不另补一轮。
            // 已经按新旧编号补过的(升级前补的、上次善后补的)不再补;同时还留着进行中的那条就去掉,只留一轮
            val written = conversations.turns(run.threadId).any { it.runId == turnId || it.runId == noticeId || it.runKey == run.id.value }
            if (written) conversations.dropRunning(run.threadId, run.id.value)
            else {
                val outcome = interruptedOutcome(run)
                val running = runningTurn(run)
                // 带上运行创建时的对话代次:对话删过(代次已加一)的,这次补写不把它写回来
                if (running != null) conversations.finishTurn(run.threadId, run.id.value, interruptedTurn(running, run, turnId, outcome), runEpoch = run.epoch)
                else conversations.append(run.threadId, Turn(run.goal, outcome, "failed", runId = turnId, runKey = run.id.value), runEpoch = run.epoch)
            }
            outbox.deliver(channel, peer, Delivery.Notice(noticeId, run.threadId,
                tr(R.string.recover_interrupted, run.goal.takeWhole(40))))
        }
    }

    private fun runningTurn(run: StoredRun): Turn? =
        conversations.turns(run.threadId, includeRunning = true).lastOrNull { it.running && it.runKey == run.id.value }

    /** 进行中那一轮改成中断:原话、插话、来回、途中的话照留;编号换成记录编号(还没开起记录的退回中断提示的编号)。 */
    private fun interruptedTurn(running: Turn, run: StoredRun, turnId: String, outcome: String) =
        running.copy(outcome = outcome, status = "failed", runId = running.runId ?: turnId, endedAt = running.endedAt.takeIf { it > 0 } ?: System.currentTimeMillis())

    private suspend fun interruptedOutcome(run: StoredRun) =
        listOfNotNull(tr(R.string.recover_interrupted_turn), interruptedSummary(run)).joinToString("\n")

    private suspend fun closeRunning(run: StoredRun) {
        val running = runningTurn(run) ?: return
        val turnId = run.recordId ?: interruptedNotice(run.id.value)
        conversations.finishTurn(run.threadId, run.id.value, interruptedTurn(running, run, turnId, interruptedOutcome(run)), runEpoch = run.epoch)
    }

    /** 只读上次落盘的事件补交代;记录已清理或读不出时仍保留通用中断原因。 */
    private suspend fun interruptedSummary(run: StoredRun): String? {
        val id = run.recordId ?: return null
        val events = try {
            records?.events(id).orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        if (!StopSummary.worthSaying(events, null)) return null
        val text = StopSummary.plain(run.goal, events, null, label, appLabel)
        return if (text.length > RECOVERY_SUMMARY_CHARS) text.takeWhole(RECOVERY_SUMMARY_CHARS) + "…" else text
    }

    private fun finish(run: StoredRun, reply: String) {
        store.save(run.copy(phase = RunPhase.Ended, roundInProgress = false))
        run.triggerWindowKey?.let { key ->
            if (run.runSucceeded == false) triggers.actionFailed(key, reply) else triggers.delivered(key)
        }
    }

    companion object {
        private const val RECOVERY_SUMMARY_CHARS = 2_400

        internal fun uncertainNotice(resultId: String) = "uncertain:$resultId"
        internal fun failedNotice(resultId: String) = "failed:$resultId"
        internal fun interruptedNotice(runId: String) = "$INTERRUPTED_PREFIX$runId"
        private const val INTERRUPTED_PREFIX = "interrupted:"

        /** 这条提示是不是「运行中断，可在对话里重新发起」那条(通知据此挂上对话的标签,之后办成了好撤掉)。 */
        internal fun isInterruptedNotice(deliveryId: String) = deliveryId.startsWith(INTERRUPTED_PREFIX)

        /** [run] 善后时可能要查的送达记录：结果本身和三种提示。 */
        internal fun receiptsOf(run: StoredRun): Set<String> = buildSet {
            run.deliveryId?.let { add(it); add(uncertainNotice(it)); add(failedNotice(it)) }
            add(interruptedNotice(run.id.value))
        }

        /**
         * 送达账本只留最近的有结果的记录；还没了结（不是 [RunPhase.Ended]）的运行善后时要查的记录不能跟着被裁掉，
         * 否则下一次善后以为还没告知过，把结果不明的结果再发一遍。账本裁剪时留着这些。
         */
        fun receiptsToKeep(runs: List<StoredRun>): Set<String> =
            runs.filter { it.phase != RunPhase.Ended }.flatMapTo(mutableSetOf()) { receiptsOf(it) }
    }
}
