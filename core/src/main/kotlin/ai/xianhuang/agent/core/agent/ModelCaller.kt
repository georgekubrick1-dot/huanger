package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.trace.RunTrace
import ai.xianhuang.agent.core.action.ConfirmDecision
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.StreamingChatModel
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.model.Usage
import ai.xianhuang.agent.core.net.RateLimitGovernor
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.parseArgs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 一次模型调用:历史只追加,估算越过触发点才压缩一次([ContextCompressor],完整历史不动)、主模型一时的故障按 [retry] 重试、上下文超长时压得更狠再发一次,
 * lightSteps 打开时按 [router] 在大小模型之间分工(轻量模型出错不重试,这一步直接改问主模型)。每个任务开始时 [reset]。
 */
internal class ModelCaller(
    private val model: ChatModel,
    private val tools: ToolDispatcher,
    private val router: ModelRouter?,
    private val flags: SpeedFlags,
    private val retry: RetryPolicy,
    private val emit: (RunEvent) -> Unit,
    private val now: () -> Long,
    private val autonomous: Boolean = false,
    private val trace: RunTrace? = null,
    /** 每次真正发请求前调用:几块屏同时比价时由宿主错开零点几秒,不在同一瞬间挤着发。 */
    private val beforeSend: suspend () -> Unit = {},
    /** 429 限流冷却(进程共用一份,按端点 + 模型分开;见 [RateLimitGovernor])。 */
    private val governor: RateLimitGovernor = RateLimitGovernor.shared,
    /** 成本分解(开关 costTrace):每次发成功的请求报一下内容,只作记录;关着时为 null。 */
    private val cost: CostTrace? = null,
) {
    /**
     * 上一次请求遇到 524 / 超时(服务端答得太慢):下一次重试把旧屏全换成摘要(只留最新一份,摘要更短)再发,
     * 不原样重发同样大的请求。发成功后恢复。只在开了 screenDigest 时起作用。
     */
    private var squeeze = false
    /** 每个模型一份压缩状态:各自的上下文、各自发出的那份历史,轻量模型那次压缩不连累主模型的请求前缀。 */
    private val compressors = java.util.IdentityHashMap<ChatModel, ContextCompressor>()
    // 省 token:只留最近 4 次工具往返原样,更早的缩短并折成结构化摘要(目标/已确认的事实/进展/下一步);
    // 模型自己给了压缩触发点就按它(闲晃官方模型约 4 万),否则按窗口算
    private fun compressorFor(m: ChatModel) =
        compressors.getOrPut(m) { ContextCompressor(tools.index, keepRecent = KEEP_RECENT_STEPS, structured = true,
            diffScreens = tools.inlineScreen, triggerOverride = m.capabilities.compactionTriggerTokens,
            targetOverride = m.capabilities.compactionTargetTokens, minTrigger = m.capabilities.compactionMinTriggerTokens,
            effects = { tools.ctx.effects }, maxOutput = m.capabilities.maxOutputTokens) }
    private val compactions = java.util.IdentityHashMap<ChatModel, CompactionState>()
    /** 本任务里已为重试等过的时间(对着 [RetryPolicy.taskWaitBudgetMs])。 */
    private var taskRetryWaitMs = 0L

    /** 本任务的系统提示词:开工时按发给模型的同一份工具列表拼([SystemPrompt.assemble]),任务内不变。 */
    var systemPrompt: String = ""

    /** 最近一次调用在成功那次请求之前花掉的时间(失败的请求、退避)。 */
    var lastRetryWaitMs = 0L
        private set

    /** 本任务里轻量模型给出、已进历史的回复;换模型时按它去掉别家模型的私有数据。 */
    private val lightReplies: MutableSet<Message> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())

    /** 带真实用量的回复(按消息身份)和给出它的模型,是量请求大小的锚点([UsageMeter]);压缩改写前缀后清空。 */
    private val anchors = java.util.IdentityHashMap<Message, Pair<ChatModel, UsageMeter.Anchor>>()
    /** 每个模型最近一次请求的固定开销估算;回复进历史时和用量一起记进锚点。 */
    private val lastOverhead = java.util.IdentityHashMap<ChatModel, Int>()

    /** 本任务里因内容审核拦截不再发出的截图(按内容比较);发出时换成一句说明,见 [withholdBlocked]。 */
    private val withheld = HashSet<Part.Image>()

    /** 发出的这份里去掉 [withheld] 的截图,原处留一句说明(完整历史不动)。 */
    internal fun withholdBlocked(messages: List<Message>): List<Message> {
        if (withheld.isEmpty()) return messages
        return messages.map { m ->
            if (m.parts.none { it is Part.Image && it in withheld }) m
            else m.copy(parts = m.parts.map { p -> if (p is Part.Image && p in withheld) Part.Text(WITHHELD_NOTE) else p })
        }
    }

    fun reset(prompt: String) {
        systemPrompt = prompt
        withheld.clear()
        compactions.clear()
        taskRetryWaitMs = 0
        compressors.values.forEach { it.forget() }
        lightReplies.clear()
        anchors.clear()
        lastOverhead.clear()
        historySpecs = emptyList()
    }

    /**
     * 全文放进了历史、没进工具表的工具(见 AgentLoopOffer,主模型接受未声明的工具调用时)。发给不接受的模型(如轻量模型)时
     * 把它们补进那份工具表:同名的收着时的入口换成全文,其余接在末尾。
     */
    var historySpecs: List<ToolSpec> = emptyList()

    private fun specsFor(specs: List<ToolSpec>, using: ChatModel): List<ToolSpec> {
        if (historySpecs.isEmpty() || using.capabilities.undeclaredToolCalls) return specs
        val full = historySpecs.associateBy { it.name }
        return specs.map { full[it.name] ?: it } + historySpecs.filter { h -> specs.none { it.name == h.name } }
    }

    /** 回复进了历史:是轻量模型给的就记下;有真实 usage 的记成上下文大小的锚点。 */
    fun noteReply(m: Message, used: ChatModel, usage: Usage?) {
        if (router?.isLight(used) == true) lightReplies += m
        val overhead = lastOverhead[used]
        if (usage != null && overhead != null) anchors[m] = used to UsageMeter.Anchor(usage, overhead)
    }

    /** 发给 [using] 的整份请求有多大:最近一条它给的、带真实用量的回复作锚点,没有就全量估算(见 [UsageMeter])。 */
    private fun requestTokens(messages: List<Message>, using: ChatModel, overhead: Int, scale: Double): Int =
        UsageMeter.of(messages, overhead, scale) { m -> anchors[m]?.takeIf { it.first === using }?.second }

    /** 本任务里分工是否在起作用:开关打开、轻量模型能接手机步、没因不可恢复的错误停用。 */
    private val routing: Boolean get() = flags.lightSteps && router?.active == true

    /** 开了分工就在运行记录里记每次调用的模型和角色(停用之后也记,便于对比)。 */
    val recordRoles: Boolean get() = flags.lightSteps && router != null

    fun roleOf(m: ChatModel) = if (router?.isLight(m) == true) ROLE_LIGHT else ROLE_MAIN

    /**
     * 按 [router] 选模型。轻量模型出错、没调工具(不带调用的回复是最终回答,只由主模型给),或要放弃、确认、接管、追问、做不可逆的事,
     * 它的回复不执行(作为 [ROLE_LIGHT_REJECTED] 记下用量),这一步改问主模型,改问前用 [restarted] 报新的起问时刻。
     * 返回回复和实际用的模型。
     */
    suspend fun routed(
        history: List<Message>, specs: List<ToolSpec>, track: StepTrack, step: Int, restarted: (Long) -> Unit,
        onText: ((String) -> Unit)? = null,
    ): Pair<ModelReply, ChatModel> {
        track.asked(light = false)
        val r = router?.takeIf { routing } ?: return ask(history, specs, step, onText = onText) to model
        val picked = r.pick(track.context(step, history.any { m -> m.parts.any { it is Part.Image } }))
        if (!r.isLight(picked)) return ask(history, specs, step, onText = onText) to model
        // 轻量模型的窗口装不下「固定前缀 + 最新一屏」:它那份历史每步都被整段折叠,看不到屏,只会来回读屏。本任务余下都用主模型
        val fixed = TokenEstimate.of(systemPrompt) + specs.sumOf { TokenEstimate.of(it.name + it.description + it.parametersJsonSchema) }
        val latest = history.lastOrNull { m -> m.parts.any { it is Part.ToolResult } }?.let { TokenEstimate.of(listOf(it)) } ?: 0
        val window = picked.capabilities.contextTokens
        val trigger = picked.capabilities.compactionTriggerTokens
        if (!ModelRouter.fits(window, fixed, latest, trigger)) {
            r.disable()
            emit(RunEvent.State(now(), LIGHT_OFF, "window_too_small window=$window trigger=${ContextLimits.of(window, trigger).trigger} fixed=$fixed screen=$latest"))
            return ask(history, specs, step, onText = onText) to model
        }
        // 轻量模型还在 429 冷却里:这一步直接问主模型(各自冷却,不让轻量那家的限流拖慢这一步)
        picked.rateLimitKey?.let { key ->
            val left = governor.remainingMs(key)
            if (left > 0) {
                emit(RunEvent.State(now(), "light_to_main", "light_cooling ${left}ms"))
                return ask(history, specs, step, onText = onText) to model
            }
        }
        // 轻量模型的上下文可能更小:它报超长、它那次折叠多少,都不连累主模型(压缩状态按模型分开记)
        val asked = now()
        val lightCall = try {
            completeWithState(viewFor(history, picked), specsFor(specs, picked), picked, RetryPolicy.NONE, step, onText)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ModelError.TaskBudgetExceeded) {
            // 本任务的 Token 上限整个运行共用一份:轻量这一问被拦,改问主模型也一样,交给循环收尾
            throw e
        } catch (e: Exception) {
            // Key、额度、模型名、请求本身不对,重试也没用:本任务余下的步都用主模型(轻量那家今天到了每日上限也一样)
            if (e is ModelError.Auth || e is ModelError.IllegalHeader || e is ModelError.QuotaExceeded || e is ModelError.DailyBudgetExceeded ||
                e is ModelError.PolicyRefused || e is ModelError.ModelNotFound ||
                e is ModelError.ModelNotAvailable || e is ModelError.ToolsUnsupported ||
                e is ModelError.ChatGptLimitReached || e is ModelError.ChatGptNotEligible || e is ModelError.SignInExpired || e is ModelError.AccountPlanNotAllowed ||
                (e is ModelError.Server && e.status in 400..499)) r.disable()
            null
        }
        val light = lightCall?.reply
        val first = light?.parts?.firstActionCall()
        if (first != null && !needsMain(first)) {
            commitSessionState(lightCall)
            track.asked(light = true)
            return light to picked
        }
        r.noteTrouble()
        val text = light?.parts?.filterIsInstance<Part.Text>()?.joinToString("") { it.text }?.trim().orEmpty()
        emit(RunEvent.ModelReply(
            now(), step, RunEvent.clip(Redactor.text(text)), first?.name, first?.let { Redactor.reply(tools.verb(it.name), it.argsJson) },
            light?.usage?.inputTokens, light?.usage?.outputTokens, light?.usage?.cachedInputTokens, now() - asked,
            picked.name, ROLE_LIGHT_REJECTED,
        ))
        emit(RunEvent.State(now(), "light_to_main", first?.name ?: if (light == null) "light_error" else "no_tool"))
        onText?.invoke("")
        restarted(now())
        return ask(history, specs, step, onText = onText) to model
    }

    private fun needsMain(call: Part.ToolCall): Boolean =
        ModelRouter.mainOnly(call.name, tools.verb(call.name)) ||
            (!autonomous && ConfirmDecision.mayBeIrreversible(tools, call.name, parseArgs(call.argsJson)))

    /** 问 [using](默认主模型):发出的是给它看的那份历史([viewFor])压缩后的副本。 */
    suspend fun ask(history: List<Message>, specs: List<ToolSpec>, step: Int, using: ChatModel = model, onText: ((String) -> Unit)? = null): ModelReply =
        completeWithState(viewFor(history, using), specsFor(specs, using), using, retry, step, onText).also(::commitSessionState).reply

    private class CompletedCall(val reply: ModelReply, val visible: Set<String>, val compacted: Boolean)

    /** 仅在当前生效模型 send() 成功后提交可见快照与精准退休(C-4)，防止失败重试或被拒轻量模型污染共享会话状态。 */
    private fun commitSessionState(call: CompletedCall) {
        tools.setVisibleObservations(call.visible)
        if (call.compacted) tools.compacted(call.visible)
    }

    /**
     * 发给 [to] 的历史:别的模型给出的回复去掉思考内容和调用上的私有数据(这些只能原样回给产生它的那个模型)。
     * 只看字段在不在,不分服务商。
     */
    private fun viewFor(history: List<Message>, to: ChatModel): List<Message> {
        val toLight = router?.isLight(to) == true
        if (!toLight && lightReplies.isEmpty()) return history
        return history.map { m ->
            val foreign = m.role == Role.Assistant && (m in lightReplies) != toLight
            if (!foreign || m.parts.none { it is Part.Thinking || (it is Part.ToolCall && it.opaque != null) }) m
            else m.copy(parts = m.parts.mapNotNull { p ->
                when {
                    p is Part.Thinking -> null
                    p is Part.ToolCall && p.opaque != null -> p.copy(opaque = null)
                    else -> p
                }
            })
        }
    }

    private suspend fun completeWithState(history: List<Message>, specs: List<ToolSpec>, using: ChatModel, policy: RetryPolicy, step: Int,
        onText: ((String) -> Unit)? = null): CompletedCall {
        var retries = 0
        lastRetryWaitMs = 0
        val began = now()
        val overhead = TokenEstimate.of(systemPrompt) + specs.sumOf { TokenEstimate.of(it.name + it.description + it.parametersJsonSchema) }
        val contextTokens = using.capabilities.contextTokens
        val compressor = compressorFor(using)
        var compaction = compactions[using] ?: CompactionState()
        var overflowRetried = false
        var overflowRewrote = false
        var didCompact = false
        var blockedRetried = false
        while (true) {
            val current = ContextRecovery.ensure(history, compressor.current(history, contextTokens))
            val currentTokens = requestTokens(current, using, overhead, compressor.scale)
            val raw = compressor.compress(history, contextTokens, currentTokens, compaction.aggressive, overhead, using.capabilities.maxImages)
            if (raw.rewritten) {
                anchors.clear()
                // C-4: 记录本次确实发生了步骤折叠，待计算 visibleReads(sent.messages) 且 send() 成功后精准退休
                if (raw.foldedSteps > 0) didCompact = true
            }
            val restored = ContextRecovery.ensure(history, raw.messages).let { ms ->
                // 实验开关:旧屏只留摘要,只改发出的这份(压缩的状态、完整历史不变)
                if (flags.screenDigest) ScreenDigest.apply(ms, tools.index, if (squeeze) SQUEEZED else DIGEST_KEEP) else ms
            }.let(::withholdBlocked)
            val sent = if (restored === raw.messages) raw else raw.copy(messages = restored, estimate = TokenEstimate.of(restored))
            val (next, report) = CompactionPolicy.sent(compaction, sent.foldedSteps)
            if (report) emit(RunEvent.Compressed(now(), sent.foldedSteps))
            compaction = next
            compactions[using] = compaction
            try {
                // C-4: 先基于实际发出的 sent.messages 计算仍可见的 snapshotId，send() 成功后统一提交
                val visible = visibleReads(sent.messages)
                // 这个端点 + 模型撞过 429(本任务、别的任务、并行的副屏都算):等冷却窗口过去再发;不在冷却立即返回
                using.rateLimitKey?.let { key ->
                    val cooled = governor.awaitClear(key)
                    if (cooled > 0) {
                        taskRetryWaitMs += cooled
                        emit(RunEvent.State(now(), "rate_limit_cooldown", "${roleOf(using)} ${cooled}ms"))
                    }
                }
                // 这一次之前花掉的(失败的请求、退避)都算重试等待
                lastRetryWaitMs = now() - began
                beforeSend()
                val chars = sent.messages.sumOf { m -> m.parts.sumOf { p -> partChars(p) } }
                val sentAt = now()
                suspend fun send(): ModelReply = if (onText == null) using.complete(systemPrompt, sent.messages, specs)
                    else if (using is StreamingChatModel) using.completeStreaming(systemPrompt, sent.messages, specs, onText)
                    else using.complete(systemPrompt, sent.messages, specs).also { result ->
                        result.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
                            .takeIf(String::isNotEmpty)?.let(onText)
                    }
                val reply = if (trace == null) send() else {
                    val change = when {
                        overflowRewrote -> "overflow_compaction folded=" + raw.foldedSteps
                        raw.rewritten && current != sent.messages -> "history_rewritten folded=" + raw.foldedSteps
                        else -> null
                    }
                    overflowRewrote = false
                    trace.modelCall(step, using, tools::verb, change, sent.messages) { send() }
                }
                // 每次请求记下大约多少字、估多少 token、用了多久,便于对比瘦身前后
                emit(RunEvent.State(now(), "model_request", "chars=$chars est=${sent.estimate + overhead} in=${reply.usage?.inputTokens ?: -1} " +
                    "ms=${now() - sentAt} squeezed=$squeeze retries=$retries top=${biggest(sent.messages)}"))
                squeeze = false
                val done = reply.also { r ->
                    using.rateLimitKey?.let(governor::reportSuccess)
                    lastOverhead[using] = overhead
                    cost?.request(systemPrompt, specs, sent.messages, r.usage?.inputTokens, r.usage?.cachedInputTokens)
                    r.usage?.let { compressor.calibrate(sent.estimate + overhead, it.inputTokens) }
                }
                return CompletedCall(done, visible, didCompact)
            } catch (e: ModelError.ContextTooLong) {
                onText?.invoke("")
                val (after, again) = CompactionPolicy.overflow(compaction, overflowRetried) {
                    compressor.overflow(history, contextTokens, overhead)
                }
                compaction = after
                compactions[using] = compaction
                overflowRetried = true
                if (again) { anchors.clear(); overflowRewrote = true; didCompact = true }
                if (!again) throw e
            } catch (raised: ModelError) {
                onText?.invoke("")
                val e = ModelError.classify(raised)
                // 内容审核拦下(0.6.14 K12s:B 站首页截图被拦,提示却叫用户查 Base URL):这次发出的截图以后都不再发,
                // 只换这一种发法重发一次;没有截图可去、或去掉后仍被拦,就照实交出
                if (e is ModelError.ContentBlocked) {
                    val images = sent.messages.flatMap { m -> m.parts.filterIsInstance<Part.Image>() }.filter { it !in withheld }
                    if (blockedRetried || images.isEmpty()) throw e
                    blockedRetried = true
                    withheld += images
                    emit(RunEvent.State(now(), "content_blocked_retry", "${roleOf(using)} withheld=${images.size}"))
                    continue
                }
                emit(RunEvent.State(now(), "model_request_failed", "${RetryPolicy.label(e)} chars=${sent.messages.sumOf { m -> m.parts.sumOf { p -> partChars(p) } }}"))
                val limitKey = using.rateLimitKey
                if (e is ModelError.RateLimited && limitKey != null) {
                    // 429 记进共享冷却窗口(移植上游 Mika 371c4bcab):回到循环顶部由 awaitClear 统一等,不再「3 次就放弃」,
                    // 只受本任务的重试等待上限管。网关自己的限流(有网关原话:每分钟次数、并发)按账户算,冷却整个网关地址;
                    // 服务商对某个模型的限流只冷却那个模型。不重试的调用(轻量模型)只记冷却,照旧交出改问主模型
                    val wait = governor.reportRateLimited(limitKey, e.retryAfterMs, accountWide = e.detail.isNotEmpty())
                    if (policy.maxRetries == 0 || taskRetryWaitMs + wait > policy.taskWaitBudgetMs) throw e
                    retries += 1
                    emit(RunEvent.State(now(), "model_retry", "${roleOf(using)} ${RetryPolicy.label(e)} #$retries ${wait}ms"))
                    continue
                }
                val wait = policy.delayFor(e, retries, taskRetryWaitMs) ?: throw e
                if (RetryPolicy.slow(e)) squeeze = true
                retries += 1
                taskRetryWaitMs += wait
                emit(RunEvent.State(now(), "model_retry", "${roleOf(using)} ${RetryPolicy.label(e)} #$retries ${wait}ms"))
                // 等待中取消任务就此结束
                delay(wait)
            }
        }
    }

    companion object {
        /** [RunEvent.ModelReply.role] 的取值;分工没起作用时为 null。 */
        const val ROLE_MAIN = "main"
        /** 本任务停用分工时发的那条状态(只发一次)。 */
        const val LIGHT_OFF = "light_off"
        const val ROLE_LIGHT = "light"
        /** 轻量模型的回复没执行,这一步改问了主模型;仍是一次模型调用,用量照记。 */
        const val ROLE_LIGHT_REJECTED = "light_rejected"
        /** 替掉被内容审核拦下的截图的说明(给模型看,英文骨架)。 */
        val WITHHELD_NOTE: String get() = ai.xianhuang.agent.core.prompt.Feedback["content_blocked_withheld"]
        /** 开了旧屏摘要时平常留最近 2 份整屏。 */
        val DIGEST_KEEP = ScreenDigest.Policy(keep = 2)
        /** 上一次太慢(524、超时)后的重试:只留最新一份整屏,摘要更短。 */
        val SQUEEZED = ScreenDigest.Policy(keep = 1, chars = 80)

        /** 一段消息大约多少字(图片不算字)。 */
        internal fun partChars(p: Part): Int = when (p) {
            is Part.Text -> p.text.length
            is Part.ToolResult -> p.content.length
            is Part.ToolCall -> p.name.length + p.argsJson.length
            else -> 0
        }
    }
}

