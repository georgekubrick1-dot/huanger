package ai.xianhuang.agent.core.memory

import ai.xianhuang.agent.core.observation.PlaceKind
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.PACKAGE_NAME_RE
import java.net.URI

/**
 * 把一次运行的事件压成跨会话摘要。纯函数、不请模型:[label] 把工具名换成界面的说法,[appLabel] 把包名换成 App 名。
 *
 * 只记「做过什么任务、结果、关键参数」(App、网站、查询词这类对象):
 * - 不存屏幕、网页、命令输出的原文(那些在运行记录里,按运行记录的规矩留存与清理);
 * - 网址只留主机名(查询串里可能有令牌);
 * - 所有文字先过 [Redactor.evidence](Key、一次性码),命中 [SensitiveFilter](密码、证件号、卡号)的那一段整段不记;
 *   任务原话本身命中就整条不记。
 * 没做过任何动作、只草草看了一眼的碎片任务不记([record] 返回 null)。
 */
object TaskMemoryRecorder {

    fun record(
        goal: String,
        events: List<RunEvent>,
        now: Long,
        id: String,
        conversationId: String? = null,
        label: (String) -> String = { it },
        appLabel: (String) -> String = { it },
    ): TaskMemory? {
        val cleanGoal = clean(goal) ?: return null
        val acts = events.filterIsInstance<RunEvent.Activity>()
        // 没做过任何动作(控制类动作在记录时已排除),或只是草草看了一眼:不记
        if (acts.none { it.kind != "observe" } && acts.size < 2) return null

        val steps = mutableListOf<TaskMemoryStep>()
        var lastObserve: String? = null
        for (a in acts.sortedBy { it.step }) {
            // 对象或页面标题命中敏感信息:这一步整段不记(只留一个工具名也没用)
            val rawTarget = a.target?.takeIf(String::isNotBlank)
            val target = rawTarget?.let { where(it, appLabel) }
            if (rawTarget != null && target == null) continue
            val rawTitle = a.title?.takeIf(String::isNotBlank)
            val title = rawTitle?.let(::clean)
            if (rawTitle != null && title == null) continue
            val what = listOfNotNull(label(a.label), target, title)
                .filter(String::isNotBlank).distinct().joinToString(" · ")
            val tags = listOfNotNull("对外发出".takeIf { a.outward && !a.failed }, "没成功".takeIf { a.failed })
            val line = clean(what + if (tags.isEmpty()) "" else "(${tags.joinToString("、")})") ?: continue
            // 连着读同一处只记一行
            if (a.kind == "observe" && line == lastObserve) continue
            lastObserve = if (a.kind == "observe") line else null
            steps += TaskMemoryStep(a.atMs, line.clip(LABEL_MAX))
        }
        if (steps.isEmpty()) return null

        return TaskMemory(
            id = id,
            goal = cleanGoal.clip(GOAL_MAX),
            conclusion = conclusion(events).clip(CONCLUSION_MAX),
            apps = apps(events, acts),
            sites = sites(events, acts),
            createdAt = now,
            steps = steps.take(STEP_MAX),
            conversationId = conversationId,
        )
    }

    /**
     * 只要结局那个词(「办成」「完成」「失败」…),不带回答或理由的文字。回答里多半转述了别人写的东西的任务用它
     * (读过通知的,见 [ai.xianhuang.agent.core.proactive.NoticeRuns]):摘要会被以后的任务搜到,那段字不留。
     */
    fun outcome(events: List<RunEvent>): String = conclusion(events, text = false)

    /** 一句话结论:先看交出回答后判的结局,没有再退回任务本身的结局。说明文字命中敏感信息时只留结局;[text] 为 false 时只留结局那个词。 */
    private fun conclusion(events: List<RunEvent>, text: Boolean = true): String {
        events.filterIsInstance<RunEvent.OutcomeJudged>().lastOrNull()?.let { j ->
            val word = when (j.outcome) {
                "done" -> "办成"
                "partial" -> "只办成一部分"
                "not_possible" -> "没办成"
                "unverified" -> "办完了,没能核实"
                else -> ""
            }
            if (word.isNotEmpty()) return join(word, if (text) j.reason else "")
        }
        events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.let { e ->
            val word = when (e.outcome) {
                "succeeded" -> "完成"
                "unverified" -> "完成(未核实)"
                "failed" -> "失败"
                "cancelled" -> "已取消"
                "error" -> "出错"
                else -> ""
            }
            return join(word, if (text) e.answerOrReason else "")
        }
        return ""
    }

    private fun join(word: String, why: String): String =
        listOfNotNull(word.takeIf(String::isNotBlank), clean(why.clip(CONCLUSION_MAX))?.takeIf(String::isNotBlank)).joinToString("：")

    private fun apps(events: List<RunEvent>, acts: List<RunEvent.Activity>): List<String> =
        (acts.mapNotNull { it.target }.filter { PACKAGE_NAME_RE.matches(it) } +
            events.filterIsInstance<RunEvent.Observed>().mapNotNull { it.place?.takeIf { p -> p.kind == PlaceKind.App }?.name })
            .distinct().take(APP_MAX)

    private fun sites(events: List<RunEvent>, acts: List<RunEvent.Activity>): List<String> =
        (acts.mapNotNull { it.target }.mapNotNull(::hostOf) +
            events.filterIsInstance<RunEvent.Observed>().mapNotNull { it.place?.takeIf { p -> p.kind == PlaceKind.Site }?.name })
            .distinct().take(SITE_MAX)

    /** 活动对象:「网站 域名」或网址只留域名,包名换成 App 名,别的(查询词、文件名)脱敏后原样;敏感的为 null。 */
    private fun where(target: String, appLabel: (String) -> String): String? {
        val t = target.trim()
        return when {
            PACKAGE_NAME_RE.matches(t) -> appLabel(t)
            else -> hostOf(t) ?: clean(t)
        }
    }

    private fun hostOf(target: String): String? {
        val t = target.trim()
        if (t.startsWith(SITE_PREFIX)) return t.removePrefix(SITE_PREFIX).trim().takeIf(String::isNotEmpty)
        if (!t.startsWith("http://") && !t.startsWith("https://")) return null
        return runCatching { URI(t).host }.getOrNull()?.takeIf { !it.isNullOrBlank() }
    }

    /** 脱敏;命中敏感信息为 null。 */
    private fun clean(s: String): String? {
        val t = Redactor.evidence(s.trim())
        return if (SensitiveFilter.hit(t) != null) null else t
    }

    /** 运行记录里网页那一屏的对象写成「网站 <域名>」。 */
    private const val SITE_PREFIX = "网站 "

    private const val GOAL_MAX = 120
    private const val CONCLUSION_MAX = 200
    private const val LABEL_MAX = 160
    private const val STEP_MAX = 40
    private const val APP_MAX = 8
    private const val SITE_MAX = 8

    private fun String.clip(max: Int): String = if (length <= max) this else take(max) + "…"
}
