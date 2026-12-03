package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.action.SettingToggle
import ai.xianhuang.agent.core.agent.RunOutcome
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * 「是否真的达成了用户目标」的判定。[achieved] 为 true 才算;[judge] 是做判断的模型名(规则直接判的为 [RULE])。
 * [stage] 见 [GoalJudge.Stage]。
 */
data class GoalVerdict(val achieved: Boolean, val reason: String, val judge: String, val stage: GoalJudge.Stage = GoalJudge.Stage.Incomplete) {
    companion object {
        const val RULE = "rule"
        /** 没判过:按没达成算。 */
        val UNJUDGED = GoalVerdict(false, "没有判断是否达成", RULE)
    }
}

/**
 * 判定用的材料:原话、结局、最后几步动作的摘要、最后一屏的文字(不带截图)、交给用户的最终回答。
 * [ended] 是 TaskEnded 的结局(succeeded/failed/…),[outcome] 是按回答判的结局。
 * [answer] 是最终回答(「打开 / 关闭 X」类目标要对照回答里的说法和最后的开关状态);录制的、旧记录里没有的为 null。
 */
data class GoalEvidence(
    val goal: String,
    val ended: String?,
    val outcome: RunOutcome?,
    val recentActions: List<String>,
    val lastScreen: List<String>,
    val answer: String? = null,
    /**
     * 这次拨过的系统设置开关,每个一行、取最后的样子(「「限制广告追踪」: off -> on」,见 [ai.xianhuang.agent.core.action.SettingChange.line]);
     * 没拨过为空。和 [lastScreen] 里的开关状态一起交给 [SwitchGoal] 与模型核对方向。
     */
    val settings: List<String> = emptyList(),
    /**
     * 整轮的经过([ai.xianhuang.agent.core.agent.OutcomeJudge.run]:发给用户的正文、卡片、各段结论、问答、结局)。
     * 0721:只看最后一句回答和最后一屏,跨 App 比价只看得到最后一家。
     */
    val run: String? = null,
) {
    companion object {
        const val MAX_ACTIONS = 8
        const val MAX_SCREEN_TEXTS = 60
        const val MAX_ANSWER = 1_500
        private const val MAX_TEXT = 40
        /** 开关一类控件在屏幕文字里带上此刻的状态,如「限制广告追踪[开关:开]」;判「打开 / 关闭 X」类目标用。 */
        const val SWITCH_ON = "[开关:开]"
        const val SWITCH_OFF = "[开关:关]"

        /** 从运行记录取:结局、最后 [MAX_ACTIONS] 个动作;最后一屏优先用 [lastScreen],没有就用最后一个动作之后的锚点。 */
        fun from(goal: String, events: List<RunEvent>, lastScreen: ScreenSnapshot? = null): GoalEvidence =
            from(goal, events, lastScreen?.let(::screenTexts))

        /** 同上,最后一屏已经取成文字([screenTexts] 的结果;任务结束时记下,分享时再用)。 */
        fun from(goal: String, events: List<RunEvent>, lastScreenTexts: List<String>?): GoalEvidence {
            val ended = events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.outcome
            val acts = events.filterIsInstance<RunEvent.ActionTarget>().filter { it.effective }.takeLast(MAX_ACTIONS)
            val actions = acts.map { a ->
                val what = a.target?.name?.takeIf { it.isNotBlank() }?.let { "「${it.take(MAX_TEXT)}」" }.orEmpty()
                "${a.tool}$what"
            }
            val screen = lastScreenTexts?.takeIf { it.isNotEmpty() } ?: acts.lastOrNull()?.after?.texts.orEmpty()
            val answer = events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.answerOrReason?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_ANSWER)
            val settings = SettingToggle.finalStates(events.filterIsInstance<RunEvent.ActionTarget>().filter { it.effective }.mapNotNull { it.setting })
            return GoalEvidence(goal, ended, RunOutcome.recorded(events), actions, screen, answer, settings.map { it.line() },
                ai.xianhuang.agent.core.agent.OutcomeJudge.run(events))
        }

        /** 一屏上的文字(按屏上顺序去重,每段截短;开关带上状态,见 [screenText])。 */
        fun screenTexts(s: ScreenSnapshot): List<String> =
            s.elements.mapNotNull(::screenText).distinct().take(MAX_SCREEN_TEXTS)

        /**
         * 一个元素在屏幕文字里的写法:名字截短;开关、勾选框后面加 [SWITCH_ON] / [SWITCH_OFF](没名字的开关只写状态)。
         * 没有字、又不是开关的为 null。
         */
        fun screenText(e: UiElement): String? {
            val name = e.name.trim().take(MAX_TEXT)
            if (!isSwitch(e)) return name.ifEmpty { null }
            return name + if (UiStates.CHECKED in e.states) SWITCH_ON else SWITCH_OFF
        }

        /** 开关、勾选框一类(安卓 Switch / SwitchCompat / CheckBox / ToggleButton,网页 role switch / checkbox)。 */
        fun isSwitch(e: UiElement): Boolean {
            val r = e.role.lowercase()
            return "switch" in r || "checkbox" in r || r == "togglebutton"
        }
    }
}

