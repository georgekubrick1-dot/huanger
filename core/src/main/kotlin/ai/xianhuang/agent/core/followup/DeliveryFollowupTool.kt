package ai.xianhuang.agent.core.followup

import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.notDoneObj
import ai.xianhuang.agent.core.tool.markRefused
import ai.xianhuang.agent.core.tool.markVerified
import ai.xianhuang.agent.core.memory.MemoryKind
import ai.xianhuang.agent.core.memory.MemoryRejected
import ai.xianhuang.agent.core.memory.MemorySource
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.bool
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.ok
import ai.xianhuang.agent.core.tool.str
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val ORDER_FOLLOWUP = "order_followup"

/**
 * 外卖、点餐、团购下单后的主动跟进(见 [DeliveryFollowup]):建一组查单 + 问反馈、撤一组(订单取消、用户说收到了)、
 * 记下用户的评价(好的进备选名单,差的记原因、以后少推)、一句话开关。
 * 只写本机的安排、设置和记忆,不动屏幕(和 plan_add、memory_save 一样声明为只读风险,不经审批);只读的 Run 里不给。
 */
internal object DeliveryFollowupTool : AgentTool {
    override val verb = Verb.DeliveryFollowup
    override val label = "外卖跟进"
    override val risk = Risk.Read
    override val offScreen = true
    override val logged = true
    private const val MAX = 80

    override val def = ToolDef(ORDER_FOLLOWUP, Prompts.tool(ORDER_FOLLOWUP), mapOf(
        "op" to str("create (default), list, cancel, feedback, off, on, status.",
            listOf("create", "list", "cancel", "feedback", "off", "on", "status")),
        "app" to str("App name as the user calls it, e.g. 美团."),
        "package" to str("Package of the app the order is in, e.g. com.sankuai.meituan."),
        "shop" to str("Shop name as shown on the order."),
        "eta" to str("Expected delivery time as shown on the page, e.g. 「预计 12:35 送达」, 「约30分钟」, or ISO 8601 with timezone."),
        "orderId" to str("Order number when shown; omit if not shown."),
        "items" to str("What was ordered, short."),
        "group" to str("For cancel: the group from create or list."),
        "keepFeedback" to bool("For cancel when the user says it arrived: keep the feedback question (default true then); false drops both."),
        "liked" to bool("For feedback: true if the user liked it, false if not."),
        "shortlist" to bool("For feedback when liked: the user agreed to add the shop to their shortlist."),
        "feedbackReason" to str("For feedback with liked=false: the user's reason in their own words, shortened if long."),
        // 0.7.2.9 起叫 feedbackReason(reason 只留给步骤说明);旧名再收一个版本
        "reason" to str("Old name of feedbackReason."),
        "quote" to str("For feedback, off, on: the user's exact words."),
    ), emptyList())

