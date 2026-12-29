package ai.xianhuang.agent.lushu

import ai.xianhuang.agent.core.replay.Route
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.lushu.LushuSharer
import ai.xianhuang.agent.core.lushu.UiSteps
import ai.xianhuang.agent.core.tool.ToolIndex

/**
 * 结果卡片上要不要放「分享成路书」入口。
 * 只看本机能判的:这条路线是不是路书——在 App 界面上至少有一步实际操作(按 [UiSteps] 数:不算打开 App、打开链接和最后回看)、
 * 认得出用的 App。0.7.3.9 起不设步数门槛、不要求跨 App 或多段:单个 App、一步办成的也照常给入口,所有账号一样。
 * (任何 App 都能分享;大部分步骤只能按画面位置点的游戏、自绘画面也照常给入口,见 [ai.xianhuang.agent.core.lushu.BlindSteps]);
 * 真能不能分享由 LushuSharer 在预览时再判;服务端若仍有发布步数门槛,分享后照它回的原因显示,本机不再卡。
 */
object LushuShareOffer {
    fun eligible(route: Route): Boolean =
        UiSteps.hasUiStep(route) && route.packages.isNotEmpty()

    /**
     * 一轮里记下的各段路线(路线和这一段的原话)中本身就是路书的([eligible]),各自分享。单个 App、单段的也算,
     * 不要求跨 App 或多段;一段都不是时 TaskRun 才试着按段拼场景卡(RouteRecorder.recordScene)。
     */
    fun shareable(saved: List<Pair<Route, String>>): List<Pair<Route, String>> = saved.filter { eligible(it.first) }

    /**
     * 是路书、但本机就能判定不分享的(停用的路线、认不出 App……,不调模型):
     * 给出分类和 App 名,结果卡片上入口的位置改成一句为什么不分享;能进预览的为 null。
     */
    fun blocked(route: Route, goal: String, sharer: LushuSharer): LushuSharer.DraftResult.Rejected? {
        if (!eligible(route)) return null
        return sharer.offlineBlock(route, goal)
    }

    /** 这一轮结果卡片上分享入口的位置放什么。 */
    enum class Decision {
        /** 给「分享成路书」入口。 */
        Offer,
        /** 不给入口,改说「这件事晃儿一步就能办，不用路书」:直达工具(设闹钟、计时器、加日程)办成的,界面上又没有实际操作。 */
        OneStep,
        /** 不给入口,改说一句为什么不分享(见 [blocked]、[ai.xianhuang.agent.core.lushu.ShareBlock])。 */
        Blocked,
        /** 什么都不放。 */
        None,
    }

    /**
     * [route] 是这次记下的路线(没记下为 null),[events] 是运行记录。是路书([eligible])就给入口(哪怕也用过直达工具,
     * 包括直达工具失败后改在界面上手点办成的);界面上没有实际操作、又有直达工具成功办成过的,说一句一步就能办。
     * [block] 是本机判定不分享的分类([blocked]):给了就说为什么不分享,不悄悄不出入口。
     * 0.7.3.9 起不再按步数藏入口(以前界面不到 3 步不给、整条不到服务端发布门槛 6 步时说「步骤太少，暂不能发布成路书」)。
     */
    fun decide(route: Route?, events: List<RunEvent>, tools: ToolIndex, block: ai.xianhuang.agent.core.lushu.ShareBlock? = null): Decision = when {
        route != null && block != null -> Decision.Blocked
        route != null && eligible(route) -> Decision.Offer
        UiSteps.directDone(events, tools) -> Decision.OneStep
        else -> Decision.None
    }

    /** 运行记录中路书分享决策的事件名(S6-P1 可观测性,供 huanger_task_trace 诊断为何未上传)。 */
    const val TRACE_EVENT = "route_share_offer"

    /**
     * 生成 `route_share_offer` 运行记录详情:写清 decision、总步数、界面步数、本机拦因(offlineBlock)。
     * 自动发布这一条为什么没发(例如没同意 lushu-v5、旧授权又没覆盖,见 [LushuAutoScope])记在 `lushu_share` 的 why 里。
     */
    fun traceDetail(
        decision: Decision,
        route: Route?,
        offlineBlock: LushuSharer.DraftResult.Rejected?,
        byUser: Boolean = true,
    ): String {
        val parts = mutableListOf("decision=${decision.name.lowercase()}")
        if (!byUser) parts += "origin=non_user"
        if (route != null) {
            parts += "route=${route.id}"
            parts += "steps=${route.steps.size}"
            parts += "uiSteps=${UiSteps.count(route)}"
        } else {
            parts += "route=none"
        }
        if (offlineBlock != null) {
            parts += "reason=offline_block"
            parts += "block=${offlineBlock.block.code}"
            offlineBlock.code?.let { parts += "code=${it.wire}" }
        }
        return parts.joinToString(" ")
    }
}

/** 一轮对话上路书分享入口的去向([ai.xianhuang.agent.core.agent.Turn.shareState] 的取值)。 */
object ShareState {
    const val DISMISSED = "dismissed"
    const val SHARED = "shared"
    const val WITHDRAWN = "withdrawn"
    /** 自动分享开着、收尾时正在自动提交(0.6.18.3):结果卡片直接说「正在自动分享」,不先出「去分享」;没提交成就清回 null。 */
    const val AUTO = "auto"
}
