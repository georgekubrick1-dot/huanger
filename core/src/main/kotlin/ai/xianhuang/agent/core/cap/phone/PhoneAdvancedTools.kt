package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.tool.markDispatched
import ai.xianhuang.agent.core.tool.markNotOk
import ai.xianhuang.agent.core.tool.markRead
import ai.xianhuang.agent.core.tool.markVerified
import ai.xianhuang.agent.core.tool.unledgered
import ai.xianhuang.agent.core.agent.EffectExpect
import ai.xianhuang.agent.core.agent.EffectKind
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.observation.Trust
import ai.xianhuang.agent.core.observation.Untrusted
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.EvidenceLog
import ai.xianhuang.agent.core.tool.argStr
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.int
import ai.xianhuang.agent.core.tool.str
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.toPx
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import ai.xianhuang.agent.core.uistate.action
import ai.xianhuang.agent.core.uistate.screenAction
import ai.xianhuang.agent.core.uistate.lastOrSnapshot
import ai.xianhuang.agent.core.uistate.screen
import ai.xianhuang.agent.core.uistate.session

/** 按界面实际内容推进，直到找到目标或内容停止变化。 */
internal object PhoneFind : PhoneTool {
    override val verb = Verb.PhoneFind
    override val risk = Risk.Write
    override val composite = true
    override val label = "滚动查找"
    override val def = ToolDef("phone_find", Prompts.tool("phone_find"), mapOf(
        "text" to str("Text or accessibility description to find."),
        "resourceId" to str("Full or partial Android resource ID."),
        "role" to str("Full or partial role or class."),
        "direction" to str("Where the target is: up or down.", listOf("up", "down")),
        "maxScrolls" to int("Maximum scrolls before returning, 1-200 (default 30).", 1, 200),
    ), listOf("direction"))

    /** F3/E B1:滚动查找是导航加读取,不进账;找到为 done_verified,没找到为 failed(滚过就算执行过)。 */
    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution = find(a, ctx).let { r ->
        if (r.content["ok"] == JsonPrimitive(true)) r.markRead("readback", "found", executed = true)
        else r.markNotOk(setOf("actions_unavailable"), executed = ((r.content["scrolls"] as? JsonPrimitive)?.intOrNull ?: 0) > 0)
    }

    override val ledgerFree = true

    private suspend fun find(a: Args, ctx: ToolContext): ToolExecution = ctx.session.textOnly {
        val query = PhoneAutomationEngine.Query(a.str("text", max = 200), a.str("resourceId", max = 200), a.str("role", max = 100))
        if (query.text == null && query.resourceId == null && query.role == null) throw ArgError("text", "give a target")
        val direction = a.str("direction")!!
        if (direction !in setOf("up", "down")) throw ArgError("direction", "must be up or down")
        val sub = ctx.sub ?: return@textOnly fail("actions_unavailable")
        val limit = a.int("maxScrolls", 1, 200) ?: 30
        var app: String? = null
        var previous: Int? = null
        var unchanged = 0
        var scrolled = 0
        var reason = "scroll_limit"
        var result: JsonObject? = null
        var seen = emptyList<Observation>()
        for (i in 0..limit) {
            val read = ctx.session.observe(withImage = false, recordFrame = false)
            seen = read.observations
            if (read.content["ok"] != JsonPrimitive(true)) { reason = "read_failed"; break }
            val screen = ctx.session.lastSnapshot
            if (screen == null) { reason = "read_failed"; break }
            val currentApp = screen.packageName ?: screen.unreadableApp
            if (screen.protected || !screen.hasWindow || currentApp == null) { reason = "screen_needs_review"; break }
            if (app == null) app = currentApp else if (app != currentApp) { reason = "app_switched"; break }
            result = PhoneAutomationEngine.find(screen, query, 100)
            if ((result["total"] as? JsonPrimitive)?.intOrNull ?: 0 > 0) { reason = "found"; break }
            val fingerprint = screen.windows.hashCode().takeIf { screen.windows.isNotEmpty() } ?: screen.elements.hashCode()
            unchanged = if (fingerprint == previous) unchanged + 1 else 0
            if (unchanged >= 2) { reason = "content_unchanged"; break }
            previous = fingerprint
            if (i == limit) break
            val action = sub.run(Part.ToolCall("${ctx.callId}.scroll${i + 1}", "phone_scroll", buildJsonObject {
                put("direction", direction); put("amount", 3)
            }.toString()))
            if (action.content["ok"] != JsonPrimitive(true)) {
                reason = (action.content["error"] as? JsonPrimitive)?.contentOrNull ?: "scroll_failed"
                break
            }
            scrolled++
        }
        ToolExecution(buildJsonObject {
            put("ok", reason == "found")
            put("found", reason == "found")
            put("stoppedBecause", reason)
            put("scrolls", scrolled)
            result?.forEach { (key, value) -> put(key, value) }
        }, observations = seen)
    }
}

