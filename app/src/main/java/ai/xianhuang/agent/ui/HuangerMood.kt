package ai.xianhuang.agent.ui

/**
 * 对话页顶栏晃儿形象此刻的样子(0.6.18)。每种一个表情/姿态/道具和一段小动画,画法见 [HuangerFace]。
 * 状态只由 [HuangerMoods.of] 从这一刻的对话状态推出,界面不另记。
 */
enum class HuangerMood {
    /** 空闲待命:原版眨眼。 */
    Idle,
    /** 听你说话:按住说话中,或松开后还在识别。 */
    Listening,
    /** 思考中:真正在等模型这一次请求,还没出字、也没在调用工具。 */
    Thinking,
    /** 正在输出回答:模型这次请求的字正一个个出来。 */
    Speaking,
    /** 正在操作手机执行任务(调用工具、照路书连做几步、等另一个 App)。 */
    Operating,
    /** 等你决定:提问、决策卡、花钱确认、接管、暂停、等解锁。 */
    Asking,
    /** 任务完成。 */
    Done,
    /** 出错、失败。 */
    Failed,
    /** 任务被你停止。 */
    Stopped,
    /** 没有网络。 */
    Offline,
}

internal object HuangerMoods {
    /**
     * 这一刻的形象。优先级从上往下:
     * 1. 你正在按住说话或语音还在识别:听你说([Listening]),别的都让它;
     * 2. 没有网络:[Offline](模型、语音都要网,任务也走不下去);
     * 3. 按最后一轮的状态,见 [ofStatus]。
     *
     * [hasDraft] 是这一轮还有没被正文接替的实时文字(同 [liveDraft] 不为 null,即对话流里那段「正在写的回答」在显示)。
     */
    fun of(
        status: ExchangeStatus?, waitingForModel: Boolean, hasDraft: Boolean, voiceActive: Boolean, online: Boolean, stopping: Boolean = false,
    ): HuangerMood = when {
        voiceActive -> HuangerMood.Listening
        // 点了停止、还在收尾:已经是停止的样子,不再思考、不再敲手机
        stopping && status == ExchangeStatus.Working -> HuangerMood.Stopped
        !online -> HuangerMood.Offline
        else -> ofStatus(status, waitingForModel, hasDraft)
    }

    /**
     * 按最后一轮算。那一轮是从历史记录读出来、早就结束了的([Exchange.live] 为 false):打开旧对话时晃儿是待命的样子,
     * 不一直挂着上回的完成/出错脸;这次打开 App 后跑完的那一轮才停在结局的样子。
     */
    fun of(last: Exchange?, hasDraft: Boolean, voiceActive: Boolean, online: Boolean): HuangerMood {
        val status = last?.status?.takeUnless { !last.live && !it.isActive() }
        return of(status, last?.waitingForModel == true, hasDraft, voiceActive, online, stopping = last?.stopping == true)
    }

    /**
     * 只看任务状态。「思考中」和吊顶进度行的「正在处理」(见 liveLine 里的 waitingForModel)是同一个口径:
     * 只在 [ExchangeStatus.Working] 且执行层报的是「这一步还没说话、没调工具、没有进度」时才是;
     * 停下来等你回答、确认、接管,或被停止时,执行层都会把 waitingForModel 清掉,这里也按状态先判,不会出现「思考中」。
     */
    fun ofStatus(status: ExchangeStatus?, waitingForModel: Boolean, hasDraft: Boolean): HuangerMood = when (status) {
        null -> HuangerMood.Idle
        ExchangeStatus.Working -> when {
            hasDraft -> HuangerMood.Speaking
            waitingForModel -> HuangerMood.Thinking
            else -> HuangerMood.Operating
        }
        ExchangeStatus.WaitingUnlock,
        is ExchangeStatus.NeedsTakeover, is ExchangeStatus.NeedsInput,
        is ExchangeStatus.NeedsConfirmation, is ExchangeStatus.Paused -> HuangerMood.Asking
        // 排着队还没开始、或是另一台设备上的一轮:本机没在跑,也不在等模型
        is ExchangeStatus.Queued, is ExchangeStatus.Elsewhere -> HuangerMood.Idle
        is ExchangeStatus.Done -> HuangerMood.Done
        is ExchangeStatus.Failed -> HuangerMood.Failed
        is ExchangeStatus.Cancelled -> HuangerMood.Stopped
    }

    /** 动画怎么放:系统关了动画时一律只画静态形象。 */
    enum class Motion {
        /** 一直循环(在干活、在听、在等你)。 */
        Loop,
        /** 隔一阵放一下(待命时眨眼):两次之间不占帧。 */
        Burst,
        /** 进入这个状态时放一次,之后停在静态(完成跳一下、出错晃一下、停止点一下头)。 */
        Once,
        /** 不动。 */
        Still,
    }

    fun motion(mood: HuangerMood, reduceMotion: Boolean): Motion = if (reduceMotion) Motion.Still else when (mood) {
        HuangerMood.Idle -> Motion.Burst
        HuangerMood.Listening, HuangerMood.Thinking, HuangerMood.Speaking,
        HuangerMood.Operating, HuangerMood.Asking, HuangerMood.Offline -> Motion.Loop
        HuangerMood.Done, HuangerMood.Failed, HuangerMood.Stopped -> Motion.Once
    }

    /** 一次性动画放多久(毫秒)。 */
    fun onceMs(mood: HuangerMood): Long = when (mood) {
        HuangerMood.Done -> 620
        HuangerMood.Failed -> 560
        HuangerMood.Stopped -> 420
        else -> 0
    }

    /** 一次性动画只在这一页里从别的状态换过来时放;刚打开一个早就结束的对话不跳。 */
    fun playsOnce(from: HuangerMood?, to: HuangerMood): Boolean = from != null && from != to

    /** 待命时多久眨一次眼、一次眨多久(毫秒)。 */
    const val BLINK_EVERY_MS = 3600L
    const val BLINK_MS = 180L

    /** 换状态时新旧两个形象交叉淡入淡出的时长(毫秒);轮廓不动,只换五官和道具,不闪。 */
    const val CROSSFADE_MS = 220
}
