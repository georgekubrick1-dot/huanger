package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agent.TaskState

/**
 * 一步卡住的兜底(任务运行层,不碰引擎的 loopGuard):界面上还在「干活」,可步号、工具、连做进度
 * 都没变过超过 [limitMs],就算这一步卡死了,像用户按了停止一样停下、结局记成「卡住了」。
 *
 * 0.7.2.1 正式服冒烟:改闹钟时进了时钟 App 的日期选择器,停在第 13 步约 9 分钟不动,只能手动停。
 * 等用户(要回答、接管、确认、等条件)不是 Running,不计时;模型回复流式出字只改 preview,不算进展。
 */
internal class StepStall(private val limitMs: Long = STEP_STALL_MS) {
    private var key: Any? = null
    private var since = 0L

    /** 记下 [now] 时的状态;这一步卡住超过上限时返回 true。 */
    fun observe(state: TaskState, now: Long): Boolean {
        val k = (state as? TaskState.Running)?.takeIf { it.tool !in LONG_TOOLS }?.let { Triple(it.step, it.tool, it.progress) }
        if (k == null || k != key) {
            key = k
            since = now
            return false
        }
        return now - since >= limitMs
    }

    companion object {
        /** 一步(连同等这一步的模型回复)最多这么久没变化。最慢的单步(比价、长网页读取)也在两三分钟内。 */
        const val STEP_STALL_MS = 5 * 60_000L
        const val CHECK_MS = 5_000L
        /** 本来就会一步做很久的:子任务、并行比价、命令和脚本、整页收集。它们自己有超时,不在这里算卡住。 */
        val LONG_TOOLS = setOf(
            "spawn_agent", "parallel_compare", "run_command", "run_bundled_script",
            "web_script", "web_run_site_command", "phone_collect",
        )
    }
}
