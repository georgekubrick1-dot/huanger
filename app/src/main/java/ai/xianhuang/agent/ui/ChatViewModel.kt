package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.cap.web.KeptPage
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.i18n.trPlural
import ai.xianhuang.agent.core.assembly.legacyNames
import ai.xianhuang.agent.core.tool.LegacyNames
import ai.xianhuang.agent.chat.BranchCopyResult
import ai.xianhuang.agent.chat.BranchOrigin
import ai.xianhuang.agent.chat.BranchWorkspace
import ai.xianhuang.agent.chat.ChatDraftStore
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.chat.ConversationSummary
import ai.xianhuang.agent.chat.CurrentChat
import ai.xianhuang.agent.chat.DeleteImpact
import ai.xianhuang.agent.chat.DraftAttachment
import ai.xianhuang.agent.chat.SavedDraft
import ai.xianhuang.agent.chat.SharedFile
import ai.xianhuang.agent.cap.sandbox.ImportResult
import ai.xianhuang.agent.confirm.ConfirmationCopy
import ai.xianhuang.agent.confirm.ConfirmationNotifier
import ai.xianhuang.agent.core.agent.AttachmentLines
import ai.xianhuang.agent.core.agent.Conversation
import ai.xianhuang.agent.core.agent.MessageRoute
import ai.xianhuang.agent.core.agent.QuoteMessage
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.task.TaskGate
import ai.xianhuang.agent.core.agent.NoticeTurn
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.memory.MemoryItem
import ai.xianhuang.agent.core.memory.MemoryNote
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.core.skills.SkillNote
import ai.xianhuang.agent.memory.RunNotes
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.settings.Problem
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.task.SteerNote
import ai.xianhuang.agent.task.SteerState
import ai.xianhuang.agent.task.unconsumed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import ai.xianhuang.agent.voice.HoldToTalk
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ai.xianhuang.agent.core.tool.ToolIndex
import ai.xianhuang.agent.core.assembly.knownTools
import ai.xianhuang.agent.core.cap.web.AttachedPage
import ai.xianhuang.agent.core.userscreen.UserScreenMessage
import kotlin.coroutines.CoroutineContext

/** 界面对任务服务能做的事;真机上由 TaskService 实现,测试里换成记录调用。 */
interface TaskActions {
    fun start(goal: String, conversationId: String)
    /**
     * 按路书卡片开一轮(0.7.2,方案 §3.3):[card] 是执行用的卡片快照 JSON(CardForRun),[useId] 是「用这个」给的使用号。
     * 默认当普通原话开(测试里不关心卡片)。
     */
    fun startCard(goal: String, conversationId: String, card: String, useId: String) = start(goal, conversationId)
    /** 任务进行中在它的对话里插的话;[messageId] 用来跟这句话的去向。 */
    fun steer(conversationId: String, messageId: String, text: String) = start(text, conversationId)
    /** 任务正常在跑时插的话,分流判成另一件事(0.7.3.21):投递和 [steer] 一样,只多记下这个判断,续跑时写得出断的是哪件事。 */
    fun steerNew(conversationId: String, messageId: String, text: String) = steer(conversationId, messageId, text)
    /**
     * 提问卡挂着时另说的一件事(分流判成新事,0.7.3.7 D1):和 [steer] 一样按插话交,另告诉模型分流的这个结论、那一问还没答。
     * 默认同 [steer]。
     */
    fun steerAside(conversationId: String, messageId: String, text: String) = steer(conversationId, messageId, text)
    fun cancel()
    fun resume()
    /** 决策卡上的「暂停」:停下这个任务、放出名额,这一轮记成已暂停(见 TaskRun.pause)。 */
    fun pause() = cancel()
    fun takeOver()
    fun handBack()
    fun finishedMyself()
    fun skip()
    fun answer(text: String)
    /** 分流没判断出这句是不是在回答(超时、判不了,0.7.3.7 D1):照回答交,另告诉模型分流没结论。默认同 [answer]。 */
    fun answerUnsure(text: String) = answer(text)
    /** [key] 是卡片所属的那次申报。 */
    fun approve(key: Int)
    fun decline(key: Int)
    /** 同意并且本次任务内同类的不再问(卡上给了这一项时);默认同 [approve]。 */
    fun approveForTask(key: Int) = approve(key)
    /** 并行任务时让服务显示这个对话的任务(只管显示:对外的状态流跟着它)。 */
    fun show(conversationId: String) {}

    // 并行任务时应用内的按钮带着屏上的对话,只作用于该对话的任务;它已经没有任务就作废。默认同不带对话的版本。
    fun cancelIn(conversationId: String) = cancel()
    fun resumeIn(conversationId: String) = resume()
    fun pauseIn(conversationId: String) = pause()
    fun takeOverIn(conversationId: String) = takeOver()
    /** 不等任务来问,直接把这个对话的任务的副屏 App 拉到主屏。 */
    fun grabIn(conversationId: String) {}
    /** 小窗里的接管/交还:用户在副屏上亲手操作(不拉到主屏),Agent 暂停;交还后 Agent 重新读屏再继续。 */
    fun handControlIn(conversationId: String, on: Boolean) {}
    /** 接管中的一个触摸事件;[x]/[y] 是画面里 0..1 的相对位置。 */
    fun touchIn(conversationId: String, action: Int, x: Float, y: Float, downTime: Long, eventTime: Long) {}
    /** 多屏并行时某一块屏小窗里的接管/交还(只作用于 [displayId] 那块屏),同 [handControlIn]。 */
    fun screenControlIn(conversationId: String, displayId: Int, on: Boolean) {}
    /** 多屏并行时某一块屏小窗里的触摸,同 [touchIn]。 */
    fun screenTouchIn(conversationId: String, displayId: Int, action: Int, x: Float, y: Float, downTime: Long, eventTime: Long) {}
    /** 多屏并行时某一块屏黑屏时的「拉到主屏」(只作用于 [displayId] 那块屏),同 [grabIn]。 */
    fun screenGrabIn(conversationId: String, displayId: Int) {}
    fun handBackIn(conversationId: String) = handBack()
    fun finishedMyselfIn(conversationId: String) = finishedMyself()
    fun skipIn(conversationId: String) = skip()
    fun answerIn(conversationId: String, text: String) = answer(text)
    fun answerUnsureIn(conversationId: String, text: String) = answerIn(conversationId, text)
    fun approveIn(conversationId: String, key: Int) = approve(key)
    fun approveForTaskIn(conversationId: String, key: Int) = approveForTask(key)
    fun declineIn(conversationId: String, key: Int) = decline(key)
}

enum class StepState { Ok, Run, Wait, Dim }

/**
 * 一步里的一个动作:做了什么([label],工具的界面说法,不是工具名)、对什么、结果如何(运行记录里的 effect)。
 * 点开这一步时逐条列出来——一行标题写的是汇总,想看它到底点了什么、打了什么字,看这里。
 */
data class StepAction(val label: String, val target: String?, val effect: String?, val failed: Boolean)

/**
 * 执行过程里的一行,来自实际做过的事(运行事件里的活动):[title] 是做了什么(读取类合并成「看了微信的聊天列表」),
 * [reason] 是模型给那一步写的用意(没写时为空),[subtitle] 是没成功时的说明,平时为空。
 */
data class StepRow(val step: Int, val title: String, val subtitle: String, val state: StepState, val reason: String = "", val at: Long = 0L) {
    /** 这一步在界面上的说法:模型自己的话,没有时用工具的说法。 */
    val text: String get() = reason.ifEmpty { title }
}

sealed interface ExchangeStatus {
    data object Working : ExchangeStatus
    data object WaitingUnlock : ExchangeStatus
    /** 付款接管时 [item]/[amount]/[address] 单独列在卡片上;[permission] 是系统权限框的权限种类,标题按它写(见 [TakeoverCopy])。 */
    data class NeedsTakeover(
        val reason: String, val message: String,
        val item: String? = null, val amount: String? = null, val address: String? = null,
        val permission: String? = null,
    ) : ExchangeStatus
    /** [confirm]:先问用户关卡的确认卡(ADR 0030),只在给的选项里选,第一项推荐;不给「其他」「稍后」。 */
    /** [payCard] 不为 null 时是付款卡(0.7.2.0),[payApp] 是付款所在 App 的包名或名字。 */
    data class NeedsInput(
        val prompt: String, val options: List<String>?, val confirm: Boolean = false,
        val payCard: ai.xianhuang.agent.core.action.PayCard? = null, val payApp: String? = null,
        /** 询问卡(0.7.2.7):卡头「询问」,按钮的字和动作按它画;决策卡为 null。 */
        val inquiry: ai.xianhuang.agent.core.inquiry.Inquiry? = null,
    ) : ExchangeStatus
    /**
     * 等用户同意一次要花钱的操作(只能同意这一次);[title]「要你同意:<动作>」,[body] 一行一个字段(App、对象、完整内容、金额)。
     * [key] 是这次申报的编号,按钮带着它,点在旧卡片上不算数。
     */
    /** [taskWide] 时卡上多一项「本次任务内都允许」(见 TaskState.WaitingConfirmation.taskWide)。 */
    data class NeedsConfirmation(val title: String, val body: String, val key: Int, val note: String? = null, val taskWide: Boolean = false,
        /** 拨号确认:卡上的号码不打码,用户要看清拨给谁才能同意。 */
        val showNumbers: Boolean = false) : ExchangeStatus
    /** 停下来等;[resumable] 时点「继续」接着做,否则条件满足后自动继续(卡片上不给「继续」)。 */
    data class Paused(val why: String, val resumable: Boolean = true) : ExchangeStatus
    /** 还没开始,排在开始队列里;轮到时自动开始,只能取消。 */
    data class Queued(val why: String) : ExchangeStatus
    /**
     * [verified] 为 false 表示办完了但没能核实,[note] 是原因;这时不打绿勾。[unconfirmed] 是回答里核对后仍没找到出处的几处,
     * 卡片上逐条列出。[reviewed] 为 false 是什么也没核对(聊天、回答里没有可核对的值):不打任何标。[evidence] 只有旧记录里模型自己写的「依据:」段才有;新的回答来源从运行记录里取(见 [evidenceSource])。
     */
    /**
     * [judged]:交出回答后判的结局([Turn.result]),只留 not_possible / partial(0.7.2.11:看屏判 wrong、只办了一部分的,
     * 卡片上不再只当办完了,写一行「可能没办成」;不退回重做、不改回答)。
     */
    /**
     * 0732 修法 E1:[judged] 存原样的结局(含判定前的 [VerdictView.JUDGING]),[seen] 是不是看屏判的,[endedAt] 认挂太久的「核对中」;
     * 显示按 [VerdictView.of](开关项 [VerdictView.mode]):默认非办成的一律「未确认,建议看一眼」。
     */
    data class Done(
        val answer: String, val evidence: String?, val verified: Boolean = true, val note: String? = null,
        val unconfirmed: List<String> = emptyList(), val reviewed: Boolean = true,
        val judged: String? = null, val seen: Boolean = false, val endedAt: Long = 0L,
    ) : ExchangeStatus {
        /** 判定的显示;[VerdictMode.Legacy] 下为 null(照旧)。 */
        val verdict: Verdict? get() = VerdictView.of(judged, seen, endedAt)

        val unverifiedLine: String? get() = when (verdict) {
            // 代码核对列出的没确认的几处更具体:有就列它们(同样是「没确认」,不说失败)
            // 判定还没出来:卡片那一行不先下结论(「核对中」写在顶栏、胶囊、通知上)
            Verdict.Checking -> checkedLine
            // 没有逐处清单、但结局带着原因(交出前核对说还差什么、结果页防截屏……):接在后面,不只写一句「未确认」(0.7.3.11 真机回归)
            Verdict.Unconfirmed -> unconfirmedItems
                ?: note?.takeIf { !verified && it.isNotBlank() }?.let { tr(R.string.chat_verdict_unconfirmed_because, it) }
                ?: tr(R.string.chat_verdict_unconfirmed)
            Verdict.NotDone -> tr(if (judged == JUDGED_PARTIAL) R.string.chat_judged_partial else R.string.chat_judged_not_done)
            Verdict.ExternalSource -> VerdictView.externalSourceLine(judged)
            Verdict.UserStopped -> tr(R.string.chat_verdict_user_stopped)
            Verdict.Done -> checkedLine
            null -> when (judged) {
                JUDGED_NOT_DONE -> tr(R.string.chat_judged_not_done)
                JUDGED_PARTIAL -> tr(R.string.chat_judged_partial)
                else -> checkedLine
            }
        }

        /**
         * 「这几处没能确认:A、B」。同一处只写一次(写操作账本给的是「第 N 步 动作 对象」,步数不同、动作和对象一样的算同一处,留最后一次;
         * 0732 存储路线 bug:同一条路线存了几十次,这里列了几十条「提交 biz_route_save」,旧记录里存着的也照这样收);
         * 超过 [UNCONFIRMED_SHOWN] 处只写前几处,后面接「等 N 处」。
         */
        private val unconfirmedItems: String? get() {
            val items = unconfirmed.associateBy { UNCONFIRMED_STEP.replace(it.trim(), "") }.values.toList()
            if (items.isEmpty()) return null
            val sep = tr(R.string.list_sep)
            val listed = if (items.size <= UNCONFIRMED_SHOWN) items.joinToString(sep)
                else tr(R.string.chat_unconfirmed_more, items.take(UNCONFIRMED_SHOWN).joinToString(sep), items.size)
            return tr(R.string.chat_unconfirmed, listed)
        }

        private val checkedLine: String? get() = when {
            unconfirmed.isNotEmpty() -> unconfirmedItems
            verified || !reviewed -> null
            else -> note?.let { tr(R.string.chat_unverified_because, it) } ?: tr(R.string.chat_unverified)
        }

        companion object {
            const val JUDGED_NOT_DONE = "not_possible"
            const val JUDGED_PARTIAL = "partial"
            /** 没能确认的几处最多逐条写几处(和 core 的 EffectLedger.MAX_LISTED 一致),多的合并成「等 N 处」。 */
            const val UNCONFIRMED_SHOWN = 3
            /** 写操作账本那几处开头的「第 N 步」(core 的 Effect.label):比是不是同一处时不算它。 */
            private val UNCONFIRMED_STEP = Regex("^第\\s*\\d+\\s*步\\s*")
            /**
             * 存下的结局原样留着,显示由 [VerdictView] 按开关定。F3/E B6(施工图 3.6):这一轮本身记成 unverified
             * (交回答前对账仍有写操作没读回,[doubtful])时,判定说办成也不显示办成——按「办了但核不了」显示「未确认」;
             * 判定还没出来([VerdictView.JUDGING])、没走判定(null,旧记录:照旧显示「办完了,但没能核实」)的原样。
             */
            fun judgedOf(result: String?, doubtful: Boolean = false): String? =
                if (doubtful && result == ai.xianhuang.agent.core.agent.RunOutcome.Done.wire) ai.xianhuang.agent.core.agent.RunOutcome.Unverified.wire
                else result

            /**
             * 这一轮里用户自己在卡片上选了拒绝(「这次不用」「取消」「不允许」……)的,不写「可能没办成」(0.7.2.12,0.7.2.11 真机 S23:
             * 选了「这次不用」,卡片下面却说可能没办成,读起来像晃儿办砸了)。结局照旧存着,只改显示。
             */
            fun judgedOf(t: Turn, doubtful: Boolean = false): String? =
                judgedOf(t.result, doubtful)?.takeUnless { (it == JUDGED_NOT_DONE || it == JUDGED_PARTIAL) && declinedByUser(t) }

            fun declinedByUser(t: Turn): Boolean = t.interactions.any { i ->
                val a = i.answer?.trim().orEmpty()
                a.isNotEmpty() && i.options.isNotEmpty() && (a in i.options || i.inquiry != null) &&
                    (ai.xianhuang.agent.core.record.BodyMessagePublisher.declines(a) ||
                        a == runCatching { ai.xianhuang.agent.task.PhoneUseAsk.skip }.getOrNull() ||
                        // 应用访问禁用卡的「不开，别用它」(0.7.3.5,真机 F-01:选了它,顶上却写「未确认，建议看一眼」):字面认不出,按卡上的字认
                        a == runCatching { tr(R.string.appaccess_ask_decline).trim() }.getOrNull())
            }
        }
    }
    /** [honestStop]:如实停下的(受阻、用户说算了,0.7.3.7 P1):照样写「没有完成」和原因,但不弹恢复卡。 */
    data class Failed(val reason: String, val honestStop: Boolean = false) : ExchangeStatus
    /**
     * 同一账号另一台设备上的一轮,同步过来时那台还没报结局([Turn.elsewhere]):本机没在跑它,也不会去跑;
     * [device] 是那台设备的名字或型号,不知道为空串。那台同步上来最终结局后整轮被换掉。
     */
    data class Elsewhere(val device: String) : ExchangeStatus {
        val line: String get() = if (device.isBlank()) tr(R.string.chat_elsewhere) else tr(R.string.chat_elsewhere_on, device)
    }
    /**
     * 用户停止了。[summary] 是停止后补上的交代(做过什么、哪些没做完),当作这一轮的回答;还没写好、没什么可交代时为 null。
     * [summarizing] 时交代还在写(「正在整理已做的事…」)。
     */
    data class Cancelled(
        val summary: String? = null, val summarizing: Boolean = false,
        /**
         * 用户在等他回答的决策卡上点了「暂停」(0.7.1.2):界面写「已暂停」不写已停止,不算失败;
         * [question] 是当时等着回答的那一问(断点续跑卡上写明),没有为 null。
         */
        val paused: Boolean = false, val question: String? = null,
    ) : ExchangeStatus
}

/**
 * 一问一答:用户的一句话、执行过程、此刻的状态或结果。[live] 表示是这次打开 App 后跑的任务(带步骤)。
 * [runId] 是任务结束后可以查看的运行记录;在跑或没有记录时为 null。
 */
data class Exchange(
    val goal: String,
    val steps: List<StepRow>,
    val status: ExchangeStatus,
    val live: Boolean,
    val runId: String? = null,
    /** 模型请求在途时只显示状态，不把等待伪装成一次执行步骤。 */
    val waitingForModel: Boolean = false,
    /**
     * 这一轮已经开始等过模型(0.7.1.2):第一次 [waitingForModel] 之后一直为 true,执行工具、停下等你时也不清。
     * 对话流的占位气泡按它常驻到出字或出卡片(见 [draftRow]);晃儿形象仍只看 [waitingForModel]。
     */
    val thinking: Boolean = false,
    /** 用户点了停止、执行层还在收尾(「正在停止…」):既不是在等模型,也不是在操作。 */
    val stopping: Boolean = false,
    /**
     * 跟到的最大步号(0.6.16):包括没有动作记录、不在步骤列表里的那几步(核对结果等),
     * 吊顶的「N 步」「第 N 步」按它算,和运行过程页的「共 N 步」、列表里最大的编号一致(见 [WorkPanel.stepCount])。
     */
    val lastStep: Int = 0,
    /** 在跑时估的总步数和总时长(见 [EtaCopy]);不写估算、结束了的为 null。 */
    val eta: ai.xianhuang.agent.core.eta.EtaView? = null,
    /** 模型这次请求已经给出的可见文字；完成前可能成为进度说明或答复。不再显示时执行层已把它发布成正文(ADR 0031),见 bodyHandoff。 */
    val draft: String? = null,
    /** 结果卡片下的记忆提示(记住了 / 更新了 / 忘掉了 / 要我以后都这样做吗)。 */
    val memoryNotes: List<MemoryNote> = emptyList(),
    /** 这次用到的记忆条目编号(代码记录的,不是模型自述)。 */
    val usedMemory: List<String> = emptyList(),
    /** 结果卡片下的技能提示(学会了 / 最近不灵先停用了)。 */
    val skillNotes: List<SkillNote> = emptyList(),
    /** 这一轮导出到「下载/Huanger」的文件,显示成文件卡片。 */
    val files: List<SharedFile> = emptyList(),
    /** 这次打开 App 后开始跟的时刻(毫秒);不知道时为 0。 */
    val startedAt: Long = 0L,
    /** 结束时算出的用时;没结束或不知道开始时刻时为 null。 */
    val elapsedMs: Long? = null,
    /** 到此刻实际做过的事(运行事件);[steps] 由它推出。 */
    val activities: List<RunEvent.Activity> = emptyList(),
    /** 模型给各步写的话(进度说明或调用用意),按步号。 */
    val notes: Map<Int, String> = emptyMap(),
    /** 此刻在做什么:模型这一步的话,或不经模型连做几步时的进度;没有时为空。 */
    val line: String = "",
    /** 任务进行中用户在这里插的话和它们的去向。 */
    val steers: List<SteerNote> = emptyList(),
    /** 这一轮结束后留在后台运行的那一页的站点(见 [Turn.keptPage]);没留为 null。 */
    val keptPage: String? = null,
    /** 那一页后来关掉的原因([Turn.keptPageClosed]);还开着或不知道为 null。 */
    val keptPageClosed: String? = null,
    /** 每一步实际做的动作(按步号):标题是汇总,点开一步时看这里的明细。 */
    val stepActions: Map<Int, List<StepAction>> = emptyMap(),
    /** 这一轮里模型的提问、确认、接管和用户的回答,按先后;显示在聊天里(见 [ai.xianhuang.agent.core.agent.Interaction])。 */
    val interactions: List<ai.xianhuang.agent.core.agent.Interaction> = emptyList(),
    /** 模型途中写给用户的话,按先后(见 [ai.xianhuang.agent.core.agent.Turn.narrations]);聊天里作为正文显示。 */
    val narrations: List<String> = emptyList(),
    /** 和 [narrations] 一一对应的时刻(毫秒);旧记录没有。聊天里按时间排、显示时间。 */
    val narrationTimes: List<Long> = emptyList(),
    /** 模型途中写给用户的回复(答插话里的问题、回应选择,见 [ai.xianhuang.agent.core.agent.Turn.replies]);聊天里作为正文全文显示。 */
    val replies: List<ai.xianhuang.agent.task.BodyReply> = emptyList(),
    /** 这一轮在对话里留的安全时刻提示和拦下的次数(见 [ai.xianhuang.agent.task.SafetyState]、[Turn.safetyNotes])。 */
    val safety: ai.xianhuang.agent.task.SafetyState = ai.xianhuang.agent.task.SafetyState(),
    /** 这一轮结束(回答出来)的时刻;没结束或旧记录为 0。 */
    val endedAt: Long = 0L,
    /** 结果卡片下的路书分享入口(见 [Turn.shareRoute]);这一轮没有可分享的路线为 null。 */
    val share: LushuShareRow? = null,
    /**
     * 卡片消息(0.7.2):这一轮是「用这个」发起的,用户这边的气泡画成这张路书卡片(见 [Turn.card]),不只是标题文字;
     * 普通的一句话为 null。
     */
    val lushuCard: ai.xianhuang.agent.core.lushu.LushuCard? = null,
    /** 这一轮在运行账本里的编号([Turn.runKey]);在跑的这一轮存进去之前、旧记录为 null。 */
    val runKey: String? = null,
    /** 这一轮是跟进时它并进的那一轮([Turn.parentRunKey]);「运行过程」按 [RunGroups] 合成一个。 */
    val parentRunKey: String? = null,
    /** 并进这一轮的跟进各段的运行记录([Turn.stageRuns])。 */
    val stageRuns: List<String> = emptyList(),
    /**
     * 这一轮不是用户发的,是晃儿替用户发起的(定时任务、提醒、跟进,见 [Turn.systemNote]、[Turn.scheduled])。
     * 吊顶按任务合并时([RunGroups])它不并进用户的任务,也不把用户前后两句隔成两件事。
     */
    val system: Boolean = false,
    /** 点了决策卡上的「暂停」、任务还在收尾:结束时记成已暂停(见 [ChatViewModel.pause])。 */
    val pausing: Boolean = false,
)

