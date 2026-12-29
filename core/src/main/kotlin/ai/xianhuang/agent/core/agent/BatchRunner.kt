package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.tool.StatusRead

import ai.xianhuang.agent.core.access.AppAccessDenied
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.run.SKIPPED_FOR_NEW_MESSAGE
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.guard.GuardVerdict
import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.NOTE_CHANGED_DURING_READ
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Until
import ai.xianhuang.agent.core.tool.UntilOutcome
import ai.xianhuang.agent.core.uistate.Rebound
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.interfaces
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

const val DO_STEPS_TOOL = "do_steps"
private const val MIN_STEPS = 1
/** 只限制单次调用的资源消耗,不把连续操作的合理长度写成任务规则。 */
private const val MAX_STEPS = 20
private const val EXPECT_MAX = 200
/** 第二步起,判定和执行前等界面稳定的上限(与动作自带屏幕相同)。 */
private const val SETTLE_MS = 1500L
/** 一步的等待条件(都可不给);expect 是旧写法,意思从「做完看一眼」变成「等到出现」。 */
private const val EXPECT = "expect"
private const val EXPECT_GONE = "expect_gone"
private const val EXPECT_APP = "expect_app"
private const val WAIT_STABLE = "wait_stable"
private const val TIMEOUT_S = "timeout_s"
private val STEP_FIELDS = setOf("tool", "args", EXPECT, EXPECT_GONE, EXPECT_APP, WAIT_STABLE, TIMEOUT_S)
/** 等待条件的字段:模型写进 args 里时挪到这一步上。 */
private val WAIT_FIELDS = setOf(EXPECT, EXPECT_GONE, EXPECT_APP, WAIT_STABLE, TIMEOUT_S)

/**
 * 应用访问被挡、先问被拦(登录、发验证码、付款…)等:批里要停下,并把执行入口的说明原样带给模型
 * (先问被拦时说明里写了该问用户还是交给用户,不能只给一个错误码让模型换个批再点)。
 */
private fun appAccessDenied(code: String) = ai.xianhuang.agent.core.access.AppAccessDenied.isAppAccessCode(code) ||
    code in ai.xianhuang.agent.core.action.Refusals.ASK_FIRST_CODES ||
    code == ai.xianhuang.agent.core.action.Refusals.NEW_FEE || code == ai.xianhuang.agent.core.action.Refusals.PAYMENT_AUTH ||
    code == ai.xianhuang.agent.core.action.Refusals.SETTING_ALREADY || code == ai.xianhuang.agent.core.action.Refusals.TARGET_COVERED

/** 一批里的一步;[until] 是做完之后、接着做之前要等到的样子,没给为 null。 */
/** [ignored]:这一步没用上的等待参数(没给等待条件时的 timeout_s,见 [BatchRunner.parse]),只进运行记录。 */
data class BatchStep(val tool: String, val argsJson: String, val until: Until? = null, val ignored: List<String> = emptyList())

/**
 * 一次执行多个连续动作,逐步核对,出意外就停。每一步(第二步起先等界面稳定)经 [ActionExecutor] 执行,
 * 和单步同一套顺序;批里不使用、也不假设任何同意,不可逆的一步命中就停在它之前,不执行。
 * 核对不通过:工具失败、被切到别的 App、输入回读不一致。一步带了等待条件([Until])时做完先等它成立
 * ([ToolDispatcher.waitUntil]:读屏比字面,不问模型),到时限、看出弹框或换了 App 就停;等了多久写进这一步的结果。
 * 每一步对守卫和运行记录都是一个动作(运行记录里 source = "batch")。
 */
