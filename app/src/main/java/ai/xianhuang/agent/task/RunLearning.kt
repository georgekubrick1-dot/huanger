package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.run.byUser
import ai.xianhuang.agent.core.general.NOTICES_READ
import ai.xianhuang.agent.core.proactive.ObservedContext
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.core.agent.LearnGate
import ai.xianhuang.agent.core.agent.RunOutcome
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.lushu.GoalVerdict
import ai.xianhuang.agent.core.knowledge.FrontMatter
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.knowledge.AppKnowledgeDrafter
import ai.xianhuang.agent.core.knowledge.AppKnowledgeDraftStore
import ai.xianhuang.agent.core.knowledge.AppKnowledgeStage
import ai.xianhuang.agent.core.knowledge.AppRunInput
import ai.xianhuang.agent.core.memory.Change
import ai.xianhuang.agent.core.memory.MemoryExtractor
import ai.xianhuang.agent.core.memory.MemorySource
import ai.xianhuang.agent.core.memory.MemoryStore
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.skills.DraftInput
import ai.xianhuang.agent.core.skills.DraftResult
import ai.xianhuang.agent.core.skills.Eligibility
import ai.xianhuang.agent.core.skills.PersonalSkills
import ai.xianhuang.agent.core.skills.SkillDrafter
import ai.xianhuang.agent.core.skills.SkillFollow
import ai.xianhuang.agent.core.skills.SkillNote
import ai.xianhuang.agent.core.skills.SkillOutcomes
import ai.xianhuang.agent.core.skills.SkillResult
import ai.xianhuang.agent.core.skills.SkillStatus
import ai.xianhuang.agent.memory.RunNotes
import ai.xianhuang.agent.settings.MemorySwitches
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ai.xianhuang.agent.core.tool.ToolIndex

/** 一次运行结束后,学东西要用的全部材料;由 [TaskRun] 在任务收尾时交出。 */
data class RunAftermath(
    val conversationId: String,
    val runId: String?,
    val goal: String,
    val end: TaskState,
    /** 用户本次说的话;记忆关着时为空。 */
    val utterances: List<String>,
    /** 任务中 memory_save 存下的。 */
    val saved: List<Change>,
    val usedMemory: List<String>,
    val toolNames: Set<String>,
    /** 按名字查工具做的动作。 */
    val tools: ToolIndex,
    /** 这次运行的事件(从运行记录读);读不到为空。 */
    val events: suspend () -> List<RunEvent>,
    val origin: RunOrigin = RunOrigin.Ui,
    val knowledge: KnowledgeStore? = null,
    /** 交出回答后判的结局;只从办成的学([LearnGate])。没判成、没判过为 [RunOutcome.Unknown]。 */
    val outcome: RunOutcome = RunOutcome.Unknown,
    /** 收尾时的方向核对([LearnGate]):改错了项、调过了头、开关拨反的不起草技能、不提取记忆。没判为 null。 */
    val direction: GoalVerdict? = null,
    /**
     * 这段对话里有通知提醒([ai.xianhuang.agent.core.agent.NoticeTurn]),或这次任务开工时带了从通知里得来的那一段
     * ([ai.xianhuang.agent.core.proactive.ObservedContext]):用户在这里说的话多半是在回应别人写的通知
     * (「好,就按他说的」),和读过网页的任务一样,不自动从里面提取记忆。用户明说要记的(memory_save)不受影响。
     */
    val noticeTainted: Boolean = false,
)

