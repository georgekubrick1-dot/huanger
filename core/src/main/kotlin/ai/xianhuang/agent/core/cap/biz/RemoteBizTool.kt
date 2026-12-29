package ai.xianhuang.agent.core.cap.biz

import ai.xianhuang.agent.core.tool.markShown
import ai.xianhuang.agent.core.tool.markDispatched
import ai.xianhuang.agent.core.tool.markVerified
import ai.xianhuang.agent.core.run.byUser
import ai.xianhuang.agent.core.action.ActionRisk
import ai.xianhuang.agent.core.biz.BizApiError
import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.biz.BizCardItem
import ai.xianhuang.agent.core.biz.BizCardRules
import ai.xianhuang.agent.core.biz.BizCardSink
import ai.xianhuang.agent.core.biz.bizCardsOf
import ai.xianhuang.agent.core.capability.Capability
import ai.xianhuang.agent.core.capability.CapabilityKey
import ai.xianhuang.agent.core.capability.CapabilityStatus
import ai.xianhuang.agent.core.capability.PromptEnv
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Trust
import ai.xianhuang.agent.core.observation.Untrusted
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Entry
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.USER_PROMPT
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.UUID
import ai.xianhuang.agent.core.action.Risk as ApprovalRisk

/**
 * 远程业务工具(Mika 业务工具插槽,后端 `docs/product/v1/Mika业务工具插槽设计.md`):按后端工具清单造工具对象,
 * 每个对象只存清单里自己那一项;执行时把「名字 + 参数」交给后端 `/v1/tools/{name}`。和某次任务有关的东西(端口、发起方式、
 * 卡片去向)都从工具上下文取([BIZ_RUN]),对象可以被并行的任务共用。
 *
 * 修改类工具:`confirm=true` 的走两步——后端先只检查并给确认单号和确认内容,这里用后端的确认内容在对话里问用户
 * (「确认」「取消」两个按钮),用户确认了才调 `/v1/tools/confirm/{id}`。修改类工具不自动重试。
 */
internal class RemoteBizTool(val item: BizToolItem) : AgentTool {
    override val def: ToolDef = requiredOf(item.parameters).let { required ->
        ToolDef(item.name, item.description, callablePropsOf(item.parameters, required), required)
    }
    override val verb = Verb.Interact
    override val capability: String = item.group
    override val label: String = LABEL
    override val offScreen = true
    override val risk: Risk = when (item.risk) {
        "read" -> Risk.Read
        "self_change" -> Risk.Write
        else -> Risk.External
    }
    override val approvalRisk: ApprovalRisk = ApprovalRisk(when (item.risk) {
        "read" -> ActionRisk.Read
        "self_change" -> ActionRisk.Change
        "irreversible" -> ActionRisk.Irreversible
        else -> ActionRisk.External
    })
    override val logged: Boolean get() = item.mutation
    override val entry: Entry? = if (item.entry) Entry.Opens else null
    override val entrySummary: String? = item.entrySummary?.takeIf { item.entry && it.isNotBlank() }

    /** 写操作进账时的对象:动作的中文名 + 标题(「保存路线「武汉一日」」),不露 biz_route_save 这种内部名;查询类不进账,为 null。 */
    override fun subject(o: JsonObject, ctx: ToolContext): String? =
        if (!item.mutation) null else writeSubject(name, o)