class BatchRunner(
    private val tools: ToolDispatcher,
    private val guards: OperationGuards,
    private val executor: ActionExecutor,
    /** 每个子步的守卫结论(执行前、执行后各一次)交回循环,计入卡住提醒与重复输入;返回要附给模型的建议。 */
    private val noteVerdicts: (step: BatchStep, exec: ToolExecution?, verdicts: List<GuardVerdict>) -> String? = { _, _, _ -> null },
    /** 用户此刻有没有新插话在等(只看内存里的收件箱);有就在两个子步之间停下,交给循环去送。 */
    private val steerWaiting: () -> Boolean = { false },
    /** 重定位一类的运行事件写到哪;不接就不记。 */
    private val event: (RunEvent) -> Unit = {},
) {
    private class Stop(
        val index: Int, val reason: String, val entry: JsonObject, val executed: Boolean, val extra: JsonObject = JsonObject(emptyMap()),
        /** 停下之后没做的那些子步也各给一条结果(新插话时),子步和结果一一对上。 */
        val rest: List<JsonElement> = emptyList(),
    )

    private val retry = RefRetry(tools, event)

    /** 所有子步里出现过的守卫结论;循环据此判断这一步有没有守卫提醒。 */
    val verdicts = mutableListOf<GuardVerdict>()
    private var advice: String? = null

    /** 各步按条件等界面花的时间之和;运行记录把它算作等待,不算操作。 */
    var waitedMs = 0L
        private set

    suspend fun run(steps: List<BatchStep>, callId: String, step: Int = 0): ToolExecution {
        val entries = mutableListOf<JsonElement>()
        var last: ToolExecution? = null
        // 各子步读到的观察(已记进账本);整批的结果带着它们,裁剪时按它们的形态缩短
        val seen = mutableListOf<Observation>()
        var stop: Stop? = null
        fun skipFrom(i: Int): Stop {
            val skipped = steps.drop(i).map { entry(it.tool) { put("ok", false); put("error", NEW_MESSAGE); put("executed", false) } }
            return Stop(i, NEW_MESSAGE, skipped.first(), executed = false, rest = skipped.drop(1))
        }
        // C-5: 钉住批首及批内各步快照,避免连续操作超过端口 keep=4 窗口或输入法弹起位移后整批因 ref_expired 中断
        val pinnedSnapshots = linkedMapOf<String, ScreenSnapshot>()
        fun pinSnapshot(toolName: String, args: JsonObject = JsonObject(emptyMap())) {
            tools.interfaces.snapshotFor(tools.declared(toolName), args)?.let { pinnedSnapshots[it.snapshotId] = it }
            if (args.isNotEmpty()) {
                tools.interfaces.snapshotFor(tools.declared(toolName), JsonObject(emptyMap()))?.let { pinnedSnapshots[it.snapshotId] = it }
            }
        }
        steps.firstOrNull()?.let { first ->
            val firstArgs = parseStepArgs(first.argsJson)
            pinSnapshot(first.tool, firstArgs)
        }
        for ((i, s) in steps.withIndex()) {
            if (i > 0 && steerWaiting()) {
                stop = skipFrom(i)
                break
            }
            // 上一步的界面还在变时判定会读到过渡画面,expect 也会误判。
            // 等稳定、等条件时读屏同样过应用访问核对:换页过渡里一时认不出窗口归属(app_access_unverified)
            // 不能当成异常抛出循环让任务「异常中断」(0.6.14 X60 GT S2 交回后约 30 秒),按拒绝停下交给模型
            if (i > 0) try { tools.settle(SETTLE_MS) } catch (e: AppAccessDenied) { stop = accessStop(i, s, e, executed = false); break }
            // P-H10:发送、发布、下单、删除、付款只能是一批的最后一步;放在中间就停在它之前,它和后面的都不做
            if (i < steps.lastIndex) outwardHit(s)?.let { hit ->
                stop = Stop(i, OUTWARD_NOT_LAST, entry(s.tool) {
                    put("ok", false); put("error", OUTWARD_NOT_LAST); put("executed", false)
                    put("action", hit.action.name); put("matched", hit.matched)
                }, executed = false)
            }
            if (stop != null) break
            var out = executor.run(Part.ToolCall("$callId.${i + 1}", s.tool, s.argsJson), Origin.Batch(step))
            // 编号过期、什么也没做成:目标还在此刻的屏上而且认得准就照它重做一次(完整走一遍执行入口,含全部安全闸);
            // 批首的编号隔了几步,按钉住的那几屏认(C-5)。此刻看是对外动作、又不在批末的不重做
            var rebound: Rebound? = null
            if (out is ActionOutcome.Ran && retry.expired(out.exec.content)) {
                val again = retry.rebind(s.tool, s.argsJson, pinnedSnapshots)?.let { it to s.copy(argsJson = it.args.toString()) }
                if (again != null && (i == steps.lastIndex || outwardHit(again.second) == null)) {
                    rebound = again.first
                    out = executor.run(Part.ToolCall("$callId.${i + 1}", s.tool, again.second.argsJson), Origin.Batch(step))
                }
            }
            pinSnapshot(s.tool)
            val before = out.before
            note(s, null, before)
            fun notRun(reason: String, extra: JsonObject = JsonObject(emptyMap()), message: String? = null) = Stop(i, reason, entry(s.tool) {
                put("ok", false); put("error", reason); put("executed", false)
                message?.let { put("message", it) }
                if (before.isNotEmpty()) put("guard", JsonArray(before.map { it.toJson() }))
            }, executed = false, extra = extra)
            val exec = when (out) {
                is ActionOutcome.Ran -> rebound?.let { r -> out.exec.with(content = retry.noted(out.exec.content, r)) } ?: out.exec
                is ActionOutcome.Refused -> {
                    val hit = out.hit
                    // 应用权限拒绝:把执行入口给的下一步说明一起交给模型,别让它只看到错误码
                    // 用户接管后交回、屏上变了(R9):这一步和后面的都不做,原因一起带给模型
                    val message = (out.content["message"] as? JsonPrimitive)?.contentOrNull
                        ?.takeIf { appAccessDenied(out.code) || out.code == ai.xianhuang.agent.core.action.HandbackScreen.CODE }
                    stop = if (hit == null) notRun(out.code, message = message)
                    else notRun(out.code, buildJsonObject { put("action", hit.action.name); put("matched", hit.matched) }, message)
                    break
                }
                is ActionOutcome.Cancelled -> { stop = notRun("cancelled"); break }
            }
            // 这一步之前的停留、间隔或这次等待被用户插话截断:这一步什么也没做,和后面的一起跳过,交给循环去送那句话
            if (exec.content["error"] == JsonPrimitive(NEW_MESSAGE)) {
                waitedMs += exec.waitMs
                stop = skipFrom(i)
                break
            }
            seen += exec.observations
            // 子步里为节奏补的停留同样算这一批的等待
            waitedMs += exec.waitMs
            val afterVerdicts = out.after
            note(s, exec, afterVerdicts)
            val all = before + afterVerdicts
            last = exec
            val c = exec.content
            val screen = c["screen"] as? JsonObject
            val failed = StatusRead.stopped(c)
            val hard = when {
                failed -> (c["error"] as? JsonPrimitive)?.contentOrNull ?: "failed"
                c["verification"] == JsonPrimitive("mismatch") -> "action_not_applied"
                c["app_switched"] != null -> "app_switched"
                // 开到了用户的主屏上(挪回来了也是换了地方):后面的步骤是按原来那一屏排的
                c["opened"] != null -> "opened_elsewhere"
                // 网站、App 说到上限了:后面的步骤不再做
                c["limitReached"] != null -> "limit_reached"
                else -> null
            }
            val transientChangedNote = screen != null && screen["note"] == JsonPrimitive(NOTE_CHANGED_DURING_READ) &&
                screen["imageReason"] == null && screen["protected"] != JsonPrimitive(true) &&
                screen["captureError"] == null && screen["readable"] != JsonPrimitive(false)
            val review = i < steps.lastIndex && screen != null &&
                (screen["imageReason"] != null || screen["protected"] == JsonPrimitive(true) ||
                    screen["captureError"] != null || screen["readable"] == JsonPrimitive(false) ||
                    (screen["note"] != null && !transientChangedNote))
            // 动作自带的屏幕可能还是加载中的样子:等到要出现的字出现了,就不必再看图
            val until = s.until?.takeIf { hard == null && (!review || it.appears != null) }
            val waited = try {
                until?.let { tools.waitUntil(it, executor.recorder::now, steerWaiting) }
            } catch (e: AppAccessDenied) {
                // 这一步已经做了,等它的条件时被挡下:停在这一步
                stop = accessStop(i, s, e, executed = true)
                break
            }
            waited?.let { waitedMs += it.waitedMs }
            // 最后一步只等界面稳定、到时限还在动(轮播、动图):后面没有要按这一屏做的步骤了,批照常做完,wait 里写明没等到(TL-4)
            val settledLast = i == steps.lastIndex && s.until?.let { it.stable && it.appears == null && it.gone == null && it.place == null } == true
            val reason = hard ?: when {
                waited != null && !waited.met -> when (waited.stopped) {
                    UntilOutcome.TIMEOUT -> "expectation_unmet".takeUnless { settledLast }
                    UntilOutcome.NEW_MESSAGE -> null
                    else -> waited.stopped
                }
                review && waited?.met != true -> "screen_needs_review"
                else -> null
            }
            val e = entry(s.tool) {
                put("ok", reason == null)
                exec.changed?.let { put("changed", it) }
                effectKind(c)?.let { put("effect", it) }
                (c["verification"] as? JsonPrimitive)?.let { put("verification", it) }
                reason?.let { put("error", it) }
                if (waited != null && !waited.met) s.until?.let { untilFields(it).forEach { (k, v) -> put(k, v) } }
                waited?.let { w ->
                    put("wait", buildJsonObject { put("met", w.met); w.stopped?.let { put("stopped", it) }; put("waited_ms", w.waitedMs) })
                }
                (c["app_switched"] as? JsonPrimitive)?.let { put("app_switched", it) }
                (c["opened"] as? JsonObject)?.let { put("opened", it); (c["hint"] as? JsonPrimitive)?.let { h -> put("hint", h) } }
                (c["chooser"] as? JsonObject)?.let { put("chooser", it) }
                (c["limitReached"] as? JsonPrimitive)?.let { put("limitReached", it); (c["hint"] as? JsonPrimitive)?.let { h -> put("hint", h) } }
                if (all.isNotEmpty()) put("guard", JsonArray(all.map { it.toJson() }))
            }
            if (reason != null) { stop = Stop(i, reason, JsonObject(e + ("executed" to JsonPrimitive(true))), executed = true); break }
            // 等的时候用户插了话:后面的子步在下一轮开头照常跳过;这已是最后一步时就停在它这里
            if (waited?.stopped == UntilOutcome.NEW_MESSAGE && i == steps.lastIndex) {
                stop = Stop(i, NEW_MESSAGE, JsonObject(e + ("executed" to JsonPrimitive(true))), executed = true); break
            }
            entries += e
            if (guards.stop != null && i < steps.size - 1) {
                stop = Stop(i + 1, "guard_stopped", entry(steps[i + 1].tool) { put("ok", false); put("error", "guard_stopped"); put("executed", false) }, executed = false)
                break
            }
        }
        return finish(steps, entries, stop, last, callId, step, seen)
    }

    private fun finish(
        steps: List<BatchStep>, done: List<JsonElement>, stop: Stop?, lastRun: ToolExecution?, callId: String, step: Int, seen: List<Observation>,
    ): ToolExecution {
        // 用户接管后交回、屏上变了才停的:前面子步带回的那一屏是交回前的,不再当成这一批的结果画面交给模型
        val last = lastRun.takeUnless { stop?.reason == ai.xianhuang.agent.core.action.HandbackScreen.CODE }
        val completed = stop?.index ?: steps.size
        executor.recorder.event(RunEvent.Batch(executor.recorder.now(), completed, steps.size, stop != null, stop?.reason))
        val screen = last?.content?.get("screen")
        val content = buildJsonObject {
            put("ok", stop == null)
            when (stop?.reason) {
                null -> Unit
                "confirmation_required" -> {
                    put("error", "confirmation_required")
                    stop.extra.forEach { (k, v) -> put(k, v) }
                    val what = stop.extra["matched"]?.let { (it as JsonPrimitive).content }
                    put("message", "Step ${stop.index + 1} of ${steps.size} spends money ($what). " +
                        "It was not run, and the steps after it were not run either. Payment steps never go in do_steps: " +
                        if (executor.confirms) "follow the step's message (request_confirmation, or hand_to_user for a payment), then do that step on its own as a single tool call."
                        else "do it on its own as a single tool call, not as part of a batch.")
                    put("counts_as_failure", false)
                }
                NEW_MESSAGE -> {
                    put("error", "batch_stopped")
                    put("reason", NEW_MESSAGE)
                    put("message", (if (stop.executed) "Step ${stop.index + 1} of ${steps.size} was run, but waiting for its condition was cut short"
                        else "Steps ${stop.index + 1}-${steps.size} of ${steps.size} were skipped") + " to handle a new message from the user. " +
                        "Read the message first, then decide what to do next.")
                    put("counts_as_failure", false)
                }
                else -> {
                    put("error", "batch_stopped")
                    put("reason", stop.reason)
                    val n = "Step ${stop.index + 1} of ${steps.size}"
                    if (appAccessDenied(stop.reason)) {
                        // 权限拒绝不是普通的操作失败:不要建议「换个批继续」,把下一步该怎么做说清楚
                        val detail = (stop.entry["message"] as? JsonPrimitive)?.contentOrNull
                            ?: "Step ${stop.index + 1} of ${steps.size} was not run (${stop.reason})."
                        put("message", "$detail The remaining steps in this batch were not run.")
                        put("retryable", false)
                    } else {
                        put("message", (if (stop.executed) "$n was run but did not pass its check (${stop.reason})" else "$n was not run (${stop.reason})") +
                            "; the steps after it were not run. Check the screen, then continue one step at a time or with a new batch.")
                    }
                }
            }
            advice?.let { put("advice", it) }
            put("completed", completed); put("total", steps.size)
            put("steps", JsonArray(done + listOfNotNull(stop?.entry) + stop?.rest.orEmpty()))
            screen?.let { put("screen", it) }
            if (stop != null) put("recoverable", true)
        }
        // F3/E B2:整批的 status 按子步汇总(每步只派发,所以整批没停是 dispatched;停了照旧 ok:false)。
        // do_steps 不经分发器归一化:影子档只进运行记录,on 档才写进给模型的结果。子步的写操作已由执行入口各自记账
        val (shown, record) = batchStatus(content, stop == null)
        // 子步的画面已经逐个存过
        // 最后一个子步发给模型的画面(能看图的主模型才有)留给循环,接在整批结果后面
        return ToolExecution(shown, record = record, changed = last?.changed, frame = if (!executor.recorder.savesScreens) last?.frame ?: last?.image else null,
            screenElements = last?.screenElements, images = last?.images.orEmpty(), imageIds = last?.imageIds.orEmpty(), place = last?.place,
            observations = seen)
    }

    private fun batchStatus(content: JsonObject, whole: Boolean): Pair<JsonObject, JsonObject> {
        if (!whole) return content to JsonObject(emptyMap())
        val tier = ai.xianhuang.agent.core.rules.Rules.tier(EffectSwitches.STATUS_TEXT)
        val st = mapOf(ai.xianhuang.agent.core.tool.ToolStatus.STATUS to JsonPrimitive(ai.xianhuang.agent.core.tool.ToolStatusKind.Dispatched.wire),
            ai.xianhuang.agent.core.tool.ToolStatus.EXECUTED to JsonPrimitive(true))
        return when (tier) {
            ai.xianhuang.agent.core.rules.Tier.On -> JsonObject(content + st) to JsonObject(emptyMap())
            ai.xianhuang.agent.core.rules.Tier.Shadow -> content to JsonObject(mapOf(ai.xianhuang.agent.core.tool.STATUS_RECORD to JsonObject(st)))
            ai.xianhuang.agent.core.rules.Tier.Off -> content to JsonObject(emptyMap())
        }
    }

    /** 等界面时读屏被应用访问挡下:停在第 [index] 步,带上拒绝的说明(和执行入口挡下时同一种停法)。 */
    private fun accessStop(index: Int, s: BatchStep, e: AppAccessDenied, executed: Boolean): Stop = Stop(index, e.code, entry(s.tool) {
        put("ok", false); put("error", e.code); put("executed", executed)
        put("message", e.message.orEmpty())
        e.packageName?.let { put("package", it) }
    }, executed = executed)

    /** 这一步是不是只能放在批末的对外动作(判定见 [ai.xianhuang.agent.core.action.OutwardLast]);参数读不出为 null。 */
    private fun outwardHit(s: BatchStep): Irreversible? {
        val args = try { Json.parseToJsonElement(s.argsJson.ifBlank { "{}" }) as? JsonObject } catch (e: SerializationException) { null } ?: return null
        return ai.xianhuang.agent.core.action.OutwardLast.hit(tools, s.tool, args)
    }

    private fun note(s: BatchStep, exec: ToolExecution?, v: List<GuardVerdict>) {
        verdicts += v
        noteVerdicts(s, exec, v)?.let { advice = it }
    }

    private fun entry(tool: String, b: JsonObjectBuilder.() -> Unit) = buildJsonObject { put("tool", tool); b() }

    private fun parseStepArgs(argsJson: String): JsonObject =
        try { Json.parseToJsonElement(argsJson.ifBlank { "{}" }) as? JsonObject ?: JsonObject(emptyMap()) }
        catch (_: SerializationException) { JsonObject(emptyMap()) }

    companion object {
        /** 子步因用户新插话没做时的停止原因。 */
        const val NEW_MESSAGE = SKIPPED_FOR_NEW_MESSAGE

        /** 对外的不可逆动作不在一批的最后一步(P-H10):停在它之前。 */
        const val OUTWARD_NOT_LAST = "outward_not_last"

        /**
         * 校验 do_steps 的参数;[available] 是此刻提供给模型的工具名,[batchable] 是能放进一批的工具(按工具声明,
         * 只有屏幕动作和等待;观察、追问、接管、确认都不行)。
         * 返回步骤,或点名第几步的错误说明。
         */
        fun parse(argsJson: String, available: Set<String>, batchable: List<String>): Pair<List<BatchStep>?, String?> {
            val o = try { Json.parseToJsonElement(argsJson.ifBlank { "{}" }) as? JsonObject } catch (e: SerializationException) { stepsOnly(argsJson) }
                ?: return null to "arguments: must be a JSON object"
            // 多写的顶层参数不挡整批(模型常顺手带上 note 一类);steps 被写成 JSON 字符串时照样解析
            val arr = when (val raw = o["steps"]) {
                is JsonArray -> raw
                is JsonPrimitive -> if (raw.isString) try { Json.parseToJsonElement(raw.content) as? JsonArray } catch (e: SerializationException) { null } else null
                else -> null
            } ?: return null to "steps: required, an array of $MIN_STEPS-$MAX_STEPS steps"
            if (arr.size !in MIN_STEPS..MAX_STEPS) return null to "steps: must have $MIN_STEPS-$MAX_STEPS items"
            val out = arr.mapIndexed { i, e ->
                val n = i + 1
                val given = e as? JsonObject ?: return null to "steps[$n]: must be an object with tool, args and optional expect"
                // 等待条件写进了 args 里(expect、wait_stable……):挪到这一步上,不当成工具参数;
                // 这一步上别的不认识的字段直接忽略,不让整批失败
                val misplaced = (given["args"] as? JsonObject)?.filterKeys { it in WAIT_FIELDS }.orEmpty()
                val s = JsonObject(misplaced + given.filterKeys { it in STEP_FIELDS } +
                    ((given["args"] as? JsonObject)?.let { a -> mapOf("args" to JsonObject(a.filterKeys { it !in WAIT_FIELDS })) } ?: emptyMap()))
                val tool = (s["tool"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null to "steps[$n].tool: required"
                if (tool !in batchable || tool !in available) {
                    return null to "steps[$n].tool: $tool cannot be batched; only ${batchable.filter { it in available }.joinToString()}"
                }
                val args = when (val a = s["args"]) {
                    null -> JsonObject(emptyMap())
                    is JsonObject -> a
                    else -> return null to "steps[$n].args: must be an object"
                }
                val texts = listOf(EXPECT, EXPECT_GONE, EXPECT_APP).associateWith { k ->
                    when (val x = s[k]) {
                        null -> null
                        is JsonPrimitive -> x.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
                            ?: return null to "steps[$n].$k: must be a non-blank string"
                        else -> return null to "steps[$n].$k: must be a string"
                    }?.also { if (it.length > EXPECT_MAX) return null to "steps[$n].$k: must be at most $EXPECT_MAX characters" }
                }
                val stable = when (val x = s[WAIT_STABLE]) {
                    null -> false
                    is JsonPrimitive -> x.takeIf { !it.isString }?.booleanOrNull ?: return null to "steps[$n].$WAIT_STABLE: must be true or false"
                    else -> return null to "steps[$n].$WAIT_STABLE: must be true or false"
                }
                val max = Until.MAX_MS / 1000
                val seconds = when (val x = s[TIMEOUT_S]) {
                    null -> null
                    is JsonPrimitive -> x.takeIf { !it.isString }?.doubleOrNull?.takeIf { it in 1.0..max.toDouble() }
                        ?: return null to "steps[$n].$TIMEOUT_S: must be a number of seconds, 1-$max"
                    else -> return null to "steps[$n].$TIMEOUT_S: must be a number of seconds, 1-$max"
                }
                val waits = texts.values.any { it != null } || stable
                // 只给了等多久、没说等什么(C8,上轮 TL-2:do_steps 参数错里最多的一类):没有可等的,忽略 timeout_s 照常做这一步
                val until = if (!waits) null else Until(texts[EXPECT], texts[EXPECT_GONE], texts[EXPECT_APP], stable,
                    seconds?.let { (it * 1000).toLong() } ?: Until.DEFAULT_MS)
                BatchStep(tool, args.toString(), until, listOfNotNull(TIMEOUT_S.takeIf { seconds != null && !waits }))
            }
            return out to null
        }

        /**
         * 整段不是合法的 JSON,但 steps 那个数组写完整了(12-24、12-25 两天 21 次,全是末尾多写了半截 `"reason":: `):
         * 要做的几步都在,只丢了用意说明,照那几步做。数组自己没写完整、中间缺括号的为 null,照旧退回。
         */
        internal fun stepsOnly(argsJson: String): JsonObject? {
            val key = STEPS_KEY.find(argsJson) ?: return null
            val from = key.range.last
            var depth = 0; var quoted = false; var escaped = false
            for (i in from until argsJson.length) {
                val c = argsJson[i]
                when {
                    escaped -> escaped = false
                    quoted -> if (c == '\\') escaped = true else if (c == '"') quoted = false
                    c == '"' -> quoted = true
                    c == '[' || c == '{' -> depth++
                    c == ']' || c == '}' -> if (--depth == 0) {
                        val steps = try { Json.parseToJsonElement(argsJson.substring(from, i + 1)) as? JsonArray } catch (e: SerializationException) { null }
                        return steps?.let { JsonObject(mapOf("steps" to it)) }
                    }
                }
            }
            return null
        }

        private val STEPS_KEY = Regex("""^\s*\{\s*"steps"\s*:\s*\[""")

        /** 等待条件按模型的写法交回(没等到时附在那一步的结果里)。 */
        private fun untilFields(u: Until): JsonObject = buildJsonObject {
            u.appears?.let { put(EXPECT, it) }
            u.gone?.let { put(EXPECT_GONE, it) }
            u.place?.let { put(EXPECT_APP, it) }
            if (u.stable) put(WAIT_STABLE, true)
            put(TIMEOUT_S, u.timeoutMs / 1000.0)
        }

        /**
         * 一批里的步骤作用在两块以上的屏上时给模型的说明([surfaceOf] 是工具作用的屏,不动屏的等待为 null);
         * 都在同一块屏上为 null。
         */
        fun mixedSurface(steps: List<BatchStep>, surfaceOf: (String) -> String?): String? {
            val surfaces = steps.mapNotNull { surfaceOf(it.tool) }.distinct()
            if (surfaces.size < 2) return null
            return Feedback.format("batch.mixed_surface", "surfaces" to surfaces.joinToString(", "))
        }

        /** 运行记录用(0721 起):批里的参数原样记,只遮认得出的 Key;密码框的字由端口另报,见 [Redactor.reply]。 */
        fun recordedArgs(argsJson: String): String = Redactor.text(argsJson)

        /** do_steps 的定义;[batchable] 是能放进一批的工具名。 */
        fun spec(batchable: List<String>) = ToolSpec(
            DO_STEPS_TOOL,
            Prompts.tool("do_steps"),
            buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("steps", buildJsonObject {
                        put("type", "array"); put("minItems", MIN_STEPS); put("maxItems", MAX_STEPS)
                        put("description", "The actions in order, at most $MAX_STEPS; all on the same screen.")
                        put("items", buildJsonObject {
                            put("type", "object")
                            put("properties", buildJsonObject {
                                put("tool", buildJsonObject { put("type", "string"); put("description", "Tool for this step: one of the listed tools, called as on its own."); put("enum", JsonArray(batchable.map(::JsonPrimitive))) })
                                put("args", buildJsonObject { put("type", "object"); put("description", "The arguments that tool takes on its own.") })
                                put(EXPECT, buildJsonObject {
                                    put("type", "string"); put("maxLength", EXPECT_MAX)
                                    put("description", "Optional: after this step, wait until an element's name contains this text. Text already on screen before the step also matches, so pick text the step brings up.")
                                })
                                put(EXPECT_GONE, buildJsonObject {
                                    put("type", "string"); put("maxLength", EXPECT_MAX)
                                    put("description", "Optional: wait until no element's name contains this text (a loading or progress label).")
                                })
                                put(EXPECT_APP, buildJsonObject {
                                    put("type", "string"); put("maxLength", EXPECT_MAX)
                                    put("description", "Optional: wait until the app in front (package name) or the page address contains this.")
                                })
                                put(WAIT_STABLE, buildJsonObject { put("type", "boolean"); put("description", "Optional: wait until the screen stops changing.") })
                                put(TIMEOUT_S, buildJsonObject {
                                    put("type", "number"); put("minimum", 1); put("maximum", Until.MAX_MS / 1000)
                                    put("description", "Optional: longest wait for this step's conditions, in seconds (default ${Until.DEFAULT_MS / 1000}).")
                                })
                            })
                            put("required", JsonArray(listOf(JsonPrimitive("tool"), JsonPrimitive("args"))))
                            put("additionalProperties", false)
                        })
                    })
                    put("reason", buildJsonObject { put("type", "string"); put("description", ai.xianhuang.agent.core.tool.REASON_NOTE) })
                })
                put("required", JsonArray(listOf(JsonPrimitive("steps"))))
                put("additionalProperties", false)
            }.toString(),
        )
    }
}

/** 结果里 effect 的种类;动作没报效果为 null。 */
/** 动作报回的实际效果的种类(能力写在结果的 effect 里);没报为 null。 */
private fun effectKind(c: JsonObject): String? = ((c["effect"] as? JsonObject)?.get("kind") as? JsonPrimitive)?.contentOrNull
