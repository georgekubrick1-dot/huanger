package ai.xianhuang.agent.account

import ai.xianhuang.agent.core.decision.DecisionMode
import ai.xianhuang.agent.core.decision.DecisionModel
import ai.xianhuang.agent.core.decision.DecisionPolicy
import ai.xianhuang.agent.core.decision.DecisionStatus
import ai.xianhuang.agent.core.decision.HttpDecisionModel
import ai.xianhuang.agent.core.rules.LoopRuleRegistry
import ai.xianhuang.agent.core.rules.Tier

/**
 * 决策模型的上限(见 [ai.xianhuang.agent.settings.FeatureFlags.decisionCap]),每个场景实际用的档都在它之内。
 * [followsBackend] 为假:[mode] 是人手动选的档(开发者选项、评测钩子)或 Dev 包的默认,后端只能在它之内收窄。
 * [followsBackend] 为真:这一档没有人选过(正式包的默认),每个场景只用后端给它明确下发的档,
 * 拿不准一律关(见 [DecisionAccess.followed])。
 */
data class DecisionCap(val mode: DecisionMode, val followsBackend: Boolean = false)

/**
 * 决策模型能不能用、用哪一档(见 docs/dev/decision-model.md)。只有晃儿官方模型才有这个后端:
 * 自配模型的用户、没登录、后端说没开时一律不用。
 *
 * 状态由 [HuangerAccount.refreshDecisionStatus] 在启动、登录后取一次(`GET /v1/huanger/decision/status`),存在本机;
 * 之后开任务、回前台时距上次取到满 30 分钟再取([DecisionStatusRefresh],0.7.3.6 起),失败留着旧的;
 * 没取到过(老后端、断网)时按「可能开着」处理,第一次请求遇到 `decision_disabled` 后本进程内不再请求(见 [HttpDecisionModel])。
 * 跟着后端([DecisionCap.followsBackend],正式包的默认)例外:没取到过就是关(见 [followed])。
 */
object DecisionAccess {
    /** 这次运行实际的模式:用户的选择 [chosen],经账号与后端状态收窄。 */
    fun mode(chosen: DecisionMode, signedIn: Boolean, ownModels: Boolean, status: DecisionStatus?): DecisionMode = when {
        chosen == DecisionMode.Off -> DecisionMode.Off
        !signedIn || ownModels -> DecisionMode.Off
        status?.enabled == false -> DecisionMode.Off
        else -> chosen
    }

    /** 进程里那一份决策模型客户端(带业务令牌与设备头,收到 decision_disabled 后整个进程不再请求)。 */
    val shared: HttpDecisionModel by lazy {
        HttpDecisionModel(HuangerAccount.base(), http = HuangerAccount.http, headers = mapOf("User-Agent" to HuangerAccount.USER_AGENT))
    }

    /**
     * 给一次运行的决策模型与策略([policyFor]):没有场景要问时模型为 null。[cap] 是 `FeatureFlags.decisionCap()` 或评测钩子给的档。
     * TaskRun 组装 AgentLoop 时调;其他线程在 AgentLoop 里经 `decider` 用,不要自己再建客户端。
     */
    fun forRun(cap: DecisionCap, account: HuangerAccount): Pair<DecisionModel?, DecisionPolicy> {
        // 距上次取到满 30 分钟就在后台重取一次(APP-3):这次照用手上的,下一个任务用新的;不在开任务的路上等网络
        account.refreshDecisionStatusSoon()
        // 跟着后端时只认这个版本、这个账号自己取到的状态;人选的档照旧用存着的那份
        val status = if (cap.followsBackend) account.decisionStatusFetchedHere() else account.decisionStatus()
        val policy = policyFor(cap, account.signedIn, account.ownModels.value, status, ai.xianhuang.agent.BuildConfig.EVAL_BUILD)
        return (if (policy.consults) shared else null) to policy
    }

    /**
     * 上限 [cap] 经账号与后端状态收窄后的策略;没有哪个场景要问时是 [DecisionPolicy.OFF]。
     * 人选的档、Dev 包默认:[mode] 再按 [policy];跟着后端的:[followed]。
     */
    fun policyFor(cap: DecisionCap, signedIn: Boolean, ownModels: Boolean, status: DecisionStatus?, evalBuild: Boolean = false): DecisionPolicy {
        val policy = if (cap.followsBackend) followed(cap.mode, signedIn, ownModels, status, evalBuild)
        else mode(cap.mode, signedIn, ownModels, status).let { if (it == DecisionMode.Off) DecisionPolicy.OFF else policy(it, status, evalBuild) }
        return if (policy.consults) policy else DecisionPolicy.OFF
    }

    /**
     * 按场景的策略:[mode] 是上限(开发者选项的选择经收窄后),后端下发了 `roles` 时每个场景再取两者较低的一档;
     * 老后端(没有 `roles`)时所有场景都用 [mode]。
     */
    fun policy(mode: DecisionMode, status: DecisionStatus?, @Suppress("UNUSED_PARAMETER") evalBuild: Boolean = false): DecisionPolicy =
        DecisionPolicy(mode = mode, roles = status?.roles, roleDefault = status?.mode ?: DecisionMode.Off)