    /** 清单里要登录的,没登录时不提供;修改类只在有人在场的对话任务里提供(插槽设计 9.6)。 */
    override fun available(ctx: ToolContext): Boolean {
        val run = ctx[BIZ_RUN] ?: return false
        if (item.needLogin && !run.signedIn()) return false
        if (item.mutation && !run.mutationsAllowed) return false
        return true
    }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val run = ctx[BIZ_RUN] ?: return failure("unavailable", "Business tools are not available in this task.", false)
        val args = if ("reason" in propsOf(item.parameters)) a.o else JsonObject(a.o - "reason")
        if ((item.mutation || item.risk != "read") && !run.port.verifiedNonPayment(item, args)) {
            return if (run.port.paymentVerdict(item, args) == PaymentVerdict.INVALID) {
                // 未知工具或参数不合:按参数错误返回,不引导 hand_to_user(payment)。
                invalidMutation()
            } else ToolExecution(ai.xianhuang.agent.core.action.Refusals.paymentAuth(
                "remote business write has no verified non-payment contract"), notDispatched = true)
        }
        // 同一工具同一路线参数连续被拒 [MAX_REJECTS] 次:本任务里不再发请求(0732:biz_route_save 一次任务被拒 40 多次)
        val rejectKey = if (item.mutation) rejectKey(args) else null
        if (rejectKey != null && run.rejects(rejectKey) >= MAX_REJECTS) return rejectLimit()
        val accountAnchor = run.identity()
        val manifestAnchor = run.manifest()
        val meta = run.meta()
        val first = withTimeoutOrNull(item.timeoutMs + NETWORK_SLACK_MS) { invokeOnce(run, args, meta) }
            ?: return timeout()
        val result = if (first is BizToolResult.Failed && first.error.status == 0 && !item.mutation) {
            // 查询类断网自动重试一次(插槽设计 6.5);修改类不重试,免得做两次
            withTimeoutOrNull(item.timeoutMs + NETWORK_SLACK_MS) { invokeOnce(run, args, meta.copy(callId = newCallId())) } ?: return timeout()
        } else first
        // 被按参数拒了记一次,成了清零;别的失败(服务不通、超时)说明不了参数对不对,不记也不清
        if (rejectKey != null) when {
            result is BizToolResult.Ok -> run.clearRejects(rejectKey)
            result is BizToolResult.Failed && result.error.code == VALIDATION_FAILED -> run.noteRejected(rejectKey)
        }
        return when (result) {
            is BizToolResult.Failed -> failed(result.error)
            is BizToolResult.Ok -> {
                run.onVersion(result.manifestVersion)
                if (RouteBrief.isBrief(item)) RouteBrief.confirm(result.data, ctx[USER_PROMPT])
                else if (result.data["needConfirm"] == JsonPrimitive(true)) confirmThenRun(run, result.data, args, ctx, accountAnchor, manifestAnchor) else done(run, name, unionReady(item, result.data, ctx), keepLinks = UnionLinks.isUnion(item), write = item.mutation)
            }
        }
    }

    /** 参数不合或本 App 不认识的修改类工具:没派发,按参数错误交给模型,不让它 hand_to_user(payment)。 */
    private fun invalidMutation() = failure("invalid_arguments",
        "$name was not dispatched: this app version does not accept its arguments or does not know it as a non-payment operation. " +
            "Do not call hand_to_user for it; fix the arguments from the message or tell the user the tool is unavailable.", true)

    private suspend fun invokeOnce(run: BizRun, args: JsonObject, meta: BizCallMeta) = run.port.invoke(name, args, meta)

    /** 两步执行的第二步:问用户(卡片上的字是后端给的确认内容),确认了才执行。 */
    private suspend fun confirmThenRun(run: BizRun, data: JsonObject, args: JsonObject, ctx: ToolContext,
        account: String?, manifest: BizManifest?): ToolExecution {
        fun verified() = account != null && run.signedIn() && run.identity() == account &&
            manifest != null && run.manifest() == manifest && manifest.tools.singleOrNull { it.name == name } == item &&
            run.mutationsAllowed && item.mutation && item.confirm == true && run.port.verifiedNonPayment(item, args)
        if (!verified()) return ToolExecution(ai.xianhuang.agent.core.action.Refusals.paymentAuth(
            "confirmation has no host-verified non-payment operation"), notDispatched = true)
        if (kotlinx.coroutines.currentCoroutineContext()[ai.xianhuang.agent.core.run.SteerSignal]?.pending?.value == true)
            return declined("interrupted", "New user input is pending; confirmation was not sent.")
        val id = (data["confirmationId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
            ?: return failure("bad_response", "The server asked for confirmation without a nonempty string confirmation id.", false)
        val summary = (data["summary"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val prompt = ctx[USER_PROMPT] ?: return declined("no_user", "Nobody can confirm this right now; it was not done.")
        val answer = prompt.ask(Prompts.fill(CONFIRM_PROMPT, mapOf("summary" to summary)), listOf(CONFIRM, CANCEL))
        if (answer == null) return declined("no_answer", "The user did not answer the confirmation; nothing was done.")
        if (answer.trim() != CONFIRM) return declined("user_declined",
            "The user declined. Nothing was done. Do not submit the same action again unless the user asks for it.")
        if (!verified()) return ToolExecution(ai.xianhuang.agent.core.action.Refusals.paymentAuth(
            "non-payment confirmation contract changed"), notDispatched = true)
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (kotlinx.coroutines.currentCoroutineContext()[ai.xianhuang.agent.core.run.SteerSignal]?.pending?.value == true)
            return declined("interrupted", "New user input is pending; confirmation was not sent.")
        val res = run.port.confirm(id, run.meta())
        return when (res) {
            is BizToolResult.Failed -> failed(res.error)
            is BizToolResult.Ok -> { run.onVersion(res.manifestVersion); done(run, name, res.data, confirmed = true, write = true) }
        }
    }

    private fun timeout() = failure("DEPENDENCY_UNAVAILABLE", "The business service did not answer in time. Say it is temporarily unavailable.", true)

    /**
     * 同一路线:改已有的按 routeId,新建的按标题 + 日期。参数里认不出是哪条路线的(审核报名、提交查到的信息)为 null,不设上限——
     * 不然不相干的两次被拒会把这个工具在本任务里整个停掉。
     */
    private fun rejectKey(args: JsonObject): String? {
        fun s(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val route = s("routeId").ifEmpty { s("title").takeIf(String::isNotEmpty)?.let { it + "|" + s("date") }.orEmpty() }
        return if (route.isEmpty()) null else "$name|$route"
    }

    /** 没发出去:只说事实(连续被拒、本任务不再发);保存路线另带「一条路线只放一天」这条后端规则,多天行程被拒多半是它。 */
    private fun rejectLimit() = ToolExecution(buildJsonObject {
        put("ok", false); put("error", REJECT_LIMIT)
        put("message", if (name == ROUTE_SAVE) ai.xianhuang.agent.core.prompt.Feedback["biz.validation_limit.route_save"]
            else ai.xianhuang.agent.core.prompt.Feedback["biz.validation_limit"])
        put("recoverable", false)
    }, notDispatched = true)

    companion object {
        const val LABEL = "查业务数据"
        /** 后端参数校验不过的错误码。 */
        const val VALIDATION_FAILED = "VALIDATION_FAILED"
        /** 同一工具同一路线参数连续被拒几次后,本任务里不再发请求(下一个任务重新计)。 */
        const val MAX_REJECTS = 2
        const val REJECT_LIMIT = "rejected_repeatedly"
        private const val ROUTE_SAVE = "biz_route_save"
        const val CONFIRM = "确认"
        const val CANCEL = "取消"
        const val CONFIRM_PROMPT = "{{summary}}\n\n要继续吗？"
        /** 后端按清单的 timeoutMs 计时;这边多等一点网络往返。 */
        const val NETWORK_SLACK_MS = 4_000L

        fun newCallId(): String = UUID.randomUUID().toString()

        internal fun propsOf(schema: JsonObject): Map<String, JsonObject> =
            (schema["properties"] as? JsonObject).orEmpty().mapValues { (_, v) -> v as? JsonObject ?: JsonObject(emptyMap()) }

        internal fun requiredOf(schema: JsonObject): List<String> =
            (schema["required"] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString && p.content.isNotBlank() }?.content }

        /**
         * required 指向 properties 里没声明的参数时(#539,和 MCP 同一问题),补一个空的宽松 schema,
         * 否则 Args 一边拒绝传它、一边拒绝不传它,工具永远调不成。reason 由 ToolDef 统一补。
         */
        internal fun callablePropsOf(schema: JsonObject, required: List<String>): Map<String, JsonObject> {
            val props = propsOf(schema)
            return props + required.filterNot { it in props || it == "reason" }.associateWith { JsonObject(emptyMap()) }
        }
    }
}

/**
 * 一次同时查几样(插槽设计第 8 章):只收查询类业务工具,一次发给后端 `/v1/tools/batch`,各项结果按顺序交回。
 * 不折叠,一直提供(有业务工具时)。
 */
internal class BizBatchTool(private val tools: () -> Map<String, RemoteBizTool>) : AgentTool {
    override val def = ToolDef(NAME, Prompts.tool(NAME, "max" to MAX), mapOf(
        "calls" to buildJsonObject {
            put("type", "array"); put("maxItems", MAX); put("minItems", 1)
            put("description", "Independent queries to run at the same time.")
            put("items", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("tool", buildJsonObject { put("type", "string"); put("description", "Name of a biz_ query tool that is in your tool list now") })
                    put("args", buildJsonObject { put("type", "object"); put("description", "That tool's arguments") })
                })
                putJsonArray("required") { add(JsonPrimitive("tool")) }
            })
        },
    ), listOf("calls"))
    override val verb = Verb.Interact
    override val capability: String = BizCapabilities.BATCH_GROUP
    override val label: String = RemoteBizTool.LABEL
    override val offScreen = true
    override val risk = Risk.Read
    override val approvalRisk = ApprovalRisk(ActionRisk.Read)

    override fun available(ctx: ToolContext): Boolean = ctx[BIZ_RUN] != null && tools().values.any { it.item.kind == "query" && it.available(ctx) }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val run = ctx[BIZ_RUN] ?: return failure("unavailable", "Business tools are not available in this task.", false)
        val calls = (a.o["calls"] as? JsonArray).orEmpty()
        if (calls.isEmpty() || calls.size > MAX) return failure("invalid_arguments", "calls must have 1 to $MAX items.", true)
        val known = tools()
        val parsed = calls.mapIndexed { i, el ->
            val o = el as? JsonObject ?: return failure("invalid_arguments", "calls[$i] must be an object.", true)
            val name = (o["tool"] as? JsonPrimitive)?.contentOrNull ?: return failure("invalid_arguments", "calls[$i].tool is required.", true)
            val tool = known[name]?.takeIf { it.available(ctx) }
                ?: return failure("invalid_arguments", "calls[$i]: unknown or unavailable tool $name. Query tools you can use here: " +
                    known.values.filter { it.item.kind == "query" && !it.item.mutation && !RouteBrief.isBrief(it.item) && it.available(ctx) }.map { it.name }.joinToString() + ".", true)
            if (tool.item.mutation) return failure("invalid_arguments", "calls[$i]: $name changes data; call it on its own.", true)
            if (RouteBrief.isBrief(tool.item)) return failure("invalid_arguments", "calls[$i]: $name shows a confirmation card; call it on its own.", true)
            val args = o["args"] as? JsonObject ?: JsonObject(emptyMap())
            try { Args(tool.def, args) } catch (e: ai.xianhuang.agent.core.tool.ArgError) {
                return failure("invalid_arguments", "calls[$i] ($name): ${e.message}", true)
            }
            name to JsonObject(args - "reason")
        }
        val results = run.port.batch(parsed, run.meta())
        val parts = parsed.zip(results).map { (call, r) ->
            when (r) {
                is BizToolResult.Ok -> {
                    run.onVersion(r.manifestVersion)
                    val item = known.getValue(call.first).item
                    val data = unionReady(item, r.data, ctx)
                    run.publish(call.first, data, UnionLinks.isUnion(item)); call.first to summarize(data, keepLinks = UnionLinks.isUnion(item))
                }
                is BizToolResult.Failed -> call.first to errorJson(r.error)
            }
        }
        val observations = parts.mapNotNull { (n, o) -> observationOf(n, o) }
        // 有子项没做成:顶层不再报 ok:true(0732 修法 F4);不算一次失败,成功的子项结果照样给
        val failedCount = results.count { it is BizToolResult.Failed }
        return ToolExecution(buildJsonObject {
            // F3E B4:全成 done_verified(只读);部分成 partial;全败 failed(子项各自的错误在 results 里)
            if (failedCount == 0) { put("ok", true); markShown("${results.size} queries") }
            else if (failedCount == results.size) {
                put("ok", false); put("executed", false); put("counts_as_failure", false); put("status", "failed")
                put("failed", failedCount); put("succeeded", 0)
                put("message", "All ${results.size} calls failed; their errors are in results. Do not say any of them returned data.")
            } else {
                put("ok", false); put("executed", false); put("counts_as_failure", false); put("status", "partial")
                put("failed", failedCount); put("succeeded", results.size - failedCount)
                put("message", "$failedCount of ${results.size} calls failed; their errors are in results. Use the ones that succeeded; do not say the failed ones returned data.")
            }
            putJsonArray("results") { parts.forEach { (n, o) -> add(buildJsonObject { put("tool", n); o.forEach { (k, v) -> put(k, v) } }) } }
        }, observations = observations)
    }

    companion object {
        const val NAME = "biz_batch"
        const val MAX = 5
    }
}

