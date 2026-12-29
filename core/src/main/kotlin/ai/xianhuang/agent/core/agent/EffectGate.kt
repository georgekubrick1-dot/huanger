package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.rules.Tier

/**
 * 交回答前的对账框架(E,施工图 3.4)。独立成类:AgentLoop.loop 贴着 JVM 单方法字节码上限,主循环只在 conclude 外面调它。
 *
 * 1. 模型第一次要交回答时开始对账([EffectLedger.closeout]):此后的读取才算「交回答前再读一次」。
 * 2. 有做了、期望能读回、却还没在交回答前读到的写操作,本任务还没退回过:退回一次([beforeAnswer] 给出事实提醒)。
 *    退回最多一次,硬编码,不受开关影响。
 * 3. 再交回答时仍读不到的(以及期望表达不了的):标成未确认,回答末尾追加账本生成的一句,本轮按 unverified 记([afterAnswer])。
 * 4. 档位(`e.reconcile`):on 生效;shadow 只记「本会退回 / 本会加句」(运行记录 reconcile_shadow),不改变行为;off 什么也不做。
 *    子任务不加句(账本交给父任务)。
 * 5. `e.handback`=on 且有未确认 / 没做成的写操作时,正文里把这几笔说成「已确认 / 已完成」的句子降级成「做了但没确认」([EffectClaim]),
 *    用户看到的最终文字不自相矛盾;点名了已确认那一笔的句子照旧。
 */
class EffectGate(
    private val ledger: EffectLedger,
    private val handback: () -> Tier = { Rules.tier(EffectSwitches.HANDBACK) },
    // 放最后:EffectGate(ledger) { tier } 的尾随 lambda 仍是对账档位
    private val tier: () -> Tier = { Rules.tier(EffectSwitches.RECONCILE) },
) {
    /** 本任务已经退回过一次(on 档真的退回,或 shadow 档本会退回)。 */
    var bounced: Boolean = false
        private set

    fun reset() { bounced = false }

    sealed interface Before {
        data object Pass : Before
        /** on:退回一次,[notice] 是给模型的事实提醒。 */
        data class Bounce(val notice: String, val items: List<Effect>) : Before
        /** shadow:本会退回,只记录。 */
        data class Shadow(val items: List<Effect>) : Before
    }

    /** 模型要交回答时先调:[evidenceMark] 是此刻证据账本的位置。 */
    fun beforeAnswer(evidenceMark: Int): Before {
        val t = tier()
        if (t == Tier.Off || ledger.isEmpty) return Before.Pass
        ledger.closeout(evidenceMark)
        if (bounced) return Before.Pass
        val open = ledger.unsettled()
        if (open.isEmpty()) return Before.Pass
        bounced = true
        return if (t == Tier.On) Before.Bounce(ledger.reminder(open), open) else Before.Shadow(open)
    }

    /**
     * 回答确定要交出、[afterAnswer] 之前调:还有做了、期望能读回、却没在交回答前读到的写操作时,引擎自己按当前屏读一次文字
     * ([read] 读到的经证据账本进 [EffectLedger.noteRead],比对规则不变)。0.7.3.3 对话 4e377dfc:退回后模型用截图看过、
     * 回答里也说了搜索结果还在,但截图不产生文字读取,账本没见到,结尾追加了「这一步没能确认」,和屏上、运行过程都对不上。
     * 只在 on 档、已开始对账时读;返回读之前还开着的几笔(读完仍开着的由 [afterAnswer] 照旧标未确认),不需要读为 null。
     */
    suspend fun readBeforeHandOver(read: suspend () -> Unit): List<Effect>? {
        if (tier() != Tier.On || ledger.isEmpty || ledger.closeoutMark == null) return null
        val open = ledger.unsettled().takeIf { it.isNotEmpty() } ?: return null
        read()
        return open
    }

    /** 收下的回答经对账后的样子:[answer] 已追加未确认句;[unconfirmed] 是标成未确认的几笔(给 TaskState 和界面)。 */
    data class After(val answer: String, val unconfirmed: List<String>, val applied: Boolean, val wouldAppend: String?)

    /** 回答确定要交出时调。[child] 为子任务:不加句。 */
    fun afterAnswer(answer: String, child: Boolean): After {
        val t = tier()
        if (t == Tier.Off || ledger.isEmpty) return After(answer, emptyList(), false, null)
        val open = ledger.unsettled() + ledger.noExpect()
        val failed = ledger.failed()
        val line = ledger.appendix(open, failed)
        if (t != Tier.On) return After(answer, emptyList(), false, line)
        if (open.isEmpty() && failed.isEmpty()) return After(answer, emptyList(), true, null)
        ledger.markUnconfirmed(open)
        val body = if (handback() == Tier.On) EffectClaim.soften(answer, open + failed, ledger.confirmed()) else answer
        val shown = if (child || line == null) body else body.trimEnd() + "\n\n" + line
        // 同一动作同一对象只列一处(0732:同一条路线存了几十次,结尾列了几十条);超过几处的合并由界面做
        return After(shown, EffectLedger.distinct(open).map { it.label }, true, line)
    }
}