/**
 * 有运行记录可看的那次运行。通知提醒那一轮([NoticeTurn])是 Huanger 直接写进对话的,没跑过任务,它的编号只是用来认它的:
 * 界面上「查看过程」、来源、重新开始都按这个给,那一轮就都没有(不然点进去只会说「记录已过期」)。
 * 认轮次、和存下的那份对上([ChatViewModel] 里按 [Exchange.runId])照旧用原来的编号。
 */
val Exchange.recordedRun: String? get() = runId?.takeUnless { it.startsWith(NoticeTurn.RUN_PREFIX) }

/**
 * 一轮下面的路书分享入口:可分享的本机路线、用户处理过没有(见 [ai.xianhuang.agent.lushu.ShareState])、已分享时的编号与返点。
 * [routeId] 为 null 而 [oneStep] 为 true:直达工具一步办成,不给入口,只说一句不用路书(见 [Turn.shareOneStep])。
 */
data class LushuShareRow(
    val routeId: String?, val state: String? = null, val shareId: String? = null, val rebate: Double? = null,
    /** 服务器判的 new_book/new_path/same_path;[auto] 是自动分享的。 */
    val match: String? = null, val auto: Boolean = false,
    val oneStep: Boolean = false,
    /** 办成了但不分享:分类(见 [Turn.shareBlock])和那句话里的 App 名。 */
    val block: ai.xianhuang.agent.core.lushu.ShareBlock? = null, val blockApp: String? = null,
    /** 已分享时离分享标准还差什么(见 [Turn.shareGate]);老记录为 null。 */
    val gate: ai.xianhuang.agent.account.PublishGate? = null,
    /** 本机拒绝过的原因码(见 [Turn.shareReject]);能分享为 null。 */
    val reject: String? = null,
    /** 上传后服务器给的状态(见 [Turn.shareLifecycle]):pending 待分享 / shared 已分享;老记录、没生成为 null。 */
    val lifecycle: String? = null,
) {
    companion object {
        fun of(t: Turn): LushuShareRow? = t.shareRoute?.let { LushuShareRow(it, t.shareState, t.shareId, t.shareRebate, t.shareMatch, t.shareAuto,
            gate = ai.xianhuang.agent.lushu.ShareGateCode.decode(t.shareGate), reject = t.shareReject, lifecycle = t.shareLifecycle) }
            ?: ai.xianhuang.agent.core.lushu.ShareBlock.ofCode(t.shareBlock)?.let { LushuShareRow(null, block = it, blockApp = t.shareBlockApp) }
            ?: if (t.shareOneStep) LushuShareRow(null, oneStep = true) else null
    }
}

/** 在跑时的一行进展:等你时说等什么;模型请求在途时只给中性状态;否则是这一步的话,没有就是最近做的事。 */
fun liveLine(ex: Exchange): String? {
    when (ex.status) {
        is ExchangeStatus.NeedsTakeover -> return tr(R.string.takeover_title)
        is ExchangeStatus.NeedsInput -> return tr(R.string.chat_wait_answer)
        is ExchangeStatus.NeedsConfirmation -> return tr(R.string.chat_wait_approval)
        is ExchangeStatus.Queued -> return tr(R.string.chat_queued)
        else -> Unit
    }
    if (ex.waitingForModel) return tr(R.string.chat_working)
    return ex.line.ifEmpty { null } ?: ex.steps.lastOrNull()?.text
}

/** 插话下面那行小字;还没有去向时不写。 */
fun steerLabel(state: SteerState): String? = when (state) {
    SteerState.Pending -> null
    SteerState.Received -> tr(R.string.steer_received)
    SteerState.Joined -> tr(R.string.steer_joined)
    SteerState.Next -> tr(R.string.steer_next)
    SteerState.Cancelled -> tr(R.string.steer_cancelled)
}

/**
 * 排队的那件事能不能取回编辑(见 [FollowUpBar])。悬浮胶囊发的带着屏幕、浏览器页上选了字发的带着页面说明,取回来时输入框开头是
 * `[[screen:…]]` 那一行或几行页面说明原文,删掉就丢了屏幕和页面,改坏就认不出页面,这两种不给编辑。
 */
internal fun editableQueued(text: String): Boolean = !UserScreenMessage.has(text) && AttachedPage.parse(text).page == null

/**
 * 结束后收起的那一行:「做了 12 步 · 1 分 20 秒」;不知道用时就只说步数。
 *
 * [metrics] 是这一轮运行的小结(运行记录关上时由全部事件算出,「运行过程」页顶上那一行和「共 N 步」用的同一份):
 * 有它就以它为准——步数是那一页列出的步数([RunMetrics.displaySteps]),用时是开始到结束([RunMetrics.totalMs]),
 * 写法也和那一页一样。没有时(还没读到、旧记录被清掉)才用界面自己跟到的:[Exchange.steps] 是合并过读取、
 * 去掉了不知读哪里的那几行的步骤列表,[Exchange.elapsedMs] 从界面跟上这一轮算起,半路才跟上时都偏小。
 */
fun stepsSummary(ex: Exchange, metrics: RunMetrics? = null): String {
    val steps = WorkPanel.doneSteps(ex, metrics)
    val elapsed = metrics?.totalMs ?: ex.elapsedMs
    return trPlural(R.plurals.chat_steps_done, steps) + elapsed?.let { " · " + RunMetricsCopy.duration(it) }.orEmpty()
}

/** 收起的那一行要不要写步数:小结里有步,或界面跟到过步骤。 */
fun hasStepsSummary(ex: Exchange, metrics: RunMetrics? = null): Boolean =
    WorkPanel.doneSteps(ex, metrics) > 0

/** 结果卡片上记忆与技能提示的按钮;真机上由记忆存储与个人技能实现(读写在后台线程),测试里换成记录调用。 */
interface LearningActions {
    suspend fun undo(token: String): Boolean
    suspend fun approve(pendingId: String): Boolean
    /** 撤销令牌已失效(重启过)时「不要」直接删掉那条待批准的做法。 */
    suspend fun forget(memoryId: String): Boolean
    fun viewSkill(draftId: String)
    suspend fun restoreSkill(name: String)
    suspend fun deleteSkill(name: String)
    /** 提示改了(撤销、批准后去掉那一行):存进对话并通知界面。 */
    suspend fun save(notes: RunNotes)
}

/**
 * 选好、等着随下一句话发出去的附件:内容地址([uri])、名字和大小;发送时才复制进对话工作区。
 * [photo] 的在输入框上方是缩略图,其余是文件小卡片。
 */
data class PendingAttachment(
    val uri: String, val name: String, val size: Long, val photo: Boolean = AttachmentMessage.isPhoto(name),
    /** 系统分享进来时复制的私有副本(见 `ChatDraftStore.stash`);普通选来的为 null。 */
    val local: String? = null,
)

enum class PipMode { Running, NeedsYou, Done }

/**
 * 画中画只放画面:状态只靠边框光(绿色在干活、橙色呼吸要你处理),要你做的事在对话卡片里。
 * [closed]:用户把这个任务的小画面关掉了,只剩右下角一个小按钮(点它再打开;要你处理时它变橙色)。
 * 关掉只管这一个任务,下一个任务照常出小画面。
 */
data class PipUi(
    val visible: Boolean = false,
    val mode: PipMode = PipMode.Running,
    val expanded: Boolean = false,
    val closed: Boolean = false,
    /** 拉满(放大时右上角的放大):占满标题和输入框之间,不接管;再点缩小回到中等大小。 */
    val full: Boolean = false,
)

enum class ComposerMode {
    /** 没有任务,发出去就是新任务。 */
    Idle,
    /** 任务在跑:发出去的话交给这个任务,停止是另一个按钮。 */
    Busy,
    /** Agent 在等回答,发出去就是回答。 */
    Answer,
}

/** 等用户选的那句话。 */
data class RelationAsk(val id: String, val text: String)

data class ChatUi(
    val conversationId: String? = null,
    val exchanges: List<Exchange> = emptyList(),
    val bodyMessages: List<ai.xianhuang.agent.chat.BodyMessage> = emptyList(),
    val hiddenBodyIds: Set<String> = emptySet(),
    /** 上次发送被拦下时缺的条件;为空表示没被拦。 */
    val blocked: List<Problem>? = null,
    val pip: PipUi = PipUi(),
    val composer: ComposerMode = ComposerMode.Idle,
    val takeoverStage: Takeover.Stage = Takeover.Stage.None,
    /** 沙箱就绪时输入框旁才有附件按钮。 */
    val attachEnabled: Boolean = false,
    /** 输入框里的字;和 [attachments]、[quote] 一起按对话存成草稿(见 [ChatViewModel.input])。 */
    val input: String = "",
    val attachments: List<PendingAttachment> = emptyList(),
    /** 正在把附件复制进工作区(发送时)。 */
    val importing: Boolean = false,
    /** 没收下的附件(太大或读不了);为空不提示。 */
    val rejectedAttachments: List<String> = emptyList(),
    /** 超过一次能带的个数([AttachTray.LIMIT])没加上的个数;为 0 不提示。 */
    val overLimit: Int = 0,
    /** 输入框上方要随下一句话发出去的引用(长按消息选「引用」);没有为 null。随这个对话的草稿保存。 */
    val quote: QuoteMessage.Quote? = null,
    /** 草稿最后改动的时间(见 [input])。 */
    val draftAt: Long = 0L,
    /** 任务在跑时发来的一件新事,已经排到当前任务之后:给一个「停掉当前去做这个」的选择。[RelationAsk.id] 是排队项。 */
    val switchAsk: RelationAsk? = null,
) {
    /** 任务此刻正在后台的虚拟屏上操作(输入框上方那行提示):开过屏、在干活,不在等你或等解锁。 */
    val operatingPhone: Boolean
        get() = pip.visible && pip.mode == PipMode.Running && exchanges.lastOrNull()?.status == ExchangeStatus.Working
}

/**
 * 一个对话输入栏里还没发出去的东西:文字、待发送附件、引用,以及只在进程里有意义的附件状态
 * (正在复制、没收下的、超过个数的)。屏上那个对话的在 [ChatUi] 里,别的对话的在 [ChatViewModel] 的草稿表里。
 */
private data class ComposerDraft(
    val input: String = "",
    val attachments: List<PendingAttachment> = emptyList(),
    val quote: QuoteMessage.Quote? = null,
    val importing: Boolean = false,
    val rejected: List<String> = emptyList(),
    val overLimit: Int = 0,
    /** 最后改动的时间;历史记录里只有草稿的对话按它排。 */
    val at: Long = 0L,
) {
    val hasContent: Boolean get() = input.isNotEmpty() || attachments.isNotEmpty() || quote != null || importing

    fun applyTo(ui: ChatUi) = ui.copy(input = input, attachments = attachments, quote = quote, importing = importing,
        rejectedAttachments = rejected, overLimit = overLimit, draftAt = at)

    /** 落盘的那部分(正在复制、没收下这些提示不存)。 */
    fun saved() = SavedDraft(input, quote, attachments.map { DraftAttachment(it.uri, it.name, it.size, it.photo, it.local) }, at)
}

private fun ChatUi.draft() = ComposerDraft(input, attachments, quote, importing, rejectedAttachments, overLimit, draftAt)

private fun SavedDraft.toDraft(readable: (String) -> Boolean) = ComposerDraft(
    input = text, quote = quote,
    attachments = attachments.filter { it.local != null || readable(it.uri) }.map { PendingAttachment(it.uri, it.name, it.size, it.photo, it.local) },
    at = updatedAt,
)

/**
 * 聊天界面的状态。步骤列表来自运行事件里实际做过的事(活动);进展那一行是模型这一步的话,
 * 等待模型时仅显示状态。任务在跑时输入框发的话交给这个任务(插话)。
 * 整个进程只用一个实例,界面关掉再打开时正在跑的任务的步骤还在。
 */