/** 一次请求里最大的几条(看是什么撑大的):「下标:类型:字数:哪几个键最大」。 */
internal fun biggest(messages: List<Message>): String =
    messages.flatMapIndexed { i, m -> m.parts.map { p -> Triple(i, p, ModelCaller.partChars(p)) } }
        .sortedByDescending { it.third }.take(3).joinToString(",") { (i, p, n) ->
            val keys = (p as? Part.ToolResult)?.let { r ->
                val o = try { Json.parseToJsonElement(r.content) as? JsonObject } catch (e: SerializationException) { null }
                val src = (o?.get("screen") as? JsonObject) ?: o
                src?.entries?.sortedByDescending { it.value.toString().length }?.take(3)?.joinToString("/") { it.key + it.value.toString().length }
            }.orEmpty()
            "$i:${p::class.simpleName}:$n:$keys"
        }

/** 发出的历史里还完整可见的读取(按编号,从早到晚):带元素列表的读取结果与带 screen 对象的动作结果。 */
internal fun visibleReads(messages: List<Message>): Set<String> {
    val out = LinkedHashSet<String>()
    for (m in messages) for (p in m.parts) {
        if (p !is Part.ToolResult) continue
        val obj = try { Json.parseToJsonElement(p.content) as? JsonObject } catch (e: SerializationException) { null } ?: continue
        val shown = (obj["screen"] as? JsonObject) ?: obj.takeIf { it["elements"] is JsonArray } ?: continue
        (shown["snapshotId"] as? JsonPrimitive)?.contentOrNull?.let(out::add)
    }
    return out
}

/** 压缩时原样留下的最近工具往返次数;更早的缩短并折进摘要。 */
internal const val KEEP_RECENT_STEPS = 4