/** 一次任务里业务工具要用的东西,任务开始时由能力放进工具上下文。 */
internal class BizRun(
    val port: BizToolPort,
    val signedIn: () -> Boolean,
    /** 修改类工具能不能用:只在用户在场的对话任务里。 */
    val mutationsAllowed: Boolean,
    private val invokeMode: String,
    private val taskId: String,
    val onVersion: (Int?) -> Unit,
    private val cards: BizCardSink?,
    /** 卡片归到哪一轮(对话里的 `Turn.runId`);还不知道时用 [taskId]。 */
    private val cardRunId: () -> String?,
    private val now: () -> Long = System::currentTimeMillis,
    val identity: () -> String? = { null },
    val manifest: () -> BizManifest? = { null },
) {
    fun meta() = BizCallMeta(RemoteBizTool.newCallId(), taskId, invokeMode)

    /**
     * 同一写操作(工具 + 路线)上次成功之后被后端按参数拒绝的次数:成功清零,别的失败(服务不通、超时)不记也不清。
     * 到了上限就不再发,所以本任务里不会再清零。
     */
    private val rejected = java.util.concurrent.ConcurrentHashMap<String, Int>()
    fun rejects(key: String): Int = rejected[key] ?: 0
    fun noteRejected(key: String) { rejected.merge(key, 1, Int::plus) }
    fun clearRejects(key: String) { rejected.remove(key) }

    /** 本次运行查到的、能成为卡片的条目(`entityType:entityId` → 卡片);[BizShowCardsTool] 只从这里取。biz_batch 会并发写。 */
    private val seen = java.util.concurrent.ConcurrentHashMap<String, BizCardItem>()

    /**
     * 业务工具的结果不再直接出卡(docs/dev/chat-biz-cards.md 第四节):白名单([BizCardRules.TYPES])里的条目按
     * `entityType:entityId` 记进本次运行的缓存,`extra[sourceTool]` 记下来源工具;模型调 biz_show_cards 时才出卡。
     * 同一实体再查到时用新的覆盖,只是存好的路线(来源 biz_route_save)保留这个来源,卡片才带「发布」。
     * 团购券(deal)另从 `items[].stopDeals[].deals[]` 取;联盟搜索([isUnion])只登记其中的团购券,链接就是它返回的联盟链接。
     * 团购券卡只留合规的链接([dealLinksOnly]);这里只读结果,不改给模型的内容。
     */
    fun publish(tool: String, data: JsonObject, isUnion: Boolean = false) {
        val items = data["items"] as? JsonArray
        val stopDeals = items.orEmpty().flatMap { item ->
            ((item as? JsonObject)?.get("stopDeals") as? JsonArray).orEmpty().flatMap { stop ->
                val o = stop as? JsonObject
                val shopId = (o?.get("shopId") as? JsonPrimitive)?.contentOrNull
                val deals = (o?.get("deals") as? JsonArray).orEmpty().mapNotNull { d ->
                    (d as? JsonObject)?.let { if ("entityType" in it) it else JsonObject(it + ("entityType" to JsonPrimitive(BizCardRules.DEAL))) }
                }
                if (!shopId.isNullOrBlank()) {
                    val ids = deals.mapNotNull { (it["entityId"] as? JsonPrimitive)?.contentOrNull }
                    if (ids.isNotEmpty()) shopDeals[shopId] = ids
                    ids.forEach { dealShop[it] = shopId }
                }
                deals
            }
        }
        if (tool == ROUTE_SAVE) items.orEmpty().firstNotNullOfOrNull { (it as? JsonObject)?.takeIf { o -> o["entityType"] == JsonPrimitive("route") } }
            ?.let { (it["entityId"] as? JsonPrimitive)?.contentOrNull }?.let { savedRoute = it }
        (bizCardsOf(items) + bizCardsOf(JsonArray(stopDeals)))
            .filter { it.entityType in BizCardRules.TYPES && (!isUnion || it.entityType == BizCardRules.DEAL) }
            .map { when (it.entityType) { BizCardRules.DEAL -> dealLinksOnly(it); BizCardRules.AMAP -> AmapLinks.cardLinksOnly(it); else -> it } }
            .forEach { card ->
            seen.compute(cardKey(card.entityType, card.entityId)) { _, old ->
                val source = if (old?.extra?.get(BizCardRules.SOURCE_TOOL) == ROUTE_SAVE && tool != ROUTE_SAVE) ROUTE_SAVE else tool
                card.copy(extra = card.extra + (BizCardRules.SOURCE_TOOL to source))
            }
        }
    }

    /** 本次运行查到过的那条(白名单内);没有为 null。 */
    fun cached(entityType: String, entityId: String): BizCardItem? = seen[cardKey(entityType, entityId)]

    /** 店铺站点的在售团购(来自 biz_route_save 的 stopDeals,按后端顺序):店铺 id → 团购 id;团购 id → 店铺 id。 */
    private val shopDeals = java.util.concurrent.ConcurrentHashMap<String, List<String>>()
    private val dealShop = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** 本次运行最近一次 biz_route_save 存下的路线;biz_show_cards 没带上它时自动补卡。 */
    @Volatile var savedRoute: String? = null
        private set

    fun dealsOfShop(shopId: String): List<String> = shopDeals[shopId].orEmpty()
    fun shopOfDeal(dealId: String): String? = dealShop[dealId]

    /** 这一轮已展示的卡片的编号(`entityType:entityId` → 从 1 起的编号),回答里用 `[card:N]` 引用;同一实体再展示沿用原编号。 */
    private val numbers = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** 给要展示的卡片编号(写进 `extra[marker]`)。 */
    @Synchronized fun numbered(items: List<BizCardItem>): List<BizCardItem> = items.map { c ->
        val n = numbers.getOrPut(cardKey(c.entityType, c.entityId)) { numbers.size + 1 }
        c.copy(extra = c.extra + (BizCardRules.MARKER to n.toString()))
    }

    /** 把模型选中的这批卡片交给界面,归到这一轮、时刻取此刻;没有界面时什么也不做。 */
    fun show(items: List<BizCardItem>) {
        val sink = cards ?: return
        runCatching { sink.publish(BizCardBatch(cardRunId() ?: taskId, BizCardRules.SHOW_TOOL, items, now())) }
    }

    private companion object {
        const val ROUTE_SAVE = "biz_route_save"
        fun cardKey(type: String, id: String) = "$type:$id"
        private val LINK_KEYS = listOf("appUrl", "webUrl", "pageParams.appUrl", "pageParams.webUrl")

        /** 团购券卡只留能放行的链接:App 链接要是美团唤起([UnionLinks.isAppLink]),网页要是 https 且过 [LinkPolicy]。 */
        fun dealLinksOnly(c: BizCardItem): BizCardItem = c.copy(extra = c.extra.filter { (k, v) ->
            k !in LINK_KEYS || if (k.endsWith("appUrl")) UnionLinks.isAppLink(v)
            else v.startsWith("https://") && ai.xianhuang.agent.core.tool.LinkPolicy.check(null, v, UnionLinks.MEITUAN) == null
        })
    }
}

