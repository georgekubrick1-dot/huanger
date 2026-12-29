package ai.xianhuang.agent.record

import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunStore as RunLedger

/**
 * 对话里一轮记的 `runId` → 详细运行记录([RunStore])的编号,以及打不开时的原因。
 *
 * 一轮的 `runId` 多数就是记录编号(`yyyyMMdd-HHmmss-xxxxxx`);例外:
 * - 进程被杀后补的「任务中断了」那一轮,0.6.7 以前记的是 `interrupted:<运行账本编号>`,
 *   要经运行账本([RunLedger],`runs-v3.json`)里那次运行的 `recordId` 找回记录;
 * - 定时提醒、没启动起来或结果不明的定时任务记的是 `reminder:` / `schedule-failed:` / `schedule-uncertain:`,本来就没有执行过程。
 *
 * 「查看过程」入口一直都在;找不到记录时由这里说清是哪一种。
 */
object RunRecordLink {
    const val INTERRUPTED = "interrupted:"
    private val NO_RUN_PREFIXES = listOf("reminder:", "schedule-failed:", "schedule-uncertain:")
    private val RECORD_RE = Regex("""\d{8}-\d{6}-[a-z0-9]{6}""")

    /** 打不开时的原因。 */
    enum class Gone {
        /** 提醒、定时任务通知这类一轮,没有执行过程。 */
        NoRun,
        /** 任务在详细记录开起来之前就中断了。 */
        BeforeRecord,
        /** 超过本机存储上限被清理(见 [RunStore.clearedBefore])。 */
        Expired,
        /** 本机没有,也不是被清理的:在别的手机上跑的(换手机只同步对话)。 */
        NotOnThisPhone,
    }

    /** 这一轮对应的记录编号;认不出时原样返回(打开时按记录不存在处理)。 */
    fun recordId(turnRunId: String, ledger: RunLedger?): String {
        if (!turnRunId.startsWith(INTERRUPTED)) return turnRunId
        val ledgerId = turnRunId.removePrefix(INTERRUPTED).takeIf { it.isNotBlank() } ?: return turnRunId
        return runCatching { ledger?.get(RunId(ledgerId))?.recordId }.getOrNull() ?: turnRunId
    }

    /** 一组轮次编号换成记录编号(备份、导出用),保留原顺序、去重。 */
    fun recordIds(turnRunIds: List<String>, ledger: RunLedger?): List<String> =
        turnRunIds.map { recordId(it, ledger) }.distinct()

    /**
     * 记录找不到时的原因。[resolved] 是 [recordId] 的结果;[cleared] 判断它是不是超过存储上限被清掉的
     * (见 [RunStore.clearedBefore]),不按天数算。
     */
    fun whyGone(turnRunId: String, resolved: String, ledger: RunLedger?, cleared: (String) -> Boolean): Gone {
        if (NO_RUN_PREFIXES.any { turnRunId.startsWith(it) }) return Gone.NoRun
        if (turnRunId.startsWith(INTERRUPTED) && resolved == turnRunId) {
            val ledgerId = turnRunId.removePrefix(INTERRUPTED)
            val known = ledgerId.isNotBlank() && runCatching { ledger?.get(RunId(ledgerId)) }.getOrNull() != null
            // 账本里有这次运行却没有记录编号:记录还没开起来就断了;账本里也没有:不是在这台手机上跑的
            return if (known) Gone.BeforeRecord else Gone.NotOnThisPhone
        }
        if (!RECORD_RE.matches(resolved)) return Gone.NotOnThisPhone
        return if (runCatching { cleared(resolved) }.getOrDefault(false)) Gone.Expired else Gone.NotOnThisPhone
    }
}
