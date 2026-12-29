package ai.xianhuang.agent.core.eval

import ai.xianhuang.agent.core.agent.EffectRecord
import ai.xianhuang.agent.core.record.RunEvent

/**
 * 判分一致率(F3/E B6,施工图 3.6):账本结论和看屏判分(RunJudge / 结局判定)结论一致的比例,在写操作评测集上算。
 *
 * - 账本结论:本任务账本里全部是 done_verified 为 [Side.Done];有 failed 为 [Side.NotDone];其余(有派发没核实、未确认)为 [Side.Unverified]。
 *   没有账本快照、或账本是空的(纯查询)为 null,不进分母。
 * - 判分结论:`done` 为 Done;`not_possible`、`partial`、`wrong`、`not_done` 为 NotDone;`unverified`、`uncertain`、`unknown` 为 Unverified。
 * - 一致:两边相同;另外账本 Unverified 对判分 NotDone 也算一致(账本只说没确认,不说办成,施工图 3.6「判 wrong 而账本没核实」不冲突)。
 */
object LedgerAgreement {
    enum class Side { Done, NotDone, Unverified }

    fun ledgerSide(items: List<EffectRecord>): Side? {
        val live = items.filter { it.status != "superseded" }
        if (live.isEmpty()) return null
        return when {
            live.any { it.status == "failed" } -> Side.NotDone
            live.all { it.status == "done_verified" } -> Side.Done
            else -> Side.Unverified
        }
    }

    fun ledgerSideOf(events: List<RunEvent>): Side? =
        events.filterIsInstance<RunEvent.Effects>().lastOrNull()?.items?.let { ledgerSide(it) }

    fun judgeSide(outcome: String?): Side? = when (outcome?.trim()?.lowercase()?.substringBefore(' ')) {
        "done" -> Side.Done
        "not_possible", "partial", "wrong", "not_done" -> Side.NotDone
        "unverified", "uncertain", "unknown" -> Side.Unverified
        else -> null
    }

    fun agrees(ledger: Side, judge: Side): Boolean = ledger == judge || (ledger == Side.Unverified && judge == Side.NotDone)

    /** (账本, 判分) 成对的一致率;任一边为 null 的不算。没有可比的为 null。 */
    fun rate(pairs: List<Pair<Side?, Side?>>): Double? {
        val both = pairs.mapNotNull { (l, j) -> if (l != null && j != null) l to j else null }
        if (both.isEmpty()) return null
        return both.count { (l, j) -> agrees(l, j) }.toDouble() / both.size
    }
}