internal val BIZ_RUN = CapabilityKey<BizRun>("biz_run")

/** 联盟搜索的结果:按手机上装没装美团挑好要打开的链接并放行;高德打车/导航条目给 open 并放行([AmapLinks]);其他工具原样。 */
internal suspend fun unionReady(item: BizToolItem, data: JsonObject, ctx: ToolContext): JsonObject = when {
    UnionLinks.isUnion(item) -> UnionLinks.prepare(data, UnionLinks.meituanInstalled(ctx), ctx)
    AmapLinks.has(data) -> AmapLinks.prepare(data, ctx)
    else -> data
}

// ---------- 结果整理 ----------

/** 交给模型的结果:每条只留回答要用的字段,最多 [MAX_ITEMS] 条;别人写的内容套不可信标记。完整结果记进本次运行的卡片缓存(模型调 biz_show_cards 才出卡)。 */
internal fun done(run: BizRun, tool: String, data: JsonObject, confirmed: Boolean = false, keepLinks: Boolean = false, write: Boolean = false): ToolExecution {
    run.publish(tool, data, keepLinks)
    val content = buildJsonObject {
        put("ok", true)
        // F3E B4:写类业务后端返回了存下的实体编号(保存路线的 routeId + revision)就是按编号核实过(store_id,交回答前不用再读);
        // 同一编号再存一次,账本里后一笔取代前一笔。没返回编号的照旧只算派发。查询类读到了就是 done_verified(只读,不进账本)
        val kind = ai.xianhuang.agent.core.agent.EffectKind.Service
        val stored = if (write) storedId(data) else null
        when {
            stored != null -> markVerified(ai.xianhuang.agent.core.agent.EffectEvidence.STORE_ID,
                "$tool ${stored.first}" + (stored.second?.let { " revision $it" } ?: ""),
                ai.xianhuang.agent.core.agent.EffectExpect.StoreId(tool, stored.first).toJson(kind))
            write -> markDispatched(ai.xianhuang.agent.core.agent.EffectExpect.None.toJson(kind))
            else -> markShown("biz $tool")
        }
        if (confirmed) put("confirmed", true)
        summarize(data, keepLinks).forEach { (k, v) -> put(k, v) }
    }
    return ToolExecution(content, observations = listOfNotNull(observationOf(tool, content)), record = buildJsonObject { put("biz", data) })
}

