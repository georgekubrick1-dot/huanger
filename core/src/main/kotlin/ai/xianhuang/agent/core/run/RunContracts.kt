package ai.xianhuang.agent.core.run

import ai.xianhuang.agent.core.action.ConfirmChoice
import ai.xianhuang.agent.core.agent.Turn

@JvmInline value class RunId(val value: String) {
    init { require(value.isNotBlank()) }
    override fun toString(): String = value
}

/** 一次运行的不可变开局信息。后续步骤会补能力、资源预算与审批快照。 */
data class RunSpec(
    val id: RunId,
    val goal: String,
    val threadId: String,
    val priorTurns: List<Turn> = emptyList(),
    val provenance: RunProvenance = RunProvenance(),
    /** null 表示默认能力；子 Run 可给严格子集。 */
    val capabilities: Set<String>? = null,
    /** 条件检查 Run 只允许读取；网页导航作为取得读取对象的准备动作例外。 */
    val readOnly: Boolean = false,
    /**
     * 只看不办(外卖跟进的查单、问反馈,见 core.followup.DeliveryFollowup):可以打开 App、点进页面、滑动、返回去看,
     * 不能输入,命中任何不可逆字样(下单、付款、取消、提交、发送……)的动作一律不做;只读的 Run 也据此放开这几种翻页动作。
     */
    val lookOnly: Boolean = false,
    /**
     * 副屏子任务(比价、同时办):手机工具和规则与主任务同一套(不可逆拦截、去结算先问、禁购、用户说了才做);
     * 子任务问不到人,下单付款一律不做。只能动分给它的那个 App 由宿主的屏幕端口管。
     */
    val phoneComparison: Boolean = false,
    /** 比价子任务这一个 App 要查的问题(父任务给的商品、规格)。不是比价子任务为 null。 */
    val comparisonQuery: String? = null,
    /**
     * 比价子任务:用户这次要做到哪一步(见 core.child.ComparisonIntent);比价子任务一律不加购物车、不收藏
     * (只由父任务比完后对选中的那一个做)。同时办(不是比价)和非子任务为 null。
     */
    val comparisonIntent: ai.xianhuang.agent.core.child.ComparisonIntent? = null,
    /** 子任务:父任务转交的用户原话(开局、插话、追问的回答);领券、问商家按它判。不是子任务为空。 */
    val userWords: List<String> = emptyList(),
    /** 子任务:父任务此刻在禁购(用户说过别下单)时定下禁购的那句话;子任务沿用同一个禁购。不禁购为 null。 */
    val purchaseBan: String? = null,
    val parent: RunId? = null,
    val stepBudget: Int? = null,
    /** 本任务已报告的输入加输出 Token 上限,主循环、旁路调用和子任务共用一份(见 RunUsageTally);null 不限。 */
    val tokenBudget: Long? = null,
    /** 由同一批次并行派发的子任务，宿主为它单独分配有状态的资源（各自的后台浏览器）。 */
    val parallelChild: Boolean = false,
    /**
     * 这次按对话里的路书卡片执行(0.7.2,见 [ai.xianhuang.agent.core.lushu.CardRun]):卡片的步骤链作为段计划,
     * 每段带 knowledgeRefs 取参考;卡片说明进上下文。不按卡片执行为 null。
     */
    val card: ai.xianhuang.agent.core.lushu.LushuCard? = null,
) {
    init {
        require(goal.isNotBlank() && threadId.isNotBlank())
        require(tokenBudget == null || tokenBudget > 0)
    }
}

/** 从本次对话送给运行的输入。取消走控制通道,不会等在插话队列里。 */
sealed interface RunInput {
    /**
     * 插话是补充:撤掉还在等的模型请求,接在已有历史后面重问(做过的一概保留);正在执行的工具照常做完、结果照记,
     * 撤掉也不丢东西的等待提前结束(见 [waitOrSteer])。
     */
    data class Steer(val messageId: String, val text: String) : RunInput
    /** 和 [Steer] 走同一条路(旧入口的名字)。 */
    data class Redirect(val messageId: String, val text: String) : RunInput
    /** [unsure]:分流没判断出这句是不是在回答这一问,照回答交(见 [RunInbox.Handler.answer])。 */
    data class Answer(val text: String, val askId: String? = null, val unsure: Boolean = false) : RunInput
    data class Confirm(val choice: ConfirmChoice, val askId: String? = null) : RunInput
    data class HandBack(val result: ai.xianhuang.agent.core.tool.HandBack, val askId: String? = null) : RunInput
    data object Cancel : RunInput
}

enum class InputReceipt { Accepted, NoPendingInteraction, NextTask, Closed }

sealed interface RunPhase {
    data object Queued : RunPhase
    data object Preparing : RunPhase
    data object Running : RunPhase
    data class WaitingUser(val askId: String? = null) : RunPhase
    data class Parked(val askId: String) : RunPhase
    data class Paused(val reason: String) : RunPhase
    data object Finishing : RunPhase
    data object Aftercare : RunPhase
    data object Ended : RunPhase
    data object Interrupted : RunPhase
}