class ChatViewModel(
    private val scope: CoroutineScope,
    taskState: StateFlow<TaskState>,
    private val takeoverStage: StateFlow<Takeover.Stage>,
    private val actions: TaskActions,
    private val store: ConversationStore,
    /**
     * 服务还有任务(这个对话上一个任务还在收尾,或别处开始的任务在跑);并行关着时新任务等它收完再交给服务,
     * 免得这个对话的新一句被当成上一个任务的插话。等着时那条消息下面写「等前一个任务做完再开始」。
     */
    private val serviceBusy: StateFlow<Boolean> = MutableStateFlow(false),
    /** 包名换成 App 显示名(确认卡片用)。 */
    private val appLabel: (String) -> String = { it },
    /**
     * 当前任务有没有虚拟屏。屏到第一次打开 App 才建,没建过屏的任务(纯对话、不用手机就能答)不出画中画,
     * 问答和确认都在聊天卡片里。
     */
    private val screenOpen: StateFlow<Boolean> = MutableStateFlow(false),
    /**
     * 刚结束的那个任务的运行记录编号,服务在报结束之前写好;收到结束状态时挂到那一问一答上,
     * 卡片上就有「查看过程」。之后它再变也不改已结束的那条。
     */
    private val endedRunId: StateFlow<String?> = MutableStateFlow(null),
    /**
     * 对话里正在跑的那个任务的运行记录编号(任务一开头就有;还没分到时为 null)。按对话取,和 [endedRunIds] 一样
     * 不看服务对外的「显示中的任务」:并行时那可能是别的对话的。在跑时挂上它,「运行过程」当场就能打开。
     */
    private val liveRunId: (conversationId: String) -> String? = { null },
    /** 对话里正在跑的任务是哪一轮派生的跟进:那一轮的 runKey 和它自己的 runKey(见 [RunGroups]);不是跟进为 null。 */
    private val liveRunGroup: (conversationId: String) -> Pair<String, String>? = { null },
    /** 对话里正在跑的任务是不是晃儿自己发起的(定时任务、提醒、跟进到点),见 [Exchange.system]。 */
    private val liveRunSystem: (conversationId: String) -> Boolean = { false },
    /** 对话里正在跑的任务能不能「暂停」(0.7.1.2):用户在 App 里发起、有人在场;定时、远程、无人值守的不行。 */
    private val livePausable: (conversationId: String) -> Boolean = { true },
    /** 每个对话最近结束的任务的运行记录编号;给了就按卡片所在的对话取,不用上面那个(它只跟显示中的任务)。 */
    private val endedRunIds: StateFlow<Map<String, String?>>? = null,
    /** 开关 parallelTasks:打开时不同对话的任务可以同时跑,界面只跟着屏上这个对话的任务。界面没在跟任务时重读。 */
    private val parallelFlag: () -> Boolean = { false },
    /** 服务显示中的任务:(对话, 状态),两者一起写;并行时用它代替 [taskState],别的对话的状态不进来。 */
    private val shownTask: StateFlow<Pair<String, TaskState>?> = MutableStateFlow(null),
    /** 正在跑或排队的任务所在的对话。 */
    private val activeConversations: StateFlow<List<String>> = MutableStateFlow(emptyList()),
    /** 该对话正在跑的任务的原话;切过去接着显示时用。 */
    private val runGoal: (String) -> String? = { null },
    /**
     * 该对话正在跑的任务登记的时刻(`TaskRun.startedAt`,和存进对话那一轮的 `Turn.at` 同一个)。
     * 接上别处开始、或界面后来才跟上的任务时,这一问一答的开始时刻用它,不用「此刻」:
     * 否则用时只算跟上之后那一段,点数也按这个时刻分轮,前面花的算到了上一轮。
     */
    private val runStartedAt: (String) -> Long? = { null },
    /** 该对话正在跑的任务自己的状态(不论服务此刻显示的是谁);切走后靠它接着记那一问一答的步骤。 */
    private val runState: (String) -> StateFlow<TaskState>? = { null },
    /** 任务结束后补上的记忆与技能提示,按运行编号。 */
    private val runNotes: StateFlow<Map<String, RunNotes>> = MutableStateFlow(emptyMap()),
    private val learning: LearningActions? = null,
    /** 此刻的记忆条目(从加密存储读出);提示的文字和「用到」的内容从这里现取,对话文件里不存内容。 */
    private val memoryItems: StateFlow<List<MemoryItem>> = MutableStateFlow(emptyList()),
    /** 沙箱是否就绪。 */
    private val sandboxReady: StateFlow<Boolean> = MutableStateFlow(false),
    /** 当前任务导出的文件;任务开始时由服务清空。 */
    private val sharedFiles: StateFlow<List<SharedFile>> = MutableStateFlow(emptyList()),
    /** 把选中的文件(内容 URI 字符串)复制进对话工作区的 inbox/。 */
    private val importAttachments: suspend (conversationId: String, uris: List<String>) -> ImportResult = { _, _ -> ImportResult(emptyList(), emptyList()) },
    /** 读出选中文件(内容 URI 字符串)的名字、大小和是不是照片;读盘的活由调用方放到后台线程。 */
    private val describeAttachments: suspend (uris: List<String>) -> List<PendingAttachment> = { uris -> uris.map { PendingAttachment(it, it.substringAfterLast('/'), 0L) } },
    /** 步骤行里工具的说法。 */
    private val toolLabels: ToolLabels = ToolLabels(knownTools()),
    /** 显示中的任务实际做过的事(运行事件里的活动)。 */
    private val activities: StateFlow<List<RunEvent.Activity>> = MutableStateFlow(emptyList()),
    /** 显示中的任务估的总步数和总时长;不写估算时为 null。 */
    private val eta: StateFlow<ai.xianhuang.agent.core.eta.EtaView?> = MutableStateFlow(null),
    /** 显示中的任务收到的插话和去向。 */
    private val steers: StateFlow<List<SteerNote>> = MutableStateFlow(emptyList()),
    /** 显示中的任务和用户的来回(提问、确认、接管)。 */
    private val interactions: StateFlow<List<ai.xianhuang.agent.core.agent.Interaction>> = MutableStateFlow(emptyList()),
    /** 显示中的任务途中写给用户的回复。 */
    private val replies: StateFlow<List<ai.xianhuang.agent.task.BodyReply>> = MutableStateFlow(emptyList()),
    /** 显示中的任务的安全时刻和计数。 */
    private val safety: StateFlow<ai.xianhuang.agent.task.SafetyState> = MutableStateFlow(ai.xianhuang.agent.task.SafetyState()),
    /** 停止之后正在写交代的那几次运行(运行编号);那一轮下面显示「正在整理已做的事…」。 */
    private val summarizing: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
    /** 算用时的时钟(毫秒)。 */
    private val clock: () -> Long = System::currentTimeMillis,
    /** 删掉一个对话会连带什么(见 `ConversationDeleter.impact`)。 */
    private val deletionImpact: (String) -> DeleteImpact = { DeleteImpact.NONE },
    /** 删掉一个对话和属于它的一切(见 `ConversationDeleter.delete`)。 */
    private val removeConversation: suspend (String) -> Unit = {},
    /** 「一起删除」:删掉挂在对话上的未来安排(见 `ConversationDeleter.removeFuturePlans`)。 */
    private val removeFuturePlans: suspend (String) -> Int = { 0 },
    /** 任务结束后留在后台运行的那一页(全局至多一页);对话页在它来自的那一轮下面显示一行,顶栏写「后台保持着 1 个网页」。 */
    val keptPage: StateFlow<KeptPage?> = MutableStateFlow(null),
    /** 关掉留着的那一页(用户点了那一行上的「关闭」)。 */
    private val closeKept: () -> Unit = {},
    /** 分支时复制源对话工作区的 inbox/(附件);没注入就只复制轮次。 */
    private val branchWorkspace: BranchWorkspace? = null,
    /** 分支标题:在源标题或第一句话后面加本地化后缀(太长时截断);默认原样。 */
    private val branchTitle: (String) -> String = { it },
    /** 读写对话记录、复制分支在哪儿做。 */
    private val io: CoroutineContext = Dispatchers.IO,
    /** 判断为另一件事的插话排在这里,当前任务收尾后由服务依次开始;null 时按旧办法新开对话。 */
    private val followUps: ai.xianhuang.agent.task.FollowUpQueue? = null,
    /**
     * 分流:任务还开着(在跑、在问你、等你处理)时打的一句话是回答、补充当前任务,还是一件无关的新事(轻量模型判断,见
     * [ai.xianhuang.agent.core.agent.MessageRouter])。参数:对话、任务原话、正在问的(没在问为 null)、选项、这句话。
     * 判断不了为 null,照原来的做法(回答或插话)。
     */
    private val routeMessage: (suspend (conversationId: String, task: String, question: String?, options: List<String>?, message: String) -> MessageRoute?)? = null,
    /** 输入草稿落盘的地方(按对话);null 时只在进程里保留(测试默认)。 */
    private val draftStore: ChatDraftStore? = null,
    /** 进程重开后草稿里的附件地址还读不读得到(外部授权可能已失效);读不到的那一项不再恢复。 */
    private val canRead: (uri: String) -> Boolean = { true },
    /** 选上附件时尽量留住读权限(可持久的就持久化),进程重开后草稿里的附件还能读。 */
    private val keepAccess: (uris: List<String>) -> Unit = {},
    /** 附件不在任何草稿里了(发出去、去掉、删了对话):放掉留着的读权限。 */
    private val dropAccess: (uris: List<String>) -> Unit = {},
    /**
     * 系统分享进来的文件:趁授权还在完整复制成草稿的私有副本(见 [ChatDraftStore.stash]),返回挂到输入框上的附件和没收下的文件名。
     * 默认不复制、原样当普通附件(测试用)。
     */
    private val stashShared: suspend (uris: List<String>) -> Pair<List<PendingAttachment>, List<String>> = { uris -> describeAttachments(uris) to emptyList() },
    /** 付款接管挪到主屏后主屏上不是收银台时那一页的说法(见 [Takeover.movedPage]);付款卡片据此如实说现在在哪一页。 */
    val takeoverPage: StateFlow<String?> = MutableStateFlow(null),
    /** 接管没成的原因(见 [ai.xianhuang.agent.task.TakeoverNotes.problemText]);接管卡片上如实写出来,不让「我来处理」看起来点了没反应。 */
    val takeoverNote: StateFlow<String?> = MutableStateFlow(null),
    /** 这次交到用户手上时没挪屏(前台模式,App 本来就在主屏);接管卡据此不说「已把这个 App 放到主屏」。 */
    val takeoverInPlace: StateFlow<Boolean> = MutableStateFlow(false),
    /** 这次交到用户手上的是网页;接管卡据此说「网页已放到主屏」,不说「这个 App」。 */
    val takeoverWeb: StateFlow<Boolean> = MutableStateFlow(false),
    /** 新对话用的人格 id(设置 › 人格与朗读里选的);新对话第一句话发出前写进对话绑定。null 时不写(按默认晃儿)。 */
    private val newChatPersona: () -> String? = { null },
    /**
     * 晃儿给用户每句话点的表情(0.7.2.12):发出去的话(只算用户写的字,不含引用和附件行)交给它在后台挑一个,
     * 不等它、不进任务;界面按对话、按原文取来画角标。
     */
    val reactions: ai.xianhuang.agent.chat.MessageReactions = ai.xianhuang.agent.chat.NoReactions,
) {
    /** 对话绑定的人格 id;没绑过为 null(按默认晃儿)。 */
    fun personaOf(id: String): String? = store.persona(id)

    /** 换这个对话的人格:下一轮任务开局起生效,正在跑的这一轮不变。 */
    fun setPersona(id: String, personaId: String): Boolean = store.setPersona(id, personaId)

    /** 给用户的一句提示(界面弹出来);例如自动新开了对话、后台任务已满。 */
    private val _notices = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4)
    val notices: kotlinx.coroutines.flow.SharedFlow<String> = _notices
    /** 没发出去、要放回输入框的话(后台任务已满时)。 */
    private val _restoreInput = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 2)
    val restoreInput: kotlinx.coroutines.flow.SharedFlow<String> = _restoreInput

    /** 用户在对话页上关掉留在后台的那一页。 */
    fun closeKeptPage() = closeKept()

    private val _ui = MutableStateFlow(ChatUi())
    val ui: StateFlow<ChatUi> = _ui.asStateFlow()

    /** 从历史记录搜索过来的一次性跳转;对话页滚到那条消息后清掉(见 [consumeJump])。 */
    private val _jump = MutableStateFlow<ChatJump?>(null)
    val jump: StateFlow<ChatJump?> = _jump.asStateFlow()
    private var jumpSerial = 0L

    /**
     * 打开某个对话并跳到正文里的那条消息([eventId] 是 [ai.xianhuang.agent.chat.BodyMessage.eventId])。
     * 已经在这个对话里时只设跳转,不重新载入;有任务在跑的对话走 [switchTo]。
     * 换不过去(任务进行中、没开并行)时不留跳转,调用方看 [ChatUi.conversationId] 判断成没成。
     */
    fun openConversationAt(id: String, eventId: String, running: Boolean = false) {
        if (_ui.value.conversationId != id) { if (running) switchTo(id) else openConversation(id) }
        if (_ui.value.conversationId == id) _jump.value = ChatJump(id, eventId, ++jumpSerial)
    }

    /**
     * 已经打开了 [id] 这个对话后,按晃儿通知、安排带来的定位串([ChatFocus])滚到那条消息并闪烁几下(0.6.17)。
     * 找不到那条(删了、隐藏了、旧记录没有编号)时不留跳转:对话照常停在末尾。返回找没找到。
     */
    fun focusMessage(id: String, focus: String?): Boolean {
        pendingFocus = null
        val ui = _ui.value
        if (ui.conversationId != id || focus.isNullOrBlank()) return false
        if (jumpTo(ui, id, focus)) return true
        // 正文还在后台读(刚打开、冷启动从通知进来):记下,读到这个对话的正文后再找一次(见 settleFocus)。
        // 这个对话早已打开、正文不会再自己重读时也要有个结论:主动重读一次,读完还找不到就提示(0.7.2.1)
        pendingFocus = id to focus
        scope.launch { refreshBody(id) }
        return false
    }

    /**
     * 「打开对话并定位」的统一入口(0.7.2.1 chat-focus):晃儿通知、安排、RN 页、搜索之外的业务入口都走这里。
     * 只打开确实存在的本账号对话(见 [openSavedConversation]);[focus] 为空时停在末尾,不提示。返回打没打开。
     */
    fun openAt(id: String, focus: String?): Boolean {
        if (!openSavedConversation(id)) return false
        if (!focus.isNullOrBlank()) focusMessage(id, focus)
        return true
    }

    /** 定位的那条已不在(删了、隐藏了、旧记录对不上):停在末尾,提示一句,不静默。 */
    fun focusMissed() {
        _notices.tryEmit(tr(R.string.chat_focus_missing))
    }

    /** 等正文读到后再定位的 (对话, 定位串);找到、换了对话、或这个对话的正文读完仍找不到时清掉。 */
    private var pendingFocus: Pair<String, String>? = null

    private fun jumpTo(ui: ChatUi, id: String, focus: String, rows: Boolean = false): Boolean {
        // 正文读全后仍没有那一轮的话(只有卡片、结果卡)时退到那一轮在对话页里的那一行(见 ChatFocus.rowOf);
        // 正文还在读时不退,免得抢在那条消息到之前定位到别的行
        val event = ChatFocus.eventId(displayedBody(ui), focus)
            ?: ChatFocus.rowOf(ui.exchanges.map { it.runKey to it.runId }, focus)?.takeIf { rows } ?: return false
        _jump.value = ChatJump(id, event, ++jumpSerial, flash = true)
        return true
    }

    /** 屏上正文变了:有等着定位的就再找一次。[loaded] = 这个对话的正文刚从磁盘读全,再找不到就放弃(对话照常停在末尾)。 */
    private fun settleFocus(loaded: Boolean) {
        val (id, focus) = pendingFocus ?: return
        val ui = _ui.value
        if (ui.conversationId != id) { pendingFocus = null; return }
        if (jumpTo(ui, id, focus, rows = loaded)) { pendingFocus = null; return }
        if (loaded) { pendingFocus = null; focusMissed() }
    }

    /** 对话页处理完跳转后清掉;期间又来了新请求时不误清。 */
    fun consumeJump(jump: ChatJump) {
        _jump.update { if (it == jump) null else it }
    }

    /** 删掉了(或正在删)的对话:侧栏当场不再列出,不等删完。 */
    private val _deleted = MutableStateFlow<Set<String>>(emptySet())
    val deleted: StateFlow<Set<String>> = _deleted.asStateFlow()
    /** 还没删完的。 */
    private val deleting = mutableSetOf<String>()

    // ---------- 输入草稿 ----------
    // 屏上那个对话的草稿就在 _ui 里(input / attachments / quote);切走时收进 drafts,切回来取出。
    // 「新对话」(还没说过话的那个)的草稿只有一份,记在 FRESH 下:点「新对话」回来还是它。

    /** 屏上以外各对话的草稿,键见 [draftKey]。 */
    private val drafts = MutableStateFlow<Map<String, ComposerDraft>>(emptyMap())

    /** 并行时「新对话」先分到的编号;在它里面开始任务前一直算「新对话」,再点「新对话」还回到它。 */
    private var freshId: String? = null

    /** 草稿按什么存:新对话(还没编号或是 [freshId])都记在 [FRESH] 下,别的按对话编号。 */
    private fun draftKey(conversationId: String?) = if (conversationId == null || conversationId == freshId) FRESH else conversationId

    /** 读回上次存下的草稿之前不写盘(免得空表盖掉文件),分享进来的文件也等它(启动时会清掉没挂上的副本)。 */
    private val restored = kotlinx.coroutines.CompletableDeferred<Unit>()

    /** 现在该落盘的全部草稿:屏上这份加上收起来的那些;删掉的对话不存。 */
    private fun snapshot(saved: Map<String, ComposerDraft> = drafts.value, ui: ChatUi = _ui.value): Map<String, SavedDraft> =
        (saved + (draftKey(ui.conversationId) to ui.draft()))
            .filterKeys { it !in _deleted.value }
            .mapValues { it.value.saved() }.filterValues { !it.isEmpty }

    /** 把屏上这份草稿收起来(换对话之前调用)。 */
    private fun stowDraft() {
        val ui = _ui.value
        val key = draftKey(ui.conversationId)
        val d = ui.draft()
        drafts.update { if (d.hasContent) it + (key to d) else it - key }
    }

    /** 换到 [ui] 这个对话时把它收起来的草稿放回输入栏。 */
    private fun withDraft(ui: ChatUi): ChatUi {
        val key = draftKey(ui.conversationId)
        val d = drafts.value[key] ?: return ui
        drafts.update { it - key }
        return d.applyTo(ui)
    }

    /** 改 [key] 那份草稿:在屏上就改输入栏,收着就改收着的那份。 */
    private fun updateDraft(key: String, change: (ComposerDraft) -> ComposerDraft) {
        if (key in _deleted.value) return
        if (draftKey(_ui.value.conversationId) == key) _ui.update { change(it.draft()).applyTo(it) }
        else drafts.update { saved ->
            val d = change(saved[key] ?: ComposerDraft())
            if (d.hasContent) saved + (key to d) else saved - key
        }
    }

    /** 输入框里的字变了(打字、语音、预填)。 */
    fun input(text: String) {
        if (text == _ui.value.input) return
        _ui.update { it.copy(input = text, draftAt = clock()) }
    }

    /**
     * 点了新对话里的推荐任务:输入框空着(或就是这句)时填进去返回 true;已经写了别的,不覆盖,返回 false
     * (界面先问一句,用户确认了再调 [input])。
     */
    fun pickExample(text: String): Boolean {
        val now = _ui.value.input
        if (now.isNotBlank() && now != text) return false
        input(text)
        return true
    }

    /** 还没说过话、只有草稿的对话(不含「新对话」那一份):侧栏和历史记录里也列出来,点开接着写。 */
    val draftConversations: StateFlow<List<ConversationSummary>> = combine(drafts, _deleted, _ui) { saved, gone, ui ->
        // 屏上这个也算:它还没存进对话列表时,侧栏里照样有它这一行
        (saved + (draftKey(ui.conversationId) to ui.draft())).filter { (key, d) -> key != FRESH && key !in gone && (d.input.isNotBlank() || d.attachments.isNotEmpty()) }
            .entries.sortedByDescending { it.value.at }
            .map { (id, d) -> ConversationSummary(id, draftTitle(d), d.at) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private fun draftTitle(d: ComposerDraft) = ChatCopy.plainTitle(d.input).ifBlank { d.attachments.firstOrNull()?.name ?: tr(R.string.chat_new) }

    /** 对话列表前面补上只有草稿、还没存进列表的对话([draftConversations]);改过名的用改的名字。 */
    fun withDrafts(history: List<ConversationSummary>, drafts: List<ConversationSummary> = draftConversations.value): List<ConversationSummary> {
        val listed = history.map { it.id }.toSet()
        return drafts.filter { it.id !in listed }.map { d -> runCatching { store.title(d.id) }.getOrNull()?.let { d.copy(title = it) } ?: d } + history
    }

    /** 马上把草稿写盘(界面退到后台时);平时改动后稍等一下再写。 */
    fun flushDrafts() {
        if (!restored.isCompleted) return
        draftStore?.write(snapshot())
    }

    /** 启动时读回上次的草稿:用户此刻所在的对话有草稿就打开它;界面上已经有新内容的不拿旧的盖。 */
    private fun applyRestored(saved: Map<String, ComposerDraft>) {
        val ui = _ui.value
        val reopen = (store.currentChat() as? CurrentChat.Open)?.id?.takeIf { it in saved && it !in _deleted.value }
        if (reopen != null && ui.conversationId == null && ui.exchanges.isEmpty() && !ui.draft().hasContent && liveIndex < 0 && !busy()) {
            _ui.update { visitBody(it.copy(conversationId = reopen, exchanges = saved(reopen))) }
        }
        val onScreen = draftKey(_ui.value.conversationId)
        saved.forEach { (key, d) ->
            if (key == onScreen) {
                if (!_ui.value.draft().hasContent) _ui.update { d.applyTo(it) }
            } else drafts.update { if (key in it) it else it + (key to d) }
        }
    }

    private fun startDrafts() {
        val disk = draftStore
        if (disk == null) { restored.complete(Unit); return }
        scope.launch {
            val saved = try {
                withContext(io) {
                    disk.readAll().also { disk.cleanup() }.mapValues { it.value.toDraft(canRead) }.filterValues { it.hasContent }
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyMap() }
            applyRestored(saved)
            restored.complete(Unit)
            var held = uris(snapshot())
            combine(drafts, _ui) { d, ui -> snapshot(d, ui) }.distinctUntilChanged().collectLatest { snap ->
                delay(DRAFT_SAVE_MS)
                val ok = withContext(io) { disk.write(snap) }
                if (!ok) return@collectLatest
                // 不在任何草稿里了的附件:放掉留着的读权限(私有副本由存储自己删)
                val now = uris(snap)
                (held - now).takeIf { it.isNotEmpty() }?.let { dropAccess(it.toList()) }
                held = now
            }
        }
    }

    private fun uris(snap: Map<String, SavedDraft>) = snap.values.flatMap { d -> d.attachments.filter { it.local == null }.map { it.uri } }.toSet()
    /** 屏上这个对话排着的下一件(输入栏上方的排队条)。 */
    val queued: StateFlow<List<ai.xianhuang.agent.task.QueuedFollowUp>> = combine(
        followUps?.changes ?: MutableStateFlow(emptyList()), _ui.map { it.conversationId }.distinctUntilChanged(),
    ) { items, id -> items.filter { it.conversationId == id && !it.claimed } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** 最近一次分支复制工作区的结果(超过上限、目标已有 inbox 等);界面提示完调 [clearBranchCopy]。 */
    private val _branchCopy = MutableStateFlow<BranchCopyResult?>(null)
    val branchCopy: StateFlow<BranchCopyResult?> = _branchCopy.asStateFlow()

    /** 屏上这个对话以外、有任务在跑或排队的对话(顶部「另 n 个任务进行中」)。 */
    val otherRunning: StateFlow<List<String>> = combine(activeConversations, _ui.map { it.conversationId }.distinctUntilChanged()) { active, current ->
        active.filter { it != current }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /**
     * 并行时切走的、任务还在跑的对话:那一问一答(原话、标准、步骤、文件)和开没开过屏都留着,
     * 后台按它自己任务的状态接着更新步骤,切回来原样接上。任务结束时丢掉(那一轮由服务存进对话)。
     */
    private class Parked(val exchange: Exchange, val screenSeen: Boolean, val pipClosed: Boolean = false)
    private val parked = mutableMapOf<String, Parked>()
    private val parkedJobs = mutableMapOf<String, Job>()

    /** 把屏上这个对话正在跟的那一问一答停到一边(换到别的对话之前调用)。 */
    private fun parkLive() {
        val ui = _ui.value
        val id = ui.conversationId ?: return
        val live = ui.exchanges.getOrNull(liveIndex) ?: return
        if (!live.status.active() || id !in activeConversations.value) return
        parked[id] = Parked(live, screenSeen, pipClosed)
        parkedJobs.remove(id)?.cancel()
        val flow = runState(id) ?: return
        parkedJobs[id] = scope.launch {
            flow.collect { s ->
                if (!s.active()) {
                    if (s != TaskState.Idle) { parked.remove(id); parkedJobs.remove(id)?.cancel() }
                    return@collect
                }
                parked[id]?.let { p -> parked[id] = Parked(reduce(p.exchange, s, appLabel, toolLabels), p.screenSeen, p.pipClosed) }
            }
        }
    }

    private fun unpark(id: String): Parked? {
        parkedJobs.remove(id)?.cancel()
        return parked.remove(id)
    }

    /** 开关在没有任务时重读,开始任务、换对话时也重读([refreshParallel]):这里在跟的任务中途改开关不改这一轮的行为。 */
    private var parallelOn = parallelFlag()
    private fun parallel(): Boolean {
        if (liveIndex < 0 && activeConversations.value.isEmpty()) parallelOn = parallelFlag()
        return parallelOn
    }

    /**
     * 开始任务、换对话时重读开关(这个界面没在跟任务时):设置里刚改的开关不用重建界面就生效,
     * 和服务每次开始任务时重读一致。别的对话的任务照旧跑,它们在服务里按各自开始时的开关。
     */
    private fun refreshParallel() {
        if (liveIndex < 0) parallelOn = parallelFlag()
    }

    /** 正在跟踪的任务在 exchanges 里的位置;-1 表示没有。 */
    private var liveIndex = -1
    private var lingerJob: Job? = null
    /** 排在服务收尾后面、还没交给服务的开始;在这期间点停止就直接作废它。 */
    private var pendingStart: Job? = null
    /** 正在跟踪的任务开过屏;一旦开过,到任务结束(含完成后停留的那几秒)都显示画中画。 */
    private var screenSeen = false
    /** 用户把正在跟踪的这个任务的小画面关掉了(换任务时清掉,见 [PipUi.closed])。 */
    private var pipClosed = false
    private val bodyReadVersion = java.util.concurrent.atomic.AtomicLong()
    private data class BodyScope(val owner: String?, val conversationId: String?)
    private var bodyVisit = 0L
    private var bodyScope = BodyScope(store.bodyOwner(), _ui.value.conversationId)
    private val pendingBodyHides = mutableMapOf<BodyScope, Set<String>>()

    /** 在导航写入UI的同一调用栈中换代，包括同id重开及被StateFlow合并的ABA。 */
    private fun visitBody(ui: ChatUi): ChatUi {
        bodyVisit++
        bodyReadVersion.incrementAndGet()
        val next = BodyScope(store.bodyOwner(), ui.conversationId)
        val changed = next != bodyScope
        bodyScope = next
        pendingBodyHides.keys.removeAll { it.owner != next.owner }
        val messages = if (changed) next.conversationId?.let(store::bodyMessages).orEmpty() else ui.bodyMessages
        val hidden = if (changed) next.conversationId?.let(store::hiddenBodyIds).orEmpty() else ui.hiddenBodyIds
        return ui.copy(bodyMessages = messages, hiddenBodyIds = hidden + pendingBodyHides[next].orEmpty())
    }

    init {
        // 屏上换到哪个对话就读一次它存下的表情(新开、切换、从历史打开都走这里)
        scope.launch { _ui.map { it.conversationId }.distinctUntilChanged().collect { id -> id?.let { runCatching { reactions.ensure(it) } } } }
        // 开关关着时也按状态带的对话认:别的对话的任务(悬浮胶囊、定时任务开始的)不接到屏上这个对话里
        scope.launch { taskState.collect { s -> if (!parallel()) shownTask.value?.let { onShown(it.first, s) } ?: onState(s) } }
        scope.launch { shownTask.collect { t -> if (t != null && parallel()) onShown(t.first, t.second) } }
        // 退出登录或换账号后屏上还是上一个账号的对话:回到新对话页,不再显示它
        scope.launch {
            store.current.collect {
                val id = _ui.value.conversationId ?: return@collect
                if (!store.visible(id) && !busy()) openFresh(useFreshDraft = true)
            }
        }
        // 不论是谁存进屏上这个对话的(悬浮胶囊、定时任务、这里),都按存下的那份补上
        scope.launch {
            store.changes.collect { id ->
                if (id == _ui.value.conversationId) {
                    // 任务跑着时每存一轮就来一次:整份对话 JSON 在后台读、解析,回主线程只做合并(移植 Mika 5f3191899)
                    val records = withContext(io) { savedRecords(id) }
                    if (id == _ui.value.conversationId) syncSaved(id, saved(records))
                }
                // 删掉的对话又有人往里存了:重新列出来
                if (id in _deleted.value && id !in deleting && store.turns(id).isNotEmpty()) _deleted.update { it - id }
            }
        }
        // 并行时只收屏上这个对话的任务的接管进度
        scope.launch {
            takeoverStage.collect { s -> if (ownTask()) _ui.update { it.copy(takeoverStage = s) } }
        }
        // 只认任务进行中新列出的标准:订阅时的旧值可能是上一个任务的
        // 有没有屏和状态一样是每个任务各自的:并行时只收屏上这个对话的任务的
        scope.launch { screenOpen.collect { if (it && ownTask()) onScreenOpened() } }
        scope.launch { sandboxReady.collect { r -> _ui.update { it.copy(attachEnabled = r) } } }
        scope.launch { sharedFiles.collect { if (ownTask()) onSharedFiles(it) } }
        scope.launch { runNotes.collect { notes -> _ui.update { ui -> ui.copy(exchanges = ui.exchanges.map { withNotes(it, notes) }) } } }
        scope.launch { activities.collect { if (ownTask()) onActivities(it) } }
        scope.launch { eta.collect { if (ownTask()) onEta(it) } }
        scope.launch { steers.collect { if (ownTask()) onSteers(it) } }
        scope.launch {
            interactions.collect { list ->
                if (!ownTask()) return@collect
                _ui.update { ui ->
                    val li = liveIndex
                    if (li < 0 || li >= ui.exchanges.size) ui
                    else ui.copy(exchanges = ui.exchanges.toMutableList().also { it[li] = it[li].copy(interactions = list) })
                }
            }
        }
        scope.launch {
            replies.collect { list ->
                if (!ownTask()) return@collect
                _ui.update { ui ->
                    val li = liveIndex
                    if (li < 0 || li >= ui.exchanges.size || ui.exchanges[li].replies == list) ui
                    else ui.copy(exchanges = ui.exchanges.toMutableList().also { it[li] = it[li].copy(replies = list) })
                }
            }
        }
        scope.launch {
            safety.collect { s ->
                if (!ownTask()) return@collect
                _ui.update { ui ->
                    val li = liveIndex
                    if (li < 0 || li >= ui.exchanges.size || ui.exchanges[li].safety == s) ui
                    else ui.copy(exchanges = ui.exchanges.toMutableList().also { it[li] = it[li].copy(safety = s) })
                }
            }
        }
        // 任务登记进任务列表(原话可以取了)可能晚于它的第一个状态:那时接上的那一问一答补上原话
        scope.launch { activeConversations.collect { fillGoal() } }
        scope.launch { summarizing.collect { set -> _ui.update { ui -> ui.copy(exchanges = ui.exchanges.map { withSummarizing(it, set) }) } } }
        scope.launch {
            _ui.map { it.conversationId to it.bodyMessages.isEmpty() }.distinctUntilChanged().collect { (id, _) -> refreshBody(id) }
        }
        scope.launch {
            store.changes.collect { id -> if (id == _ui.value.conversationId) refreshBody(id) }
        }
        // 等着定位的那条可能随实时正文、刷新一起到(0.6.17)
        scope.launch {
            _ui.map { Triple(it.conversationId, it.bodyMessages, it.hiddenBodyIds) }.distinctUntilChanged().collect { settleFocus(loaded = false) }
        }
        startDrafts()
    }

    private suspend fun refreshBody(id: String?) {
        val key = BodyScope(store.bodyOwner(), id)
        if (key != bodyScope || id != _ui.value.conversationId) return
        val visit = bodyVisit
        val version = bodyReadVersion.incrementAndGet()
        val (messages, hidden) = if (id == null) emptyList<ai.xianhuang.agent.chat.BodyMessage>() to emptySet<String>()
        else withContext(io) { store.bodyMessages(id) to store.hiddenBodyIds(id) }
        var applied = false
        _ui.update {
            if (bodyVisit == visit && bodyScope == key && store.bodyOwner() == key.owner &&
                it.conversationId == id && bodyReadVersion.get() == version && (id == null || store.visible(id))) {
                applied = true
                val pending = pendingBodyHides[key].orEmpty() - hidden
                if (pending.isEmpty()) pendingBodyHides.remove(key) else pendingBodyHides[key] = pending
                it.copy(bodyMessages = messages, hiddenBodyIds = hidden + pending)
            } else it
        }
        // 只认最新这次读到的正文:被后来的读取作废的旧结果不能拿来判「读完了还找不到」(0.7.2.1)
        if (applied && _ui.value.conversationId == id && bodyVisit == visit) settleFocus(loaded = true)
    }

    fun bodyTurnIndex(eventId: String): Int? {
        val ui = _ui.value
        val id = ui.conversationId ?: return null
        val message = ui.bodyMessages.firstOrNull { it.eventId == eventId } ?: return null
        val turn = store.turns(id, includeRunning = true).firstOrNull { it.runKey == message.runId || (it.runKey == null && it.runId == message.runId) } ?: return null
        return ui.exchanges.indexOfFirst { ex ->
            if (turn.runId != null) ex.runId == turn.runId else ex.startedAt == turn.at && ex.goal == (turn.systemNote ?: turn.userText)
        }.takeIf { it >= 0 }
    }

    fun bodyActionKey(key: String): String {
        if (!key.startsWith("body-")) return key
        val eventId = key.removePrefix("body-")
        val index = bodyTurnIndex(eventId) ?: return key
        val message = _ui.value.bodyMessages.firstOrNull { it.eventId == eventId } ?: return key
        return if (message.author == "user" && eventId.endsWith(":user")) "u$index"
        else if (message.kind == "result" || eventId.endsWith(":result")) "r$index" else key
    }

    fun hideBody(eventId: String) {
        val id = _ui.value.conversationId ?: return
        val key = BodyScope(store.bodyOwner(), id)
        if (key != bodyScope || !store.visible(id)) return
        pendingBodyHides[key] = pendingBodyHides[key].orEmpty() + eventId
        _ui.update { it.copy(hiddenBodyIds = it.hiddenBodyIds + eventId) }
        scope.launch {
            withContext(io) { store.hideBodyForOwner(id, eventId, key.owner) }
            if (store.bodyOwner() == key.owner) refreshBody(id)
        }
    }

    /** 停止的那一轮:交代还在写时标上「正在整理」;写好了、写不成就去掉。 */
    private fun withSummarizing(ex: Exchange, set: Set<String> = summarizing.value): Exchange {
        val st = ex.status as? ExchangeStatus.Cancelled ?: return ex
        val on = st.summary == null && ex.runId != null && ex.runId in set
        return if (st.summarizing == on) ex else ex.copy(status = st.copy(summarizing = on))
    }

    private fun onEta(view: ai.xianhuang.agent.core.eta.EtaView?) = _ui.update { ui ->
        val ex = ui.exchanges.getOrNull(liveIndex)
        if (ex == null || ex.eta == view) ui
        else ui.copy(exchanges = ui.exchanges.toMutableList().also { it[liveIndex] = ex.copy(eta = view) })
    }

    private fun onActivities(list: List<RunEvent.Activity>) {
        if (liveIndex < 0) return
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            if (liveIndex in exchanges.indices) {
                val ex = exchanges[liveIndex].copy(activities = list)
                val (steps, actions) = stepsOf(ex, toolLabels, appLabel)
                exchanges[liveIndex] = ex.copy(steps = steps, stepActions = actions)
            }
            ui.copy(exchanges = exchanges)
        }
    }

    /**
     * 插话的去向按编号改到它所在的那一问一答上(任务收尾后它可能已经不是在跟的那条)。
     * 别处(悬浮胶囊)插给正在跟的任务的话,这里还没有的,挂到正在跟的那一问一答下面。
     */
    private fun onSteers(list: List<SteerNote>) {
        val byId = list.associateBy { it.id }
        _ui.update { ui ->
            val shown = ui.exchanges.flatMap { ex -> ex.steers.map { it.id } }.toSet()
            val added = list.filter { it.id !in shown }
            ui.copy(exchanges = ui.exchanges.mapIndexed { i, ex ->
                val updated = if (ex.steers.none { it.id in byId }) ex
                    else ex.copy(steers = ex.steers.map { n -> byId[n.id]?.let { n.copy(state = it.state, interrupted = it.interrupted ?: n.interrupted, finished = it.finished ?: n.finished) } ?: n })
                if (i == liveIndex && added.isNotEmpty() && ex.status.active()) updated.copy(steers = updated.steers + added) else updated
            })
        }
    }

    /** 服务对外的那几项(接管进度、有没有屏、导出的文件)此刻是不是屏上这个对话的任务的:并行时看显示中的是谁。 */
    private fun ownTask() = !parallel() || shownTask.value?.first == _ui.value.conversationId

    private fun withNotes(ex: Exchange, notes: Map<String, RunNotes>): Exchange {
        val n = ex.runId?.let(notes::get) ?: return ex
        return ex.copy(memoryNotes = n.memoryNotes, usedMemory = n.usedMemory, skillNotes = n.skillNotes)
    }

    /** 提示这一行的文字,内容从此刻的记忆里取;那条已经删掉时写「一条已删除的记忆」。 */
    fun noteText(note: MemoryNote): String = note.text(memoryItems.value.find { it.id == note.memoryId })

    /** 撤销这条记忆改动;令牌已失效(重启过)时只把「撤销」去掉。 */
    fun undoNote(runId: String, note: MemoryNote) {
        val token = note.undoToken ?: return
        scope.launch {
            val ok = learning?.undo(token) ?: false
            editNotes(runId) { ex -> ex.copy(memoryNotes = if (ok) ex.memoryNotes - note else ex.memoryNotes.map { if (it == note) it.copy(undoToken = null) else it }) }
        }
    }

    /** 做法:「好」批准。 */
    fun approveNote(runId: String, note: MemoryNote) {
        val id = note.pendingId ?: return
        scope.launch {
            learning?.approve(id)
            editNotes(runId) { ex -> ex.copy(memoryNotes = ex.memoryNotes - note) }
        }
    }

    /** 做法:「不要」撤销这次新增;令牌没了就直接删掉那条。 */
    fun rejectNote(runId: String, note: MemoryNote) {
        scope.launch {
            val undone = note.undoToken?.let { learning?.undo(it) } ?: false
            if (!undone) note.pendingId?.let { learning?.forget(it) }
            editNotes(runId) { ex -> ex.copy(memoryNotes = ex.memoryNotes - note) }
        }
    }

    /** 「用到 n 条记忆」点开时的内容;已删掉的不列。 */
    fun usedMemoryTexts(ids: List<String>): List<String> {
        val byId = memoryItems.value.associateBy { it.id }
        return ids.mapNotNull { byId[it]?.content }
    }

    fun viewSkill(note: SkillNote) { note.draftId?.let { learning?.viewSkill(it) } }

    fun restoreSkill(runId: String, note: SkillNote) {
        val name = note.suspended ?: return
        scope.launch {
            learning?.restoreSkill(name)
            editNotes(runId) { ex -> ex.copy(skillNotes = ex.skillNotes - note) }
        }
    }

    fun deleteSkill(runId: String, note: SkillNote) {
        val name = note.suspended ?: return
        scope.launch {
            learning?.deleteSkill(name)
            editNotes(runId) { ex -> ex.copy(skillNotes = ex.skillNotes - note) }
        }
    }

    private suspend fun editNotes(runId: String, change: (Exchange) -> Exchange) {
        var saved: Exchange? = null
        _ui.update { ui ->
            ui.copy(exchanges = ui.exchanges.map { if (it.runId == runId) change(it).also { e -> saved = e } else it })
        }
        val ex = saved ?: return
        val conversation = _ui.value.conversationId ?: return
        learning?.save(RunNotes(conversation, runId, ex.memoryNotes, ex.usedMemory, ex.skillNotes))
    }

    private fun onSharedFiles(files: List<SharedFile>) {
        if (liveIndex < 0) return
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            if (liveIndex in exchanges.indices) exchanges[liveIndex] = exchanges[liveIndex].copy(files = files)
            ui.copy(exchanges = exchanges)
        }
    }

    private fun canAttach(ui: ChatUi) = ui.attachEnabled && ui.composer == ComposerMode.Idle && !ui.importing

    /** 从相机、相册、文件选择器拿到的文件:没有任务在跑、沙箱就绪时才收;读出名字和大小后挂在输入框上方,随下一句话发出去。 */
    fun attach(uris: List<String>) {
        if (uris.isEmpty() || !canAttach(_ui.value)) return
        // 记下是哪个对话的输入栏:读名字期间换了对话,也挂回原来那个对话的草稿
        val key = draftKey(_ui.value.conversationId)
        keepAccess(uris)
        scope.launch {
            val items = try { describeAttachments(uris) } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
            addAttachments(key, items, emptyList())
        }
    }

    /** 挂到 [key] 那份草稿上;没挂上的(满了、那个对话此刻收不了附件)放掉读权限。 */
    private fun addAttachments(key: String, items: List<PendingAttachment>, rejected: List<String>) {
        var added = emptyList<PendingAttachment>()
        val onScreen = draftKey(_ui.value.conversationId) == key
        if (key !in _deleted.value && (!onScreen || canAttach(_ui.value))) updateDraft(key) { d ->
            val (all, dropped) = AttachTray.add(d.attachments, items)
            added = all
            d.copy(attachments = all, overLimit = dropped, rejected = rejected, at = clock())
        }
        val unused = items.filter { i -> added.none { it.uri == i.uri } }
        unused.filter { it.local == null }.map { it.uri }.takeIf { it.isNotEmpty() }?.let(dropAccess)
    }

    /** 面板里最近的照片点一下:选上或取消;已经满了返回 false。 */
    fun toggleAttachment(item: PendingAttachment): Boolean {
        val ui = _ui.value
        if (!canAttach(ui)) return true
        val t = AttachTray.toggle(ui.attachments, item)
        _ui.update { it.copy(attachments = t.items, draftAt = clock()) }
        return !t.full
    }

    fun removeAttachment(uri: String) = _ui.update { ui -> ui.copy(attachments = ui.attachments.filterNot { it.uri == uri }, draftAt = clock()) }

    fun dismissRejected() = _ui.update { it.copy(rejectedAttachments = emptyList(), overLimit = 0) }

    private fun onScreenOpened() {
        if (liveIndex < 0 || screenSeen) return
        screenSeen = true
        _ui.update { ui ->
            val live = ui.exchanges.getOrNull(liveIndex)
            if (live != null && live.status.active()) ui.copy(pip = gated(ui.pip.copy(visible = true))) else ui
        }
    }

    /**
     * 小画面什么时候给:屏得开过(其余字段照算,开屏那一刻直接用)。用户关掉了这个任务的小画面时只留小按钮,
     * 也不再自动展开(接管开始时同样不弹开,要你处理的事在对话卡片里,小按钮变橙色)。
     */
    private fun gated(p: PipUi) = when {
        !screenSeen -> p.copy(visible = false, expanded = false, closed = false)
        pipClosed -> p.copy(expanded = false, closed = true)
        else -> p.copy(closed = false)
    }


    /** 长按消息选了「引用」:引的内容放到输入框上方,随下一句话发出去(新任务、插话、回答都带)。空的不引。 */
    fun quote(from: QuoteMessage.From, text: String) {
        val t = text.trim()
        if (t.isNotEmpty()) _ui.update { it.copy(quote = QuoteMessage.Quote(from, t), draftAt = clock()) }
    }

    fun clearQuote() = _ui.update { it.copy(quote = null, draftAt = clock()) }

    /**
     * 发送输入框里的话;有引用时引用写在话的前面(见 [QuoteMessage])。返回 false 表示没发出去(条件不满足,或任务在跑)。
     * 发出去后这一句从输入框和草稿里清掉([text] 和输入框不是同一句时,比如卡片上的「重试」,输入框不动);
     * 带附件的等附件收下、任务真的开始才清,没开始就留在草稿里。
     */
    /**
     * 决策卡「其他」里写的字(0.6.16 B6):它就是这张卡的回答。仍先分流(可能是一件新事),但判成「补充」时也按回答交,
     * 不当插话:当插话时提问还挂着,卡上同样的字和「提交决定」还能点,再点一次就又发一遍「收到补充」。
     */
    fun sendFromCard(text: String, check: Prerequisites.Check): Boolean {
        cardAnswer = true
        try { return send(text, check) } finally { cardAnswer = false }
    }
    private var cardAnswer = false

    fun send(text: String, check: Prerequisites.Check): Boolean {
        refreshParallel()
        val ui = _ui.value
        if (ui.importing) return false
        val withFiles = ui.composer == ComposerMode.Idle && ui.attachments.isNotEmpty()
        val sent = sendQuoted(text.trim(), ui, check)
        if (sent && !withFiles) _ui.update { it.copy(input = if (it.input == text) "" else it.input, quote = null) }
        return sent
    }

    private fun sendQuoted(words: String, ui: ChatUi, check: Prerequisites.Check): Boolean {
        // 附件只跟新任务走;回答问题时不带
        if (ui.composer == ComposerMode.Idle && ui.attachments.isNotEmpty()) return sendWithAttachments(QuoteMessage.compose(ui.quote, words), ui.attachments, check, ui.input, words)
        // 只有引用、没写话时不发
        if (words.isEmpty()) return false
        val goal = QuoteMessage.compose(ui.quote, words)
        when (ui.composer) {
            ComposerMode.Answer -> {
                val liveInput = ui.exchanges.getOrNull(liveIndex)?.status as? ExchangeStatus.NeedsInput
                val plain = ChatCopy.plainTitle(goal)
                // 应用访问禁用 / 未授权卡只认预设选项;在底部输入框发非选项自由文字时按插话(steer)送进任务收件箱并唤醒等待中的卡片,
                // 避免落进 answer() 后被 blockedAppConfirm 静默丢弃成 no_answer(APP-8)。
                if (!cardAnswer && liveInput != null && isBlockedAppCard(liveInput.options) &&
                    liveInput.options?.any { it.trim() == plain } != true) {
                    return steer(goal, check).also { if (it) react(_ui.value.conversationId, words) }
                }
                if (routeFirst(goal, ui, check)) return true.also { react(ui.conversationId, words) }
                act({ actions.answer(goal) }) { actions.answerIn(it, goal) }
                react(ui.conversationId, words)
                return true
            }
            ComposerMode.Busy -> {
                if (routeFirst(goal, ui, check)) return true.also { react(ui.conversationId, words) }
                return steer(goal, check).also { if (it) react(_ui.value.conversationId, words) }
            }
            ComposerMode.Idle -> Unit
        }
        if (!check.canStartTask) {
            _ui.update { it.copy(blocked = check.blockers) }
            return false
        }
        val id = ui.conversationId ?: store.newConversation()
        begin(goal, id)
        react(id, words)
        return true
    }

    /** 用户自己说的一句话发出去了:交给 [reactions] 在后台点个表情(只用写的字;不等、不进任务)。 */
    private fun react(conversationId: String?, words: String) {
        val id = conversationId ?: return
        if (words.isBlank()) return
        runCatching { reactions.react(id, words) }
    }

    /**
     * 带着附件开新任务:先把附件复制进对话工作区的 inbox/(期间输入框上方显示正在添加),
     * 全部复制成功后,把每个附件写成一行「附件:<路径>(<大小>)」接在话后面开始任务。有附件没收下时保留草稿并列出失败项,由用户重试或移除后再发送。
     * 复制期间换了对话或开始了别的任务就不发了(复制进去的文件留在原对话的工作区里),输入的字和附件留在那个对话的草稿里。
     */
    private fun sendWithAttachments(text: String, items: List<PendingAttachment>, check: Prerequisites.Check, typed: String, words: String = ""): Boolean {
        if (!check.canStartTask) {
            _ui.update { it.copy(blocked = check.blockers) }
            return false
        }
        val id = _ui.value.conversationId ?: store.newConversation()
        _ui.update { visitBody(it.copy(conversationId = id, importing = true, rejectedAttachments = emptyList(), overLimit = 0)) }
        val key = draftKey(id)
        val quote = _ui.value.quote
        scope.launch {
            val r = try { importAttachments(id, items.map { it.uri }) } catch (e: CancellationException) { throw e } catch (e: Exception) { ImportResult(emptyList(), items.map { it.name }) }
            // 有附件没收下:不发,话和附件都留在草稿里,列出失败项,由用户重试或移除后再发(移植上游 8058ca9af)
            if (r.rejected.isNotEmpty()) {
                updateDraft(key) { it.copy(importing = false, rejected = r.rejected) }
                return@launch
            }
            val goal = withAttachments(text, r.added)
            if (goal.isEmpty()) updateDraft(key) { it.copy(importing = false, attachments = emptyList(), rejected = r.rejected) }
            else updateDraft(key) { it.copy(importing = false, rejected = r.rejected) }
            val now = _ui.value
            if (goal.isEmpty() || now.conversationId != id || now.composer != ComposerMode.Idle || id in _deleted.value) return@launch
            begin(goal, id)
            react(id, words)
            _ui.update { it.copy(input = if (it.input == typed) "" else it.input, quote = if (it.quote == quote) null else it.quote) }
        }
        return true
    }

    /** 在对话 [id] 里开始新任务 [goal]:界面上加一问一答,交给服务(并行关着、服务还忙时排在它收尾后面)。 */
    /**
     * 广场上点「用这个」之后发进对话的路书卡片消息(0.7.2):在当前空对话或新对话里开一轮,晃儿立即按卡片开始做,没有填空页。
     * [card] 是「用这个」回包里的整张卡,[useId] 是使用号。卡片不能执行(失败卡、版本不认得)、正在忙或前置条件不满足时不发,返回 false。
     * 气泡怎么画由界面线程做(读 Turn.card)。
     */
    fun sendCard(card: ai.xianhuang.agent.core.lushu.LushuCard, useId: String, check: Prerequisites.Check): Boolean {
        refreshParallel()
        val ui = _ui.value
        if (!card.runnable || ui.composer != ComposerMode.Idle) return false
        if (!check.canStartTask) {
            _ui.update { it.copy(blocked = check.blockers) }
            return false
        }
        val goal = ai.xianhuang.agent.core.lushu.CardRun.goal(card).ifBlank { return false }
        val id = ui.conversationId?.takeIf { ui.exchanges.isEmpty() } ?: store.newConversation()
        pendingCard = ai.xianhuang.agent.core.lushu.LushuCard.encode(card) to useId
        try { begin(goal, id) } finally { pendingCard = null }
        return true
    }
    /** [sendCard] 交给 [begin] 的卡片(快照 JSON、使用号);别的时候为 null。 */
    private var pendingCard: Pair<String, String>? = null

    private fun begin(goal: String, id: String) {
        lingerJob?.cancel()
        // 新对话里开始了任务:它不再是「新对话」,之后的草稿按它自己的编号存
        if (id == freshId) freshId = null
        // 这个对话的编号定下来了:胶囊之后接着它(新开的对话到这一刻才有编号)
        markCurrent(CurrentChat.Open(id))
        // 上一个任务收尾时先撤屏再报结束,这里读到的就是新任务开始前的样子;
        // 并行时那是别的对话的任务的屏,新任务还没有屏
        // 新消息开始时不能继承上一次运行的屏；真正建好本次的屏后由 screenOpen 打开小窗。
        screenSeen = false
        pipClosed = false
        // 新对话的第一句:先把新对话默认人格绑上,任务开局才读得到;已有的对话(含旧版本留下、没绑过的)不动,照旧是默认晃儿
        if (_ui.value.exchanges.isEmpty() && store.persona(id) == null) newChatPersona()?.let { store.setPersona(id, it) }
        val startCard = pendingCard?.first?.let(ai.xianhuang.agent.core.lushu.LushuCard::parse)
        _ui.update {
            liveIndex = it.exchanges.size
            visitBody(it.copy(
                conversationId = id,
                exchanges = it.exchanges + Exchange(goal, emptyList(), ExchangeStatus.Working, live = true, startedAt = clock(),
                    lushuCard = startCard),
                blocked = null,
                attachments = emptyList(),
                pip = gated(PipUi(visible = true)),
                composer = ComposerMode.Busy,
            ))
        }
        val cardStart = pendingCard
        fun startNow() { if (cardStart != null) actions.startCard(goal, id, cardStart.first, cardStart.second) else actions.start(goal, id) }
        // 并行时服务忙着(别的对话的任务在跑)也直接交给它
        if (serviceBusy.value && !parallel()) {
            // 等着的这段时间说清楚在等什么,不让它看着像卡住了;交给服务后由任务自己的状态接着写
            _ui.update { ui ->
                val exchanges = ui.exchanges.toMutableList()
                exchanges[liveIndex] = exchanges[liveIndex].copy(line = tr(R.string.chat_wait_previous_task))
                ui.copy(exchanges = exchanges)
            }
            // 交过去时别处(定时、电脑)可能刚好先开始了一个:服务把它排在那个后面,不丢
            pendingStart = scope.launch {
                serviceBusy.first { !it }
                pendingStart = null
                startNow()
                // 等着期间插的话:原话的任务先开始,再交给它
                held.toList().also { held.clear() }.forEach { n -> actions.steer(id, n.id, n.text) }
            }
        } else {
            startNow()
        }
    }

    /**
     * 任务在跑时发的话:挂在正在跟的那一问一答下面,交给这个任务;它的去向由服务报回来([steers])。
     * 它可能成为下一件事,所以和开新任务过同一道检查。任务还没交给服务([pendingStart])时先留着,开始之后再发。
     */
    private fun steer(text: String, check: Prerequisites.Check): Boolean {
        val id = _ui.value.conversationId ?: return false
        if (liveIndex !in _ui.value.exchanges.indices) return false
        if (!check.canStartTask) {
            _ui.update { it.copy(blocked = check.blockers) }
            return false
        }
        val note = SteerNote(java.util.UUID.randomUUID().toString(), text, SteerState.Pending)
        val live = _ui.value.exchanges[liveIndex]
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            exchanges[liveIndex] = exchanges[liveIndex].let { it.copy(steers = it.steers + note) }
            ui.copy(exchanges = exchanges)
        }
        deliverSteer(id, note)
        return true
    }

    // ---------- 分流:回答、补充当前任务,还是一件新事 ----------

    /**
     * 任务还开着(在跑、在问你、等你处理)时打的字,交给任务之前先请轻量模型分一下流([routeMessage],最多等 [ROUTE_MS])。
     * 返回 true:这句话由这里接手(判断期间挂在这一轮下面,和插话一样能撤回);false:照原来的做法(回答或插话)。
     * 不分流的:没配分流、太短(好的、继续)、带引用、和某个选项一字不差(就是选它)、任务还没交给服务、开不了新任务。
     * 决策卡上选中选项后点「提交决定」走 [answer],不经过这里;卡上「其他」写的字走 [send],和底部输入框一样。
     */
    private fun routeFirst(text: String, ui: ChatUi, check: Prerequisites.Check): Boolean {
        val router = routeMessage ?: return false
        val id = ui.conversationId ?: return false
        val live = ui.exchanges.getOrNull(liveIndex) ?: return false
        if (!live.status.active() || pendingStart?.isActive == true || !check.canStartTask) return false
        val plain = ChatCopy.plainTitle(text)
        if (plain.length < MIN_CLASSIFY || QuoteMessage.parse(text).quote != null) return false
        val (question, options) = asked(live.status)
        if (options?.any { it.trim() == plain } == true) return false
        val note = SteerNote(java.util.UUID.randomUUID().toString(), text, SteerState.Pending)
        addSteerNote(note)
        val liveRun = live.runId
        val fromCard = cardAnswer
        scope.launch {
            val route = withTimeoutOrNull(ROUTE_MS) {
                try { router(id, live.goal, question, options, text) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            }
            val now = _ui.value.exchanges.getOrNull(liveIndex)
            val still = _ui.value.conversationId == id && now != null && now.status.active() && (liveRun == null || now.runId == null || now.runId == liveRun)
            when {
                // 任务在等的时候已经收尾了:照插话交给服务,它会排成这个对话的下一件事
                !still -> deliverSteer(id, note)
                // 等分流期间切到了应用访问禁用/未授权卡:非选项文字一律走插话,不交给 answer() 吞掉(APP-8)
                !fromCard && (now!!.status as? ExchangeStatus.NeedsInput)?.let { isBlockedAppCard(it.options) } == true -> deliverSteer(id, note)
                // 先问卡(含「单个任务询问」卡、付款卡,confirm=true)挂着时判成新事:走插话(steer + supersedeInput)而不是 answer(),
                // 既不把无关的新话错记成权限卡的已选回答,又立刻顶掉等待让 CardReplyJudge 与主循环继续推进(APP-8)
                route == MessageRoute.New && !fromCard && (now!!.status as? ExchangeStatus.NeedsInput)?.confirm == true -> deliverSteer(id, note, separate = true)
                // 判成新事(U-3):不自动停掉当前任务、也不静默排队,原话按插话交给当前任务的模型,由它判断怎么办
                // (另起一件事时任务在等用户的,模型先问用户一次再停,见 capabilities/general.md)。
                // 提问卡挂着时(0.7.3.7 D1,R2-03):不再按这张卡的回答交(问「想记什么」时插问天气,天气被记成了备忘),
                // 照插话交并告诉模型「分流认为这是另一件事、那一问还没答」,模型先回应这句、再回到那一问
                route == MessageRoute.New && now!!.status is ExchangeStatus.NeedsInput && !fromCard -> deliverSteer(id, note, aside = true)
                route == MessageRoute.New -> deliverSteer(id, note, separate = true)
                // 提问卡挂着时说的是补充当前任务(「顺便看看飞行模式」):照插话交给任务,提问卡继续等回答(0.6.14 S3 ③)
                // 卡上「其他」写的是对这张卡的回答:补充也按回答交,卡随之变只读,不会再交第二遍(0.6.16 B6)
                route == MessageRoute.Amend && now!!.status is ExchangeStatus.NeedsInput && !fromCard -> deliverSteer(id, note)
                // 回答、判断不了:照原来的做法;还在问你就当回答,否则当插话(停着等你时任务也会把它当回答)。
                // 判断不了(超时、出错、没把握)时照回答交(护栏:正常答卡不被当成插话),同时如实告诉模型分流没结论(0.7.3.7 D1)
                now!!.status is ExchangeStatus.NeedsInput -> {
                    removeSteerNote(note.id)
                    if (route == null && !fromCard) act({ actions.answerUnsure(text) }) { actions.answerUnsureIn(it, text) }
                    else act({ actions.answer(text) }) { actions.answerIn(it, text) }
                }
                else -> deliverSteer(id, note)
            }
        }
        return true
    }

    private fun addSteerNote(note: SteerNote) = _ui.update { ui ->
        if (liveIndex !in ui.exchanges.indices) return@update ui
        val exchanges = ui.exchanges.toMutableList()
        exchanges[liveIndex] = exchanges[liveIndex].let { it.copy(steers = it.steers + note) }
        ui.copy(exchanges = exchanges)
    }

    /** 当前等待的输入卡是不是应用访问禁用 / 尚未授权卡(只认预设按钮,非选项输入走插话)。 */
    private fun isBlockedAppCard(options: List<String>?): Boolean {
        if (options.isNullOrEmpty()) return false
        return runCatching {
            AskFirstChoiceCopy.isBlockedAppAsk(
                options,
                tr(R.string.appaccess_ask_allow),
                tr(R.string.appaccess_ask_decline),
                tr(R.string.appaccess_ask_allow_one),
                tr(R.string.appaccess_ask_allow_all),
                tr(R.string.appaccess_ask_cancel),
            )
        }.getOrDefault(false)
    }

    /** 正在问的话和选项;没在问为 (等什么, null)。 */
    private fun asked(status: ExchangeStatus): Pair<String?, List<String>?> = when (status) {
        is ExchangeStatus.NeedsInput -> status.prompt to status.options
        is ExchangeStatus.NeedsTakeover -> status.message.ifBlank { status.reason } to null
        is ExchangeStatus.NeedsConfirmation -> status.title to null
        is ExchangeStatus.Paused -> status.why to null
        else -> null to null
    }

    /** 任务停着等用户:问你、要你处理(含人机验证)、要你同意、暂停等你点继续。锁屏和排队不算。 */
    private fun waitsForUser(status: ExchangeStatus) = status is ExchangeStatus.NeedsInput || status is ExchangeStatus.NeedsTakeover ||
        status is ExchangeStatus.NeedsConfirmation || status is ExchangeStatus.Paused

    /**
     * 任务正常在跑时来了一件新事:默认排到当前任务之后(和「排到下一件」同一个队列,排队条上照样能改成引导、编辑、取消),
     * 同时在对话里问一句要不要停掉当前的去做它([ChatUi.switchAsk])。没有队列时照插话交给任务。
     */
    private fun offerSwitch(id: String, note: SteerNote) {
        val q = followUps ?: return deliverSteer(id, note)
        val item = ai.xianhuang.agent.task.QueuedFollowUp(note.id, id, note.text, clock(), ai.xianhuang.agent.task.QueuedSource.Explicit)
        if (!q.add(item)) return deliverSteer(id, note)
        removeSteerNote(note.id)
        _ui.update { it.copy(switchAsk = RelationAsk(item.id, note.text)) }
    }

    /** 新事那张卡片上的选择:[stopCurrent] 停掉当前去做它;否则做完当前再做(已经排着,只收起卡片)。 */
    fun resolveSwitch(stopCurrent: Boolean) {
        val ask = _ui.value.switchAsk ?: return
        _ui.update { it.copy(switchAsk = null) }
        if (!stopCurrent) return
        val id = _ui.value.conversationId ?: return
        val item = followUps?.cancel(ask.id) ?: return  // 已经开始了或被取消、编辑了
        stopThenBegin(id, SteerNote(item.id, item.text, SteerState.Pending))
    }

    /** 等旧任务停下、再开新任务的那一段;停不下来超过 [SWITCH_WAIT_MS] 就把新事排进队列(排队条上能「现在开始」),不丢。 */
    private var switching: Job? = null

    /**
     * 停掉这个对话正在跟的任务(收尾交代里会写它停在哪里、在等你什么,见 [ai.xianhuang.agent.core.agent.StopSummary]),
     * 等它真的收尾了,再在同一个对话里按 [note] 开新任务。
     */
    private fun stopThenBegin(id: String, note: SteerNote) {
        removeSteerNote(note.id)
        val old = liveIndex
        if (old !in _ui.value.exchanges.indices || !_ui.value.exchanges[old].status.active()) { begin(note.text, id); return }
        cancel()
        _notices.tryEmit(tr(R.string.route_stopped_for_new))
        switching?.cancel()
        switching = scope.launch {
            val ended = withTimeoutOrNull(SWITCH_WAIT_MS) {
                _ui.first { it.conversationId != id || it.exchanges.getOrNull(old)?.status?.active() != true }
                activeConversations.first { id !in it }
            }
            switching = null
            val ui = _ui.value
            if (ended != null && ui.conversationId == id && liveIndex < 0 && id !in _deleted.value) { begin(note.text, id); return@launch }
            // 停得太慢或用户已经去了别处:排进这个对话的队列,不丢
            val q = followUps
            if (id !in _deleted.value && q != null && q.add(ai.xianhuang.agent.task.QueuedFollowUp(note.id, id, note.text, clock()))) return@launch
            _restoreInput.tryEmit(note.text)
        }
    }
    private fun removeSteerNote(noteId: String) = _ui.update { ui ->
        ui.copy(exchanges = ui.exchanges.map { ex -> if (ex.steers.any { it.id == noteId }) ex.copy(steers = ex.steers.filterNot { it.id == noteId }) else ex })
    }

    /** 排队条:改成引导当前任务(这个对话还有任务在跑时)。 */
    fun steerQueued(itemId: String): Boolean {
        val q = followUps ?: return false
        val id = _ui.value.conversationId ?: return false
        if (liveIndex !in _ui.value.exchanges.indices || !_ui.value.exchanges[liveIndex].status.active()) return false
        val item = q.cancel(itemId) ?: return false
        val note = SteerNote(java.util.UUID.randomUUID().toString(), item.text, SteerState.Pending)
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            exchanges[liveIndex] = exchanges[liveIndex].let { it.copy(steers = it.steers + note) }
            ui.copy(exchanges = exchanges)
        }
        deliverSteer(id, note)
        return true
    }

    /** 排队条:现在开始。这个对话空着就在这里开始;还有任务在跑、能并行时新开一个对话去做。 */
    fun startQueued(itemId: String): Boolean {
        val q = followUps ?: return false
        val id = _ui.value.conversationId ?: return false
        val item = q.pendingFor(id).firstOrNull { it.id == itemId } ?: return false
        val busy = id in activeConversations.value || (liveIndex in _ui.value.exchanges.indices && _ui.value.exchanges[liveIndex].status.active())
        if (busy && !parallel()) return false
        if (!q.remove(item.id)) return false
        val check = Prerequisites.Check(emptyList())
        if (busy) splitOff(id, SteerNote(item.id, item.text, SteerState.Pending), check) else begin(item.text, id)
        return true
    }

    fun cancelQueued(itemId: String): Boolean = followUps?.cancel(itemId) != null

    /** 任务在跑时「现在开始」只在能并行(新开对话去做)时给。 */
    fun canStartQueuedNow(): Boolean = parallel() && activeConversations.value.size < MAX_TASKS

    /** 排队条:取回输入框改一改再发。 */
    fun editQueued(itemId: String): String? {
        if (_ui.value.input.isNotBlank() || _ui.value.quote != null || _ui.value.attachments.isNotEmpty()) return null
        val item = followUps?.cancel(itemId) ?: return null
        val parsed = QuoteMessage.parse(item.text)
        _ui.update { it.copy(input = parsed.words, quote = parsed.quote, draftAt = clock()) }
        return parsed.words
    }

    /** [aside]:提问卡挂着时分流判成另一件事(见 [TaskActions.steerAside])。 */
    private fun deliverSteer(id: String, note: SteerNote, aside: Boolean = false, separate: Boolean = false) {
        if (pendingStart?.isActive == true) held += note
        else if (aside) actions.steerAside(id, note.id, note.text)
        else if (separate) actions.steerNew(id, note.id, note.text)
        else actions.steer(id, note.id, note.text)
    }

    /**
     * 和正在做的事完全无关的一句:从这一轮里拿掉,新开一个对话去做(原来的任务在后台接着跑)。
     * 已经有 [MAX_TASKS] 个任务在跑或排队时不开,提示用户先完成一个,话放回输入框。
     */
    private fun splitOff(id: String, note: SteerNote, check: Prerequisites.Check) {
        _ui.update { ui -> ui.copy(exchanges = ui.exchanges.map { ex -> if (ex.steers.any { it.id == note.id }) ex.copy(steers = ex.steers.filterNot { it.id == note.id }) else ex }) }
        if (activeConversations.value.size >= MAX_TASKS) {
            _notices.tryEmit("已经有 $MAX_TASKS 个后台任务了，请至少完成一个再继续")
            _restoreInput.tryEmit(note.text)
            // 输入框空着就放回去(写了别的不盖)
            _ui.update { if (it.conversationId == id && it.input.isBlank()) it.copy(input = note.text, draftAt = clock()) else it }
            return
        }
        // 自动新开的对话不拿用户「新对话」里写着的草稿
        openFresh(useFreshDraft = false)
        val fresh = _ui.value.conversationId ?: return deliverSteer(id, note)
        if (!check.canStartTask) { _ui.update { it.copy(blocked = check.blockers) }; return }
        begin(note.text, fresh)
        _notices.tryEmit("这件事和正在做的无关，已新开一个对话；原来的任务在后台继续")
    }

    /**
     * 日程页发起的一句话(「会前 15 分钟提醒我」「同步美柚」「交晃儿安排」等):一律放进一个新开的空对话,
     * 屏上对话里在跑的任务、停着的问题卡都不碰(不当插话、不当回答),原来的任务在后台继续。
     * - [send] 为 true:在新对话里开始任务;已有 [MAX_TASKS] 个任务、或 [check] 挡着时不开,话填进新对话的输入框并提示。
     * - [send] 为 false:只把话填进新对话的输入框,让用户补一句再发。
     * - 并行关着、屏上任务没结束(换不了对话)时:话存成一个新对话的草稿(侧栏里能打开),提示前一个任务结束后再发;
     *   不往正在跑的任务里塞,也不排进它的队列。
     * - [text] 为空且 [send] 为 false(日程页晃儿引导气泡):只新开一个输入框空着的对话,什么都不填、不发;
     *   换不了对话时什么都不做(停在当前对话)。
     * 新对话有自己的编号(不用「新对话」那一份草稿,它照样留着)。返回 true 表示任务已开始或话已填进屏上新对话的输入框
     * (空话时表示已换到新开的空对话)。
     */
    fun startFromSchedule(text: String, check: Prerequisites.Check, send: Boolean): Boolean {
        val words = text.trim()
        if (words.isEmpty()) return !send && openBlankConversation()
        refreshParallel()
        val previous = _ui.value.conversationId
        val hadTask = busy() || (previous != null && previous in activeConversations.value)
        if (!canSwitch()) {
            val id = store.newConversation()
            updateDraft(draftKey(id)) { it.copy(input = words, at = clock()) }
            _notices.tryEmit("当前任务还在进行，已把这句话存成一个新对话；前一个任务结束后可在侧栏打开发送")
            return false
        }
        val fresh = store.newConversation()
        openBlank(fresh)
        fun fill() = _ui.update { it.copy(input = words, draftAt = clock()) }
        val note = if (hadTask) "已新开对话；原来的任务在后台继续" else null
        if (!send) {
            fill()
            note?.let { _notices.tryEmit(it) }
            return true
        }
        if (activeConversations.value.size >= MAX_TASKS) {
            fill()
            _notices.tryEmit("已经有 $MAX_TASKS 个后台任务了，请至少完成一个再发送")
            return false
        }
        if (!check.canStartTask) {
            fill()
            _ui.update { it.copy(blocked = check.blockers) }
            return false
        }
        begin(words, fresh)
        note?.let { _notices.tryEmit(it) }
        return true
    }

    /**
     * 业务页的情境气泡、按住底栏晃儿说话、日程页不带话的入口:新开一个空对话,输入框空着,什么都不填、不发
     * (不用「新对话」那份草稿)。屏上任务在跑、停着的问题卡都不碰,原来的任务在后台继续。
     * 并行关着、屏上任务没结束(换不了对话)时什么都不做,返回 false。
     */
    fun openBlankConversation(): Boolean {
        refreshParallel()
        if (!canSwitch()) return false
        val previous = _ui.value.conversationId
        val hadTask = busy() || (previous != null && previous in activeConversations.value)
        openBlank(store.newConversation())
        if (hadTask) _notices.tryEmit("已新开对话；原来的任务在后台继续")
        return true
    }

    /** 原话的任务还没交给服务时插的话。 */
    private val held = mutableListOf<SteerNote>()

    /**
     * 只收屏上这个对话的任务的状态;界面刚起来还没有对话时接上正在跑的那个(连同那个对话存下的轮次)。
     * 服务换去显示别的对话的任务(别处刚开始了一个)时,这里正在跟的任务还在跑就让服务显示回来,不让它停在半路。
     */
    private fun onShown(conversationId: String, s: TaskState) {
        // 删掉的对话的任务正在停下:不接到屏上
        if (conversationId in _deleted.value) return
        val current = _ui.value.conversationId
        when {
            current == null -> {
                if (!s.active()) return
                // 屏上「新对话」里写着的草稿不跟进那个任务的对话:收起来,换上那个对话自己的
                stowDraft()
                _ui.value = visitBody(withDraft(ComposerDraft().applyTo(_ui.value).copy(conversationId = conversationId, exchanges = saved(conversationId))))
            }
            current != conversationId -> {
                val live = _ui.value.exchanges.getOrNull(liveIndex)
                if (live != null && live.status.active() && current in activeConversations.value && pendingStart?.isActive != true) actions.show(current)
                return
            }
        }
        onState(s)
    }

    /**
     * 切到某个对话(并行时任务在跑也能切):载入它的历史;它有任务在跑就让服务显示那个任务,并接上它此刻的状态。
     * 开关关着时同 [openConversation]。
     */
    fun switchTo(conversationId: String) {
        refreshParallel()
        if (!parallel()) return openConversation(conversationId)
        val same = conversationId == _ui.value.conversationId
        // 屏上已经是这个对话、它的任务正接着显示:没有可切的。照下面重摆一遍会把这一轮的小画面开关、步骤面板都冲回默认
        // (从悬浮胶囊、通知再打开这个对话就走到这里,关掉的小画面又弹出来)。
        // 任务已不在跑、屏上却还停在进行中(漏收了结束)时不算,照常重新载入
        if (same && conversationId in activeConversations.value && _ui.value.exchanges.getOrNull(liveIndex)?.status?.active() == true) {
            markCurrent(CurrentChat.Open(conversationId))
            return
        }
        lingerJob?.cancel()
        if (!same) { parkLive(); stowDraft() }
        val keep = _ui.value.draft()
        val past = saved(conversationId)
        liveIndex = -1
        // 没有任务的对话不带别的任务的接管进度;输入栏换成那个对话自己的草稿(还是这个对话就照旧)
        // 附件按钮看的是设备能力,不是对话的内容:重建 ChatUi 时要带过去,不然切一次对话就没了(状态流不会重发)
        val fresh = ChatUi(conversationId = conversationId, exchanges = past, bodyMessages = store.bodyMessages(conversationId), hiddenBodyIds = store.hiddenBodyIds(conversationId), takeoverStage = Takeover.Stage.None, attachEnabled = _ui.value.attachEnabled)
        _ui.value = visitBody(if (same) keep.applyTo(fresh) else withDraft(fresh))
        markCurrent(CurrentChat.Open(conversationId))
        if (conversationId !in activeConversations.value) { unpark(conversationId); return }
        follow(conversationId, unpark(conversationId))
    }

    /**
     * 接上屏上这个对话正在跑的任务(不论从哪里开始的:这里、悬浮胶囊、定时任务)。没在跟时先摆好那一问一答
     * (切走时停着的 [p],或按任务的原话新起一条),再让服务显示它,并按服务此刻对外的各项补齐。
     */
    private fun follow(conversationId: String, p: Parked? = null) {
        val fresh = liveIndex < 0
        if (fresh) {
            // 先把这个对话的那一问一答摆好,再让服务显示它:服务一换显示,状态可能当场就送进来(onShown),
            // 那时这一问一答必须已经在,不然会另起一条没有原话的
            val live = p?.exchange ?: Exchange(runGoal(conversationId).orEmpty(), emptyList(), ExchangeStatus.Working, live = true, startedAt = startOf(conversationId),
                system = liveRunSystem(conversationId))
            screenSeen = p?.screenSeen ?: false
            pipClosed = p?.pipClosed ?: false
            _ui.update {
                liveIndex = it.exchanges.size
                it.copy(exchanges = it.exchanges + live, composer = ComposerMode.Busy, pip = gated(PipUi(visible = true)))
            }
        }
        actions.show(conversationId)
        val shown = shownTask.value?.takeIf { it.first == conversationId } ?: return
        // 正在跟的那一问一答不拿服务里已收尾的状态去结束它(那可能是上一个任务的)
        if (!fresh && !shown.second.active()) return
        // 服务对外的这几项此刻都是这个任务的了:按它们补齐(状态流只在变化时送,切过来不一定再送一次)
        if (!screenSeen && screenOpen.value) screenSeen = true
        _ui.update { it.copy(takeoverStage = takeoverStage.value) }
        onSharedFiles(sharedFiles.value)
        onActivities(activities.value)
        onEta(eta.value)
        onSteers(steers.value)
        onState(shown.second)
    }

    /**
     * 对话页重新看得见时(回到前台、从别的页面回来):别处存进屏上这个对话的轮次补上;
     * 这个对话有任务在跑(从悬浮胶囊、定时任务开始的)而这里没在跟,或服务显示的换成了别的任务,就接上它。
     */
    fun refresh() {
        refreshParallel()
        val id = _ui.value.conversationId ?: return
        scope.launch { refreshBody(id) }
        syncSaved(id)
        if (id !in activeConversations.value || pendingStart?.isActive == true) return
        // 开关关着、这里没在跟任务时换对话要等任务结束:那时屏上这个对话的任务就是服务里唯一在跑的
        follow(id, if (parallel()) unpark(id) else null)
    }

    /** 这个对话存下的轮次,连同各轮导出的文件和此刻的记忆与技能提示。 */
    private fun saved(conversationId: String): List<Exchange> = saved(savedRecords(conversationId))

    /** 读盘、解析这个对话存下的轮次;可以在后台线程调(解析整份对话 JSON 不该占主线程)。 */
    private fun savedRecords(conversationId: String): List<Pair<Turn, List<SharedFile>>> =
        runCatching { store.records(conversationId) }.getOrDefault(emptyList())

    /** 把读到的轮次换成屏上的条目,配上此刻的记忆备注和总结状态;在主线程调。 */
    private fun saved(records: List<Pair<Turn, List<SharedFile>>>): List<Exchange> =
        records.map { (t, files) -> withSummarizing(withNotes(fromTurn(t).copy(files = files), runNotes.value)) }

    /**
     * 存储里这个对话变了(别处跑完存进一轮、改了某一轮):屏上按存下的那份重排。这里跟过的那几轮按运行编号认
     * (没有编号的按原话),用这里的那份(带步骤和用时),不重复;还没存进去的接在后面;正在跟的那一问一答留在最后。
     */
    private fun syncSaved(conversationId: String) = syncSaved(conversationId, saved(conversationId))

    /** [stored] 是这个对话存下的条目(可以先在后台读好),和屏上正在跟的合并。 */
    private fun syncSaved(conversationId: String, stored: List<Exchange>) {
        _ui.update { ui ->
            if (ui.conversationId != conversationId) return@update ui
            val live = ui.exchanges.getOrNull(liveIndex)
            val tracked = ui.exchanges.filterIndexed { i, ex -> ex.live && i != liveIndex }.toMutableList()
            // 从最近的往前配:同一句原话说过好几次时,配上的是最近那次
            val merged = stored.asReversed().map { s ->
                val mine = tracked.lastOrNull { if (s.runId != null) it.runId == s.runId else it.runId == null && it.goal == s.goal }
                    ?: return@map s
                tracked.remove(mine)
                // 停止后补上的交代记在存下的那份里
                val m0 = if (mine.status is ExchangeStatus.Cancelled && s.status is ExchangeStatus.Cancelled && (s.status.summary != null || s.status.paused)) mine.copy(status = s.status) else mine
                // 交出回答后判的结局也是后来才存进去的(0.7.2.11):没办成、只办了一部分的,屏上这一份跟着改那一行
                val m = (m0.status as? ExchangeStatus.Done)?.let { d ->
                    (s.status as? ExchangeStatus.Done)?.takeIf { it.judged != d.judged || it.seen != d.seen }
                        ?.let { m0.copy(status = d.copy(judged = it.judged, seen = it.seen, endedAt = it.endedAt.takeIf { e -> e > 0 } ?: d.endedAt)) }
                } ?: m0
                // 留页的记录(留下的站点、后来关掉的原因)也只在存下的那份里
                val k = if (s.keptPage != null) m.copy(keptPage = s.keptPage, keptPageClosed = s.keptPageClosed) else m
                // 路书分享入口在任务结束后才补进存下的那份
                val r = if (s.share != null) k.copy(share = s.share) else k
                // 开始时刻以存下的那份为准(任务登记的时刻):这里可能是半路才跟上的,分轮算点数要按真正开始的时刻
                val t0 = if (s.startedAt > 0 && s.startedAt != r.startedAt) r.copy(startedAt = s.startedAt) else r
                // 跟进归哪一轮、并进来的各段只在存下的那份里(合成一个「运行过程」用)
                val t = if (t0.runKey != s.runKey || t0.parentRunKey != s.parentRunKey || t0.stageRuns != s.stageRuns || t0.system != s.system)
                    t0.copy(runKey = s.runKey, parentRunKey = s.parentRunKey, stageRuns = s.stageRuns, system = s.system) else t0
                if (t.goal.isEmpty()) t.copy(goal = s.goal) else t
            }.asReversed()
            val exchanges = merged + tracked + listOfNotNull(live)
            if (exchanges == ui.exchanges) return@update ui
            liveIndex = if (live != null) exchanges.lastIndex else -1
            ui.copy(exchanges = exchanges)
        }
    }

    fun dismissBlocked() = _ui.update { it.copy(blocked = null) }

    /** 停止:任务连同还没交到它手里的插话一起作废(插话不再当成下一件事)。 */
    fun cancel() {
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            if (liveIndex in exchanges.indices) exchanges[liveIndex] = exchanges[liveIndex].let { ex ->
                ex.copy(steers = ex.steers.map { if (it.state.unconsumed) it.copy(state = SteerState.Cancelled) else it })
            }
            ui.copy(exchanges = exchanges)
        }
        val pending = pendingStart
        if (pending == null || !pending.isActive) {
            // 这个对话在服务里有任务(在跑或排着队)就只停它:不带编号的停止按服务显示中的任务算,
            // 这条还排在别处开始的任务后面时,停掉的会是那个任务
            val id = _ui.value.conversationId
            if (id != null && id in activeConversations.value) actions.cancelIn(id) else act({ actions.cancel() }) { actions.cancelIn(it) }
            return
        }
        // 任务还没交给服务:作废这次开始;服务里正在收尾的是上一个任务,不去碰它
        pending.cancel()
        pendingStart = null
        held.clear()
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            if (liveIndex in exchanges.indices) exchanges[liveIndex] = exchanges[liveIndex].copy(status = ExchangeStatus.Cancelled())
            ui.copy(exchanges = exchanges, pip = PipUi(), composer = ComposerMode.Idle)
        }
        liveIndex = -1
    }
    fun resume() = act({ actions.resume() }) { actions.resumeIn(it) }

    /**
     * 决策卡上的「暂停」(0.7.1.2):这一轮停在等你回答的地方,停下任务、放出并行名额(排着的马上开始),
     * 这一轮记成「已暂停」,下面留断点续跑卡。只对在等你回答的这一轮有效;任务已经结束、卡已经答过时不发。
     */
    fun pause() {
        val id = _ui.value.conversationId
        val live = _ui.value.exchanges.getOrNull(liveIndex) ?: return
        if (live.status !is ExchangeStatus.NeedsInput && live.status !is ExchangeStatus.NeedsConfirmation) return
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            if (liveIndex in exchanges.indices) exchanges[liveIndex] = exchanges[liveIndex].copy(pausing = true)
            ui.copy(exchanges = exchanges)
        }
        if (id != null && id in activeConversations.value) actions.pauseIn(id) else act({ actions.pause() }) { actions.pauseIn(it) }
    }
    /** 决策卡要不要放「暂停」:屏上这个对话的任务是你在 App 里发起、有人在场的(见 [PauseRule])。 */
    fun canPause(): Boolean = _ui.value.conversationId?.let(livePausable) ?: true

    fun takeOver() = act({ actions.takeOver() }) { actions.takeOverIn(it) }
    fun handBack() = act({ actions.handBack() }) { actions.handBackIn(it) }
    fun finishedMyself() = act({ actions.finishedMyself() }) { actions.finishedMyselfIn(it) }
    fun skip() = act({ actions.skip() }) { actions.skipIn(it) }
    fun answer(text: String) {
        act({ actions.answer(text) }) { actions.answerIn(it, text) }
        react(_ui.value.conversationId, QuoteMessage.words(text))
    }
    fun approve(key: Int) = act({ actions.approve(key) }) { actions.approveIn(it, key) }
    fun approveForTask(key: Int) = act({ actions.approveForTask(key) }) { actions.approveForTaskIn(it, key) }
    fun decline(key: Int) = act({ actions.decline(key) }) { actions.declineIn(it, key) }

    /**
     * 应用内的按钮:开关关着时作用于服务显示中的任务(M1);并行时带上按下那一刻屏上的对话,只作用于它的任务,
     * 这个对话没有任务就不发。
     */
    private inline fun act(serial: () -> Unit, scoped: (String) -> Unit) {
        if (!parallel()) return serial()
        val id = _ui.value.conversationId ?: return
        if (id in activeConversations.value) scoped(id)
    }

    fun expandPip() = _ui.update { if (it.pip.visible) it.copy(pip = it.pip.copy(expanded = true)) else it }
    /** 要你处理时点画中画:收起它,由界面滚到要你处理的那张卡片。 */
    fun attendPip() = collapsePip()
    fun collapsePip() = _ui.update { it.copy(pip = it.pip.copy(expanded = false, full = false)) }
    /** 放大时右上角:拉满(不接管)/ 缩回中等大小。 */
    fun fullPip(on: Boolean) = _ui.update { if (it.pip.visible) it.copy(pip = it.pip.copy(expanded = true, full = on)) else it }
    /** 拉满时的接管/交还(副屏上直接操作)。 */
    fun handControlPip(on: Boolean) {
        val id = _ui.value.conversationId ?: return
        actions.handControlIn(id, on)
    }

    /**
     * 拉满小窗左上角此刻的状态和动作([ui] 是界面这一刻读到的那份,读了它界面才跟着变)。
     * [handControl]:用户正在小窗里亲手操作副屏。
     */
    fun pipControl(ui: ChatUi, handControl: Boolean, recordingSteps: Int? = null): PipControl =
        PipControl.of(handControl, ui.takeoverStage, ui.exchanges.getOrNull(liveIndex)?.status, recordingSteps)

    /** 点了拉满小窗左上角的动作:都接到已有的流程上,不另起一套。 */
    fun pipAction(action: PipControl.Action) {
        when (action) {
            PipControl.Action.TakeOver -> handControlPip(true)
            // 和接管卡上的「已完成，交回」、胶囊上的「处理好了」同一条路:TaskRun.handBack 先收起小窗里的亲手操作,
            // 晃儿请你接手时再把那次接管一并交回(=「处理好了」),任务接着做
            PipControl.Action.HandBackFromPip -> handBack()
            // 录完了:结束录制(步数不够时界面已经问过一句)
            PipControl.Action.FinishRecording -> handControlPip(false)
            PipControl.Action.HandBackTakeover -> handBack()
            PipControl.Action.HandBackResume -> resume()
        }
    }

    fun touchPip(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long) {
        val id = _ui.value.conversationId ?: return
        actions.touchIn(id, action, x, y, downTime, eventTime)
    }

    /** 多屏并行时某一块屏小窗左上角的动作(接管 / 交回):和单屏 [pipAction] 同一条路,只作用于那块屏。 */
    fun screenAction(displayId: Int, action: PipControl.Action) {
        val id = _ui.value.conversationId ?: return
        when (action) {
            PipControl.Action.TakeOver -> actions.screenControlIn(id, displayId, true)
            else -> actions.screenControlIn(id, displayId, false)
        }
    }

    fun touchScreen(displayId: Int, action: Int, x: Float, y: Float, downTime: Long, eventTime: Long) {
        val id = _ui.value.conversationId ?: return
        actions.screenTouchIn(id, displayId, action, x, y, downTime, eventTime)
    }

    /** 多屏并行时某一块屏的「拉到主屏」(每块屏都能拉,黑屏或普通画面):只拉那一块屏的 App,只停那块屏的子任务(同单屏 [grabPip])。 */
    fun grabScreen(displayId: Int) {
        val id = _ui.value.conversationId ?: return
        actions.screenGrabIn(id, displayId)
    }

    /** 拉到主屏:把副屏上的 App 拉到主屏交给用户(用完点胶囊或对话里的交还)。 */
    fun grabPip() {
        val id = _ui.value.conversationId ?: return
        collapsePip()
        actions.grabIn(id)
    }

    /** 用户关掉这个任务的小画面:只留右下角的小按钮,这个任务结束前不再自己浮出来。 */
    fun closePip() {
        if (liveIndex < 0) return
        pipClosed = true
        _ui.update { it.copy(pip = gated(it.pip)) }
    }

    /** 点小按钮:把这个任务的小画面再打开。 */
    fun reopenPip() {
        pipClosed = false
        _ui.update { it.copy(pip = gated(it.pip)) }
    }

    /** 业务页只打开确实存在的本账号历史；失败时调用方留在原页并提示。 */
    fun openSavedConversation(id: String): Boolean {
        if (id.isBlank() || id in _deleted.value || id in deleting) return false
        if (store.list().none { it.id == id }) return false
        refreshParallel()
        if (!parallel() && busy()) return false
        openConversation(id)
        return _ui.value.conversationId == id
    }

    /** 切到某个对话;任务在跑时不切。 */
    fun openConversation(id: String) {
        refreshParallel()
        if (parallel()) return switchTo(id)
        if (busy()) return
        val same = id == _ui.value.conversationId
        if (!same) stowDraft()
        // 换了对话:上一个对话等着的定位作废(不等 settleFocus 的收集协程,否则切回来时迟到的正文会误触发)
        if (pendingFocus?.first != id) pendingFocus = null
        val keep = _ui.value.draft()
        val past = saved(id)
        liveIndex = -1
        val fresh = ChatUi(conversationId = id, exchanges = past, bodyMessages = store.bodyMessages(id), hiddenBodyIds = store.hiddenBodyIds(id), takeoverStage = _ui.value.takeoverStage, attachEnabled = _ui.value.attachEnabled)
        _ui.value = visitBody(if (same) keep.applyTo(fresh) else withDraft(fresh))
        markCurrent(CurrentChat.Open(id))
        // 这个对话的任务是别处开始的(悬浮胶囊、定时任务):打开就接上它
        if (id in activeConversations.value) follow(id)
    }

    /**
     * 告诉悬浮胶囊用户此刻在哪个对话([CurrentChat]):胶囊的空闲卡片接着它,而不是按对话文件最后被谁写过猜一个。
     * 写不进去不影响界面。
     */
    private fun markCurrent(current: CurrentChat) {
        runCatching { store.setCurrent(current) }
    }

    /** 正在跑的对话的任务原话(还没存下任何一轮的新对话,历史记录里拿它当标题)。 */
    fun goalOf(conversationId: String): String? =
        if (conversationId == _ui.value.conversationId) _ui.value.exchanges.firstOrNull { it.goal.isNotBlank() }?.goal ?: runGoal(conversationId)
        else parked[conversationId]?.exchange?.goal?.takeIf { it.isNotBlank() } ?: runGoal(conversationId)

    /** 右上角/侧栏的「新对话」:屏上这个对话的草稿收起来,换成「新对话」那一份草稿(上次在新对话里没发出去的字还在)。 */
    fun newConversation() = openFresh(useFreshDraft = true)

    /**
     * 换到一个新的空对话。[useFreshDraft] 为 false 时(自动新开去做无关的事、系统分享)不拿「新对话」那份草稿,
     * 它照样留着,下次点「新对话」还在。
     */
    private fun openFresh(useFreshDraft: Boolean) {
        refreshParallel()
        if (parallel()) {
            // 别的任务可能还在跑:先给新对话编号,它的状态就不会被当成这个对话的
            lingerJob?.cancel()
            parkLive()
            stowDraft()
            liveIndex = -1
            val id = store.newConversation()
            if (useFreshDraft) freshId = id
            val ui = ChatUi(conversationId = id, takeoverStage = Takeover.Stage.None, attachEnabled = _ui.value.attachEnabled)
            _ui.value = visitBody(if (useFreshDraft) withDraft(ui) else ui)
            // 还没说过话:胶囊上是一张新对话卡片(编号等说出来再定,见 begin)
            markCurrent(CurrentChat.Fresh)
            return
        }
        if (busy()) return
        stowDraft()
        liveIndex = -1
        val ui = ChatUi(takeoverStage = _ui.value.takeoverStage, attachEnabled = _ui.value.attachEnabled)
        _ui.value = visitBody(if (useFreshDraft) withDraft(ui) else ui)
        markCurrent(CurrentChat.Fresh)
    }

    /** 屏上这个对话此刻有没有任务在跑或排队。 */
    fun currentRunning(): Boolean = _ui.value.conversationId?.let { it in activeConversations.value } == true

    /** 屏上这个对话此刻分不了支:还没存过、有任务在跑或排队、已删或正在删、输入框正忙。 */
    private fun branchBlocked(): Boolean {
        val id = _ui.value.conversationId ?: return true
        return id in activeConversations.value || id in deleted.value || id in deleting || busy()
    }

    /** 长按的消息 [key] 能「从这里分支」时返回轮次;菜单据此显示,[branchFrom] 用的是同一个判断。 */
    fun branchTurn(key: String): Int? = branchableTurn(_ui.value.exchanges, key, branchBlocked())

    /** 长按的消息 [key] 能「从这里重新问」时返回轮次;菜单据此显示,[branchBefore] 用的是同一个判断。 */
    fun retryTurn(key: String): Int? = retryableTurn(_ui.value.exchanges, key, branchBlocked())

    /** 清掉上次分支复制工作区的提示。 */
    fun clearBranchCopy() {
        _branchCopy.value = null
    }

    /**
     * 从当前对话的第 [throughTurn] 轮(0 起,含这一轮)分支:复制轮次和标题/网页来源,再复制工作区 inbox/,成功后切到新对话。
     * 返回新对话编号;[canBranchAt] 不成立(有任务在跑或排队、正在删、输入框正忙、轮次越界、这一轮还没结束)或复制失败时为 null。
     * 工作区复制的结果(超过上限等)放在 [branchCopy] 里,不当作失败。
     */
    suspend fun branchFrom(throughTurn: Int): String? =
        branchInto(throughTurn, afterTurn = true, allowed = ::canBranchAt)

    /**
     * 从当前对话的第 [turn] 条用户消息「重新问」:复制这一轮之前的轮次,返回新对话编号和要预填的文字,不自动发送。
     * 原消息的附件/屏幕不会带进输入框,用 [BranchRetry.needsReattach] 告诉界面提示重新添加。
     * [canRetryAt] 不成立(同 [branchFrom],另加这一轮用户的话是空的)或复制失败时为 null。
     */
    suspend fun branchBefore(turn: Int): BranchRetry? {
        val raw = _ui.value.exchanges.getOrNull(turn)?.goal
        val targetId = branchInto(turn, afterTurn = false, allowed = ::canRetryAt) ?: return null
        return BranchRetry(targetId, retryText(raw.orEmpty()), needsReattach(raw.orEmpty()))
    }

    /**
     * [branchFrom] 和 [branchBefore] 共用:[allowed] 成立时新建对话,复制到第 [turn] 轮([afterTurn] 时含这一轮,否则只到它之前)、
     * 标题加后缀、写分支来源,再复制工作区 inbox/,然后切到新对话。返回新对话编号;不允许或复制失败为 null,不切走。
     */
    private suspend fun branchInto(turn: Int, afterTurn: Boolean, allowed: (List<Exchange>, Int, Boolean) -> Boolean): String? {
        refreshParallel()
        _branchCopy.value = null
        val ui = _ui.value
        val sourceId = ui.conversationId ?: return null
        if (!allowed(ui.exchanges, turn, branchBlocked())) return null
        val targetId = store.newConversation()
        val base = withContext(io) { store.title(sourceId) }?.takeIf { it.isNotBlank() }
            ?: ChatCopy.title(ui.exchanges).ifBlank { tr(R.string.chat_new) }
        val origin = BranchOrigin(sourceId, turn, afterTurn, at = clock())
        val created = withContext(io) {
            if (afterTurn) store.branch(sourceId, targetId, turn, branchTitle(base), origin)
            else store.branchBefore(sourceId, targetId, turn, branchTitle(base), origin)
        }
        if (!created) return null
        _branchCopy.value = try { branchWorkspace?.copyInbox(sourceId, targetId) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        openConversation(targetId)
        return targetId
    }

    /** 删掉 [id] 会连带什么:侧栏的确认弹窗据此写明会停掉任务、挂着几条未来的安排。 */
    fun deleteImpact(id: String): DeleteImpact = deletionImpact(id)

    /** 批量删时合起来:有一个在跑就写明会停掉,未来的安排按所有选中的对话加起来。 */
    fun deleteImpact(ids: Collection<String>): DeleteImpact = ids.distinct().fold(DeleteImpact.NONE) { acc, id -> acc + deletionImpact(id) }

    /**
     * 删掉对话 [id](用户在侧栏确认过):当场从侧栏拿掉;是屏上这个对话就换成一个新的空对话。
     * [withPlans] 是用户选了「一起删除」:先删挂在它上面的未来安排,再删对话;否则安排保留。
     * 停任务、删安排、删文件在后台做(见 `ConversationDeleter`)。
     */
    fun deleteConversation(id: String, withPlans: Boolean = false) {
        if (!deleting.add(id)) return
        _deleted.update { it + id }
        // 它的草稿(和草稿里分享进来的私有副本)一起删:下一次写盘就不再有它
        drafts.update { it - id }
        if (id == freshId) freshId = null
        if (id == _ui.value.conversationId) startOver(id) else unpark(id)
        scope.launch {
            try {
                // 安排删不掉也照样删对话(和工作区删不掉一样);先删安排,免得删对话的这段时间里又到点开始
                if (withPlans) try { removeFuturePlans(id) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
                removeConversation(id)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { } finally { deleting -= id }
        }
    }

    /** 批量删对话(用户确认过一次):每个都照 [deleteConversation] 删。 */
    fun deleteConversations(ids: Collection<String>, withPlans: Boolean = false) = ids.distinct().forEach { deleteConversation(it, withPlans) }

    /** 只删对话 [id] 里从第 [start] 轮起的那个话题(本机);屏上开着这个对话就重新读一遍。 */
    fun deleteTopic(id: String, start: Int) {
        if (id in _deleted.value || busy() && id == _ui.value.conversationId) return
        scope.launch {
            val n = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { store.deleteTopic(id, start) } }.getOrDefault(0)
            if (n > 0 && id == _ui.value.conversationId) _ui.update { it.copy(exchanges = saved(id)) }
        }
    }

    /** 用户在侧栏给对话 [id] 改名:换成 [title](去掉两头空白;空的不改)。之后起好的标题不会再盖掉它。 */
    fun renameConversation(id: String, title: String) {
        if (id in _deleted.value) return
        runCatching { store.rename(id, title) }
    }

    /** 对话 [id] 已经存进对话列表(说过话,有对话文件);未发送的草稿为 false。 */
    fun isSaved(id: String): Boolean = runCatching { store.turns(id).isNotEmpty() }.getOrDefault(false)

    /** 侧栏里置顶或取消置顶对话 [id]。 */
    fun setPinned(id: String, pinned: Boolean) {
        if (id in _deleted.value) return
        runCatching { store.setPinned(id, pinned, clock()) }
    }

    /**
     * 侧栏里归档对话 [id]:从列表收起,内容、工作区、定时任务都不动。
     * 归档的是屏上这个对话时,先确认现在能换对话,再换成一个新的空对话(草稿留着,取消归档后接着用)。
     * 跑着或排着任务的对话不归档,返回 false。
     */
    fun archiveConversation(id: String): Boolean {
        if (id in _deleted.value || id in deleting) return false
        if (id in activeConversations.value) return false
        val current = _ui.value.conversationId == id
        if (current) {
            refreshParallel()
            if (busy()) return false
        }
        val ok = runCatching { store.setArchived(id, true, clock()) }.getOrDefault(false)
        // 先归档再换:换到新对话时侧栏重读,原来那个已经不在列表里了
        if (ok && current) newConversation()
        return ok
    }

    /** 侧栏里取消归档对话 [id];它回到原来的位置(置顶的还回置顶)。 */
    fun unarchiveConversation(id: String) {
        if (id in _deleted.value) return
        runCatching { store.setArchived(id, false) }
    }

    /** 归档视图里多选恢复:一条条取消归档;已经删掉的跳过。 */
    fun unarchiveConversations(ids: Collection<String>) {
        ids.filter { it !in _deleted.value }.forEach { runCatching { store.setArchived(it, false) } }
    }

    /**
     * 普通侧栏里多选后一次归档 [ids]:未保存首轮的草稿、在跑的、删掉的、当前正在看的跳过
     * (当前对话归档要换新对话,批量里不悄悄换)。返回实际归档了几个。
     */
    fun archiveConversations(ids: Collection<String>): Int {
        val current = _ui.value.conversationId
        // 与侧栏判断已保存对话的依据一致,不能只看 ID:未发送的草稿也有 ID。
        val savedIds = store.list(includeArchived = true).mapTo(mutableSetOf()) { it.id }
        return ids.count { id ->
            id in savedIds && id != current && id !in _deleted.value && id !in deleting && id !in activeConversations.value &&
                runCatching { store.setArchived(id, true, clock()) }.getOrDefault(false)
        }
    }

    /** 屏上的对话被删了:不再跟它的任务(还没交给服务的开始直接作废),换成新的空对话。 */
    private fun startOver(id: String) {
        lingerJob?.cancel()
        pendingStart?.cancel()
        pendingStart = null
        held.clear()
        unpark(id)
        liveIndex = -1
        screenSeen = false
        pipClosed = false
        val fresh = if (parallel()) store.newConversation() else null
        freshId = fresh
        // 删掉的这个对话的草稿不要了;换上的是「新对话」,带上它那份草稿
        _ui.value = visitBody(withDraft(ChatUi(conversationId = fresh, takeoverStage = Takeover.Stage.None, attachEnabled = _ui.value.attachEnabled)))
        // 屏上换成了一个新的空对话:胶囊不再接着删掉的那个
        markCurrent(CurrentChat.Fresh)
    }

    fun busy() = _ui.value.composer != ComposerMode.Idle

    /**
     * 悬浮胶囊按住说话、松开在「输入框」上:识别出的字 [text] 放进对话 [conversationId] 的输入框(接在已有的字后面),不发出,
     * 让用户自己改了再发;和对话页按住说话落在文字框上一样。新对话由调用方先编好号再交进来。
     * 任务在跑、换不了对话时存成那个对话的草稿并提示一句。放好后 [composerFocus] 加一,对话页据此聚焦输入框、弹键盘。
     */
    fun receiveSpoken(conversationId: String, text: String) {
        val spoken = text.trim()
        if (spoken.isEmpty()) return
        scope.launch {
            restored.await()
            if (conversationId != _ui.value.conversationId) openConversation(conversationId)
            val key = draftKey(conversationId)
            val onScreen = draftKey(_ui.value.conversationId) == key
            updateDraft(key) { it.copy(input = HoldToTalk.join(it.input, spoken), at = clock()) }
            if (onScreen) _composerFocus.value++ else _notices.tryEmit(tr(R.string.capsule_voice_edit_saved))
            draftStore?.let { disk -> val snap = snapshot(); withContext(io) { disk.write(snap) } }
        }
    }

    private val _composerFocus = MutableStateFlow(0)
    /** 大于 0 时对话页聚焦输入框、弹键盘(胶囊说的话放进来了),做完调 [composerFocused]。 */
    val composerFocus: StateFlow<Int> = _composerFocus

    fun composerFocused() {
        _composerFocus.value = 0
    }

    /**
     * 别的 App 分享进来:文字填进输入框,图片、文件先复制成私有副本再挂上;分享本身绝不开始任务。
     * 屏上这个对话的草稿收起来,开一个新对话放分享内容,别的对话(包括「新对话」那一份)的草稿都不动。任务在跑、换不了对话时,分享存成一个新对话的草稿,历史记录里能打开。
     */
    fun receiveShare(share: ShareIn) {
        scope.launch {
            // 等读回旧草稿(启动时会清掉没挂到草稿上的私有副本)
            restored.await()
            val (items, rejected) = if (share.uris.isEmpty()) emptyList<PendingAttachment>() to emptyList() else try {
                stashShared(share.uris)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList<PendingAttachment>() to share.uris.map { it.substringAfterLast('/') } }
            // 屏上这个对话的任务正在跑、输入框空着时分享进来的一句话:放进当前输入框,发出去就是插话,进当前这一轮
            // (0.6.14 补测:并行开着时以前一律新开对话,用户接着点发送就在新对话里开了一个新任务)
            if (shareIntoLiveTurn(share, items, rejected)) return@launch
            // 每次分享都放进自己的一个新对话:「新对话」那一份和别的对话的草稿都不动
            val key = if (canSwitch()) store.newConversation().also(::openBlank)
                else store.newConversation().also { _notices.tryEmit(tr(R.string.share_saved_as_draft)) }
            updateDraft(key) { it.copy(input = share.draft(), at = clock()) }
            if (items.isNotEmpty() || rejected.isNotEmpty()) {
                val onScreen = draftKey(_ui.value.conversationId) == key
                // 不在屏上的那份草稿(任务在跑时存下的)照样挂上;屏上的要能加附件才挂
                if (onScreen && !canAttach(_ui.value)) updateDraft(key) { it.copy(rejected = items.map(PendingAttachment::name) + rejected) }
                else updateDraft(key) { d ->
                    val (all, dropped) = AttachTray.add(d.attachments, items)
                    d.copy(attachments = all, overLimit = dropped, rejected = rejected, at = clock())
                }
            }
            // 分享进来的东西马上落盘:用户转头就走,进程可能很快被收掉
            draftStore?.let { disk -> val snap = snapshot(); withContext(io) { disk.write(snap) } }
        }
    }

    /**
     * 分享进来的只有文字、屏上这个对话有任务在跑([ComposerMode.Busy] 且这一轮还没结束)、输入框和引用都空着:
     * 填进当前输入框(不另开对话),用户点发送走插话([steer]),进当前这一轮。填了返回 true。
     */
    private fun shareIntoLiveTurn(share: ShareIn, items: List<PendingAttachment>, rejected: List<String>): Boolean {
        val ui = _ui.value
        if (items.isNotEmpty() || rejected.isNotEmpty() || share.text.isBlank()) return false
        val live = ui.exchanges.getOrNull(liveIndex) ?: return false
        if (ui.conversationId == null || ui.composer != ComposerMode.Busy || !live.status.active()) return false
        if (ui.input.isNotBlank() || ui.quote != null) return false
        _ui.update { it.copy(input = share.text.trim(), draftAt = clock()) }
        return true
    }

    /** 换到一个还没有内容的对话 [id](系统分享用):屏上这个对话的草稿收起来;记成用户此刻所在的对话,进程重开时回到它。 */
    private fun openBlank(id: String) {
        refreshParallel()
        lingerJob?.cancel()
        if (parallel()) parkLive()
        stowDraft()
        liveIndex = -1
        screenSeen = false
        pipClosed = false
        _ui.value = visitBody(ChatUi(conversationId = id, takeoverStage = Takeover.Stage.None, attachEnabled = _ui.value.attachEnabled))
        markCurrent(CurrentChat.Open(id))
    }

    /**
     * 正在操作的 App 或网站(最近一件没失败、对象是 App 或网站的事);顶栏副标题「正在操作 …」用。没有时为 null。
     * 0.7.3.8(R1 问题 6):没打开成的 App(没装)不算正在操作;对象是搜索词这类不是 App、网站的不算;
     * 查不到 App 名的(没装、系统组件没有名字)不写包名,也为 null,顶栏写通用的「正在处理」。
     */
    fun livePlace(ex: Exchange): String? =
        ex.activities.lastOrNull { !it.failed && isPlace(it.target) }?.target?.let { where(it, appLabel) }

    /** 该对话正在跑的任务的原话;侧栏「进行中」里还没存进对话列表的那条用它当标题。 */
    fun runningGoal(conversationId: String): String? = runGoal(conversationId)

    /** 能不能换到别的对话:并行时随时能换,否则要等这个对话的任务结束。 */
    fun canSwitch() = parallel() || !busy()

    /**
     * 屏上这一轮正在显示的实时文字([Exchange.draft])这一下要撤掉了(这一步去调工具、被退回重做、被插话打断、停了、结束了):
     * 执行层已经先把它发布成正文、写进了账本(ADR 0031)。这里在撤掉它的同一次界面更新里把账本里新到的正文并进来,
     * 不等 [ConversationStore.changes] 那次异步读盘 —— 否则中间有几帧正文里那段字两边都没有,看上去就是「出现了又消失」。
     * 返回(对话, 新到的正文);没有要接替的为 null。
     */
    private fun bodyHandoff(s: TaskState): Pair<String, List<ai.xianhuang.agent.chat.BodyMessage>>? {
        val ui = _ui.value
        val id = ui.conversationId ?: return null
        if (ui.exchanges.getOrNull(liveIndex)?.draft.isNullOrBlank()) return null
        if (s == TaskState.Idle || (s as? TaskState.Running)?.preview?.isNotBlank() == true) return null
        if (BodyScope(store.bodyOwner(), id) != bodyScope) return null
        val known = ui.bodyMessages.mapTo(HashSet()) { it.eventId }
        val fresh = runCatching { store.publishedBody(id) }.getOrNull()?.filterNot { it.eventId in known }
        if (fresh.isNullOrEmpty()) return null
        // 在途的那次读盘是更早的账本:让它作废,别把刚并进来的又盖掉(发布时的 changes 会再触发一次完整读取)
        bodyReadVersion.incrementAndGet()
        return id to fresh
    }

    private fun onState(s: TaskState) {
        if (liveIndex < 0) {
            // 任务不是从这里开始的(比如界面重建前就在跑):接着显示,只是没有用户那句话
            if (!s.active()) return
            screenSeen = screenOpen.value
            pipClosed = false
            _ui.update {
                liveIndex = it.exchanges.size
                // 原话、文件按对话取:这条状态属于屏上这个对话的任务
                val goal = it.conversationId?.let(runGoal).orEmpty()
                val files = if (ownTask()) sharedFiles.value else emptyList()
                val ex = Exchange(goal, emptyList(), ExchangeStatus.Working, live = true, files = files, startedAt = startOf(it.conversationId),
                    eta = if (ownTask()) eta.value else null,
                    system = it.conversationId?.let(liveRunSystem) == true)
                it.copy(exchanges = it.exchanges + ex)
            }
        }
        val handoff = bodyHandoff(s)
        _ui.update { ui ->
            val old = ui.exchanges[liveIndex]
            val ex = reduce(withGoal(old, ui.conversationId), s, appLabel, toolLabels).let {
                if (it.status.active() || !old.status.active()) {
                    // 跑的时候就挂上这个对话的任务的编号,「运行过程」当场可用;结束那一下仍走下面那一支
                    val live = if (it.status.active() && it.runId == null) ui.conversationId?.let(liveRunId) else null
                    val withRun = if (live != null) it.copy(runId = live) else it
                    // 跟进在跑时就并进它那一轮的「运行过程」(顶部工作进度不另起一张)
                    val group = if (withRun.parentRunKey == null) ui.conversationId?.let(liveRunGroup) else null
                    if (group != null) withRun.copy(parentRunKey = group.first, runKey = group.second) else withRun
                }
                // 收尾时还没交到任务手里的插话:服务把它当成这个对话的下一件事
                else withSummarizing(withNotes(it.copy(runId = endedRunFor(ui.conversationId), elapsedMs = elapsedOf(old),
                    steers = it.steers.map { n -> if (n.state.unconsumed) n.copy(state = SteerState.Next) else n }), runNotes.value))
            }
            val exchanges = ui.exchanges.toMutableList().also { it[liveIndex] = ex }
            ui.copy(
                exchanges = exchanges,
                bodyMessages = if (handoff == null || ui.conversationId != handoff.first) ui.bodyMessages
                    else (ui.bodyMessages + handoff.second).distinctBy { it.eventId }.sortedWith(ai.xianhuang.agent.chat.BodyMessage.ORDER),
                pip = gated(pipFor(ui.pip, old.status, ex)),
                composer = when {
                    ex.status is ExchangeStatus.NeedsInput -> ComposerMode.Answer
                    ex.status.active() -> ComposerMode.Busy
                    else -> ComposerMode.Idle
                },
            )
        }
        if (!s.active() && s != TaskState.Idle) {
            liveIndex = -1
            // 「停掉当前去做这个」只对在跑的任务有意义;收尾了,排着的那件照常由服务开始
            _ui.update { it.copy(switchAsk = null) }
            // 这一轮可能已先一步存进对话、补到了屏上:按运行编号并成一条
            _ui.value.conversationId?.let(::syncSaved)
            if (s is TaskState.Succeeded) {
                lingerJob = scope.launch {
                    delay(DONE_LINGER_MS)
                    _ui.update { it.copy(pip = it.pip.copy(visible = false, expanded = false)) }
                }
            }
        }
    }

    /** 正在跟的那一问一答还没有原话(接上别处开始的任务时它还没登记):按屏上这个对话的任务补上。 */
    private fun fillGoal() = _ui.update { ui ->
        val ex = ui.exchanges.getOrNull(liveIndex) ?: return@update ui
        val filled = withGoal(ex, ui.conversationId)
        if (filled === ex) ui else ui.copy(exchanges = ui.exchanges.toMutableList().also { it[liveIndex] = filled })
    }

    private fun withGoal(ex: Exchange, conversationId: String?): Exchange {
        if (ex.goal.isNotEmpty() || !ex.status.active()) return ex
        return conversationId?.let(runGoal)?.takeIf(String::isNotEmpty)?.let { ex.copy(goal = it) } ?: ex
    }

    private fun elapsedOf(ex: Exchange): Long? = ex.startedAt.takeIf { it > 0 }?.let { (clock() - it).coerceAtLeast(0) }

    /** 接上一个已在跑的任务时那一问一答的开始时刻:任务自己登记的时刻,不知道才用此刻。 */
    private fun startOf(conversationId: String?): Long =
        conversationId?.let(runStartedAt)?.takeIf { it > 0 }?.coerceAtMost(clock()) ?: clock()

    private fun endedRunFor(conversationId: String?): String? {
        // 没有对话编号(接上界面重建前就在跑的任务)时只能用显示中的那个
        val byConversation = endedRunIds ?: return endedRunId.value
        return if (conversationId == null) endedRunId.value else byConversation.value[conversationId]
    }

    private fun pipFor(old: PipUi, before: ExchangeStatus, ex: Exchange): PipUi {
        val st = ex.status
        return when (st) {
            is ExchangeStatus.Done -> PipUi(true, PipMode.Done, false)
            is ExchangeStatus.Failed, is ExchangeStatus.Cancelled, is ExchangeStatus.Elsewhere -> PipUi()
            else -> {
                val needs = st.needsUser()
                // 只有接管刚开始时自动展开(提问、暂停要让输入框和卡片按钮留在眼前);接管结束时收起;
                // 同一次接管里用户收起后不再弹开
                val takeover = st is ExchangeStatus.NeedsTakeover
                val wasTakeover = before is ExchangeStatus.NeedsTakeover
                val expanded = when {
                    takeover && !wasTakeover -> true
                    !takeover && wasTakeover -> false
                    else -> old.expanded
                }
                // 拉满跟着放大走:还放大着就保持拉满(每一步都会重算小画面,不能把用户点的拉满丢掉)
                PipUi(true, if (needs) PipMode.NeedsYou else PipMode.Running, expanded, full = expanded && old.full)
            }
        }
    }

    companion object {
        /** 同时在跑或排队的任务最多几个(超过时不再自动新开对话)。 */
        const val MAX_TASKS = 3
        /** 短于这么多字的插话(好的、继续、再便宜点)一定是接着说的,不判断。 */
        const val MIN_CLASSIFY = 6
        /** 分流(回答、补充、新事)最多等多久;超时照原来的做法(回答或插话)。 */
        const val ROUTE_MS = 3_000L
        /** 为一件新事停掉旧任务后,最多等它收尾多久;再久就把新事排进队列。 */
        const val SWITCH_WAIT_MS = 30_000L
        const val DONE_LINGER_MS = 3_000L
        /** 草稿改动后等多久再写盘(连着打字只写最后一次)。 */
        const val DRAFT_SAVE_MS = 400L
        /** 「新对话」那一份草稿的键(对话编号是 UUID,不会撞上;存盘时也用它)。 */
        private const val FRESH = "fresh"


        private fun TaskState.active() = when (this) {
            TaskState.Idle, is TaskState.Succeeded, is TaskState.Failed, TaskState.Cancelled -> false
            else -> true
        }

        private fun ExchangeStatus.active() = when (this) {
            is ExchangeStatus.Done, is ExchangeStatus.Failed, is ExchangeStatus.Cancelled, is ExchangeStatus.Elsewhere -> false
            else -> true
        }

        private fun ExchangeStatus.needsUser() =
            this is ExchangeStatus.NeedsTakeover || this is ExchangeStatus.NeedsInput || this is ExchangeStatus.Paused ||
                this is ExchangeStatus.NeedsConfirmation

        internal fun reduce(ex: Exchange, s: TaskState, appLabel: (String) -> String = { it }, labels: ToolLabels = defaultLabels): Exchange =
            state(ex, s, appLabel).let {
                val (steps, actions) = stepsOf(it, labels, appLabel)
                it.copy(steps = steps, stepActions = actions)
            }

        /**
         * [rows] 和 [actionsOf] 都要把这一轮做过的每件事走一遍(O(步数));模型边写边推时每个字都来一次状态,
         * 步骤一多(几百步)聊天页、悬浮胶囊、网页提问每个字都在主线程重排一整遍,步骤列表每次都是新的一份,
         * 吊顶跟着整块重算重画(0.7.0.1「步数多了整个 App 很卡」)。输入没变(同一份做过的事、同一份各步的话、
         * 最后一行同一个状态)就直接给上一次算好的同一份,列表身份不变,下游 remember / 比较一眼就过。
         */
        internal fun stepsOf(ex: Exchange, labels: ToolLabels, appLabel: (String) -> String): Pair<List<StepRow>, Map<Int, List<StepAction>>> {
            val last = lastState(ex.status)
            val key = RowsKey(ex.activities, ex.notes, last, labels, appLabel)
            rowsCache.hit(key)?.let { return it }
            val built = rows(ex, labels, appLabel) to actionsOf(ex.activities, appLabel, labels)
            rowsCache.put(key, built)
            return built
        }

        /** 算步骤列表用到的输入;做过的事按身份比([TaskRun] 每来一件给一份新的只读视图,同一份就是没变)。 */
        private class RowsKey(
            val activities: List<RunEvent.Activity>, val notes: Map<Int, String>, val last: StepState,
            val labels: ToolLabels, val appLabel: (String) -> String,
        ) {
            fun same(o: RowsKey) = activities === o.activities && last == o.last && labels === o.labels &&
                (notes === o.notes || notes == o.notes) && appLabel == o.appLabel
        }

        /** 最近算过的几份(聊天页、悬浮胶囊、网页提问,并行时最多三个任务);线程安全,很小。 */
        private class RowsCache(private val size: Int) {
            private val entries = ArrayDeque<Pair<RowsKey, Pair<List<StepRow>, Map<Int, List<StepAction>>>>>()
            @Synchronized fun hit(key: RowsKey) = entries.firstOrNull { it.first.same(key) }?.second
            @Synchronized fun put(key: RowsKey, value: Pair<List<StepRow>, Map<Int, List<StepAction>>>) {
                entries.addFirst(key to value)
                while (entries.size > size) entries.removeLast()
            }
        }

        private val rowsCache = RowsCache(8)

        internal fun lastState(status: ExchangeStatus, lastFailed: Boolean = false) = when (status) {
            ExchangeStatus.Working -> StepState.Run
            is ExchangeStatus.Done -> when (status.verdict) {
                Verdict.Checking -> StepState.Wait
                Verdict.Unconfirmed, Verdict.NotDone -> StepState.Dim
                else -> if (lastFailed && status.verdict != null) StepState.Dim else StepState.Ok
            }
            is ExchangeStatus.Failed, is ExchangeStatus.Cancelled, is ExchangeStatus.Elsewhere -> StepState.Dim
            else -> StepState.Wait
        }

        /** 按步号归好的动作明细:点开一步时列出来。 */
        private fun actionsOf(activities: List<RunEvent.Activity>, appLabel: (String) -> String, labels: ToolLabels) =
            activities.groupBy { it.step }.mapValues { (_, list) ->
                // 和运行过程页同一套说法「动作词 · 对象」,不把工具名、包名露给用户
                list.map { a -> StepAction(labels.step(a.label, a.subject, a.target, appLabel, a.input).text, null, a.effect, a.failed) }
            }

        private val defaultLabels by lazy { ToolLabels(ai.xianhuang.agent.core.assembly.knownTools()) }

        private fun state(ex: Exchange, s: TaskState, appLabel: (String) -> String): Exchange = when (s) {
            TaskState.Idle -> ex
            is TaskState.Running -> {
                val progress = s.progress?.let(StatusCopy::progress)
                // 「在做什么」先用模型随调用写的话,没有再用调用里的用意;给用户的回复在正文里全文显示,进度行和途中说明不用它
                val narration = s.narration.takeUnless { s.reply }
                val said = (narration ?: s.reason)?.takeIf(String::isNotBlank)
                // 点了停止、收尾还没做完(TaskRun.stopping 报的「正在停止…」):不是在等模型,进度行写「正在停止」,顶栏晃儿不画思考
                val stopping = s.step == 0 && s.tool == null && s.note == tr(R.string.task_stopping)
                val waiting = progress == null && s.tool == null && said == null && !stopping
                ex.copy(
                    status = ExchangeStatus.Working, waitingForModel = waiting, thinking = ex.thinking || waiting, stopping = stopping, draft = s.preview, lastStep = maxOf(ex.lastStep, s.step),
                    line = if (stopping) s.note else if (waiting) "" else progress ?: said.orEmpty(),
                    // 同一句话不另起一份:模型边写边推(每个字一次)时 notes 保持原样,步骤列表才认得出没变([rowsCache])
                    notes = if (s.step > 0 && said != null && ex.notes[s.step] != said) ex.notes + (s.step to said) else ex.notes,
                    narrations = narration?.trim()?.takeIf { it.isNotEmpty() && it != ex.narrations.lastOrNull() }?.let { ex.narrations + it } ?: ex.narrations,
                    narrationTimes = if (narration?.trim()?.let { it.isNotEmpty() && it != ex.narrations.lastOrNull() } == true)
                        ex.narrationTimes + System.currentTimeMillis() else ex.narrationTimes,
                )
            }
            // 等能力的前置条件:锁屏时自动继续;排队等开始;其余能点继续的才给继续
            is TaskState.Held -> ex.copy(
                status = when {
                    s.reason == TaskGate.LOCKED -> ExchangeStatus.WaitingUnlock
                    s.reason.queued -> ExchangeStatus.Queued(s.reason.why)
                    else -> ExchangeStatus.Paused(s.reason.why, s.reason.resumable)
                },
                // 等前置条件时模型那段还没定性的字(没被发布成正文)照旧留在正文里:恢复后接着写,不闪一下消失
                waitingForModel = false,
            )
            is TaskState.WaitingTakeover ->
                ex.copy(status = ExchangeStatus.NeedsTakeover(s.reason, s.message, s.item, s.amount, s.address, s.permission), waitingForModel = false, draft = null)
            is TaskState.WaitingInput -> ex.copy(status = ExchangeStatus.NeedsInput(s.prompt, s.options, s.confirm, s.payCard, s.payApp, s.inquiry), waitingForModel = false, draft = null)
            is TaskState.WaitingConfirmation -> ex.copy(
                waitingForModel = false,
                draft = null,
                status = ExchangeStatus.NeedsConfirmation(
                    ConfirmationCopy.title(s.request), ConfirmationCopy.detail(s.request, appLabel(s.request.app)),
                    ConfirmationNotifier.requestKey(s),
                    ConfirmationCopy.note(s.request),
                    taskWide = s.taskWide,
                    showNumbers = ConfirmationCopy.isCall(s.request),
                ),
            )
            // 回答原样显示(不再有模型写的依据段);来源由运行记录里代码记下的那份给出
            // 交出回答后判定还没出来:先写「已结束,核对中」(0732 修法 E1);存下的结局回写后由 syncSaved 换上
            is TaskState.Succeeded -> (ex.endedAt.takeIf { it > 0 } ?: System.currentTimeMillis()).let { ended ->
                ex.copy(status = ExchangeStatus.Done(s.answer.trim(), null, s.verified, s.note, s.unconfirmed, s.reviewed,
                    judged = (ex.status as? ExchangeStatus.Done)?.judged ?: VerdictView.JUDGING, seen = (ex.status as? ExchangeStatus.Done)?.seen == true, endedAt = ended),
                    waitingForModel = false, draft = null, line = "", endedAt = ended)
            }
            is TaskState.Failed -> ex.copy(status = ExchangeStatus.Failed(s.reason, honestStop = s.stop != null), waitingForModel = false, draft = null, line = "",
                endedAt = ex.endedAt.takeIf { it > 0 } ?: System.currentTimeMillis())
            TaskState.Cancelled -> ex.copy(status = ExchangeStatus.Cancelled(paused = ex.pausing,
                question = if (ex.pausing) ai.xianhuang.agent.core.agent.ResumeCarry.pendingQuestion(ex.interactions) else null), waitingForModel = false, draft = null, line = "",
                endedAt = ex.endedAt.takeIf { it > 0 } ?: System.currentTimeMillis())
        }

        /**
         * 步骤列表:每件实际做过的事一行。读取类只在知道读的是哪里时出现,连着读同一处合成一行(「看了微信的聊天列表」);
         * 动作写「点击 · 微信」,那一步模型写了话就用它的话;没做成的按错误码说具体情况(界面变了、没找到、没反应),不显示错误码。
         * 最后一行的状态跟着这一问一答:在跑、等你、结束。
         */
        internal fun rows(ex: Exchange, labels: ToolLabels, appLabel: (String) -> String): List<StepRow> {
            val out = mutableListOf<StepRow>()
            val said = mutableSetOf<Int>()
            for (a in ex.activities) {
                // 「动作词 · 对象」(「查看应用 · 高德地图」「点击按钮 · 去结算」),和运行过程页同一套说法
                val text = labels.activity(a.label, a.subject, a.target, a.title, appLabel, a.input)
                if (a.kind == "observe") {
                    // 读成功了却不知道读的是哪里:不列;没读成的照样列出来
                    if (a.target.isNullOrBlank() && a.subject.isNullOrBlank() && !a.failed) continue
                    val subtitle = if (a.failed) ChatCopy.failedLabel(a.effect) else ""
                    val last = out.lastOrNull()
                    if (last?.title != text || last.subtitle != subtitle) out += StepRow(a.step, text, subtitle, StepState.Ok, at = a.atMs)
                } else {
                    val reason = if (said.add(a.step)) ex.notes[a.step].orEmpty() else ""
                    out += StepRow(a.step, text, if (a.failed) ChatCopy.failedLabel(a.effect) else "", StepState.Ok, reason, at = a.atMs)
                }
            }
            if (out.isEmpty()) return out
            // 最后一件事没做成(按记录的 failed 看,不按文字比)、或判定不是办成(0732 修法 E1,原 :2626 一律写 Ok):不打勾
            out[out.lastIndex] = out.last().copy(state = lastState(ex.status, ex.activities.lastOrNull { it.kind != "observe" || !it.target.isNullOrBlank() || !it.subject.isNullOrBlank() || it.failed }?.failed == true))
            return out
        }

        /**
         * 从运行记录读出的步骤(「从断点继续」的摘要用,见 [ResumeDigest]):和界面跟到的同一套 [rows],
         * 每步的说法先用调用里写的用意(reason),没有才用随调用写的话、再没有用动作名。
         */
        internal fun digestRows(events: List<RunEvent>, labels: ToolLabels = defaultLabels, appLabel: (String) -> String = { it }): List<StepRow> {
            val notes = HashMap<Int, String>()
            for (e in events) if (e is RunEvent.ModelReply && e.acted && e.tool != null) {
                val reason = e.argsJson?.let { a ->
                    runCatching { ((kotlinx.serialization.json.Json.parseToJsonElement(a) as? kotlinx.serialization.json.JsonObject)?.get("reason") as? kotlinx.serialization.json.JsonPrimitive)?.content }.getOrNull()
                }
                (reason?.trim()?.ifEmpty { null } ?: e.text.trim().ifEmpty { null })?.let { notes[e.step] = it }
            }
            return rows(Exchange("", emptyList(), ExchangeStatus.Cancelled(), live = false, activities = events.filterIsInstance<RunEvent.Activity>(), notes = notes), labels, appLabel)
        }

        /** 活动对象是一个 App(包名,分身带「 (user N)」)或网站(「网站 域名」)。 */
        private fun isPlace(target: String?): Boolean = target != null &&
            (target.startsWith(SITE_PREFIX) || ai.xianhuang.agent.core.tool.PACKAGE_NAME_RE.matches(target.substringBefore(" (user ").trim()))

        /**
         * 活动对象给人看的说法(见 [readableTarget]):包名换成 App 名(手机上查不到用内置知识里的名字),「网站 域名」只留域名;
         * 都查不到为 null,不露包名。
         */
        private fun where(target: String, appLabel: (String) -> String): String? = readableTarget(target, appLabel)

        internal fun fromTurn(t: Turn): Exchange {
            val status = when (t.status) {
                "succeeded" -> answerParts(t.outcome).let { (a, e) -> ExchangeStatus.Done(a, e, judged = ExchangeStatus.Done.judgedOf(t), seen = t.resultSeen, endedAt = t.endedAt) }
                "unverified" -> answerParts(t.outcome).let { (a, e) -> ExchangeStatus.Done(a, e, verified = false, note = t.note, unconfirmed = t.unconfirmed,
                    judged = ExchangeStatus.Done.judgedOf(t, doubtful = true), seen = t.resultSeen, endedAt = t.endedAt) }
                "cancelled" -> ExchangeStatus.Cancelled(Conversation.stopSummary(t))
                Conversation.PAUSED -> ExchangeStatus.Cancelled(Conversation.stopSummary(t), paused = true,
                    question = ai.xianhuang.agent.core.agent.ResumeCarry.pendingQuestion(t.interactions))
                Conversation.ELSEWHERE -> ExchangeStatus.Elsewhere(t.elsewhere.orEmpty())
                else -> ExchangeStatus.Failed(t.outcome, honestStop = t.stop != null)
            }
            // 插话的时刻按原话到「用户中途发的话」记录里认(旧记录没有就是 0,界面按原来的先后排)
            val steerTimes = t.interactions.filter { it.kind == "steer" }.toMutableList()
            // 晃儿替用户发起的一轮:标题、重新开始都用给人看的那一句,不用内部指令原文
            return Exchange(t.systemNote ?: t.userText, emptyList(), status, live = false, runId = t.runId,
                memoryNotes = t.memoryNotes, usedMemory = t.usedMemory, skillNotes = t.skillNotes,
                keptPage = t.keptPage, keptPageClosed = t.keptPageClosed, interactions = t.interactions, narrations = t.narrations,
                narrationTimes = t.narrationTimes, startedAt = t.at, endedAt = t.endedAt, share = LushuShareRow.of(t),
                lushuCard = t.card?.let(ai.xianhuang.agent.core.lushu.LushuCard::parse),
                runKey = t.runKey, parentRunKey = t.parentRunKey, stageRuns = t.stageRuns,
                system = t.systemNote != null || t.scheduled,
                safety = ai.xianhuang.agent.task.SafetyState(t.safetyNotes, t.safetyCounts),
                replies = t.replies.mapIndexed { i, r -> ai.xianhuang.agent.task.BodyReply(r, t.replyTimes.getOrElse(i) { 0L }) },
                steers = t.steers.mapIndexed { i, text ->
                    val at = steerTimes.indexOfFirst { it.answer == text }.takeIf { it >= 0 }?.let { steerTimes.removeAt(it).at } ?: 0L
                    SteerNote("turn-$i", text, SteerState.Joined, t.interruptedReplies.getOrNull(i)?.takeIf(String::isNotEmpty),
                        t.finishedReplies.getOrNull(i)?.takeIf(String::isNotEmpty), at = at)
                })
        }


        /** 消息末尾每个附件一行:「附件:/workspace/inbox/<名字>(<大小>)」;[files] 是复制进工作区后的 (路径, 字节数)。 */
        internal fun withAttachments(text: String, files: List<Pair<String, Long>>): String =
            AttachmentLines.compose(text, files.map { (p, n) -> p to sizeLabel(n) })

        fun sizeLabel(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "${(bytes + 512) / 1024} KB"
            else -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }
}

/**
 * 结果卡片上的回答和依据文字,只从这里取。新的回答不带依据段(来源由代码从证据账本里找,见 [evidenceSource]);
 * 旧的运行记录、对话文件里模型自己写在末尾的「依据:」段照旧拆出来。[evidence] 给了就直接用。
 */
fun answerParts(answer: String, evidence: String? = null): Pair<String, String?> =
    evidence?.trim()?.takeIf { it.isNotEmpty() }?.let { answer.trim() to it } ?: splitEvidence(answer)

/**
 * 回答的来源:所在的 App 或网站([place],不知道时为 null)、相关的画面编号,和逐条的说明([items],「第 3 步 · 12306 · 车次查询」)。
 * 从运行记录里取:有代码记下的来源(sources 事件)就用它;旧记录用最后存下画面的那一步。
 */
data class EvidenceSource(val place: String?, val screenshots: List<Int>, val items: List<String> = emptyList())

/** 见 [EvidenceSource];[appLabel] 把包名换成 App 名,网站和网址显示域名。 */
fun evidenceSource(events: List<RunEvent>, appLabel: (String) -> String = { it }): EvidenceSource {
    events.filterIsInstance<RunEvent.Sources>().lastOrNull()?.items?.takeIf { it.isNotEmpty() }?.let { list ->
        fun where(p: String?) = p?.let { sourcePlace(it, appLabel) }
        val items = list.map { s -> listOfNotNull(tr(R.string.step_number, s.step), where(s.place), s.title).joinToString(" · ") }
        return EvidenceSource(list.asReversed().firstNotNullOfOrNull { where(it.place) }, list.flatMap { it.mediaIds }.distinct(), items)
    }
    val shots = events.filterIsInstance<RunEvent.Media>()
    val lastStep = shots.maxOfOrNull { it.step } ?: return EvidenceSource(null, emptyList())
    val final = shots.filter { it.step == lastStep }
    val place = shots.lastOrNull { it.place != null }?.place?.let { if (it.startsWith(SITE_PREFIX)) it.removePrefix(SITE_PREFIX) else appLabel(it) }
    return EvidenceSource(place, final.map { it.mediaId }.distinct())
}

/** 运行记录里网页那一屏的「地方」写成「网站 <域名>」。 */
/** 动作对象里的「网站 域名」前缀(运行记录里地点的写法,见 RunEvent.placeLabel)。 */
internal const val SITE_PREFIX = "网站 "

/**
 * 来源里的地方(「来源」那一行和来源页都用它):「网站 域名」和网址显示域名,包名换成 App 名。
 * 命令和文件的运行记录写法是「内部工具名 + 参数」(`phone_system_command「pm list …」`、`read_file /a/b.txt`):
 * 换成工具给人看的名字,文件再带上文件名;整段命令不放在这一行里,来源页点开有原文。
 */
internal fun sourcePlace(place: String, appLabel: (String) -> String): String = when {
    place.startsWith(SITE_PREFIX) -> place.removePrefix(SITE_PREFIX)
    place.startsWith("http://") || place.startsWith("https://") -> runCatching { java.net.URI(place).host }.getOrNull() ?: place
    ai.xianhuang.agent.core.tool.PACKAGE_NAME_RE.matches(place) -> appLabel(place)
    else -> TOOL_PLACE.matchEntire(place)?.let { m ->
        sourceTools.name(m.groupValues[1])?.let { label ->
            listOfNotNull(label, m.groupValues[2].substringAfterLast('/').trim().takeIf { it.isNotEmpty() }).joinToString(" ")
        }
    } ?: place
}

private val sourceTools by lazy { ToolLabels(ai.xianhuang.agent.core.assembly.knownTools()) }

/** 命令、文件类来源在运行记录里的写法:工具名后面接「参数」(参数不显示),或接一个空格和路径(显示最后一段)。 */
private val TOOL_PLACE = Regex("""([a-z][a-z0-9_]*)(?:「.*| (.*))""", RegexOption.DOT_MATCHES_ALL)

/** 「来源」那一行:「来源 · 12306 · 2 张截图」;没有地方、没有截图时省掉那一段。 */
fun sourceLabel(source: EvidenceSource?): String = listOfNotNull(
    tr(R.string.source_label), source?.place, source?.screenshots?.size?.takeIf { it > 0 }?.let { trPlural(R.plurals.screenshots, it) },
).joinToString(" · ")

/**
 * 把答案拆成「结论」和「依据」。旧的运行记录、对话文件里,回答的最后一行以「依据:」开头;
 * 模型不一定照做,所以也认「证据 / 来源」和句末接着写的情况,之后的都算依据。
 * 认不出来时整段都是结论,回答下面不放「来源」。
 */
fun splitEvidence(answer: String): Pair<String, String?> {
    val m = EVIDENCE.find(answer) ?: return answer.trim() to null
    val evidence = answer.substring(m.range.last + 1).trim()
    val main = answer.substring(0, m.range.first + m.groupValues[1].length).trim()
    if (evidence.isEmpty() || main.isEmpty()) return answer.trim() to null
    return main to evidence
}

// 段首或句末标点之后,可带 markdown 的 **、#、- 等前缀
private val EVIDENCE = Regex("""(^|\n|[。.!！?？]\s*)[\s*#>\-]*\**(?:依据|证据|来源)\**\s*[:：]\**""")

/**
 * 工具在界面上的说法:工具声明里的 label(中文)按界面语言换成对应的资源;没有 label 的原样显示工具名。
 * 改名前的运行记录里的旧名按 [legacy] 认成现在的工具。
 */
class ToolLabels(private val tools: ToolIndex, private val legacy: LegacyNames = legacyNames()) {
    /** 工具在界面上的名字;一个名字都查不到时写「调用工具」,不露出工具名(0.6.16)。 */
    fun label(tool: String): String = name(tool) ?: tr(StepKind.Tool.res)

    /** 工具的声明(改名前的旧名也认);不认识为 null。 */
    fun info(tool: String): ai.xianhuang.agent.core.tool.ToolInfo? = tools[tool] ?: legacy.resolve(tool)?.let { tools[it] }

    /**
     * 工具给人看的名字:先按声明里的 label([TOOL_LABELS]),再按业务工具表([BIZ_TOOL_NAMES])、
     * 没写 label 的工具和控制工具表([EXTRA_TOOL_NAMES],手机、网页两套去掉前缀查);都没有为 null。
     */
    fun name(tool: String): String? {
        val declared = info(tool)
        declared?.label?.let { l -> return TOOL_LABELS[l]?.let { tr(it) } ?: l }
        val n = declared?.name ?: tool
        val res = BIZ_TOOL_NAMES[n] ?: EXTRA_TOOL_NAMES[n] ?: EXTRA_TOOL_NAMES[n.removePrefix("phone_").removePrefix("web_")]
        return res?.let { tr(it) }
    }

    companion object {
        /** 工具声明里的 label → 界面文字;中文资源与 label 一字不差(ToolLabelsTest 核对每个工具都有)。 */
        val TOOL_LABELS: Map<String, Int> = mapOf(
            "查看已装的 App" to R.string.tool_list_apps,
            "打开 App" to R.string.tool_open_app,
            "声明要做的事" to R.string.tool_phone_intent,
            "分享文字到 App" to R.string.tool_share_text,
            "编辑短信" to R.string.tool_compose_sms,
            "多应用比价" to R.string.tool_parallel_compare,
            "多应用同时办" to R.string.tool_parallel_run,
            "核对数字" to R.string.tool_check_numbers,
            "查以前做过的事" to R.string.tool_task_memory_search,
            "看以前做过的事" to R.string.tool_task_memory_read,
            "设闹钟" to R.string.tool_set_alarm,
            "设计时器" to R.string.tool_set_timer,
            "查看闹钟" to R.string.tool_show_alarms,
            "添加日程" to R.string.tool_add_calendar_event,
            "批量添加日程" to R.string.tool_calendar_bulk_insert,
            "拨滚轮" to R.string.tool_set_wheel,
            "滚动查找" to R.string.tool_scroll_find,
            "等待界面条件" to R.string.tool_wait_condition,
            "等待界面事件" to R.string.tool_wait_event,
            "提取界面数据" to R.string.tool_extract,
            "检查弹窗" to R.string.tool_check_dialog,
            "多点手势" to R.string.tool_gesture,
            "回到桌面" to R.string.tool_home_screen,
            "按住拖动" to R.string.tool_drag,
            // AI 电话
            "拨打电话" to R.string.tool_call_dial,
            "通话状态" to R.string.tool_call_state,
            "挂断电话" to R.string.tool_call_hangup,
            "电话交还给你" to R.string.tool_call_takeover,
            "系统命令" to R.string.tool_shell,
            "查找界面控件" to R.string.tool_find_element,
            "采集多屏内容" to R.string.tool_collect,
            "连续操作手机" to R.string.tool_phone_run,
            "处理文件" to R.string.tool_process_files,
            "运行自带脚本" to R.string.tool_run_script,
            "读文件" to R.string.tool_read_file,
            "写文件" to R.string.tool_write_file,
            "搜索文件" to R.string.tool_search_files,
            "导出文件" to R.string.tool_export_file,
            "看图" to R.string.tool_view_image,
            "打开网页" to R.string.tool_open_page,
            "切换网页标签" to R.string.tool_switch_tab,
            "切换网页版本" to R.string.tool_switch_version,
            "保持网页开着" to R.string.tool_keep_page,
            "定下 App 做完后留着还是关掉" to R.string.tool_app_after_task,
            "读网页" to R.string.tool_read_page,
            "查看下载" to R.string.tool_downloads,
            "查看网页收到的数据" to R.string.tool_network,
            "等网页变化" to R.string.tool_wait_page,
            "读取网页数据" to R.string.tool_read_script,
            "运行站点命令" to R.string.tool_site_command,
            "上传文件" to R.string.tool_upload,
            "遇到障碍" to R.string.tool_obstacle,
            "查找 App/网站知识" to R.string.tool_find_knowledge,
            "查找技能" to R.string.tool_find_skill,
            "读手机状态" to R.string.tool_device_status,
            "读应用存储占用" to R.string.tool_app_storage,
            "联网搜索" to R.string.tool_web_search,
            "记录比价" to R.string.tool_price_table,
            "加载工具" to R.string.tool_load_tools,
            "接着读结果" to R.string.tool_read_result,
            "更新计划" to R.string.tool_update_plan,
            "记到日程" to R.string.tool_plan_add,
            "经期关怀" to R.string.tool_cycle_care,
            "外卖跟进" to R.string.tool_order_followup,
            "打车结果卡" to R.string.tool_ride_result_card,
            "订单结果卡" to R.string.tool_order_result_card,
            "比价结果卡" to R.string.tool_price_compare_card,
            "询问卡" to R.string.tool_inquiry_card,
            "录制路书" to R.string.tool_record_lushu,
            "存进密码箱" to R.string.tool_vault_save,
            "填入密码箱里的密码" to R.string.tool_vault_fill,
            "查看 App/网站知识" to R.string.tool_read_knowledge,
            "查看技能" to R.string.tool_read_skill,
            "保存技能" to R.string.tool_save_skill,
            "查看设置" to R.string.tool_list_settings,
            "改设置" to R.string.tool_set_setting,
            "说明没办成的原因" to R.string.tool_explain_failure,
            "问你一个问题" to R.string.tool_ask_user,
            "请你处理" to R.string.tool_takeover,
            "请你同意" to R.string.tool_confirm,
            "等待" to R.string.tool_wait,
            "检查屏幕" to R.string.tool_diagnose,
            "返回" to R.string.tool_back,
            "按键" to R.string.tool_press_key,
            "看屏幕" to R.string.tool_observe,
            "读取界面元素" to R.string.tool_list_elements,
            "截图" to R.string.tool_screenshot,
            "滚动" to R.string.tool_scroll,
            "滑动" to R.string.tool_swipe,
            "点击" to R.string.tool_tap,
            "输入文字" to R.string.tool_type,
            "清空输入框" to R.string.tool_clear,
        )
    }
}
