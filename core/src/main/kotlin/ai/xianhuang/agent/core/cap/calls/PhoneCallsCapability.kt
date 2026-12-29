package ai.xianhuang.agent.core.cap.calls

import ai.xianhuang.agent.core.action.CallNumbers
import ai.xianhuang.agent.core.capability.Capability
import ai.xianhuang.agent.core.capability.CapabilityKey
import ai.xianhuang.agent.core.capability.CapabilityStatus
import ai.xianhuang.agent.core.capability.PromptEnv
import ai.xianhuang.agent.core.gate.ConfirmationRequest
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Outcome
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.bool
import ai.xianhuang.agent.core.tool.capField
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.okObj
import ai.xianhuang.agent.core.tool.str
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

const val CALLS = "calls"

/**
 * AI 电话(外呼):拨出、查状态、挂断、交还机主。能力总是装上,工具只在宿主给了 [PhoneCallPort] 时提供
 * (官网版、用户开了「AI 电话」)。拨号前每一通都要用户在确认卡上同意(见 [PhoneCallDial]);没有「本次任务内都允许」。
 */
internal class PhoneCallsCapability(val port: PhoneCallPort?, val conversationId: String?) : Capability {
    override val id = CALLS
    override fun status(): CapabilityStatus = when {
        port == null -> CapabilityStatus.Unavailable("the AI phone is not set up on this device")
        else -> port.unavailable()?.let { CapabilityStatus.Degraded(it) } ?: CapabilityStatus.Available
    }
    override fun tools(): List<AgentTool> = TOOLS
    override fun sections(env: PromptEnv): List<String> =
        if (TOOLS.none { it.name in env.offered }) emptyList() else listOf(env.gate(Prompts.capability(CALLS)))
    override fun onTaskStart(ctx: ToolContext) { ctx[KEY] = this }

    companion object {
        val KEY = CapabilityKey<PhoneCallsCapability>(CALLS)
        val TOOLS: List<AgentTool> = listOf(PhoneCallDial, PhoneCallState, PhoneCallHangup, PhoneCallTakeover)
    }
}

/** 确认卡与一次性同意上用的「App」:不是哪个 App,是 AI 电话这件事。写成包名的样子,卡片上不显示这一栏。 */
const val CALL_CONFIRM_APP = "ai.xianhuang.call"

/** 能拨的号码:规范后是 7–15 位数字(可带 +);带 * # 的是 MMI / USSD,不拨。 */
internal object CallTargets {
    private val DIALABLE = Regex("^\\+?\\d{7,15}$")

    /** 规范后的号码;不是普通电话号码为 null。 */
    fun dialable(raw: String): String? {
        val kept = raw.filter { it.isDigit() || it == '+' || it == '＋' || it == '*' || it == '#' }
        if (kept.any { it == '*' || it == '#' }) return null
        return CallNumbers.normalize(raw).takeIf { DIALABLE.matches(it) }
    }

    /** 这个号码在用户这次说的话(含他点的选项)里出现过。 */
    fun saidByUser(number: String, said: List<String>?): Boolean =
        CallNumbers.asked(said).any { CallNumbers.same(it, number) }

    /** 卡上「内容」一栏:这通电话为了什么、要问什么。也是同意绑定的内容:两次调用的目标或问题不一样,同意就对不上。 */
    fun cardContent(task: PhoneCallTask): String = capField(buildString {
        append(task.goal.trim())
        task.questions.forEachIndexed { i, q -> append("\n").append(i + 1).append(". ").append(q.trim()) }
        // 语言也是同意的一部分:卡上看得到这通用英语打
        if (task.language == PhoneCallTask.LANG_EN) append("\n(English call / 用英语通话)")
    })

    fun request(number: String, task: PhoneCallTask) =
        ConfirmationRequest(IrrevAction.other, number, cardContent(task), null, CALL_CONFIRM_APP)
}

private fun calls(ctx: ToolContext) = ctx[PhoneCallsCapability.KEY]!!
private fun port(ctx: ToolContext) = calls(ctx).port!!
private fun hasPort(ctx: ToolContext) = ctx[PhoneCallsCapability.KEY]?.port != null