/**
 * phone_wait 的条件换成端口认的四种(appear、disappear、activity、stable)。模型常写成别的样子,意思只有一种的照意思等(0.7.3.20):
 * 「text:历史数据」「text=选座」是等这段字出现(两天 13 次被退回);「idle」是等界面静下来(14 次);「text」加 value 也是等字出现——
 * 这一种以前照原样交给端口,端口不认,当场报 timeout,像是等过了没等到;整个条件就是要等的那段字(「预估」)同样是等它出现。
 * 认不出的写法按参数错退回,不再报成 timeout。
 */
internal fun waitCondition(condition: String, value: String?): Pair<String, String?> {
    val c = condition.trim()
    val pair = if (value == null) CONDITION_WITH_VALUE.matchEntire(c) else null
    val name = (pair?.groupValues?.get(1) ?: c).lowercase()
    val text = pair?.groupValues?.get(2)?.trim() ?: value
    return when {
        name in WAIT_CONDITIONS -> name to text
        name == "idle" -> "stable" to null
        name == "text" || name in setOf("text_contains", "text_present", "text_appear", "text_appears") -> "appear" to text
        value == null && c.any { it.code > 127 } -> "appear" to c
        else -> throw ArgError("condition", "must be ${WAIT_CONDITIONS.joinToString()}")
    }
}

private val WAIT_CONDITIONS = listOf("appear", "disappear", "activity", "stable")
private val CONDITION_WITH_VALUE = Regex("([A-Za-z_]+)\\s*[:=]\\s*(.+)")

