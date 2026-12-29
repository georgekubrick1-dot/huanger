package ai.xianhuang.agent.core.inquiry

import ai.xianhuang.agent.core.tool.markShown
import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.biz.BizCardItem
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.ok
import ai.xianhuang.agent.core.tool.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * inquiry_card(0.7.2.7):在对话里留一张不等回答的询问卡(经期「生理期来了吗」这类定时跟进里用,任务发完就结束)。
 * 卡头「询问」,按钮按 actions:回一句话(用户点了就当用户发了这句话,晃儿接着办)、跳 App 里的页面、关闭。
 * 任务里要停下来等回答的,用 ask_user 的 card=inquiry。
 */
internal object InquiryCardTool : AgentTool {
    override val verb = Verb.InquiryCard
    override val label = "询问卡"
    override val risk = Risk.Read
    override val offScreen = true

    override val def = ToolDef(Inquiry.TOOL, Prompts.tool(Inquiry.TOOL), mapOf(
        "question" to str("The question, one short line."),
        "detail" to str("Optional one or two short lines under the question."),
        "actions" to buildJsonObject {
            put("type", "array"); put("minItems", 1); put("maxItems", 3)
            put("description", "1-3 buttons, the first is the main one. kind reply: tapping sends reply (or the label) as the user's message; navigate: opens an in-app page (target); dismiss: just closes the card.")
            put("items", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("label", buildJsonObject { put("type", "string"); put("description", "Button text, at most 20 characters.") })
                    put("kind", str("What the button does: reply (default) sends the reply text as the user's message; navigate opens the page in target; dismiss closes the card.", InquiryAction.KINDS))
                    put("target", str("For kind=navigate: the page to open.", InquiryAction.TARGETS))
                    put("reply", buildJsonObject { put("type", "string"); put("description", "What the user says when tapping it; defaults to the label.") })
                })
                put("required", JsonArray(listOf(JsonPrimitive("label"))))
            })
        },
    ), listOf("question", "actions"))

    override fun available(ctx: ToolContext) = ctx.config.inquiryCards != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val port = ctx.config.inquiryCards ?: return fail("unavailable", "Inquiry cards are not available in this task.")
        val question = a.str("question", max = 300)!!.trim()
        val detail = a.str("detail", max = 600)?.trim()
        val actions = Inquiry.parse(a.o["actions"] as? JsonArray)?.distinctBy { it.label }
            ?: throw ArgError("actions", "1-3 buttons, each with a label; kind is reply, navigate (target ${InquiryAction.TARGETS.joinToString("|")}) or dismiss")
        if (actions.isEmpty() || actions.size > 3) throw ArgError("actions", "give 1 to 3 buttons")
        val runId = port.runId() ?: ctx.config.runSpec?.id?.value ?: "inquiry"
        val extra = buildMap {
            put(Inquiry.K_QUESTION, question)
            detail?.let { put(Inquiry.K_DETAIL, it) }
            put(Inquiry.K_ACTIONS, Inquiry.encode(actions))
        }
        port.publish(BizCardBatch(runId, Inquiry.TOOL, listOf(BizCardItem(Inquiry.TYPE, "inquiry-" + ctx.clock(), question, extra = extra)), ctx.clock()))
        return ok { markShown("inquiry card"); put("shown", true); put("note", "The card is in the conversation; this run does not wait for the answer. When the user taps a reply button it arrives as their next message.") }
    }
}
