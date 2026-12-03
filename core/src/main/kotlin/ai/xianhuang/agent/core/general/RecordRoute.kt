package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.routebook.BriefDialog
import ai.xianhuang.agent.core.routebook.RecordingBrief
import ai.xianhuang.agent.core.routebook.RecordingResult
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.USER_PROMPT
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.ok
import ai.xianhuang.agent.core.tool.str
import ai.xianhuang.agent.core.tool.strArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val RECORD_ROUTE = "record_route"

/**
 * 录制路书(设计见 docs/dev/route-recording.md):用户在对话里说清在哪个 App、要做成什么、到哪步算完成、哪里要停下确认之后,
 * 模型调它。先在对话里出一张确认卡片(带「录制结束后点左上角录完了」的提醒),用户点了开始才在本任务的副屏上打开那个 App、
 * 交给用户亲手示范;用户点左上角「录完了」即结束,返回时草稿已挂到这一轮的分享入口(不返点)。
 * 不动屏幕之外的东西、不上传:上传要用户在分享入口里自己预览、授权、点分享。
 */
internal object RecordRoute : AgentTool {
    // 不按需加载:只在用户在对话里发起的任务里给(App 那边才给端口),「我想录制路书」时模型要直接看得到它
    override val verb = Verb.RecordRoute
    override val label = "录制路书"
    override val risk = Risk.Read
    /** 自己开屏、自己等用户:不过锁屏关卡,也不当成只读的并行调用。 */
    override val offScreen = true
    override val def = ToolDef(RECORD_ROUTE,
        Prompts.tool(RECORD_ROUTE),
        mapOf(
            "app" to str("The app's name as the user said it."),
            "goal" to str("What the user wants done, in their words."),
            "done_when" to str("The screen or message that means it is done, in the user's words."),
            "stops" to strArray("Places where the user wants to stop and confirm by themselves; empty when they said there are none.", RecordingBrief.MAX_STOPS),
        ), listOf("app", "goal", "done_when"))

    override fun available(ctx: ToolContext) = ctx.config.routeRecording != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val port = ctx.config.routeRecording!!
        val said = a.str("app", max = 200)!!.trim()
        val stops = a.strList("stops", 0, RecordingBrief.MAX_STOPS).orEmpty()
        val pkg = BriefDialog.matchApp(said, port.apps()) ?: return fail("app_not_found", Feedback.format("record_route.app_not_found", "app" to said))
        val label = port.apps().first { it.first == pkg }.second
        val brief = RecordingBrief(label, pkg, a.str("goal", max = 1000)!!, a.str("done_when", max = 1000)!!, stops, stopsAsked = true).clipped()
        // 密码、验证码、卡号一类的字不收:不显示、不进草稿
        if (brief.sensitive) return fail("sensitive", Feedback["record_route.sensitive"])
        val prompt = ctx[USER_PROMPT] ?: return fail("no_user", Feedback["record_route.no_user"], recoverable = false)
        val start = port.startLabel()
        val answer = prompt.ask(port.confirmText(brief), listOf(start, port.editLabel()))
            ?: return fail("not_confirmed", Feedback["record_route.not_confirmed"])
        if (answer.trim() != start) return ok { put("started", false); put("user_said", answer.take(500)); put("message", Feedback["record_route.edit"]) }
        return when (val r = port.record(brief)) {
            is RecordingResult.Draft -> ok {
                put("recorded", true); put("steps", r.steps)
                r.achieved?.let { put("reached_done", it) }
                r.reason?.let { put("judge_reason", it.take(300)) }
                put("message", Feedback["record_route.draft"])
            }
            is RecordingResult.Rejected -> ToolExecution(buildJsonObject {
                put("ok", false); put("error", "not_shareable")
                put("message", Feedback.format("record_route.rejected", "why" to r.why.name)); put("recoverable", false)
                r.cause?.let { put("cause", it) }
                r.steps?.let { put("steps", it) }
            })
            is RecordingResult.NotStarted -> ToolExecution(buildJsonObject {
                put("ok", false); put("error", "not_started")
                put("message", Feedback.format("record_route.not_started", "why" to r.why.name)); put("recoverable", false)
                r.cause?.let { put("cause", it.take(100)) }
                r.hint?.let { put("cause_hint", it.take(300)) }
            })
        }
    }
}