/** 按无障碍事件醒来，避免固定间隔反复读屏。 */
internal object PhoneWait : PhoneTool {
    override val verb = Verb.WaitFor
    override val risk = Risk.Read
    override val label = "等待界面条件"
    override val yieldsToSteer = true
    override val def = ToolDef("phone_wait", Prompts.tool("phone_wait"), mapOf(
        "condition" to str("appear, disappear, activity, or stable.", listOf("appear", "disappear", "activity", "stable")),
        "value" to str("Text for appear/disappear; activity class name for activity."),
        "timeoutMs" to int("Maximum wait in milliseconds, 0-30000 (default 10000); 0 checks appear, disappear or activity once without waiting.", 0, 30000),
    ), listOf("condition"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val (condition, value) = waitCondition(a.str("condition")!!, a.str("value", max = 200))
        if (condition != "stable" && value == null) throw ArgError("value", "required: the text to wait for")
        val timeout = (a.int("timeoutMs", 0, 30000) ?: 10000).toLong()
        val met = ctx.screen.waitFor(condition, value, timeout)
        return ToolExecution(buildJsonObject { put("ok", met); put("met", met); put("condition", condition); if (!met) put("error", "timeout") })
    }
}

internal object PhoneEventTool : PhoneTool {
    override val deferred = true
    override val verb = Verb.PhoneEvent
    override val risk = Risk.Read
    override val label = "等待界面事件"
    override val yieldsToSteer = true
    override val def = ToolDef("phone_event", Prompts.tool("phone_event"), mapOf(
        "kind" to str("window, content, notification, or any.", listOf("window", "content", "notification", "any")),
        "mode" to str("once (default) returns the next event; watch collects events during the timeout.", listOf("once", "watch")),
        "packageName" to str("Optional package name filter."),
        "timeoutMs" to int("Maximum wait in milliseconds, 1-30000 (default 10000).", 1, 30000),
        "maxEvents" to int("Maximum events in watch mode, 1-100 (default 30).", 1, 100),
    ), listOf("kind"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val kind = a.str("kind")!!
        val pkg = a.str("packageName", max = 200)
        val timeout = (a.int("timeoutMs", 1, 30000) ?: 10000).toLong()
        if (a.str("mode") == "watch") {
            val events = ctx.screen.watchEvents(kind, pkg, timeout, a.int("maxEvents", 1, 100) ?: 30)
            return ToolExecution(buildJsonObject {
                put("ok", events.isNotEmpty()); put("count", events.size)
                put("events", JsonArray(events.map { event -> buildJsonObject {
                    put("type", event.type); put("packageName", event.packageName)
                    put("text", Untrusted.wrapWithin(event.text.orEmpty(), 2_000))
                } }))
                if (events.isEmpty()) put("error", "timeout")
            })
        }
        val event = ctx.screen.nextEvent(kind, pkg, timeout)
        return ToolExecution(buildJsonObject {
            put("ok", event != null)
            if (event == null) put("error", "timeout") else {
                put("type", event.type); put("packageName", event.packageName)
                put("text", Untrusted.wrapWithin(event.text.orEmpty(), 2_000))
            }
        })
    }
}

/** 结构化读取当前可见窗口，保留列表行和表单字段的父子关系。 */
internal object PhoneExtract : PhoneTool {
    override val verb = Verb.PhoneExtract
    override val risk = Risk.Read
    override val label = "提取界面数据"
    override val def = ToolDef("phone_extract", Prompts.tool("phone_extract"), mapOf(
        "mode" to str("text, list, or form.", listOf("text", "list", "form")),
        "maxItems" to int("Maximum records, 1-200 (default 100).", 1, 200),
    ), listOf("mode"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution = ctx.session.textOnly {
        val mode = a.str("mode")!!
        val max = a.int("maxItems", 1, 200) ?: 100
        if (ctx.phone.screen.observedAppInstance()?.packageName == "com.tencent.mm") return@textOnly wechatBulkRefusal()
        // 读到的这一屏和 phone_observe 一样记进账本:只给模型看、不留记录的话,回答的来源和看屏判分都找不到它(0.7.3.20 真机 g-vivo/s4-mfw-6)
        val seen = ctx.session.observe(withImage = false, recordFrame = false).observations
        val screen = ctx.session.lastSnapshot ?: return@textOnly fail("read_failed")
        if (screen.packageName == "com.tencent.mm") return@textOnly wechatBulkRefusal()
        val records = mutableListOf<JsonObject>()
        fun text(node: UiTreeNode): List<String> = buildList {
            if (!node.secret) {
                node.text?.takeIf(String::isNotBlank)?.let(::add)
                node.description?.takeIf { it.isNotBlank() && it != node.text }?.let(::add)
            }
            node.children.forEach { addAll(text(it)) }
        }
        fun walk(node: UiTreeNode, parents: List<String>) {
            if (records.size >= max) return
            when (mode) {
                "text" -> if (!node.secret) listOfNotNull(node.text, node.description).distinct().filter(String::isNotBlank).forEach { value ->
                    if (records.size < max) records += buildJsonObject { put("text", value.take(2_000)); node.ref?.let { put("ref", it) }; put("parents", JsonArray(parents.map(::JsonPrimitive))) }
                }
                "form" -> if (node.editable) records += buildJsonObject {
                    put("role", node.role); put("secret", node.secret); node.ref?.let { put("ref", it) }
                    node.resourceId?.let { put("resourceId", it) }
                    node.hintText?.let { put("hint", it) }
                    if (!node.secret) node.text?.let { put("value", it.take(2_000)) }
                    put("parents", JsonArray(parents.map(::JsonPrimitive)))
                }
                "list" -> if (node.scrollable || node.role.contains("RecyclerView", true) || node.role.contains("ListView", true)) {
                    node.children.forEach { row ->
                        if (records.size < max) {
                            val values = text(row).distinct().filter(String::isNotBlank)
                            if (values.isNotEmpty()) records += buildJsonObject {
                                put("texts", JsonArray(values.map { JsonPrimitive(it.take(2_000)) }))
                                row.ref?.let { put("ref", it) }
                                put("bounds", JsonArray(row.bounds.map(::JsonPrimitive)))
                            }
                        }
                    }
                    return
                }
            }
            val next = (parents + listOfNotNull(node.text, node.description).firstOrNull { it.isNotBlank() }.orEmpty()).filter(String::isNotBlank).takeLast(6)
            node.children.forEach { walk(it, next) }
        }
        screen.windows.forEach { window -> window.nodes.forEach { walk(it, listOfNotNull(window.title)) } }
        ToolExecution(buildJsonObject {
            put("ok", true); put("mode", mode); put("snapshotId", screen.snapshotId)
            put("currentApp", screen.packageName ?: screen.unreadableApp)
            put("items", JsonArray(records)); put("count", records.size); put("truncated", records.size == max)
        }, observations = seen)
    }
}

/** 查顶层弹窗；指定按钮文字时才点击，避免猜测弹窗用途。 */
internal object PhoneDialog : PhoneTool {
    override val verb = Verb.PhoneDialog
    override val risk = Risk.Write
    override val composite = true
    override val label = "检查弹窗"
    override val def = ToolDef("phone_dialog", Prompts.tool("phone_dialog"), mapOf(
        "buttonText" to str("Optional exact visible label of the dialog button to tap (it may confirm or dismiss); leave empty to only inspect."),
    ))

    /**
     * F3/E B1:只看弹窗为 done_verified(没有动作);点了按钮为 dispatched——那一下经 phone_tap 走分发器,
     * 不可逆点按的记账归 B2 那条入口,这里不重复记(不进账)。没找到弹窗、按钮、按钮不唯一是 refused;点了报错为 failed。
     */
    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution = dialog(a, ctx).let { r ->
        val clicked = r.content["action"] as? JsonObject
        when {
            r.content["ok"] != JsonPrimitive(true) -> r.markNotOk(setOf("dialog_not_found", "button_not_found", "ambiguous_button", "actions_unavailable", "read_failed"),
                executed = clicked != null && clicked["executed"] != JsonPrimitive(false))
            clicked != null -> r.markDispatched(null)
            else -> r.markRead("readback", if (r.content["found"] == JsonPrimitive(true)) "dialog" else "no dialog")
        }
    }

    override val ledgerFree = true

    private suspend fun dialog(a: Args, ctx: ToolContext): ToolExecution = ctx.session.textOnly {
        ctx.session.observe(withImage = false, recordFrame = false)
        val screen = ctx.session.lastSnapshot ?: return@textOnly fail("read_failed")
        val windows = screen.windows.sortedByDescending { it.layer }
        val dialog = windows.firstOrNull { w ->
            w.nodes.any { containsDialog(it) } ||
                (w.type == "system" && w.active && w.nodes.isNotEmpty()) ||
                (w.type == "application" && windows.count { it.type == "application" } > 1 && w == windows.first())
        }
        val labels = mutableListOf<String>()
        val buttons = mutableListOf<Pair<String, String>>()
        fun visit(node: UiTreeNode) {
            if (!node.secret) {
                node.text?.takeIf(String::isNotBlank)?.let { labels += it }
                if (node.clickable && node.ref != null) listOfNotNull(node.text, node.description).firstOrNull { it.isNotBlank() }?.let { buttons += it to node.ref }
            }
            node.children.forEach(::visit)
        }
        dialog?.nodes?.forEach(::visit)
        val wanted = a.str("buttonText", max = 100)
        var clicked: JsonObject? = null
        var error: String? = null
        if (wanted != null) {
            if (dialog == null) error = "dialog_not_found"
            else {
                val matches = buttons.filter { it.first.equals(wanted, true) }
                if (matches.size != 1) error = if (matches.isEmpty()) "button_not_found" else "ambiguous_button"
                else {
                    val sub = ctx.sub
                    if (sub == null) error = "actions_unavailable"
                    else clicked = sub.run(Part.ToolCall("${ctx.callId}.dismiss", "phone_tap", buildJsonObject {
                        put("ref", matches.single().second); put("snapshotId", screen.snapshotId)
                    }.toString())).content
                }
            }
        }
        ToolExecution(buildJsonObject {
            put("ok", error == null && (clicked == null || clicked["ok"] == JsonPrimitive(true)))
            put("found", dialog != null); put("snapshotId", screen.snapshotId)
            dialog?.let { put("title", it.title); put("packageName", it.packageName) }
            put("text", Untrusted.wrapWithin(labels.distinct().joinToString("\n"), 8_000))
            put("buttons", JsonArray(buttons.distinctBy { it.first }.map { (label, ref) -> buildJsonObject { put("text", label); put("ref", ref) } }))
            error?.let { put("error", it) }
            clicked?.let { put("action", it) }
        })
    }

    private fun containsDialog(node: UiTreeNode): Boolean = node.role.contains("Dialog", true) || node.children.any(::containsDialog)
}

/** 单指路径或双指缩放，所有坐标均为 0-999。 */
internal object PhoneGesture : PhoneTool {
    override val deferred = true
    override val verb = Verb.PhoneGesture
    override val risk = Risk.External
    override val gateTarget = GateTarget.Gesture
    override val label = "多点手势"
    override val showsScreenAfter = true
    override val reportsEffect = true
    override val logged = true
    override val def = ToolDef("phone_gesture", Prompts.tool("phone_gesture"), mapOf(
        "paths" to buildJsonObject {
            put("type", "array"); put("minItems", 1); put("maxItems", 2)
            put("description", "1-2 finger paths, each 2-32 [x,y] points.")
            put("items", buildJsonObject { put("type", "array"); put("minItems", 2); put("maxItems", 32); put("items", buildJsonObject { put("type", "array"); put("minItems", 2); put("maxItems", 2); put("items", buildJsonObject { put("type", "integer"); put("minimum", 0); put("maximum", 999) }) }) })
        },
        "durationMs" to int("Gesture duration, 50-5000 ms (default 500).", 50, 5000),
    ), listOf("paths"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val given = a.o["paths"] as? JsonArray ?: throw ArgError("paths", "required")
        // 少写了一层(一串 [x,y],0.7.3.8 二轮回归 N11):每项都是两个数时只可能是一个手指的一条路径,照这样画
        val paths = if (given.size >= 2 && given.all(::isPoint)) JsonArray(listOf(given)) else given
        if (paths.size !in 1..2) throw ArgError("paths", "must contain 1 or 2 paths")
        val screen = ctx.lastOrSnapshot()
        val pixels = paths.mapIndexed { p, raw ->
            val points = raw as? JsonArray ?: throw ArgError("paths[$p]", "must be an array")
            if (points.size !in 2..32) throw ArgError("paths[$p]", "must contain 2-32 points")
            points.mapIndexed { i, item ->
                val pair = item as? JsonArray ?: throw ArgError("paths[$p][$i]", "must be [x,y]")
                val x = (pair.getOrNull(0) as? JsonPrimitive)?.intOrNull
                val y = (pair.getOrNull(1) as? JsonPrimitive)?.intOrNull
                if (pair.size != 2 || x !in 0..999 || y !in 0..999) throw ArgError("paths[$p][$i]", "coordinates must be 0-999")
                toPx(x!!, screen.width) to toPx(y!!, screen.height)
            }
        }
        return ctx.screenAction(ctx.screen.gesture(pixels, (a.int("durationMs", 50, 5000) ?: 500).toLong()))
    }

    /** 一个 [x,y]:正好两个数。 */
    private fun isPoint(e: kotlinx.serialization.json.JsonElement): Boolean =
        e is JsonArray && e.size == 2 && e.all { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.intOrNull != null }
}

/** Android shell 身份命令；与沙箱进程的命令入口分开。 */
internal object PhoneCommand : PhoneTool {
    override val deferred = true
    /** 连着失败这么多次就提醒别再换着写法试。 */
    private const val REPEATED_FAILURES = 2
    private val CLIPBOARD_CMD = Regex("\\bclipboard\\b", RegexOption.IGNORE_CASE)
    override val verb = Verb.PhoneCommand
    override val risk = Risk.Write
    override val offScreen = true
    override val label = "系统命令"
    override val def = ToolDef("phone_system_command", Prompts.tool("phone_system_command"), mapOf(
        "command" to str("Android shell command. HUANGER_DISPLAY_ID is the current task's virtual display ID."),
    ), listOf("command"))

    /**
     * F3/E B1:授权类命令跑完读回了实际状态为 done_verified(期望=那条权限的状态,交回答前再读);读回对不上、退出码非 0 为 failed(已执行);
     * 不执行的(电话号码不是用户给的、该用专门工具、没写副屏)为 refused。其余退出码 0 为 dispatched:
     * 看得出是改设置的写命令([WRITE_CMD])才进账(settings put 的期望是那一项的值),只读的查询命令不进账。
     */
    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val command = a.str("command", max = 4_000)!!
        val r = run(command, ctx)
        if (r.content["ok"] != JsonPrimitive(true)) return r.markNotOk(REFUSED, executed = r.content["exitCode"] != null)
        if (r.content["verified"] == JsonPrimitive(true)) {
            val change = PermissionCommand.parse(command).first()
            val expect = when (change) {
                is PermissionCommand.Change.Runtime -> EffectExpect.Value(change.permission.substringAfterLast('.'), "granted=${change.granted}")
                is PermissionCommand.Change.AppOp -> EffectExpect.Value(change.op, change.mode)
            }
            // 对象带上包名:给两个应用改同一项是两笔,不能互相取代
            val x = JsonObject(expect.toJson(EffectKind.Set) + (EffectExpect.TARGET to JsonPrimitive("${change.packageName} ${expect.key}")))
            return r.markVerified("readback", "${expect.key} ${expect.value}", x)
        }
        if (!WRITE_CMD.containsMatchIn(command) && !FILE_WRITE.containsMatchIn(command)) return r.markDispatched(null).unledgered()
        val put = SETTINGS_PUT.find(command)
        val expect = put?.let { EffectExpect.Value(it.groupValues[1], it.groupValues[2]) } ?: EffectExpect.None
        return r.markDispatched(expect.toJson(EffectKind.Set))
    }

    /**
     * 读回的输出记进证据账本,和沙箱的 run_command 同一写法(0.7.3.16):以前一条也不记,停下前的核对看不到手机上那次成功的结果,
     * 只看到更早在沙箱里失败的那次,把办成的事退回重做。命令是助手自己写的,放在来处里,原样回显的行不算。没执行的不记。
     */
    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        val exit = (r.content["exitCode"] as? JsonPrimitive)?.contentOrNull ?: return emptyList()
        val text = (r.content["output"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
            .removePrefix(Untrusted.OPEN).removeSuffix(Untrusted.CLOSE).trim()
        val command = o.argStr("command")
        return listOf(Observation(ObsKind.Output, "退出码 $exit:\n$text", source = "phone",
            place = Place.command("phone_system_command「${command?.take(200)}」"), trust = Trust.Untrusted, authored = command))
    }

    private val REFUSED = setOf("phone_not_from_user", "use_phone_tool", "input_wrong_display", "no_app_open",
        PRIVATE_DATA_CODE, READ_ONLY_WRITE_CODE, FORCE_STOP_CODE)
    /**
     * 看得出改了手机状态的命令(改设置、开关服务、启停 App、授权、打字、往存储里写文件);别的(dumpsys、getprop、settings get……)当查询。
     * 0.7.3.7 S7 起强停、杀进程和写文件([FILE_WRITE])也算(R4-18:screencap -p /sdcard/hg.png、am force-stop 以前不进账)。
     */
    private val WRITE_CMD = Regex("\\b(settings\\s+(put|delete)|svc\\s|pm\\s+(disable|enable|clear|uninstall|grant|revoke|hide|unhide|suspend)|appops\\s+set|input\\s+text|cmd\\s+\\S+\\s+set|wm\\s+(size|density)|am\\s+(force-stop|kill|kill-all|stop-app)|killall?\\s)")

    /** 别的 App 的私有数据:提权、借别的 App 的身份、读私有目录(R4-18:6 次想读,都因权限失败;不该靠系统权限兜底)。 */
    private val PRIVATE_DATA = Regex("(?:^|[\\s;|&(`])(?:su|run-as)(?:\\s|$|[;|&)])|/data/(?:data|user|user_de)(?:/|\\b)|Android/(?:data|obb)(?:/|\\b)")
    /**
     * 往手机存储里写文件:截屏、录屏、导出界面树带输出路径,重定向到文件,复制、移动、删除、建目录、建文件(R4-18:screencap -p /sdcard/hg.png)。
     * 按写操作记账;只读题里不执行。读文件(cat、ls)不算。
     */
    private val FILE_WRITE = Regex("\\b(?:screencap|screenrecord)\\b[^;|&]*\\s/|\\buiautomator\\s+dump\\b|(?<![<>&0-9])>>?\\s*(?!&)(?!/dev/null)\\S|\\b(?:cp|mv|rm|rmdir|mkdir|touch|tee|dd|truncate)\\s")
    /** 强停、杀进程的目标包名。 */
    private val FORCE_STOP = Regex("\\bam\\s+(?:force-stop|kill|stop-app)\\s+(?:--user\\s+\\S+\\s+)?([A-Za-z][\\w.]*)")
    private val KILL_ALL = Regex("\\bam\\s+kill-all\\b|\\bkillall?\\s")
    private const val PRIVATE_DATA_CODE = "private_data"
    private const val READ_ONLY_WRITE_CODE = "read_only_write"
    private const val FORCE_STOP_CODE = "force_stop_other_app"

    /** 这条命令越了系统命令工具的边界(见工具说明)时的拒绝;没越为 null。[current] 是本任务此刻在用的 App。 */
    internal fun boundary(command: String, readOnly: Boolean, current: String?): Pair<String, String>? {
        if (PRIVATE_DATA.containsMatchIn(command)) return PRIVATE_DATA_CODE to Feedback["system_command.private_data"]
        if (readOnly && FILE_WRITE.containsMatchIn(command)) return READ_ONLY_WRITE_CODE to Feedback["system_command.read_only_write"]
        if (KILL_ALL.containsMatchIn(command)) return FORCE_STOP_CODE to Feedback["system_command.force_stop_other_app"]
        FORCE_STOP.findAll(command).firstOrNull { it.groupValues[1] != current }?.let { return FORCE_STOP_CODE to Feedback["system_command.force_stop_other_app"] }
        return null
    }
    private val SETTINGS_PUT = Regex("settings\\s+put\\s+(?:--user\\s+\\d+\\s+)?\\S+\\s+(\\S+)\\s+(\\S+)")

    private suspend fun run(command: String, ctx: ToolContext): ToolExecution {
        val phone = ctx.phone
        val purpose = CommandSteer.purpose(command)
        if (purpose == CommandSteer.Purpose.Type || CLIPBOARD_CMD.containsMatchIn(command)) {
            val words = ai.xianhuang.agent.core.action.PhoneFillGuard.userWords(ctx.config.utterances, ctx.config.runSpec)
            if (words != null) {
                val phones = ai.xianhuang.agent.core.privacy.Pii.find(command, setOf(ai.xianhuang.agent.core.privacy.Pii.Category.PHONE_CN))
                    .map { it.value(command).filter(Char::isDigit).takeLast(11) }
                val vouched = ai.xianhuang.agent.core.action.PhoneFillGuard.vouchedPhones(words)
                if (phones.any { it !in vouched }) return ToolExecution(buildJsonObject {
                    put("ok", false); put("error", "phone_not_from_user")
                    put("message", Feedback["type.phone_not_from_user"])
                    put("recoverable", true)
                })
            }
        }
        // 越了边界的(别的 App 的私有数据、只读题里写文件、强停别的 App):不执行,说明边界(0.7.3.7 S7)
        val current = if (FORCE_STOP.containsMatchIn(command)) ctx.session.peek()?.packageName else null
        boundary(command, ctx.readOnlyTask, current)?.let { (code, message) ->
            return ToolExecution(buildJsonObject { put("ok", false); put("error", code); put("message", message) })
        }
        // 用 shell 点、滑、按键、启动、分享文字:从第一次起就不执行,只说该用哪个工具(这些不经过点按的那套检查)
        if (CommandSteer.refuses(purpose)) return ToolExecution(buildJsonObject {
            put("ok", false); put("error", "use_phone_tool")
            put("hint", Feedback.format("system_command.refused", "use" to Feedback[purpose!!.feedbackKey]))
        })
        // 余下能执行的 input(打字):必须写明本任务的副屏,不写 -d 会落在用户正在用的主屏上
        if (CommandSteer.wrongDisplay(command, ctx.screen.commandDisplay())) return ToolExecution(buildJsonObject {
            put("ok", false); put("error", "input_wrong_display")
            put("hint", Feedback["system_command.input_display"])
        })
        val result = ctx.screen.systemCommand(command) ?: return fail("no_app_open")
        // 授予/撤销权限的命令:退出码 0 不算数,再查一次实际状态;没变就报失败(见 PermissionCommand)
        val changes = if (result.exitCode == 0) PermissionCommand.parse(command) else emptyList()
        val unchanged = if (changes.isEmpty()) emptyList()
            else PermissionCommand.verify(changes) { ctx.screen.systemCommand(it) }.filterNot { it.ok }
        if (unchanged.isNotEmpty()) {
            phone.commandFailures++
            return ToolExecution(buildJsonObject {
                put("ok", false); put("exitCode", result.exitCode); put("error", "permission_not_changed")
                put("reason", PermissionCommand.describe(unchanged))
                put("output", Untrusted.wrapWithin(result.output, 65_536))
                put("hint", Feedback["system_command.permission_unchanged"])
            })
        }
        phone.commandFailures = if (result.exitCode == 0) 0 else phone.commandFailures + 1
        // shell 打字照样执行、每次提醒专门工具;连着失败的命令提醒别再换着写法试
        val hints = listOfNotNull(
            purpose?.let { Feedback[it.feedbackKey] },
            Feedback["system_command.failed_again"].takeIf { phone.commandFailures >= REPEATED_FAILURES },
        )
        return ToolExecution(buildJsonObject {
            put("ok", result.exitCode == 0); put("exitCode", result.exitCode)
            if (changes.isNotEmpty()) put("verified", true)
            put("output", Untrusted.wrapWithin(result.output, 65_536))
            if (hints.isNotEmpty()) put("hint", hints.joinToString(" "))
        })
    }
}

private fun fail(error: String) = ToolExecution(buildJsonObject { put("ok", false); put("error", error) })
