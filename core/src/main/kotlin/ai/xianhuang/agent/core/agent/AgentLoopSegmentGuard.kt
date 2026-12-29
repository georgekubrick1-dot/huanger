package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Multi-segment premature-stop guard (S1-P1 / #89):
 *
 * When a task is split into 2+ segments by [TaskSegments], models occasionally emit a plain-text
 * mid-segment transition (e.g. "拼多多的信息够用了... 接下来去高德找餐厅") or a partial summary
 * with no tool call while later segment(s) have not been visited or reported yet.
 *
 * This guard tracks which segments were actually visited (via foreground package transitions,
 * replay/kickoff place, or parallel multi-app tool results) and bounces cleanly at most once per
 * remaining-segment set (hard-capped at [MAX_NUDGES] across the run) unless the reply signals
 * inability or user handoff.
 */
internal class AgentLoopSegmentGuard(
    private val segments: List<TaskSegment>,
    private val installedPackages: Set<String> = emptySet(),
    /** 晃儿自己的包:前台是它不算用过别的 App。 */
    private val selfPackage: String? = null,
) {
    data class Bounce(
        val remaining: List<TaskSegment>,
        val notice: String,
        val detail: String,
    )

    private val visited = mutableSetOf<Int>()
    /** 用过的 App 里不属于任何一段的(换了别的 App 办);晃儿自己的包由调用方先滤掉。 */
    private val otherApps = mutableSetOf<String>()
    /** 用过网页(搜网页、打开、读网页)。 */
    private var webUsed = false
    private var nudges = 0
    private var lastNudgedRemaining: Set<Int>? = null

    /** Records that [pkg] was actively entered/used during the run. */
    fun notePackage(pkg: String?) {
        if (pkg.isNullOrBlank() || pkg == selfPackage) return
        val seg = TaskSegments.of(segments, pkg)
        if (seg != null) visited += seg.index else otherApps += pkg
    }

    /** Records that segment [index] (1-based) was entered. */
    fun noteSegment(index: Int) {
        if (segments.any { it.index == index }) visited += index
    }

    /** Records visited segment(s) from a completed non-error tool execution. */
    fun noteToolResult(verb: Verb?, fgPkg: String?, content: JsonObject, isError: Boolean) {
        if (isError) return
        if (verb in WEB_VERBS) webUsed = true
        notePackage(fgPkg)
        if (verb == Verb.CompareApps) {
            (content["results"] as? JsonArray)?.forEach { elem ->
                val pkg = (elem as? JsonObject)?.get("package")?.let { (it as? JsonPrimitive)?.contentOrNull }
                notePackage(pkg)
            }
        }
    }

    /**
     * 0.7.3.8 线 α 第 2 条(0.7.3.7 R1 问题 2):前面某一段(不是最后一段)点名的 App 本机没装,这次运行又什么都没碰
     * (没进过任何一段的 App、没用过别的 App、没上过网页),这一段就是没办成,和模型写 `<segment_done ok="no">` 是同一种停法。
     * 模型常忘了写段结果,直接回一段说明或调 end_not_done:以前同一种停法出了「已完成」「未确认」「没有完成」+ 恢复卡四种结局。
     * 返回没办成的那一段;不是这种情况为 null。
     *
     * 放行(返回 null,照旧)的边界:只有一段;读不到已装列表;没装的是最后一段;模型写了这一段办成;进过任何一段的 App
     * (换了 App 或走到后面几段);用过不属于任何一段的 App(用户同意换 App 去办了);上过网页。
     */
    fun unreachable(outcomes: Map<Int, Boolean>): TaskSegment? {
        if (segments.size < 2 || installedPackages.isEmpty()) return null
        if (visited.isNotEmpty() || otherApps.isNotEmpty() || webUsed) return null
        return segments.firstOrNull { seg ->
            seg.index < segments.size && outcomes[seg.index] != true && seg.packages.none { it in installedPackages }
        }
    }

    /** Required segments that have neither been visited nor reported in `<segment_done>`. */
    fun remaining(outcomes: Map<Int, Boolean>): List<TaskSegment> {
        if (segments.size < 2) return emptyList()
        return segments.filter { seg ->
            seg.index !in visited &&
                seg.index !in outcomes &&
                (installedPackages.isEmpty() || seg.packages.any { it in installedPackages })
        }
    }

    /**
     * Checks whether a plain-text (no-tool) reply should be bounced so the model continues the
     * remaining segment(s). Returns null when the reply should be allowed through as-is.
     */
    fun check(
        text: String,
        outcomes: Map<Int, Boolean>,
        acted: Boolean,
        toolless: Boolean,
        hasTools: Boolean,
        userDeclined: Boolean,
    ): Bounce? {
        if (!acted || toolless || !hasTools || userDeclined) return null
        if (nudges >= MAX_NUDGES) return null
        if (outcomes.values.any { !it }) return null
        val left = remaining(outcomes)
        if (left.isEmpty()) return null
        val leftIds = left.map { it.index }.toSet()
        if (leftIds == lastNudgedRemaining) return null
        if (signalsStopOrHandoff(text)) return null
        nudges++
        lastNudgedRemaining = leftIds
        val list = left.joinToString("; ") { "${it.index}. ${it.display} (${it.clause})" }
        val notice = "This multi-app task still has unfinished segment(s): $list. " +
            "Do not stop with a text-only reply yet. " +
            "Call the appropriate tool to continue the next remaining segment " +
            "(and include <segment_done n=\"N\" ok=\"yes\">...</segment_done> for any completed segment if not already written). " +
            "If a remaining segment cannot be completed or requires the user, explain clearly or use hand_to_user / end_not_done."
        val detail = left.joinToString(",") { "${it.index}:${it.app}" }
        return Bounce(left, notice, detail)
    }

    companion object {
        const val SOURCE = "segment_continue"
        const val EVENT = "segment_continue_nudge"
        /** Hard cap across an entire run (at most one bounce per distinct remaining-segment set). */
        const val MAX_NUDGES = 2
        /** 在网页上办事的动作:用过就不算「什么都没碰」(见 [unreachable])。 */
        private val WEB_VERBS = setOf(Verb.WebSearch, Verb.Navigate, Verb.ReadPage)

        private const val TRAILING = "。.!！…:：~～)）"
        private const val SENTENCE_END = "。.!！?？\n;；"

        private val USER_HANDOFF = Regex(
            "(?:请你|请您|需要你|需要您|由你|由您|请先|请手动|请自行|手动|亲自|接手|扫码|验证码|人脸|刷脸|指纹|登录|授权|付款|支付|确认一下|告诉我|请问|要不要|是否需要|需要我|" +
                "\\b(?:please\\s+(?:log\\s*in|sign\\s*in|verify|confirm|complete|handle|open|install|check|let\\s+me\\s+know)|" +
                "need\\s+you\\s+to|manually|hand\\s+over|take\\s+over|your\\s+confirmation|login\\s+required|captcha)\\b)",
            RegexOption.IGNORE_CASE,
        )

        private val INABILITY = Regex(
            "(?:无法|没法|没办法|不能|做不到|办不到|未安装|没安装|没有安装|找不到|打不开|失败|超时|受限|被拒|不支持|无权限|已中止|已暂停|已取消|暂停|中止|停止|不可用|" +
                "\\b(?:cannot|can't|couldn't|unable\\s+to|not\\s+installed|failed\\s+to|unavailable|blocked|stopped|aborted|cancelled|canceled|timed?\\s*out|no\\s+permission)\\b)",
            RegexOption.IGNORE_CASE,
        )

        private val ZH_TRANSITION = Regex(
            "(?:接下来|下面|接着|然后|现在|下一步|马上|随后|再)(?:我|晃儿|就|先|要|去|打开|切到|切换|进入|查看|查|找|搜|继续|办|处理|看)",
        )

        private val EN_TRANSITION = Regex(
            "\\b(?:next|now|then)\\b.{0,24}\\b(?:i'll|i\\s+will|going\\s+to|let\\s+me|open|check|search|switch|continue|proceed|go\\s+to)\\b",
            RegexOption.IGNORE_CASE,
        )

        private fun lastSentence(text: String): String {
            val trimmed = text.trim().trimEnd { it in TRAILING || it.isWhitespace() }
            if (trimmed.isEmpty()) return ""
            val cut = trimmed.indexOfLast { it in SENTENCE_END }
            return trimmed.substring(cut + 1).trim()
        }

        internal fun looksLikeTransition(text: String): Boolean {
            val tail = lastSentence(text)
            if (tail.isEmpty() || tail.length > 100) return false
            return ZH_TRANSITION.containsMatchIn(tail) || EN_TRANSITION.containsMatchIn(tail)
        }

        /**
         * Returns true when [text] genuinely signals inability or asks/hands off to the user.
         * User-handoff and direct questions always stop; pure inability yields if the reply ends
         * with an explicit mid-segment transition ("接下来去...").
         */
        internal fun signalsStopOrHandoff(text: String): Boolean {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return false
            if (trimmed.endsWith("?") || trimmed.endsWith("？")) return true
            if (USER_HANDOFF.containsMatchIn(trimmed)) return true
            if (looksLikeTransition(trimmed)) return false
            return INABILITY.containsMatchIn(trimmed)
        }
    }
}