/** 写操作结果里存下的实体:编号和版本(items[0].entityId / revision,或顶层 routeId / entityId);没有为 null。 */
internal fun storedId(data: JsonObject): Pair<String, String?>? {
    fun idOf(o: JsonObject?) = listOf("entityId", "routeId").firstNotNullOfOrNull { k ->
        (o?.get(k) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf(String::isNotEmpty) }
    val first = (data["items"] as? JsonArray)?.firstOrNull() as? JsonObject
    val holder = if (idOf(first) != null) first else data
    val id = idOf(holder) ?: return null
    return id to (holder?.get("revision") as? JsonPrimitive)?.contentOrNull
}

/** 业务写操作给人看的名字(和 App 的 strings_steps.xml 中文一致,App 的 `StepLabelsTest.bizWriteNamesMatchStepLabels` 守着);不认识的写「业务操作」。 */
val BIZ_WRITE_NAMES: Map<String, String> = mapOf(
    "biz_route_save" to "保存路线",
    "biz_route_publish" to "发布路线",
    "biz_route_apply" to "报名路线",
    "biz_route_decide" to "审核报名",
    "biz_route_order_record" to "记录路线订单",
    "biz_route_refund_record" to "记录退款",
    "biz_research_submit" to "提交查到的信息",
)

/** 「保存路线「武汉一日」」;参数里没有标题时只写动作名。 */
internal fun writeSubject(tool: String, args: JsonObject): String {
    val name = BIZ_WRITE_NAMES[tool] ?: "业务操作"
    val title = (args["title"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.take(40)?.takeIf(String::isNotEmpty)
    return if (title == null) name else "$name「$title」"
}

internal const val MAX_ITEMS = 10
/** 每条里给模型的文字字段的上限。 */
private const val FIELD_MAX = 600
/** 不给模型的字段:图片、跳转。 */
private val DROP = setOf("pageTarget", "coverUrl", "imageUrl", "photos", "avatarUrl", "webUrl", "appUrl", "trusted", "fromOtherUser")

/**
 * [keepLinks]:只给 biz_union_search——条目里的 appUrl / webUrl / open 原样留给模型(不截短),
 * 模型照 `open` 调 phone_open_link;其他工具照旧删掉链接。
 */
internal fun summarize(data: JsonObject, keepLinks: Boolean = false): JsonObject {
    val items = (data["items"] as? JsonArray).orEmpty()
    return buildJsonObject {
        val shown = items.take(MAX_ITEMS)
        put("items", JsonArray(shown.map { slim(it, keepLinks) }))
        if (items.isEmpty()) put("empty", true)
        if (items.size > MAX_ITEMS) put("more", items.size - MAX_ITEMS)
        listOf("total", "nextCursor", "message", "fetchedAt", "match", "store", "meituanInstalled").forEach { k -> data[k]?.let { put(k, it) } }
    }
}

private val LINK_KEYS = setOf("appUrl", "webUrl", "open")

private fun slim(e: JsonElement, keepLinks: Boolean = false): JsonElement {
    val o = e as? JsonObject ?: return e
    val untrusted = o["trusted"] == JsonPrimitive(false) || o["fromOtherUser"] == JsonPrimitive(true)
    return JsonObject(o.filterKeys { it !in DROP || (keepLinks && it in LINK_KEYS) }
        .mapValues { (k, v) -> if (keepLinks && k in LINK_KEYS) v else clip(v, untrusted && k !in ID_KEYS) }
        .let { if (untrusted) it + ("fromOtherUser" to JsonPrimitive(true)) else it })
}

private val ID_KEYS = setOf("entityType", "entityId", "status", "recruitmentStatus", "date", "departureAt", "applyDeadlineAt", "memberCount", "maxParticipants", "revision", "city")

private fun clip(v: JsonElement, untrusted: Boolean): JsonElement = when (v) {
    is JsonPrimitive -> if (v.isString) {
        val t = v.content.let { if (it.length > FIELD_MAX) it.take(FIELD_MAX) + "…" else it }
        JsonPrimitive(if (untrusted) Untrusted.wrap(t) else t)
    } else v
    is JsonArray -> JsonArray(v.take(MAX_ITEMS * 2).map { clip(it, untrusted) })
    is JsonObject -> JsonObject(v.filterKeys { it !in DROP }.mapValues { (_, x) -> clip(x, untrusted) })
}

private fun observationOf(tool: String, content: JsonObject): Observation? {
    val items = content["items"] as? JsonArray ?: return null
    if (items.isEmpty()) return null
    val text = items.joinToString("\n") { it.toString() }.take(4_000)
    val untrusted = items.any { (it as? JsonObject)?.get("fromOtherUser") == JsonPrimitive(true) }
    return Observation(ObsKind.Output, text, source = tool, trust = if (untrusted) Trust.Untrusted else Trust.Trusted)
}

/** 后端错误码 → 给模型的结果(插槽设计 6.3 的 status 处理)。 */
internal fun failed(e: BizApiError): ToolExecution = ToolExecution(errorJson(e).let { JsonObject(mapOf("ok" to JsonPrimitive(false)) + it) })

private fun errorJson(e: BizApiError): JsonObject = buildJsonObject {
    val (status, hint) = when (e.code) {
        "UNAUTHENTICATED", "ACCESS_TOKEN_EXPIRED", "ACCOUNT_DISABLED" -> "UNAUTHORIZED" to "The user needs to sign in to 闲晃 again; tell them."
        "FORBIDDEN", "TOOL_NOT_ALLOWED_IN_MODE" -> "FORBIDDEN" to "Not allowed for this user; say so, do not work around it."
        "VALIDATION_FAILED" -> "INVALID_ARGS" to "Fix the arguments from the message and retry once."
        "RATE_LIMITED" -> "RATE_LIMITED" to "Too many calls; do not retry right away."
        "TOOL_NOT_FOUND" -> "UNAVAILABLE" to "This tool is not available now."
        "CONFIRMATION_EXPIRED", "CONFIRMATION_USED" -> "INVALID_ARGS" to "The confirmation is no longer valid; call the tool again if the user still wants it."
        BizApiError.NETWORK, "DEPENDENCY_UNAVAILABLE", "INTERNAL_ERROR" -> "UNAVAILABLE" to "The service is temporarily unavailable; say so. You may use the web as a fallback and name the source."
        else -> (if (e.status in 500..599) "UNAVAILABLE" else "ERROR") to "Tell the user it did not work; do not invent a result."
    }
    put("error", e.code); put("status", status)
    put("message", e.message.take(300)); put("hint", hint)
    put("recoverable", status == "INVALID_ARGS" || status == "UNAVAILABLE")
    e.details?.let { put("details", it.toString().take(500)) }
}

internal fun failure(code: String, message: String, recoverable: Boolean) = ToolExecution(buildJsonObject {
    put("ok", false); put("error", code); put("message", message); put("recoverable", recoverable)
})

private fun declined(code: String, message: String) = ToolExecution(buildJsonObject {
    put("ok", false); put("error", code); put("message", message); put("recoverable", false); put("counts_as_failure", false)
})

/**
 * 业务工具的几组:清单里每个 group 一组,用到才展开(入口工具来自清单);[BATCH_GROUP] 一组是本地写的 biz_batch 和 biz_show_cards,不折叠。
 * 一个任务一份,工具对象来自 [BizTools] 现成的那批。
 */
internal class BizGroupCapability(
    override val id: String,
    private val members: List<AgentTool>,
    private val run: BizRun?,
    override val folds: Boolean,
) : Capability {
    override fun status(): CapabilityStatus = if (run == null) CapabilityStatus.Unavailable("business service unavailable") else CapabilityStatus.Available
    override fun tools(): List<AgentTool> = members
    override fun onTaskStart(ctx: ToolContext) { if (run != null && ctx[BIZ_RUN] == null) ctx[BIZ_RUN] = run }
    override fun sections(env: PromptEnv): List<String> =
        if (id == BizCapabilities.BATCH_GROUP && members.any { it.name in env.offered }) listOf(Prompts.capability("biz")) else emptyList()
}

/**
 * 进程里那一批现成的业务工具对象(插槽设计 5.2.2 方案甲):清单变了才重造,每个任务只挑。
 * [cards] 收模型用 biz_show_cards 选出的卡片;[signedIn] 看此刻有没有业务令牌。
 */
class BizTools(
    private val port: BizToolPort,
    private val manifest: () -> BizManifest?,
    private val signedIn: () -> Boolean,
    private val onVersion: (Int?) -> Unit = {},
    private val cards: BizCardSink? = null,
    private val identity: () -> String? = { null },
) {
    @Volatile private var built: Pair<BizManifest, Map<String, RemoteBizTool>>? = null

    internal fun current(): Map<String, RemoteBizTool> {
        val m = manifest() ?: return emptyMap()
        built?.takeIf { it.first === m }?.let { return it.second }
        val tools = m.tools.distinctBy { it.name }.associate { it.name to RemoteBizTool(it) }
        built = m to tools
        return tools
    }

    /** 这次任务的几组业务工具;[cardRunId] 给出卡片归到哪一轮。没有清单时为空。 */
    internal fun capabilities(spec: RunSpec, cardRunId: () -> String?): List<Capability> {
        val tools = current()
        if (tools.isEmpty()) return emptyList()
        val present = spec.provenance.origin.byUser && spec.provenance.attendance != Attendance.Unattended
        val mode = when {
            spec.provenance.origin == RunOrigin.Child -> "subtask"
            spec.provenance.origin == RunOrigin.Trigger || spec.provenance.attendance == Attendance.Unattended -> "scheduled"
            else -> "chat"
        }
        val run = BizRun(port, signedIn, present && !spec.readOnly, mode, spec.id.value, onVersion, cards, cardRunId,
            identity = identity, manifest = manifest)
        val groups = tools.values.groupBy { it.item.group }.map { (g, members) ->
            // 一组里没有入口的(清单写错了)不折叠,免得整组看不见
            BizGroupCapability(g, members, run, folds = members.any { it.entry != null })
        }
        return groups + BizGroupCapability(BizCapabilities.BATCH_GROUP, listOf(BizBatchTool(::current), BizShowCardsTool(::current)), run, folds = false)
    }

    /** 读旧运行记录、校验技能里的工具名时用的声明(当前清单的那些)。 */
    internal fun declared(): List<AgentTool> = current().values.toList()
}

object BizCapabilities {
    /** biz_batch、biz_show_cards 所在的那一组(不折叠)。 */
    const val BATCH_GROUP = "biz"

    /** 是不是业务能力的 id(各 biz_ 组和 [BATCH_GROUP])。 */
    fun isBiz(id: String): Boolean = id == BATCH_GROUP || id.startsWith("biz_")
}