internal object PhoneCallDial : AgentTool {
    const val NAME = ai.xianhuang.agent.core.action.ConfirmDecision.CALL_DIAL_TOOL
    override val verb = Verb.CallDial
    override val capability = CALLS
    override val label = "拨打电话"
    override val offScreen = true
    override val risk = Risk.Write
    override val def = ToolDef(NAME, Prompts.tool(NAME), mapOf(
        "number" to str("The phone number to call, exactly as the user gave it."),
        "goal" to str("What this call is for, in one or two sentences. At most ${PhoneCallTask.MAX_GOAL} characters."),
        "questions" to buildJsonObject {
            put("type", "array")
            put("description", "The questions to ask, in order, one item each. 1 to ${PhoneCallTask.MAX_QUESTIONS} items, each at most ${PhoneCallTask.MAX_QUESTION} characters.")
            putJsonObject("items") { put("type", "string") }
        },
        "context" to str("Background the caller may share when asked: who is calling on whose behalf, a one or two sentence introduction, and the answers to common questions that the user gave or this task found (unknown details are left out). At most ${PhoneCallTask.MAX_CONTEXT} characters."),
        "opening" to str("On whose behalf and why, as a short clause for the opening line, e.g. 「受某某公司招聘同事委托，想跟您确认几个情况」; in an English call a full clause starting with \"I'm calling\", e.g. \"I'm calling for the hiring team at Acme about the job you applied for\". At most ${PhoneCallTask.MAX_OPENING} characters."),
        "language" to str("The language spoken on this call: zh (Mandarin Chinese) or en (English). Write goal, questions, context and opening in that language. When omitted it follows the language of goal and questions.", enum = PhoneCallTask.LANGUAGES),
        "wait" to bool("true (default): return when the call has ended and its result is organized. false: return once the call is placed; read the result later with phone_call_state."),
    ), listOf("number", "goal", "questions"))

    override fun available(ctx: ToolContext) = hasPort(ctx)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val cap = calls(ctx)
        val port = port(ctx)
        val raw = a.str("number", min = 3, max = 40)!!
        val goal = a.str("goal", max = PhoneCallTask.MAX_GOAL)!!.trim()
        val questions = a.strList("questions", 1, PhoneCallTask.MAX_QUESTIONS, PhoneCallTask.MAX_QUESTION)!!.map { it.trim() }
        val language = a.str("language", min = 0, max = 8)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (language != null && language !in PhoneCallTask.LANGUAGES) throw ArgError("language", "must be zh or en")
        val task = PhoneCallTask(
            goal = goal,
            questions = questions,
            context = a.str("context", min = 0, max = PhoneCallTask.MAX_CONTEXT).orEmpty().trim(),
            opening = a.str("opening", min = 0, max = PhoneCallTask.MAX_OPENING).orEmpty().trim(),
            language = language ?: PhoneCallTask.inferLanguage(goal, questions),
        )
        val wait = a.bool("wait", true)
        val number = CallTargets.dialable(raw)
            ?: throw ArgError("number", "must be an ordinary phone number of 7 to 15 digits; service codes with * or # are not dialed")
        if (CallNumbers.normalize(number) in CallNumbers.EMERGENCY || port.emergency(number)) {
            return fail("emergency_number", "Emergency numbers are not dialed by the AI phone; the user calls them in person.", recoverable = false)
        }
        // 号码必须出自用户这次说的话(或他点的选项):屏幕上、网页里、模型自己推出来的号码不拨
        if (!CallTargets.saidByUser(number, ctx.config.utterances?.asked)) {
            return fail("number_not_from_user", "This number does not appear in what the user said in this task. Ask the user for the number, or to confirm it, and call again with the number they give.")
        }
        port.unavailable()?.let { return fail("call_unavailable", it) }
        // 每一通都要用户在卡上同意这一次:同意由确认关卡记着,执行入口核对后放进 approvedCall(见 ConfirmDecision)
        val request = CallTargets.request(number, task)
        val approved = ctx.approvedCall
        ctx.approvedCall = null
        if (approved != request) {
            return ToolExecution(okObj { put("asked", true) }, outcome = Outcome.Confirm(request, CALL_CONFIRM_APP))
        }
        val started = System.currentTimeMillis()
        val result = port.dial(number, task, cap.conversationId, wait)
        return ToolExecution(result, waitMs = System.currentTimeMillis() - started)
    }

    /**
     * 这通电话的结果记进核查材料:电话不在屏幕上,交付核对时没有读屏可看,不记的话「打通了、问到了什么」会被当成没有依据
     * (真机上核对的模型判过「无法验证电话确实拨出」)。只在真的拨过(结果里有通话状态)时记。
     */
    override fun observations(o: JsonObject, r: ToolExecution, log: ai.xianhuang.agent.core.tool.EvidenceLog): List<Observation> =
        CallFacts.text(r.content)?.let { listOf(Observation(ObsKind.Fact, it, source = "phone call")) }.orEmpty()
}

