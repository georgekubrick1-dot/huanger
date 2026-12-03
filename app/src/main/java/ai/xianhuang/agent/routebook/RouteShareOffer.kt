package ai.xianhuang.agent.routebook

import ai.xianhuang.agent.core.replay.Route
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.routebook.RoutebookRules
import ai.xianhuang.agent.core.routebook.RouteSharer
import ai.xianhuang.agent.core.routebook.ShareBlock
import ai.xianhuang.agent.core.routebook.UiSteps
import ai.xianhuang.agent.core.tool.ToolIndex

/**
 * 结果卡片上要不要放「分享成路书」入口。
 * 只看本机能判的:界面步数够(不少于 [RoutebookRules.MIN_STEPS] 步,按 [UiSteps] 数:不算打开 App、打开链接和最后回看)
 * (任何 App 都能分享;大部分步骤只能按画面位置点的游戏、自绘画面也照常给入口,见 [ai.xianhuang.agent.core.routebook.BlindSteps]);
 * 真能不能分享由 RouteSharer 在预览时再判。
 */
object RouteShareOffer {
    fun eligible(route: Route): Boolean =
        UiSteps.enough(route) && route.packages.isNotEmpty()

    /**
     * 界面步数够、但本机就能判定不分享的(去不掉的个人信息、步骤太多……,不调模型):
     * 给出分类和 App 名,结果卡片上入口的位置改成一句为什么不分享;能进预览的为 null。
     */
    fun blocked(route: Route, goal: String, sharer: RouteSharer): RouteSharer.DraftResult.Rejected? {
        if (!UiSteps.enough(route) || route.packages.isEmpty()) return null
        return sharer.offlineBlock(route, goal)
    }

    /**
     * 0727(用户定 publishMinSteps 保持 6):界面步数够格、但整条不到服务端发布门槛([UiSteps.publishable])的,
     * 不假装能分享:不出上传入口,入口位置写「步骤太少，暂不能发布成路书」([ShareBlock.TooShort])。
     * 直达工具已一步办成的仍走 [Decision.OneStep],这里为 null。
     */
    fun belowPublish(route: Route?, events: List<RunEvent>, tools: ToolIndex, sharer: RouteSharer): RouteSharer.DraftResult.Rejected? {
        if (route == null || !eligible(route) || UiSteps.publishable(route) || UiSteps.directDone(events, tools)) return null
        return RouteSharer.DraftResult.Rejected(RouteSharer.TOO_SHORT, ShareBlock.TooShort, sharer.mainApp(route),
            ai.xianhuang.agent.core.routebook.ShareRejectCode.TooShort, sharer.mainPackage(route))
    }

    /**
     * 没办成的任务给不给「分享这次卡住的情况」(0.7.2 方案 §3.1):至少走了 [RoutebookRules.MIN_STEPS] 步界面操作,
     * 并且不是用户主动停止或拒绝的([ai.xianhuang.agent.core.routebook.StuckReason.USER_CANCEL] 不放入口)。
     * [ended]/[kind] 是 TaskEnded 的 outcome 和失败来源;返回卡住的原因码,不给入口为 null。
     */
    fun failedOffer(route: Route?, ended: String?, kind: String?, events: List<RunEvent>): String? {
        if (route == null || !eligible(route)) return null
        val reason = ai.xianhuang.agent.core.routebook.ShareTrace.stuckReason(ended, kind, events)
        return reason.takeUnless { it == ai.xianhuang.agent.core.routebook.StuckReason.USER_CANCEL }
    }

    /** 这一轮结果卡片上分享入口的位置放什么。 */
    enum class Decision {
        /** 给「分享成路书」入口。 */
        Offer,
        /** 不给入口,改说「这件事晃儿一步就能办，不用路书」:直达工具(设闹钟、计时器、加日程)办成的,界面步数又不够。 */
        OneStep,
        /** 不给入口,改说一句为什么不分享(见 [blocked]、[ShareBlock])。 */
        Blocked,
        /** 什么都不放。 */
        None,
    }

    /**
     * [route] 是这次记下的路线(没记下为 null),[events] 是运行记录。界面步数够、整条够服务端发布门槛([UiSteps.publishable])就照常给入口(哪怕也用过直达工具,
     * 包括直达工具失败后改在界面上手点办成的);不够、又有直达工具成功办成过的,说一句一步就能办。
     * [block] 是本机判定不分享的分类([blocked]):给了就说为什么不分享,不悄悄不出入口。
     */
    fun decide(route: Route?, events: List<RunEvent>, tools: ToolIndex, block: ShareBlock? = null): Decision = when {
        route != null && block != null -> Decision.Blocked
        // 不到服务端发布门槛(上传的步数少于 [RoutebookRules.MIN_PUBLISH_STEPS],0.7.2.1 冒烟:5 步的任务也弹分享卡,
        // 分享上去只停在候选):不给入口。本机路线照旧留着给回放用
        // 0.7.2.7(fix/0727-rbshare):办成、界面步数够([eligible])就给入口,不再按服务端发布门槛悄悄不给
        // (11-24 R-S5-c1 大麦 7 步只出技能草稿)。整条不到 [RoutebookRules.MIN_PUBLISH_STEPS] 的,预览里照旧说明
        // 分享后先进候选、够门槛才上广场(ShareSheet.Preview.publishable)
        // 直达工具(闹钟、日程)已经一步办成、界面上只是又点了几下看看的,仍说一句一步就能办
        // 0727 第二轮(用户定 publishMinSteps 保持 6):不到发布门槛的不给上传入口,由 [belowPublish] 判成 Blocked 说一句
        // 「步骤太少，暂不能发布成路书」;直达工具已经一步办成的仍说一步就能办
        route != null && eligible(route) && UiSteps.publishable(route) -> Decision.Offer
        UiSteps.directDone(events, tools) -> Decision.OneStep
        else -> Decision.None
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