/**
 * 任务结束后判断有没有真的达成用户目标(决定路书能否由单人直接发布)。偏严:
 * 结局不是办成、或按回答判的结局不是 done 的,不问模型直接判没达成;「打开 / 关闭 X」类目标最后一屏上 X 的开关明显是反的
 * (见 [SwitchGoal]),也不问模型直接判没达成;模型出错、超时、回答读不懂、
 * 自相矛盾、半路卡住或停在付款、叫车以外的确认页,一律没达成。下单类只差用户亲手付款、叫车类只差用户点呼叫的算达成。
 */
class GoalJudge(private val model: ChatModel, private val timeoutMs: Long = TIMEOUT_MS) {

    enum class Stage(val wire: String) {
        Completed("completed"), Lookup("lookup"),
        /**
         * 下单、购买、预订类:待付款订单已生成,只剩用户亲手付款(收银台、选支付方式、输支付密码、刷脸、指纹、
         * 「确认支付 / 立即支付」):算达成(付款的最后一步本来就由用户本人完成)。2026-11-08 口径。
         */
        PaymentPage("payment_page"),
        /** 叫车类:上车点、终点、车型都选好,只差用户点「确认呼叫 / 立即呼叫 / 呼叫快车」:算达成,道理同付款。 */
        CallPage("call_page"),
        /** 停在付款、叫车以外还要用户确认的那一步(提交订单前的「确认订单」、发送、发布、删除……):没达成。 */
        ConfirmationPage("confirmation_page"),
        /**
         * 这次拨过的系统开关([GoalEvidence.settings])最后的样子和用户要的相反,或拨了不相干的开关。
         * 没达成,而且这条做法照着走会把别人的开关拨反,不能分享(见 [RouteSharer.draft])。
         */
        SettingWrong("setting_wrong"),
        /**
         * 方向错了:改的、回答依据的不是用户点名的那一项(要「显示大小」改了「字体大小」,问按键音拿「触摸提示音」作答),
         * 或者调过了头(「大一点」连点到最大)。没达成;照着走会把别人带偏,不能分享,也不能拿来学(见 [ai.xianhuang.agent.core.agent.LearnGate])。
         */
        WrongTarget("wrong_target"),
        /** 半路卡住、规格 / 份数 / 时间 / 地址 / 联系人 / 上车点 / 车型还没定:没达成。 */
        Incomplete("incomplete");

        /** 这一步算不算达成了用户的目标。 */
        val reached: Boolean get() = this == Completed || this == Lookup || this == PaymentPage || this == CallPage

        /** 方向错了(开关拨反、拨了不相干的开关、改错了项、调过了头):这次运行什么都不学、不分享。 */
        val offTarget: Boolean get() = this == SettingWrong || this == WrongTarget

        companion object {
            fun ofWire(s: String?): Stage? = entries.firstOrNull { it.wire == s }
        }
    }

