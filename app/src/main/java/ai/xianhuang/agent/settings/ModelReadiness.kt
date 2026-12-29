package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.model.Capabilities

/**
 * 「能不能发任务」里模型那一项的唯一判断,对话页发送前、设置首页、设置 › 手机操作都用它,不再各写各的(#24:
 * 设置页曾写死「已配置」,对话页却拦着说没有模型)。
 */
object ModelReadiness {
    /** 选了主模型。 */
    fun hasMainModel(roles: RoleChoices): Boolean = roles.main != null

    /** 闲晃官方模型模式:登录了闲晃账号、没换成自己的订阅或 Key。 */
    fun official(signedIn: Boolean, ownModels: Boolean): Boolean = signedIn && !ownModels

    /** 用量怎么给用户看:按点数、按 Token,或先不写。 */
    enum class UsageUnit { Points, Tokens, Hidden }

    /**
     * 用量按什么单位显示的唯一判断(对话页吊顶、顶栏副标题、运行过程页、调用记录都用它)。
     * 只有确实在用自己的模型(选了「自己的订阅或 Key」、主模型也不是闲晃官方那家)时才写 Token;
     * 主模型还是闲晃官方的(0.7.3.16 及以前点了「使用自己的订阅或 Key」却没配就退出来,开关留着但模型仍是官方的)一律按点数,
     * 没登录取不到点数时宁可不写也不退回 Token。[mainIsOfficial] 是主模型此刻用的是不是闲晃官方服务商。
     */
    fun usageUnit(signedIn: Boolean, ownModels: Boolean, mainIsOfficial: Boolean): UsageUnit = when {
        ownModels && !mainIsOfficial -> UsageUnit.Tokens
        signedIn -> UsageUnit.Points
        else -> UsageUnit.Hidden
    }

    /**
     * 官方模型模式下要不要(重新)接上闲晃官方模型:没有官方服务商、主模型没选或不是官方的、存了 Key(老版本)、
     * 会话头或主模型窗口和这一版不一致。[official] 是地址对得上的那家闲晃服务商(没有为 null),
     * [mainProviderId] / [mainCaps] 是主模型此刻用的服务商与能力(没选为 null)。
     * [undeclaredToolCalls] 是这一版主模型该不该接受未声明的工具调用:旧版写的配置不带这一位,不一致也重新接(0.7.3.8 回归 N5)。
     */
    fun officialNeedsRepair(
        official: Provider?, hasKey: Boolean, mainProviderId: String?, mainCaps: Capabilities?,
        sessionHeader: String, mainWindow: Int, undeclaredToolCalls: Boolean = false,
    ): Boolean = official == null || mainProviderId == null || mainProviderId != official.id || hasKey ||
        official.sessionHeader != sessionHeader || mainCaps?.contextTokens != mainWindow ||
        mainCaps?.undeclaredToolCalls != undeclaredToolCalls

    /** [ensure] 该做什么。 */
    enum class Action { Nothing, Connect, SignOut }

    /**
     * 官方模型模式下启动、切回官方、对话页发现缺主模型时该做什么:用自己的 Key 或没登录不管;
     * 账号还在但令牌没了(续期被拒后的半截状态)按登录失效退出;需要修就重新接上。
     */
    fun ensure(ownModels: Boolean, signedIn: Boolean, hasTokens: Boolean, needsRepair: Boolean): Action = when {
        ownModels || !signedIn -> Action.Nothing
        !hasTokens -> Action.SignOut
        needsRepair -> Action.Connect
        else -> Action.Nothing
    }

    /**
     * 开关说在用自己的、主模型却是闲晃官方的:旧版的来源弹窗一点就改开关、不管配没配好留下的。按实际在用的算官方,
     * 不然点数、语音、业务工具各按各的判断走。
     */
    fun leftoverOwn(ownModels: Boolean, mainIsOfficial: Boolean): Boolean = ownModels && mainIsOfficial

    /** 登录成功时:选过「自己的 Key」却没有主模型(来回切换留下的),退回官方模型,不然一登录就发不了任务。 */
    fun fallBackToOfficial(ownModels: Boolean, hasMainModel: Boolean): Boolean = ownModels && !hasMainModel
}