/**
 * 任务结束后:记下用到的个人技能和试用中 App 知识的结果(可能自动停用、转正式或归档)、从用户的话里提取记忆、
 * 办成的任务起草技能;动过手的 App 从办成的、没办成的和磕磕绊绊的运行里起草知识补充的修订(见 [AppKnowledgeDrafter])。
 * 办成按交出回答后判的结局([RunAftermath.outcome])算,不按「交出了回答」,也不要求跑过最终核查([LearnGate]);
 * 方向核对([RunAftermath.direction])判出改错了项、调过了头的,按没办成算,不起草技能、不提取记忆。
 * 全在结果通知发出之后的后台协程里做([launchAfter]);哪一步出错都不影响任务结局。
 *
 * 不起草的情形另加一条:这次走的是回放的路线([RunEvent.Replay] 有对上的步)——路线已经记住了,
 * 再起草只会把同一条路线抄一遍。只走了几步批量(do_steps)的照常起草,那是模型自己规划的。
 */
class RunLearning(
    private val switches: MemorySwitches,
    /** 记忆总开关关着时为 null。 */
    private val store: MemoryStore?,
    private val skills: PersonalSkills,
    private val catalog: GuideCatalog,
    private val extractor: MemoryExtractor?,
    private val drafter: SkillDrafter?,
    private val ids: () -> String,
    /** 评测钩子:草稿起好直接收下(训练轮)。 */
    private val autoApprove: Boolean = false,
    private val yieldToForeground: suspend () -> Unit = {},
    private val appDrafter: AppKnowledgeDrafter? = null,
    private val appDrafts: AppKnowledgeDraftStore? = null,
    /**
     * 起草技能的结果(起了、为什么没起)记一笔,写进这次的运行记录(`skill_draft`)。
     * 0.6.18 前没起草的原因全是静默的,用户问「为什么一个技能都没学到」时查不出卡在哪一关。
     */
    private val noteDraft: suspend (runId: String, result: String) -> Unit = { _, _ -> },
) {
    suspend fun learn(a: RunAftermath): RunNotes {
        yieldToForeground()
        val events = guarded(emptyList()) { a.events() }
        val used = events.filterIsInstance<RunEvent.SkillUsed>()
        // 方向错了的(改错了项、调过了头、开关拨反)按只办了一部分算:照着做的技能、试用的 App 知识记一次没办成
        val outcome = LearnGate.effective(a.outcome, a.direction)
        // 照着做了的技能(只读过的不算,见 SkillFollow):记结果和要不要起草都看它(移植上游 Mika #666/#685)
        val followed = SkillFollow.followed(events, used, a.tools, catalog::skillPlaces)
        val skillNotes = recordOutcomes(followed, used, a.end, outcome).toMutableList()
        // 试用中的 App 知识和个人技能按同一种结果算:取消的、没判成的不记
        val trial = SkillOutcomes.resultOf(a.end, outcome)?.takeIf { it != SkillResult.unreviewed }
        val trialNames = events.filterIsInstance<RunEvent.State>().filter { it.name == "knowledge_trial_used" }.map { it.detail }.distinct()
        if (trial != null) trialNames.forEach { name -> guarded(null) { appDrafts?.recordTrial(name, trial == SkillResult.verified) } }

        val changes = a.saved.toMutableList()
        val store = store
        val extractor = extractor
        // 没有运行编号就没处挂提示,用户看不到也撤销不了:不提取
        val learnable = a.origin.byUser && a.end is TaskState.Succeeded
        // 记忆只从用户亲口说的话里提取(引文逐条核对),和任务办没办成、读没读过网页无关:
        // 失败、中断的任务里用户回答过的偏好照样要记,否则说了一大堆却全丢了。
        // 用户自己停下的任务([TaskState.Cancelled])不提取:停下多半是不想要了或说错了,把那句原话记成偏好只会记错(#32)。
        // 任务途中 memory_save 存下的([RunAftermath.saved])照常列出提示,那是用户在任务里明确要记的。
        // 方向错了的运行也不提取(S19-a 把「触摸提示音 已关闭」记成了偏好),见 [LearnGate.mayExtractMemory]
        // 停下的任务里用户给过的个人资料(邮箱、发票抬头、税号、地址)照样记,只记事实(0.6.14 开票任务停下后这些全丢了);
        // 收件人、联系人这类别人的联系方式用户没明说「记住」不记(F-12,提取时由 ThirdPartyContact 挡)
        val stoppedWithProfile = a.end == TaskState.Cancelled && MemoryExtractor.mentionsProfile(a.utterances)
        val rememberable = a.origin.byUser && a.end is TaskState.Terminal && (a.end != TaskState.Cancelled || stoppedWithProfile) &&
            LearnGate.mayExtractMemory(a.direction)
        // 读过通知的任务:用户这次说的话多半是在回应别人写的东西,不自动提取(和上游读网页的规则同理;用户明说要记的 memory_save 不受影响)
        val readNotices = events.filterIsInstance<RunEvent.Activity>().any { it.label == NOTICES_READ }
            // 开工时就带着从通知里得来的那一段的也一样(运行记录里有那一笔;记录读不到时还有 a.noticeTainted)
            || events.filterIsInstance<RunEvent.State>().any { it.name == ObservedContext.RUN_STATE }
        if (rememberable && !readNotices && !a.noticeTainted && a.runId != null && store != null && extractor != null && switches.autoRemember && a.utterances.isNotEmpty()) {
            val now = store.clock()
            changes += guarded(emptyList()) {
                yieldToForeground()
                extractor.extract(a.utterances, MemoryExtractor.related(a.utterances, store.items.value), store, { q ->
                    MemorySource("user_said", q, a.conversationId, now, a.origin.name)
                }, factsOnly = a.end == TaskState.Cancelled)
            }
        }

        // 技能只从办成的学:回答如实说没办成、只办了一部分、没判成,或方向错了的,不起草
        val done = learnable && LearnGate.done(a.end, a.outcome, a.direction)
        if (done) draft(a, events, followed.toList())?.let(skillNotes::add)
        else if (a.origin.byUser && a.runId != null) guarded(Unit) {
            noteDraft(a.runId, if (a.end !is TaskState.Succeeded) "not_succeeded" else if (!LearnGate.learnable(a.end)) "unlearnable"
                else if (LearnGate.offTarget(a.direction)) "off_target" else "not_done:${a.outcome}")
        }
        // App 知识也从没办成、磕磕绊绊的运行里学(值不值得由 AppKnowledgeDrafter 按经过判)
        if (a.origin.byUser) skillNotes += draftApps(a.copy(outcome = outcome), events)
        return RunNotes(a.conversationId, a.runId.orEmpty(), MemoryExtractor.notes(changes), a.usedMemory, skillNotes)
    }

    /**
     * 每份技能单独读改写(和别的任务同时记结果也不丢);一份出错不影响别的。
     * 结果只记到这次照着做了的技能上([followed],见 [SkillFollow]):只是读过的不记;
     * 照着做了的不止一份时分不清结果归谁,一份也不记,免得没用上的技能跟着被记成没办成、被停用(#569)。
     */
    private suspend fun recordOutcomes(followed: Set<String>, used: List<RunEvent.SkillUsed>, end: TaskState, outcome: RunOutcome): List<SkillNote> {
        val result = SkillOutcomes.resultOf(end, outcome) ?: return emptyList()
        if (followed.size != 1) return emptyList()
        return used.filter { it.name in followed }.groupBy { it.name }.mapNotNull { (name, uses) ->
            val next = guarded(null) {
                skills.update(name) { s -> if (s.status == SkillStatus.active || s.status == SkillStatus.trial) SkillOutcomes.record(s, result, followed = true) else null }
            } ?: return@mapNotNull null
            when (next.status) {
                SkillStatus.suspended -> SkillNote(tr(R.string.skill_suspended, name), suspended = name)
                SkillStatus.active -> if (uses.isNotEmpty() && result == SkillResult.verified) SkillNote(tr(R.string.skill_verified, name)) else null
                else -> null
            }
        }
    }

    private suspend fun draft(a: RunAftermath, events: List<RunEvent>, used: List<String>): SkillNote? {
        val runId = a.runId ?: return null
        val why = draftBlock(a, events, used)
        if (why != null) {
            guarded(Unit) { noteDraft(runId, why) }
            return null
        }
        val d = drafter ?: return null
        val done = a.end as? TaskState.Succeeded
        val r = guarded<DraftResult>(DraftResult.Dropped("error")) {
            yieldToForeground()
            d.draft(DraftInput(runId, a.goal, done?.answer.orEmpty(), done?.sources.orEmpty(), events, a.toolNames, a.tools), skills, catalog)
        }
        val draft = r as? DraftResult.Draft
        guarded(Unit) { noteDraft(runId, if (draft != null) "drafted:${draft.skill.name}" else "dropped:${(r as DraftResult.Dropped).reason}") }
        draft ?: return null
        // 是对一份待确认草稿的更新:写回那份草稿,不另起一份
        val id = draft.replacesPending ?: ids()
        guarded(Unit) { skills.putPending(id, draft.skill) }
        if (autoApprove) {
            guarded(null) { skills.approve(id) }
            return null
        }
        val description = FrontMatter.parse(draft.skill.markdown).first["description"] as? String ?: draft.skill.name
        return SkillNote(tr(R.string.skill_learned, ai.xianhuang.agent.core.skills.SkillRedactor.forUser(description, tr(R.string.skill_placeholder))), draftId = id)
    }

    /** 不起草的原因;可以起草返回 null。 */
    private fun draftBlock(a: RunAftermath, events: List<RunEvent>, used: List<String>): String? {
        if (drafter == null) return "no_drafter"
        if (!switches.learnSkills) return "switch_off"
        // 照着本机回放的路线走的:路线已经记住了,再起草只会把同一条路线抄一遍
        if (events.any { it is RunEvent.Replay && it.matched }) return "replayed"
        // 照着个人技能做成的只记一次结果,不再起草;只是读过、没照着做的不挡起草(这次是自己办成的)
        val followed = used.firstOrNull().takeIf { SkillOutcomes.resultOf(a.end, a.outcome) == SkillResult.verified }
        return Eligibility.check(events, followed, a.tools, done = LearnGate.done(a.end, a.outcome, a.direction))
    }

    /** 这次动过手、有知识条目的每个 App 各判一次;同一个 App 已有待确认的修订就不再起草。 */
    private suspend fun draftApps(a: RunAftermath, events: List<RunEvent>): List<SkillNote> {
        val drafter = appDrafter ?: return emptyList()
        val drafts = appDrafts ?: return emptyList()
        val knowledge = a.knowledge ?: return emptyList()
        val runId = a.runId ?: return emptyList()
        if (!switches.learnSkills) return emptyList()
        val run = AppRunInput(runId, a.goal, a.end, a.outcome, events, a.tools, a.utterances)
        return AppKnowledgeDrafter.touched(events, a.tools, knowledge).mapNotNull { app ->
            if (guarded(true) { drafts.all().any { it.appName == app.name && it.stage == AppKnowledgeStage.Draft } }) return@mapNotNull null
            val current = guarded(null) { drafts.inUse(app.name) }
            val draft = guarded(null) {
                yieldToForeground()
                drafter.draft(run, app, knowledge.builtIn(app.name), current, ids(), events.lastOrNull()?.atMs ?: 0L)
            } ?: return@mapNotNull null
            if (!guarded(false) { drafts.putPending(draft) }) return@mapNotNull null
            SkillNote(tr(if (draft.revises != null) R.string.skill_app_revised else R.string.skill_app_draft, app.display))
        }
    }

    /** 学的每一步出错都不影响别的步骤;取消照常往外抛。 */
    private suspend fun <T> guarded(fallback: T, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        fallback
    }

    companion object {
        /** 先发结果通知,再在后台学:用户先看到结果,学东西慢一点没关系。 */
        suspend fun launchAfter(scope: CoroutineScope, notify: suspend () -> Unit, learn: suspend () -> Unit): Job {
            notify()
            return scope.launch { learn() }
        }
    }
}