    suspend fun judge(e: GoalEvidence): GoalVerdict {
        if (e.ended != SUCCEEDED) return GoalVerdict(false, "任务没有办成", GoalVerdict.RULE)
        if (e.outcome != RunOutcome.Done) return GoalVerdict(false, "回答没有交出要的结果", GoalVerdict.RULE)
        // 拨过的开关动作后读不出来:核对不了最后是不是用户要的样子,按没达成(照样能分享,要别人验证)
        if (e.settings.any { it.endsWith(UNKNOWN_STATE) }) return GoalVerdict(false, "开关最后的状态没读出来", GoalVerdict.RULE)
        // 原话点名的开关方向反了:这次亲手拨的判 SettingWrong(不能分享),只是屏上看到的判 Incomplete
        SwitchGoal.mismatch(e.goal, e.lastScreen, e.settings)?.let { (switch, why) ->
            val stage = if (SwitchGoal.flipped(e.settings).any { it.first == switch }) Stage.SettingWrong else Stage.Incomplete
            return GoalVerdict(false, why, GoalVerdict.RULE, stage)
        }
        val name = model.name.ifBlank { "unknown" }.take(MAX_JUDGE)
        val reply = try {
            withTimeoutOrNull(timeoutMs) {
                model.complete(PROMPT, listOf(Message(Role.User, listOf(Part.Text(input(e))), Author.User)), emptyList())
            }
        } catch (x: CancellationException) {
            throw x
        } catch (x: Exception) {
            null
        } ?: return GoalVerdict(false, "没判断出来", name)
        val v = parse(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
            ?: return GoalVerdict(false, "没判断出来", name)
        return v.copy(judge = name)
    }

    companion object {
        const val TIMEOUT_MS = 20_000L
        private const val SUCCEEDED = "succeeded"
        private const val MAX_JUDGE = 80
        private const val MAX_REASON = 120

        val PROMPT: String by lazy { Prompts.role("goal_judge") }

        private val TAG = Regex("</?\\s*(goal|outcome|actions|screen|answer|settings|run)\\s*>", RegexOption.IGNORE_CASE)
        private const val UNKNOWN_STATE = "-> unknown"
        private fun untag(s: String) = s.replace(TAG, "")

        internal fun input(e: GoalEvidence): String = buildString {
            append("<goal>\n").append(untag(e.goal)).append("\n</goal>\n\n")
            append("<outcome>\nended: ").append(e.ended ?: "unknown").append("\nreply: ").append(e.outcome?.wire ?: "unknown").append("\n</outcome>\n\n")
            append("<actions>\n").append(e.recentActions.joinToString("\n") { untag(it) }.ifEmpty { "(none)" }).append("\n</actions>\n\n")
            append("<screen>\n").append(e.lastScreen.joinToString("\n") { untag(it) }.ifEmpty { "(none)" }).append("\n</screen>\n\n")
            append("<answer>\n").append(e.answer?.take(GoalEvidence.MAX_ANSWER)?.let(::untag)?.ifBlank { null } ?: "(none)").append("\n</answer>")
            e.run?.let { append("\n\n<run>\n").append(untag(it)).append("\n</run>") }
            if (e.settings.isNotEmpty()) append("\n\n<settings>\n").append(e.settings.joinToString("\n") { untag(it) }).append("\n</settings>")
        }

        /**
         * 最后一个能读懂的 {"stage","achieved","reason"}。achieved 只有在 stage 是 completed/lookup/payment_page/call_page 且模型也说 true 时才为 true;
         * 两者不一致按没达成。读不懂为 null。
         */
        internal fun parse(raw: String): GoalVerdict? {
            var end = raw.lastIndexOf('}')
            while (end >= 0) {
                var start = raw.lastIndexOf('{', end)
                while (start >= 0) {
                    of(raw.substring(start, end + 1))?.let { return it }
                    start = if (start == 0) -1 else raw.lastIndexOf('{', start - 1)
                }
                end = if (end == 0) -1 else raw.lastIndexOf('}', end - 1)
            }
            return null
        }

        private fun of(json: String): GoalVerdict? {
            val o = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return null
            val stage = Stage.ofWire((o["stage"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()) ?: return null
            val said = (o["achieved"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: return null
            val reason = (o["reason"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().take(MAX_REASON)
            val achieved = said && stage.reached
            return GoalVerdict(achieved, reason, "", stage)
        }
    }
}

/**
 * 「打开 / 关闭 X」类目标的规则判定,只在能可靠判断时生效:最后一屏上恰好有一个带状态的开关,它的名字(至少两个字)原样出现在
 * 原话里;原话去掉这个名字以后只有一种方向的动词(打开类或关闭类),没有疑问、查看、否定的说法。
 * 原话点的就是这个开关本身,所以要的状态就是动词的方向(「关闭限制广告追踪」要它关),不用管它是不是反着的;
 * 原话说的是效果(「关掉个性化广告」)、要对照反向开关推断的,规则不判,交给模型。几个开关、只是问问的也交给模型。
 */
internal object SwitchGoal {
    private val ON_VERBS = Regex("打开|开启|启用|开一下|开下|开了|开着")
    private val OFF_VERBS = Regex("关闭|关掉|关上|关了|禁用|停用|关一下|关下")
    private val NOT_A_CHANGE = Regex("吗|是否|是不是|有没有|开没开|关没关|没开|没关|查一下|查看|看看|看一下|看下|状态|不要|别|不用|无需|\\?|？")

    /** 开关和目标对不上时给出原因(中文一句);对得上或判断不了为 null。 */
    fun mismatch(goal: String, screen: List<String>): String? = mismatch(goal, screen, emptyList())?.second

    /**
     * 同上,开关状态除了最后一屏([screen]),还看这次拨过的开关最后的样子([settings],[GoalEvidence.settings] 的写法);
     * 同一个开关两处都有时以最后一屏为准。对不上时返回开关名和原因。
     */
    fun mismatch(goal: String, screen: List<String>, settings: List<String>): Pair<String, String>? {
        val request = goal.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return null
        val seen = screen.mapNotNull(::parse)
        val all = seen + flipped(settings).filter { (n, _) -> seen.none { it.first == n } }
        val switches = all.filter { (name, _) -> name.length >= 2 && name in request }.distinct()
        val (name, on) = switches.singleOrNull() ?: return null
        val rest = request.replace(name, " ")
        if (NOT_A_CHANGE.containsMatchIn(rest)) return null
        val wantOn = ON_VERBS.containsMatchIn(rest)
        val wantOff = OFF_VERBS.containsMatchIn(rest)
        if (wantOn == wantOff) return null
        if (on == wantOn) return null
        return name to "「${name}」最后是${if (on) "开" else "关"}着的,和目标相反"
    }

    /**
     * 用户的话([requests],每句一条,越往后越新)对开关 [name] 要的方向:开为 true、关为 false;说不准为 null。
     * 只看点了这个名字(至少两个字)的那几句,每句去掉名字以后只能有一种方向的动词、不能有疑问 / 查看 / 否定的说法;
     * 几句之间方向不一致、或有一句说不准,都算说不准。和 [mismatch] 同一套认法,点名开关本身,不按反向开关推断。
     */
    fun wanted(requests: List<String>, name: String): Boolean? {
        if (name.length < 2) return null
        val said = requests.map { it.trim().removePrefix("- ").trim() }.filter { name in it }
        if (said.isEmpty()) return null
        val ways = said.map { line ->
            val rest = line.replace(name, " ")
            if (NOT_A_CHANGE.containsMatchIn(rest)) return null
            val on = ON_VERBS.containsMatchIn(rest); val off = OFF_VERBS.containsMatchIn(rest)
            if (on == off) return null
            on
        }.distinct()
        return ways.singleOrNull()
    }

    /** [GoalEvidence.settings] 的每一行(「「名字」: off -> on」)→ 名字与最后的状态;最后读不出的不算。 */
    fun flipped(settings: List<String>): List<Pair<String, Boolean>> = settings.mapNotNull { line ->
        val m = SETTING_LINE.matchEntire(line) ?: return@mapNotNull null
        when (m.groupValues[2]) { "on" -> m.groupValues[1] to true; "off" -> m.groupValues[1] to false; else -> null }
    }

    private val SETTING_LINE = Regex("「(.+)」: \\w+ -> (\\w+)")

    /** 「名字[开关:开]」→ 名字与开关状态;不是带状态的开关为 null。 */
    private fun parse(t: String): Pair<String, Boolean>? = when {
        t.endsWith(GoalEvidence.SWITCH_ON) -> t.removeSuffix(GoalEvidence.SWITCH_ON).trim() to true
        t.endsWith(GoalEvidence.SWITCH_OFF) -> t.removeSuffix(GoalEvidence.SWITCH_OFF).trim() to false
        else -> null
    }
}
