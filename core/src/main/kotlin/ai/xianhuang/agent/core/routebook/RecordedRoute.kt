package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.agent.RunOutcome
import ai.xianhuang.agent.core.memory.SensitiveFilter
import ai.xianhuang.agent.core.replay.Route
import ai.xianhuang.agent.core.replay.RouteRecorder
import ai.xianhuang.agent.core.replay.RouteStep
import ai.xianhuang.agent.core.uistate.ScreenSnapshot

/**
 * 录完之后:把录下的步骤做成本机路线([Route],和办成的任务记下的同一种),再交给 [RouteSharer] 做成草稿
 * (判达成、整理成原始控件树,上传体带 `source: "recorded"`,去隐私在服务端)。产出只进路书,不写技能。
 */
object RecordedRoute {
    /** 上传体里的来源:录制的路书不按点数返点,只计贡献值和开路人积分(后端 ADR 0030)。 */
    const val SOURCE = "recorded"

    /** 录制路书记下的路线编号前缀(本机路线库里不放,分享入口凭它认出是录制的)。 */
    const val ROUTE_PREFIX = "recorded-"
    fun isRecorded(routeId: String): Boolean = routeId.startsWith(ROUTE_PREFIX)

    sealed interface Built {
        /** [goal] 是做草稿用的「原话」:目标后面接上这次输入过的字,模板里写成 `{n}`(同补分享并进追问回答的写法)。 */
        data class Ok(val route: Route, val goal: String, val values: List<String>) : Built
        data class Rejected(val why: Why) : Built
    }

    /**
     * [Unshareable]:RouteSharer 拒了(开关拨反、改错项、认不出 App)。[BlindTaps]:0.6.9 时大部分步骤只能按画面位置点的不做;
     * 0.7.0 起照常做(录制没有运行记录,不提炼视觉路书,只带坐标),这个值不再给出,只为兼容保留。
     */
    enum class Why { NotFinished, TooShort, SecretInput, MissingInput, NoApp, Payment, Unshareable, BlindTaps }

    /**
     * [values] 是录制时输入过的字(内存里那份,按 `{1}`、`{2}`);App 重启后丢了就做不成(只好重录)。
     * 往密码框里输过、输过的字命中敏感规则(记成空串)的,整条不做;点过收银台上「确认支付」一类的也整条不做
     * (同 [RouteRecorder.isPayButton]:路书不记付款这一步)。
     */
    fun build(s: RecordingSession, values: List<String>, nowMs: Long): Built {
        if (s.phase != RecordingPhase.Finished) return Built.Rejected(Why.NotFinished)
        val pkg = s.brief.packageName ?: return Built.Rejected(Why.NoApp)
        if (s.secretInput) return Built.Rejected(Why.SecretInput)
        if (s.steps.any { RouteRecorder.isPayButton(it.target?.name) }) return Built.Rejected(Why.Payment)
        if (s.typedSlots > values.size || values.take(s.typedSlots).any { it.isBlank() }) return Built.Rejected(Why.MissingInput)
        // 和办成后分享同一口径(界面步数,见 UiSteps):不然这里放过的,脱敏时又按界面步数拒掉,用户只看到一句含糊的原因
        if (!UiSteps.enough(s.steps)) return Built.Rejected(Why.TooShort)
        val used = values.take(s.typedSlots).map { it.trim() }
        val base = s.brief.goal.trim()
        val template = if (used.isEmpty()) base else base + used.indices.joinToString("，", "（", "）") { "{${it + 1}}" }
        val goal = if (used.isEmpty()) base else base + used.joinToString("，", "（", "）")
        val packages = (listOf(pkg) + s.steps.flatMap { listOfNotNull(it.before.packageName, it.after.packageName) }).distinct()
            .take(RoutebookRules.MAX_PACKAGES)
        return Built.Ok(Route(ROUTE_PREFIX + s.id, template, used.size, packages, emptyMap(), s.steps, lastUsedMs = nowMs), goal, used)
    }

    /**
     * 给达成判定的材料:目标与完成标志、最后几步、最后一屏的文字。录制是用户自己点了「结束」,结局按办成算,
     * 到没到用户说的终点交给 [GoalJudge] 看最后一屏判。最后一屏里输入框的字、输入过的字、敏感的字都去掉。
     */
    fun evidence(s: RecordingSession, values: List<String>, last: ScreenSnapshot?): GoalEvidence {
        val actions = s.steps.takeLast(GoalEvidence.MAX_ACTIONS).map(::describe)
        val screen = last?.elements.orEmpty().asSequence()
            .filter { !it.editable && !it.secret }
            .filter { e -> val t = e.name.trim(); values.none { v -> v.isNotBlank() && v.trim() in t } && SensitiveFilter.hit(t) == null }
            .mapNotNull(GoalEvidence::screenText)
            .distinct().take(GoalEvidence.MAX_SCREEN_TEXTS).toList()
        return GoalEvidence(s.brief.judgeGoal(), "succeeded", RunOutcome.Done, actions, screen.ifEmpty { s.steps.lastOrNull()?.after?.texts.orEmpty() },
            settings = ai.xianhuang.agent.core.action.SettingToggle.finalStates(s.settings).map { it.line() })
    }

    private fun describe(st: RouteStep): String {
        val name = st.target?.name?.takeIf { it.isNotBlank() && !it.startsWith("{") }?.let { "「$it」" }.orEmpty()
        return st.tool + name
    }

    /** 录制的草稿:同 [RouteSharer.draft],上传体带 [SOURCE]。 */
    suspend fun draft(sharer: RouteSharer, built: Built.Ok, evidence: GoalEvidence): RouteSharer.DraftResult =
        sharer.draft(built.route, built.goal, evidence, source = SOURCE)
}