    /**
     * 跟着后端([DecisionCap.followsBackend])时的策略:每个场景用后端给它明确下发的档,不超过 [cap]。
     * 这一档没有人选过,拿不准一律关:没登录、用自己的模型、状态没取到过(刚装好、断网、老后端没有这个接口)、
     * 后端说没开、没下发 `roles`(老后端)时整体关;`roles` 里没有的场景关(后端名单还没加,不拿整体档 `mode` 顶替)。
     * 和 [mode] / [policy] 不同:那边的档是人选的,状态没取到时按「可能开着」,老后端时所有场景都用那一档。
     */
    fun followed(cap: DecisionMode, signedIn: Boolean, ownModels: Boolean, status: DecisionStatus?, @Suppress("UNUSED_PARAMETER") evalBuild: Boolean = false): DecisionPolicy {
        val roles = status?.takeIf { signedIn && !ownModels && it.enabled }?.roles ?: return DecisionPolicy.OFF
        return DecisionPolicy(mode = cap, roles = roles, roleDefault = DecisionMode.Off)
    }

    /**
     * 测试包按账号降档(0.7.3.6):后端给测评账号下发的 `loopTiers`(见 [DecisionStatus.loopTiers]),只认试用规则
     * ([LoopRuleRegistry.trialKeys],安全边界键永远不在里面);正式包([evalBuild] 假)一律为空,下发了也不认。
     */
    fun accountLoopTiers(evalBuild: Boolean, status: DecisionStatus?): Map<String, Tier> {
        if (!evalBuild) return emptyMap()
        val trial = LoopRuleRegistry.trialKeys
        return status?.loopTiers.orEmpty().filterKeys { it in trial }
    }

    /** 主循环规则的档位覆盖:page-rules 下发的全局覆盖 [global],再叠上这个账号的 [account](同一个键以账号的为准)。 */
    fun loopOverrides(global: Map<String, Tier>, account: Map<String, Tier>): Map<String, Tier> =
        if (account.isEmpty()) global else global + account

    /** 存下的状态的出处:哪个版本([versionCode])、哪个账号取到的。 */
    fun stamp(versionCode: Int, accountId: String): String = "$versionCode:$accountId"

    /**
     * 存下的状态 [status] 是不是这个版本、现在这个账号自己取到的([fetchedBy] 是存下时的 [stamp]);不是为 null。
     * 跟着后端时只认这样的状态:升级前存下的(没有出处,或是旧版本的)、别的账号留下的、没登录时都当没取到——
     * 后端改过配置之后,旧缓存不能在新版本头一次取到状态之前替它开场景。
     */
    fun fetchedHere(status: DecisionStatus?, fetchedBy: String?, versionCode: Int, accountId: String?): DecisionStatus? =
        status?.takeIf { accountId != null && fetchedBy == stamp(versionCode, accountId) }

    /** 档位取到多久之后算旧、要重取(APP-3,0.7.3.6):后端按账号改档后,开着的 App 最迟这么久跟上。 */
    const val STATUS_MAX_AGE_MS = 30 * 60_000L

    /** 上次重取(不论成败)之后至少隔这么久才再取:断网、后端出错时不在每个任务、每次回前台都打一次。 */
    const val STATUS_RETRY_MS = 60_000L

    /**
     * 现在该不该重取档位:[fetchedAt] 是这个版本、这个账号上次取到的时间(没有为 null),[attemptedAt] 是本进程上次去取的时间
     * (不论成败,没取过为 null)。没取到过、满 [STATUS_MAX_AGE_MS]、时钟往回拨过时该取;
     * 但离上次去取不到 [STATUS_RETRY_MS] 时先不取。
     */
    fun statusStale(fetchedAt: Long?, attemptedAt: Long?, now: Long): Boolean {
        if (attemptedAt != null && now >= attemptedAt && now - attemptedAt < STATUS_RETRY_MS) return false
        return fetchedAt == null || now < fetchedAt || now - fetchedAt >= STATUS_MAX_AGE_MS
    }
}

/**
 * 决策档位按时重取(APP-3):开任务、回前台时调 [refreshIfStale],到期([DecisionAccess.statusStale])才真的去取。
 * 同一时间只有一个请求;取失败时 [fetch] 不动存着的档位(留旧值),隔 [DecisionAccess.STATUS_RETRY_MS] 后再试。
 */
class DecisionStatusRefresh(
    private val clock: () -> Long,
    /** 这个版本、这个账号上次取到档位的时间;没有为 null。 */
    private val fetchedAt: () -> Long?,
    /** 去后端取一次并存下;失败不改存着的。 */
    private val fetch: suspend () -> Unit,
) {
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var attemptedAt: Long? = null

    /** 现在是否到期(见 [DecisionAccess.statusStale])。 */
    fun due(): Boolean = DecisionAccess.statusStale(fetchedAt(), attemptedAt, clock())

    /** 到期且没有别的请求在路上时取一次;返回这次有没有去取。 */
    suspend fun refreshIfStale(): Boolean {
        if (!due() || !running.compareAndSet(false, true)) return false
        try {
            attemptedAt = clock()
            fetch()
        } finally {
            running.set(false)
        }
        return true
    }

    /** 登录、换账号、切回官方模型时:不等到期,下一次 [refreshIfStale] 一定去取。 */
    fun reset() { attemptedAt = null }
}
