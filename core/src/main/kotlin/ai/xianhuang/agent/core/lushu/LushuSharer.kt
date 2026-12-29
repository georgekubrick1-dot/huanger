package ai.xianhuang.agent.core.lushu

import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.replay.Route

/**
 * 路书分享的门面(0.6.19.0 起,路书 v3):本机只把办成的路线整理成原始控件树([LushuDraft]),格式类敏感信息先用 Pii 规则遮盖,
 * 去隐私由服务端在内存里做(后端 docs/lushu-v3-contract.md)。本机还做两件事:看界面上有没有实际操作(算不算一条路书,不设步数门槛),
 * 有运行材料时经 [GoalJudge] 判是否真的达成(上传体的 goal);拨反开关、改错项的不分享(照着走会把别人带偏)。
 * 草稿只在本机,上传要用户看过预览、确认后由调用方发出,或用户开了自动分享。
 *
 * [judgeModel] 为 null 时不判,按没达成。[appLabel] 按包名给用户手机上看到的 App 名(读不到为 null),只给界面说话用。
 */
class LushuSharer(
    judgeModel: ChatModel?,
    private val appLabel: (String) -> String? = { null },
) {
    private val goalJudge = judgeModel?.let(::GoalJudge)

    sealed interface DraftResult {
        data class Ok(val draft: ShareDraft) : DraftResult {
            val verdict: GoalVerdict get() = draft.verdict
            val publishable: Boolean get() = draft.publishable
        }
        /**
         * [reason] 是给用户看的中文原因,[block] 是它属于哪一类([ShareBlock]),[app] 是路线主 App 的显示名(读不到为 null),
         * [code] 是 [reason] 的稳定原因码(上报用,只报码和包名,见 [ShareRejectCode]),[pkg] 是路线主 App 的包名。
         */
        data class Rejected(
            val reason: String, val block: ShareBlock = ShareBlock.Unreadable, val app: String? = null,
            val code: ShareRejectCode = ShareRejectCode.Other, val pkg: String? = null,
        ) : DraftResult {
            val message: String get() = if (block == ShareBlock.BlindTaps) block.sentence(app) else reason
        }
    }

    /**
     * [evidence] 是这次运行的结局、最后几步和最后一屏(见 [GoalEvidence.from]);没有就不判,按没达成。
     * [source] 写进上传体(录制的是 `recorded`),普通分享为 null。
     */
    suspend fun draft(route: Route, goal: String, evidence: GoalEvidence? = null, source: String? = null,
        events: List<ai.xianhuang.agent.core.record.RunEvent> = emptyList(), engine: String? = null): DraftResult {
        offlineBlock(route, goal)?.let { return it }
        val app = mainApp(route)
        val pkg = mainPackage(route)
        val verdict = if (evidence == null || goalJudge == null) GoalVerdict.UNJUDGED else goalJudge.judge(evidence)
        // 拨的系统开关最后和目标相反(反向开关拨反了):照着走会把别人的开关也拨反,不分享
        if (verdict.stage == GoalJudge.Stage.SettingWrong) return DraftResult.Rejected(SETTING_WRONG, ShareBlock.SettingWrong, app, ShareRejectCode.SettingWrong, pkg)
        // 改错了项、调过了头:照着走会把别人带偏,不分享
        if (verdict.stage == GoalJudge.Stage.WrongTarget) return DraftResult.Rejected(WRONG_TARGET, ShareBlock.WrongTarget, app, ShareRejectCode.WrongTarget, pkg)
        val words = LushuDraft.typedWords(route, goal, events)
        val tree = LushuDraft.tree(route, goal)?.let { LushuDraft.blanked(it, words) }
            ?: return DraftResult.Rejected(NO_APP, ShareBlock.Unreadable, app, ShareRejectCode.NoApp, pkg)
        // 0.7.2:段、触发;段原话里这次填过的词同样换成 ▢(0.7.2.12 起只分享办成的,不再带失败点)
        val segs = ShareTrace.segments(tree).map { s -> s.copy(goal = s.goal?.let { LushuDraft.blankSpoken(it, words) }) }
        val settled = ShareTrace.settle(segs, events, emptyList(), verdict.achieved)
        return DraftResult.Ok(ShareDraft(LushuDraft.blankedTask(LushuDraft.task(goal), words), tree, LushuDraft.preview(route), verdict,
            source, app, BlindSteps.mostlyBlind(route.steps),
            segments = settled.takeIf { it.size >= 2 }, trigger = DraftTrigger.NOW, engine = engine))
    }

    /** 路线主 App 的包名(第一个包名,没有时取步骤里的第一个);都没有为 null。 */
    fun mainPackage(route: Route): String? =
        route.packages.firstOrNull() ?: route.steps.firstNotNullOfOrNull { it.before.packageName ?: it.after.packageName }

    /** 路线主 App(第一个包名)的显示名;读不到为 null。 */
    fun mainApp(route: Route): String? {
        val pkg = mainPackage(route) ?: return null
        return runCatching { appLabel(pkg) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() && it != pkg }
    }

    /**
     * 不调模型、不联网就能判的不分享:停用的路线、界面上一步实际操作都没有(不是路书,见 [UiSteps.hasUiStep])、认不出 App。
     * 都过了为 null。不设步数门槛:有一步界面操作就能分享。「我的路书 › 待分享」加载时和结果卡片上用它预判。
     */
    fun offlineBlock(route: Route, goal: String): DraftResult.Rejected? {
        val app = mainApp(route)
        val pkg = mainPackage(route)
        return when {
            route.disabled -> DraftResult.Rejected(DISABLED, ShareBlock.Disabled, app, ShareRejectCode.Disabled, pkg)
            !UiSteps.hasUiStep(route.steps) -> DraftResult.Rejected(NO_UI_STEP, ShareBlock.NoUiStep, app, ShareRejectCode.NoUiStep, pkg)
            LushuDraft.tree(route, goal) == null -> DraftResult.Rejected(NO_APP, ShareBlock.Unreadable, app, ShareRejectCode.NoApp, pkg)
            else -> null
        }
    }

    companion object {
        const val SETTING_WRONG = "这次拨的系统开关最后和你要的相反(有的开关是反着说的,比如「限制广告追踪」打开就是关掉个性化广告),不能分享"
        const val WRONG_TARGET = "这次改的不是你点名的那一项,或者调过了头,不能分享"
        const val DISABLED = "这条做法最近对不上,已停用,不能分享"
        const val NO_APP = "没认出用了哪个 App,不能分享"
        /** 界面上一步实际操作都没有(只打开了 App 或只是翻看)时给用户看的原因。 */
        const val NO_UI_STEP = "这次没在 App 里点击或输入,没有能分享的路线"
    }
}