    override fun available(ctx: ToolContext) = ctx.config.followup != null && ctx.config.conversationId != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val port = ctx.config.followup ?: return fail("unavailable", "Delivery follow-ups are not available in this task.")
        val thread = ctx.config.conversationId ?: return fail("no_thread", "This task has no conversation.")
        val unattended = ctx.config.runSpec?.provenance?.attendance == Attendance.Unattended
        val op = a.str("op") ?: "create"
        // 到点的跟进任务里只能看和撤,不能建新的、改开关(用户不在场)
        if (unattended && op !in setOf("list", "cancel", "status", "feedback"))
            return fail("not_in_scheduled_run", "This scheduled run can only list or cancel follow-ups.", recoverable = false)
        return when (op) {
            "status" -> ok { put("enabled", port.enabled()) }
            "list" -> ok { put("enabled", port.enabled()); put("plans", list(port, thread)) }
            "off", "on" -> {
                quoted(a, ctx)?.let { return it }
                val removed = port.setEnabled(op == "on")
                ok { put("enabled", op == "on"); if (op == "off") put("removed", removed) }
            }
            "cancel" -> {
                val group = a.str("group", max = 200) ?: throw ArgError("group", "required")
                if (!group.startsWith(DeliveryFollowup.GROUP_PREFIX)) throw ArgError("group", "must start with ${DeliveryFollowup.GROUP_PREFIX}")
                // 日程里的外卖跟进按组撤,不限建它的对话(0.7.1.2「晃儿要能完全控制日程」)
                val mine = port.all().filter { it.group == group }
                if (mine.isEmpty()) return fail("group_not_found", "No follow-up with this group; use op=list.")
                val keep = a.bool("keepFeedback", false)
                val removed = if (keep) mine.filter { it.id == DeliveryFollowup.checkId(group) }.count { port.remove(it.id) }
                    else port.removeGroup(group)
                ok { put("removed", removed); put("keptFeedback", keep && mine.any { it.id == DeliveryFollowup.feedbackId(group) }) }
            }
            "feedback" -> feedback(a, ctx, port)
            "create" -> create(a, ctx, port, thread)
            else -> throw ArgError("op", "must be create, list, cancel, feedback, off, on or status")
        }
    }

    private fun create(a: Args, ctx: ToolContext, port: DeliveryFollowupPort, thread: String): ToolExecution {
        if (!port.enabled()) return ToolExecution(notDoneObj { markRefused(); put("created", false); put("reason", "turned_off") })
        val pkg = a.str("package", max = 120) ?: throw ArgError("package", "required")
        val shop = a.str("shop", max = MAX) ?: throw ArgError("shop", "required")
        val etaText = a.str("eta", max = 120) ?: throw ArgError("eta", "required")
        val now = System.currentTimeMillis()
        val eta = DeliveryFollowup.parseEta(etaText, now, ZoneId.systemDefault())
            ?: return fail("eta_unreadable", "Could not read a time from eta. Pass the expected delivery text exactly as shown, e.g. 「预计 12:35 送达」 or 「约30分钟」.")
        val order = DeliveryFollowup.Order(pkg.trim(), a.str("app", max = 40)?.trim() ?: pkg.trim(), shop.trim(), eta,
            a.str("orderId", max = 60)?.trim(), a.str("items", max = MAX)?.trim())
        val plans = DeliveryFollowup.plan(thread, order, now, originRun = ctx.config.runSpec?.id?.value)
        if (plans.isEmpty()) return ToolExecution(notDoneObj { markRefused(); put("created", false); put("reason", "eta_out_of_range"); put("eta", Instant.ofEpochMilli(eta).toString()) })
        val group = plans.first().group!!
        // 同一单再建:先撤旧的(id 相同的覆盖不了 ETA 改了的那条)
        val existing = port.all().filter { it.group == group }
        existing.forEach { port.remove(it.id) }
        val count = port.enabledCount()
        val limit = ctx.config.scheduleLimits.maxSchedules
        if (count != null && count + plans.size > limit) return ToolExecution(notDoneObj {
            markRefused(); put("created", false); put("reason", "too_many_schedules"); put("maxSchedules", limit)
        })
        val saved = plans.map { port.schedule(it) }
        ctx.followupGroups += group
        return ok {
            // F3E B4:跟进计划由计划库返回(本应用存储,按编号核实)
            markVerified("store_id", "scheduled " + plans.joinToString(",") { it.id }, ai.xianhuang.agent.core.agent.EffectExpect.StoreId("schedule", group).toJson(ai.xianhuang.agent.core.agent.EffectKind.Create))
            put("created", true); put("group", group); put("eta", Instant.ofEpochMilli(eta).toString())
            put("plans", buildJsonArray { plans.forEach { p -> add(buildJsonObject {
                put("id", p.id); put("at", Instant.ofEpochMilli(p.nextAtMs).toString())
            }) } })
            // 0.7.3.8:没有「闹钟和提醒」权限时跟进照样会跑(不准时的闹钟),但可能晚到;只给一个 false,模型照样答「快到时我会帮你看一眼」
            if (saved.any { !it.onTime }) { put("exactAlarm", false); put("message", Feedback["followup.not_on_time"]) }
        }
    }

    private fun feedback(a: Args, ctx: ToolContext, port: DeliveryFollowupPort): ToolExecution {
        quoted(a, ctx)?.let { return it }
        val memory = ctx.config.memory ?: return fail("memory_unavailable", "Memory is off; tell the user it could not be saved.")
        val shop = a.str("shop", max = MAX)?.trim() ?: throw ArgError("shop", "required")
        val app = a.str("app", max = 40)?.trim()
        val liked = a.bool("liked", true)
        val shortlist = a.bool("shortlist", false)
        val quote = a.str("quote", max = 1000)!!.trim()
        val reason = (a.str("feedbackReason", max = 60) ?: a.str("reason", max = 60))?.trim()
        if (reason != null && ctx.config.utterances!!.unsupportedSpecifics(reason, quote).isNotEmpty())
            return fail("content_not_from_user", "The reason must come from the user's words.")
        // 没存(只是喜欢、没说加进备选):refused,不算失败(F3E B4,原来是 ok+saved:false)
        if (liked && !shortlist) return ToolExecution(notDoneObj { markRefused(); put("saved", false); put("reason", "not_shortlisted") })
        val where = (app?.let { "${it}的" } ?: "") + "「$shop」"
        val content = (if (liked) "用户把${where}加进外卖备选名单" + (reason?.let { ",觉得$it" } ?: "")
            else "用户不喜欢${where}" + (reason?.let { ":$it" } ?: "") + ",以后少推荐这家").take(200)
        val keywords = listOfNotNull(shop.take(30), app, if (liked) "备选名单" else "少推荐", "外卖")
        val added = memory.add(MemoryKind.preference, content, keywords, MemorySource("user_said", quote, ctx.config.conversationId,
            memory.clock(), ctx.config.runSpec?.provenance?.origin?.name))
        added.getOrNull()?.let(ctx::noteSaved)
        return added.fold(
            onSuccess = { c -> ok { markVerified("store_id", "memory ${c.item.id}", ai.xianhuang.agent.core.agent.EffectExpect.StoreId("memory", c.item.id).toJson(ai.xianhuang.agent.core.agent.EffectKind.Create)); put("saved", true); put("id", c.item.id); put("list", if (liked) "shortlist" else "avoid") } },
            onFailure = { e -> fail((e as? MemoryRejected)?.code ?: "memory_failed", "Could not save the feedback; tell the user.", recoverable = false) },
        )
    }

    /** 开关和评价要有用户本次的原话撑着:模型不能自己替用户关掉跟进、编一条评价。 */
    private fun quoted(a: Args, ctx: ToolContext): ToolExecution? {
        val quote = a.str("quote", max = 1000) ?: throw ArgError("quote", "required")
        val utterances = ctx.config.utterances ?: return fail("quote_not_from_user", "Needs the user's own words in this conversation.", recoverable = false)
        return if (utterances.contains(quote)) null
            else fail("quote_not_from_user", "The quote must be the user's exact words from this run.", recoverable = false)
    }

    private fun list(port: DeliveryFollowupPort, thread: String) = buildJsonArray {
        port.all().filter { DeliveryFollowup.isFollowup(it.group) }.forEach { t -> add(buildJsonObject {
            put("id", t.id); t.group?.let { put("group", it) }; put("thisConversation", t.threadId == thread)
            put("at", Instant.ofEpochMilli(t.nextAtMs).toString()); put("enabled", t.enabled)
        }) }
    }
}