/** 把拨号结果写成给核查看的几行字(中文,和回答的说法对得上)。 */
internal object CallFacts {
    private val STATUS = mapOf(
        "completed" to "问完，正常结束", "inconvenient" to "对方表示不方便，已礼貌结束", "cut_off" to "接通后没问完就断了",
        "no_answer" to "没有接通", "hung_up_by_user" to "机主挂断", "taken_over" to "机主接管", "failed" to "出错",
    )

    fun text(c: JsonObject): String? {
        fun s(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        val status = s(c, "status")?.takeIf { it in STATUS } ?: return null
        return buildString {
            append("电话结果(AI 电话工具拨出并通话后返回)\n")
            append("通话结果:").append(STATUS[status]).append('\n')
            append("是否接通:").append(if (s(c, "connected") == "true") "是" else "否").append('\n')
            s(c, "durationSec")?.let { append("通话时长:").append(it).append(" 秒\n") }
            (c["answers"] as? JsonArray)?.filterIsInstance<JsonObject>()?.forEachIndexed { i, a ->
                append("问题 ").append(i + 1).append(":").append(s(a, "question").orEmpty()).append(" —— ")
                append(if (s(a, "status") == "answered") "已确认" else "未确认(没有得到确切回答；如实记为未确认)")
                s(a, "points")?.let { append("；").append(it) }
                s(a, "quote")?.let { append("；原话「").append(it).append("」") }
                append('\n')
            }
            (c["calleeQuestions"] as? JsonArray)?.filterIsInstance<JsonObject>()?.forEach { q ->
                append("对方提问:").append(s(q, "question").orEmpty()).append(if (s(q, "answered") == "true") "(已答)" else "(未答，待回复)").append('\n')
            }
            (c["followUp"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.forEach { append("需跟进:").append(it).append('\n') }
            s(c, "conclusion")?.takeIf { it.isNotBlank() }?.let { append("结论:").append(it).append('\n') }
            if (s(c, "recordingSaved") == "true") append("录音:已保存\n")
            // 交付核对看的就是这几行:接通了就能交回,没问到确切回答的如实写明,不为它退回重做;有这样的题时结局另由
            // CallAnswers 判「只办成一部分」
            if (s(c, "connected") == "true") append("说明:这通电话已经打完并整理。标「未确认」的问题没有问到确切回答，回答里逐题如实写明并列为待跟进，就可以照常交回，不需要重拨，也不需要为此再问用户。\n")
        }.trim()
    }
}

internal object PhoneCallState : AgentTool {
    const val NAME = "phone_call_state"
    override val verb = Verb.CallState
    override val capability = CALLS
    override val label = "通话状态"
    override val offScreen = true
    override val risk = Risk.Read
    override val def = ToolDef(NAME, Prompts.tool(NAME), emptyMap(), emptyList())
    override fun available(ctx: ToolContext) = hasPort(ctx)
    override suspend fun execute(a: Args, ctx: ToolContext) = ToolExecution(port(ctx).state())
}

internal object PhoneCallHangup : AgentTool {
    const val NAME = "phone_call_hangup"
    override val verb = Verb.CallHangup
    override val capability = CALLS
    override val label = "挂断电话"
    override val offScreen = true
    override val risk = Risk.Write
    override val def = ToolDef(NAME, Prompts.tool(NAME), emptyMap(), emptyList())
    override fun available(ctx: ToolContext) = hasPort(ctx)
    override suspend fun execute(a: Args, ctx: ToolContext) = ToolExecution(port(ctx).hangup())
}

internal object PhoneCallTakeover : AgentTool {
    const val NAME = "phone_call_takeover"
    override val verb = Verb.CallTakeover
    override val capability = CALLS
    override val label = "电话交还给你"
    override val offScreen = true
    override val risk = Risk.Write
    override val def = ToolDef(NAME, Prompts.tool(NAME), emptyMap(), emptyList())
    override fun available(ctx: ToolContext) = hasPort(ctx)
    override suspend fun execute(a: Args, ctx: ToolContext) = ToolExecution(port(ctx).takeover())
}
