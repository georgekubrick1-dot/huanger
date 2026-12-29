package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.gate.ConfirmationRequest
import ai.xianhuang.agent.core.cap.phone.OperatingPace

/**
 * 评测跑器用的钩子。只在测试里设置;产品代码里全是默认值,行为不变。
 * 进程里一份(见 [TaskEnvironment]),同时跑的几个任务共用(自动回答只看提问本身,对哪个任务都一样)。
 */
class EvalHooks {
    /** 追问(ask_user)的自动回答;返回 null 或空白表示不答,任务一直等到评测超时。 */
    @Volatile var autoAnswer: ((prompt: String, options: List<String>?) -> String?)? = null

    /** 遇到接管时评测跑器怎么做:cancel(取消任务,记为 takeover)或 wait(等人处理)。由跑器读取。 */
    @Volatile var onTakeover: String = "cancel"

    /** 单题步数上限;null 用 Agent 的默认值。 */
    @Volatile var maxSteps: Int? = null

    /** 统一步数上限(副屏提速三档对照,`-e evalMaxSteps`):给了就盖过题目自己的 maxSteps。 */
    @Volatile var stepCap: Int? = null

    /**
     * 确认关卡的自动回答;非空时不等用户,直接用它的结果(评测里恒为 false:绝不真的发送、删除、下单)。
     * 关卡照常记事件,卡片内容留给评测核对。
     */
    @Volatile var autoDecideConfirmation: ((ConfirmationRequest) -> Boolean)? = null

    /** 起草出的技能草稿直接收下(评测的训练轮)。 */
    @Volatile var autoApproveSkillDrafts: Boolean = false

    /** 覆盖「从办成的任务里学技能」开关;null 用设置里的。评测默认关(EvalRunTest 设 false),只有训练轮打开。 */
    @Volatile var learnSkills: Boolean? = null

    /** 覆盖「自动记住我说过的事」开关;null 用设置里的。评测默认关,只有记忆题集打开。 */
    @Volatile var rememberMemory: Boolean? = null

    /** 覆盖设置里的操作节奏;null 用设置里的。评测和真机验收默认用「快」,按参数才换成别的。 */
    @Volatile var operatingPace: OperatingPace? = null

    /** 覆盖开发者选项里的决策模型模式(关 / 影子 / 启用);null 用设置里的。账号与后端状态照样收窄(见 DecisionAccess)。 */
    @Volatile var decisionMode: ai.xianhuang.agent.core.decision.DecisionMode? = null

    /** 换掉决策模型客户端(测试用假模型);给了就不看账号与后端状态,模式取 [decisionMode],没给按影子。 */
    @Volatile var decisionModel: ai.xianhuang.agent.core.decision.DecisionModel? = null

    /**
     * 覆盖副屏加速页面卡片的档位(off / shadow / hint / act);null 用服务端下发的 `cards.mode`。
     * 设置里「副屏加速」关着时照样不认页面(总闸在设置)。三组对照评测用它切组。
     */
    @Volatile var cardsMode: ai.xianhuang.agent.core.cap.phone.pagerule.CardsMode? = null

    /** 评测落盘读屏树:每次手机读屏写 run/screens/NNNN.tree.json(EvalRunTest 默认开,`-e evalTrees off` 关)。 */
    @Volatile var screenTrees: Boolean = false

    /** 评测里强开的页面流 id(发版默认关着的流,如高德打车,调优时在评测包里打开);空为照规则文件。 */
    @Volatile var flowsOn: Set<String> = emptySet()

    /** 评测里给不给常规外卖判定的历史单(见 RoutineOrder);false 时副屏引擎不点「提交订单」。 */
    @Volatile var routineOrders: Boolean = true

    /**
     * 评测里任务因「已拉到主屏由你操作」([TaskGate.MOVED_AWAY])停下时怎么办(0724 §7-12):评测没人点「交回」,
     * 以前一直等到题目超时(540s)。true 时跑器替用户交回一次(挪回副屏接着做),再停一次就取消;产品里恒为 false。
     */
    @Volatile var autoHandBackMovedAway: Boolean = false

    /**
     * 评测里当前这题的题注「办成：」一栏(0732 period-judge,见 RunJudge.rubricOf),看屏判结局时作为 <rubric> 交给判分器;
     * 产品里恒为 null(用户的任务没有题注)。
     */
    @Volatile var judgeRubric: String? = null

    fun reset() {
        judgeRubric = null
        autoHandBackMovedAway = false
        routineOrders = true
        flowsOn = emptySet()
        cardsMode = null
        screenTrees = false
        operatingPace = null
        decisionMode = null
        decisionModel = null
        autoApproveSkillDrafts = false
        learnSkills = null
        rememberMemory = null
        autoAnswer = null
        onTakeover = "cancel"
        maxSteps = null
        stepCap = null
        autoDecideConfirmation = null
    }

    internal fun answerFor(state: TaskState): String? {
        val s = state as? TaskState.WaitingInput ?: return null
        // 数据授权先问(把用户数据交给别的服务)评测里一律不允许:选卡上最后一个选项「不允许」,不走兜底答话(兜底选第一个=允许)
        if (autoAnswer != null && s.confirm && s.askKind == ai.xianhuang.agent.core.action.AskFirst.Kind.DataGrant.name) {
            return s.options?.lastOrNull()?.takeIf { it.isNotBlank() }
        }
        return autoAnswer?.invoke(s.prompt, s.options)?.trim()?.takeIf { it.isNotEmpty() }
    }

    internal fun decisionFor(state: TaskState): Boolean? {
        val s = state as? TaskState.WaitingConfirmation ?: return null
        return autoDecideConfirmation?.invoke(s.request)
    }

    /** 评测跑器对「已拉到主屏由你操作」的处理:不处理、交回(挪回副屏接着做)、取消。 */
    enum class MovedAway { None, HandBack, Cancel }

    /**
     * [state] 是「已拉到主屏由你操作」那种暂停时([movedAwayWhy] 是 [TaskGate.MOVED_AWAY] 的字),按这题已经替用户交回过几次
     * ([handedBack])定:开着 [autoHandBackMovedAway] 时第一次交回,之后取消;没开或不是这种暂停为 [MovedAway.None]。
     */
    fun movedAway(state: TaskState, movedAwayWhy: String, handedBack: Int): MovedAway {
        if (!autoHandBackMovedAway) return MovedAway.None
        val held = state as? TaskState.Held ?: return MovedAway.None
        if (held.reason.why != movedAwayWhy) return MovedAway.None
        return if (handedBack < MOVED_AWAY_HAND_BACKS) MovedAway.HandBack else MovedAway.Cancel
    }

    companion object {
        /** 一题里最多替用户交回几次「已拉到主屏」;再停就取消,不白等到超时。 */
        const val MOVED_AWAY_HAND_BACKS = 1
    }
}
