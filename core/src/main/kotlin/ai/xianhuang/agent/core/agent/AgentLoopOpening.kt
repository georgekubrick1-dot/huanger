package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.general.Whereabouts
import ai.xianhuang.agent.core.knowledge.KnowledgeEntry
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.knowledge.NamedApps
import ai.xianhuang.agent.core.lushu.CardRun
import ai.xianhuang.agent.core.lushu.LushuReference
import ai.xianhuang.agent.core.lushu.LushuSkillPolicy
import ai.xianhuang.agent.core.memory.MemoryBlock
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.tool.ToolDispatcher
import kotlinx.coroutines.CancellationException
import java.time.ZoneId

/** Result of opening task/memory/carry/whereabouts preparation before tool offer setup. */
internal data class OpeningTask(
    val opening: UserScreenTurns.Rendered?,
    val task: String,
    val priorTurns: List<Turn>,
    val context: Message?,
    val block: MemoryBlock?,
    val whereabouts: Whereabouts.Inference?,
    val whereText: String?,
    val earlyEnd: TaskState? = null,
)

/** Result of opening spec/skills/context/replay/kickoff/segments setup before the main step loop. */
internal data class OpeningContext(
    val labels: Map<String, String>,
    val history: MutableList<Message>,
    var budget: TierBudget?,
    val segs: SegmentHandoff?,
    val segmentGuard: AgentLoopSegmentGuard?,
    var referenceProgress: RunProgress?,
    var acted: Boolean,
    var intent: IntentGate.Intent?,
    var intentAssessed: Boolean,
    val initialPlace: Place?,
)

/** Outcome of per-step pre-call checks (hard limit, token budget, tier budget, host stop). */
internal sealed interface StepLimitOutcome {
    data object Proceed : StepLimitOutcome
    data class Close(val reason: Closeout) : StepLimitOutcome
}

/**
 * Pure & cohesive opening/pre-step helpers extracted from [AgentLoop.loop].
 */
internal object AgentLoopOpening {

    fun formatWhereaboutsText(whereabouts: Whereabouts.Inference?, attendance: Attendance, zone: ZoneId): String? =
        whereabouts?.let { inf ->
            val unattended = inf.uncertain && attendance == Attendance.Unattended
            val body = listOfNotNull(
                Whereabouts.render(inf, zone),
                Feedback["whereabouts.unattended"].takeIf { unattended },
            ).joinToString("\n")
            Feedback.format("whereabouts", "body" to body)
        }

    /**
     * 纯聊天、问答(0.7.3.7 D3,R2-08):开工前不等目标说明,写好了按迟到的补上。只看开局已经算好的信号,不另加词表:
     * 开局的轻规则([TaskSpecWriter.ruleIntent],同时决定只读标记)既没认出要办事、也没认出要读手机([ruled] 为 null),
     * 开局没展开任何能力组、也没按这句话给任何工具全文,没命中 App/网站知识、
     * 没点名已装的 App,没带附件或屏幕内容,没拆段,不是按路书卡片执行。别的(手机任务)照旧在开局等目标说明定好只读和工具。
     */
    fun chatOnly(
        ruled: IntentGate.Intent?, preloadedGroups: List<String>, preloadedTools: List<String>, matchedKnowledge: Int,
        namedInstalled: Int, attachments: Boolean, segmented: Boolean, card: Boolean,
    ): Boolean = ruled == null && preloadedGroups.isEmpty() && preloadedTools.isEmpty() && matchedKnowledge == 0 &&
        namedInstalled == 0 && !attachments && !segmented && !card

    fun namedInstalledPackages(task: String, installed: List<Pair<String, String>>): List<String> {
        fun n(s: String) = s.filterNot(Char::isWhitespace).lowercase()
        val t = n(task)
        return installed.filter { (_, label) -> n(label).length >= 2 && t.contains(n(label)) }.map { it.first }
    }

    /** 开局按说法当成跨 App 比价、要拦第一次打开 App 的,按原话真点名了几个 App 再核一次;只有一个就不拦。不拦了返回记事件的话。 */
    fun settleCompare(task: String, tools: ToolDispatcher, knowledge: KnowledgeStore?, installed: List<Pair<String, String>>): String? {
        if (tools.parallelPending == null) return null
        val spoken = NamedApps.spoken(task, knowledge, installed)
        if (!tools.compareStaysInOneApp(task, spoken)) return null
        return RunEvent.clip("redirect=off;one_app=${spoken.joinToString(",")}")
    }

    fun appendMissingNamedAppsNotice(
        task: String,
        knowledge: KnowledgeStore?,
        spec: TaskSpec?,
        installed: List<Pair<String, String>>,
        webPrefix: String,
        ctx: ContextBuilder,
        history: MutableList<Message>,
        emit: (RunEvent) -> Unit,
        now: () -> Long,
    ) {
        if (knowledge == null || spec?.intent == IntentGate.Intent.Discuss || task.trimStart().startsWith(webPrefix)) return
        val missing = NamedApps.missing(task, knowledge, installed)
        if (missing.isEmpty()) return
        val names = missing.joinToString("、") { it.entry.display }
        val alts = missing.flatMap { it.alternatives }.distinct()
        history += ctx.notice(
            "named_app_missing",
            Feedback.format(
                "named_app_missing",
                "apps" to names,
                "alternatives" to if (alts.isEmpty()) Feedback["named_app_missing.no_alternatives"]
                else Feedback.format("named_app_missing.alternatives", "apps" to alts.joinToString("、")),
            ),
        )
        emit(RunEvent.State(now(), "named_app_missing", RunEvent.clip(missing.joinToString(",") { it.entry.name })))
    }

    suspend fun prepareSingleLushuReference(
        task: String,
        lushu: LushuReference,
        plan: CardRun.Plan?,
        installed: List<Pair<String, String>>,
        picked: List<ai.xianhuang.agent.core.knowledge.GuideInfo>,
        knowledge: KnowledgeStore?,
        authorizedMemory: List<String>,
        ctx: ContextBuilder,
        history: MutableList<Message>,
        emit: (RunEvent) -> Unit,
        now: () -> Long,
    ): RunProgress? {
        val pick = try {
            // 一段的卡片:只在这一段的 App 里挑,卡片的 knowledgeRefs 优先
            val only = plan?.segments?.singleOrNull()
            if (only != null) lushu.prepareSegment(1, only.clause, only.packages, authorizedMemory, plan.preferIds(1))
            else lushu.prepare(task, installed, authorizedMemory = authorizedMemory)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        // 和技能的关系见 LushuSkillPolicy(docs/dev/lushu-and-skills.md)
        val decision = LushuSkillPolicy.decide(pick.book, picked) { knowledge?.byPackage(it)?.name }
        val withSkill = decision == LushuSkillPolicy.Decision.Subordinate
        history += ctx.lushu(pick.text) { if (withSkill) Feedback.format("lushu.with_skill", "reference" to it) else it }
        emit(RunEvent.State(now(), "lushu_used", pick.book.id))
        return RunProgress.Reference(pick.book.contributors)
    }

    fun allowOpeningKnowledgeLinks(
        knowledgeGiven: List<KnowledgeEntry>,
        deepLinks: Boolean,
        tools: ai.xianhuang.agent.core.tool.ToolDispatcher,
    ) {
        if (deepLinks) knowledgeGiven.forEach { if (it.links.isNotEmpty()) tools.allowLinks(it.links) }
        else knowledgeGiven.forEach { tools.allowSearchLinks(it.links) }
    }
}
