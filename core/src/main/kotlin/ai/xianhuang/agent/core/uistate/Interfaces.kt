package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.tool.StatusRead

import ai.xianhuang.agent.core.net.UrlHost
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.Selector
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.LOCATED_REF
import ai.xianhuang.agent.core.tool.SurfaceLayer
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.ToolConfig
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.ToolIndex
import ai.xianhuang.agent.core.tool.Until
import ai.xianhuang.agent.core.tool.UntilOutcome
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.argStr
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.failCode
import ai.xianhuang.agent.core.tool.writesScreen
import ai.xianhuang.agent.core.visual.Shots
import ai.xianhuang.agent.core.vision.LocateResult
import ai.xianhuang.agent.core.vision.Locator
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 一次动作落在哪里,由界面一侧给出,执行入口的不可逆判定与审批只读它:
 * [args] 是判定用的参数(点看图找到的 @vN 时换成它登记的坐标与所见),[aimed] 是模型那一眼(按 snapshotId 找到的那次读屏,
 * 没给编号时是坐标换算会用的那一屏),[bySight] 表示点的是看图得来的位置,[seen] 是视觉模型复看确认过的所见文字,
 * [readAgeMs] 是那次读屏距今多久(不知道为 null)。[now] 此刻重新看一眼(只在要判不可逆时读;不登记编号)。
 */
class ActionTarget internal constructor(
    val args: JsonObject,
    val aimed: ScreenSnapshot?,
    val bySight: Boolean,
    val seen: String?,
    val readAgeMs: Long?,
    private val look: suspend () -> ScreenSnapshot?,
    /** [aimed] 那一屏树读不到时的屏上文字(OCR,0–999 网格);认不出那一屏时是这块屏最近读到的。树够用为空。 */
    val visibleText: List<VisibleTextLine> = emptyList(),
    /** 此刻那块屏上的文字(OCR);读不到为 null。见 [ScreenSession.ocrNow]。 */
    private val readText: suspend (ScreenSnapshot?) -> List<String>? = { null },
) {
    suspend fun now(): ScreenSnapshot? = look()

    /** 此刻 [screen] 那一屏上的文字(OCR),只给付款名额结算用;读不到为 null。 */
    suspend fun textNow(screen: ScreenSnapshot?): List<String>? = readText(screen)
}

/** 按描述指目标的参数:元素显示的字、名字或输入框提示语;可再加角色。 */
const val DESCRIBED_ELEMENT = "element"
const val DESCRIBED_ROLE = "role"
/** 和描述同时给就不知道该按哪个。 */
private val DESCRIBED_CONFLICTS = listOf("ref", "snapshotId", "x", "y")
/** 页面弹框挂着时的错误码(见 cap/web 的 DIALOG_OPEN)。 */
private const val DIALOG_OPEN_CODE = "dialog_open"
/** 不止一个对得上时最多列几个。 */
private const val DESCRIBED_LISTED = 6

/** 坐标点击没写 target、替它写上的那行屏上文字最多留这么长(和按字对准时报的 aimedAt 一样)。 */
private const val TARGET_FROM_SCREEN_MAX = 40
/** 用这一步的用意当 target 时最多留这么长(target 参数的上限)。 */
private const val TARGET_FROM_REASON_MAX = 80
/** 看图找过、没找到或没确认的原因(其余是画面拿不到、不能看)。 */
private val SIGHT_MISSED = setOf("not_found", "name_mismatch", "not_confirmed", "unverified_grounding", "vision_unavailable")

/** 按描述找目标的结果:[Resolved] 是换成编号后的参数和找到的元素,[Failed] 是给模型的失败结果。 */
sealed interface Described {
    /**
     * [note]:按开头或包含对上时附进动作结果的说明(描述了什么、实际对上了谁);完全相同为 null。
     * [element] 为 null:树里没有,看图找到的点(参数换成 @vN)。
     */
    class Resolved(val args: JsonObject, val element: UiElement?, val note: JsonObject? = null) : Described
    class Failed(val result: ToolExecution) : Described
}

/**
 * 一个任务里有界面的能力(手机、网页)共用的界面状态:每块屏一份读屏状态、在操作哪块屏、给执行入口看的动作目标、路线要的目标与锚点。
 * 分发器在每次调用前后经它做界面上的收尾(动作前看一眼、比出实际效果、附上动作之后的界面、清掉看图得来的点);
 * 分发器和核心的循环不认识它,只经 [SurfaceLayer] 用到它。开局由 [attach] 放进工具上下文,有界面的工具从上下文里取。
 */
internal class Interfaces(
    surfaces: List<Surface>,
    stableRefs: Boolean,
    private val config: ToolConfig,
    val shots: Shots,
    /** 最近一次读到的界面文字(几块屏共用);动作之后读到的和它一样就不再记一遍。 */
    lastRead: () -> String?,
) : SurfaceLayer {
    companion object {
        /**
         * 本任务的界面状态:[surfaces] 是接上了端口的屏,[stableRefs] 开着时跨读屏用稳定编号(动作自带屏幕、元素优先时总是开着)。
         * 放进 [ctx],有界面的工具从那里取。
         */
        fun attach(ctx: ToolContext, surfaces: List<Surface>, stableRefs: Boolean): Interfaces =
            Interfaces(surfaces, stableRefs || ctx.config.inlineScreen || ctx.config.adaptiveVision, ctx.config, ctx.shots) {
                ctx.evidence.recentReads.lastOrNull()
            }.also { ifs -> ifs.sessions.values.forEach { it.declaredIntent = { ctx.intent?.first } }; ctx[INTERFACES] = ifs }
    }

    val focus = SurfaceFocus(surfaces)
    val sessions: Map<String, ScreenSession> = focus.surfaces.associate { s ->
        s.id to ScreenSession(s, stableRefs, config.visionEnabled, config.recordFrames, lastRead, shots, config.vision, config.adaptiveVision, config.screenSlim, config.pageCards, config.screenTrees)
    }
    private val gateView = GateView()

    suspend fun checkAppAccess(tool: AgentTool?, after: Boolean = false) {
        if (tool == null || tool.offScreen || tool.capability !in sessions || tool.verb == Verb.ListApps) return
        sessionFor(tool).checkAppAccess(current = after || tool.verb !in APP_TARGET_VERBS)
    }

    /** 此刻在操作的那块屏的读屏状态。 */
    val session: ScreenSession get() = sessions.getValue(focus.current.id)

    override val current: String get() = focus.current.id

    override fun enter(id: String?) = focus.enter(id)

    override fun leave(succeeded: Boolean) = focus.leave(succeeded)

    /** 开着时写操作执行前取目标元素与锚点(回放开关打开时由循环设置)。 */
    override var captureTargets: Boolean = false

    /** 工具 [tool] 那块屏的读屏状态;不是屏幕工具时是最近操作的那块。 */
    private fun sessionFor(tool: AgentTool?): ScreenSession = tool?.capability?.let(sessions::get) ?: session

    /** 这个工具作用在哪块屏上;不是屏幕工具为 null。 */
    override fun surfaceOf(tool: AgentTool?): String? = tool?.capability?.takeIf { it in sessions }

    /**
     * 用另一块屏的编号操作这块屏的工具:结果是 wrong_surface,说明编号属于哪块屏、该用哪个工具。
     * 认不出编号是哪块屏的(过期太久、拼错)时为 null,照常交给工具(按过期处理)。
     */
    override fun misaimed(tool: AgentTool, args: JsonObject, tools: ToolIndex): ToolExecution? {
        val own = tool.capability?.let(sessions::get) ?: return null
        val sid = args.argStr("snapshotId") ?: return null
        if (own.owns(sid)) return null
        val owner = sessions.values.firstOrNull { it.owns(sid) }
            ?: sessions.values.firstOrNull { s -> sid.startsWith(s.surface.family.snapshotPrefix) && sid.drop(s.surface.family.snapshotPrefix.length).firstOrNull()?.isDigit() == true }
            ?: return null
        if (owner === own) return null
        val ownerId = owner.surface.id
        return fail("wrong_surface", Feedback.format("wrong_surface",
            "id" to sid, "owner" to ownerId, "tool" to tool.name, "surface" to own.surface.id,
            "instead" to (tools.counterpart(tool.name, ownerId) ?: tools.nameOf(Verb.Observe, ownerId) ?: ownerId),
            "observe" to (tools.nameOf(Verb.Observe, own.surface.id) ?: tool.name)))
    }

    /** 一次调用之前在界面上做的:路线要的目标、改变界面的动作前先看一眼。由 [finish] 收尾。 */
    private class Prep(
        val session: ScreenSession,
        val probe: ScreenSession.EffectProbe?,
        val aimed: Pair<UiElement?, List<Int>?>?,
    ) {
        /** 这次调用由界面一侧报实际效果(effect)。 */
        val reportsEffect: Boolean get() = probe != null
    }

    override suspend fun around(tool: AgentTool, args: JsonObject, inlineScreen: Boolean, body: suspend (reportsEffect: Boolean) -> ToolExecution): ToolExecution {
        if (tool.offScreen || tool.verb == Verb.ListApps) return body(false)
        // 按目标启动可离开受限应用;此时不采集旧页面,只在启动后附上允许的页面。
        if (tool.verb in APP_TARGET_VERBS) {
            val raw = body(false)
            return finish(tool, args, Prep(session, null, null), raw, inlineScreen)
        }
        val prep = prepare(tool, args)
        // 用户在付款先问卡上同意了这一下(XIAN-438):不再交回,照同意派发一次
        val approvedPay = kotlin.coroutines.coroutineContext[ai.xianhuang.agent.core.action.PaymentApproved] != null
        if (tool.writesScreen && ai.xianhuang.agent.core.action.ClassifiedRisk.changesState(tool.verb) && !approvedPay) {
            val latest = prep.probe?.before
            val checked = gateView.gateArgs(session, tool.verb, args)
            // 落点元素没名字(自绘界面)时按落点处的屏上文字认按钮:此刻那一屏读过的,没读过用模型那一眼的(0.7.3.10 P1)
            val ocr = session.ocrLinesFor(latest?.snapshotId).ifEmpty { gateView.snapshotFor(session, checked)?.let { session.ocrLinesFor(it.snapshotId) }.orEmpty() }
            ai.xianhuang.agent.core.action.PurchaseDispatchBoundary.blocks(tool, checked, latest, ocr)?.let {
                session.probeDone()
                return ToolExecution(ai.xianhuang.agent.core.action.Refusals.paymentAuth(it), notDispatched = true)
            }
        }
        if (tool.writesScreen && kotlin.coroutines.coroutineContext[ai.xianhuang.agent.core.run.SteerSignal]?.pending?.value == true) {
            return ToolExecution(kotlinx.serialization.json.buildJsonObject {
                put("ok", JsonPrimitive(false))
                put("error", JsonPrimitive(ai.xianhuang.agent.core.run.SKIPPED_FOR_NEW_MESSAGE))
                put("executed", JsonPrimitive(false))
                put("counts_as_failure", JsonPrimitive(false))
            }, notDispatched = true)
        }
        return finish(tool, args, prep, body(prep.reportsEffect), inlineScreen)
    }

    private suspend fun prepare(tool: AgentTool, o: JsonObject): Prep {
        val session = this.session
        gateView.capture = if (captureTargets && tool.routable) gateView.captureTarget(session, tool.verb, o) else null
        // 改变界面的动作:动作前先看一眼(元素表 + 画面),动作后比出实际效果
        val probe = if (tool.reportsEffect) session.probe(o.argStr("snapshotId")) else null
        val aimed = probe?.let { effectTarget(session, tool.verb, o, it.before) }
        return Prep(session, probe, aimed)
    }

    /** 调用不是界面上的(或没走到 [prepare]):路线目标不留。 */
    override fun skip() { gateView.capture = null }

    /**
     * 一次调用之后:成功的动作按 [inlineScreen] 附界面差异;画面按观察策略附上,并报回实际效果;
     * 动过这块屏之后(失败的也算,参数不对没执行的不算),这块屏上之前看图得来的点就不再可信。
     */
    private suspend fun finish(tool: AgentTool, o: JsonObject, prep: Prep, raw: ToolExecution, inlineScreen: Boolean): ToolExecution {
        val session = prep.session
        session.probeDone()
        val readsAtAction = session.reads
        var result = raw
        val ok = StatusRead.executed(result.content)
        // 结果没有模型看(回放的一步):不附动作后的读屏和截图,下一步回放自己读屏、按页面等(见 LeanStep)
        val shows = tool.showsScreenAfter && ok && !ai.xianhuang.agent.core.tool.LeanStep.on()
        if (inlineScreen && shows) result = session.withScreen(result)
        // 旧模式的视觉主模型直接看动作后画面；分级模式只在界面差异或下次 observe 需要时补图。
        if (shows && !config.adaptiveVision && result.images.isEmpty() && "screen" !in result.content) result = session.withFrame(result)
        val probe = prep.probe
        val aimed = prep.aimed
        if (ok && probe != null && aimed != null) {
            val typed = if (tool.verb == Verb.TypeText) o.argStr("text") else null
            val dragFrom = if (tool.verb == Verb.PhoneDrag) runCatching { DragArgs.aim(o["from"], "from", pause = false) as? DragArgs.Aim.Point }.getOrNull()?.let { it.x to it.y } else null
            // 松手点:活的拖动由工具到了再定(跨页、落在空位上),它记在会话里;整笔的按参数
            val dragTo = if (tool.verb == Verb.PhoneDrag) session.takeDrop() ?: runCatching { DragArgs.aim(o["to"], "to", pause = false) as? DragArgs.Aim.Point }.getOrNull()?.let { it.x to it.y } else null
            result = session.withEffect(result, probe, tool.verb, readsAtAction, aimed.first, aimed.second, typed, dragFrom, dragTo)
        }
        // 动作前所在的地点只进运行记录(不发给模型),个人技能结果按它归因;打开 App、打开网页读它们各自返回的目的地(移植上游 Mika #685)
        if (ok && tool.verb != Verb.LaunchApp && tool.verb != Verb.Navigate) {
            probe?.before?.let { before ->
                val location = if (before.web != null) UrlHost.of(before.web.url)?.let { "actionSite" to JsonPrimitive(it) }
                else (before.packageName ?: before.unreadableApp)?.let { "actionApp" to JsonPrimitive(it) }
                if (location != null) result = result.with(record = JsonObject(result.record + location))
            }
        }
        if (tool.writesScreen && result.content["error"] != JsonPrimitive("invalid_arguments")) session.clearLocated()
        // 没有模型看的一步不取,留给下一次有模型看的结果
        return if (ai.xianhuang.agent.core.tool.LeanStep.on()) result else session.withToasts(result)
    }

    /**
     * 判效果用的目标:按编号的动作是模型那一屏里的那个元素,输入、清空没给编号时是动作前有焦点的输入框;
     * 画面区域是目标的范围,坐标动作(含看图找到的点)是落点周围一小块。都没有为 (null, null)。
     */
    private fun effectTarget(session: ScreenSession, verb: Verb, o: JsonObject, before: ScreenSnapshot?): Pair<UiElement?, List<Int>?> {
        val ref = o.argStr("ref")?.takeIf { !LOCATED_REF.matches(it) }
        val el = when {
            ref != null -> gateView.snapshotFor(session, o)?.elements?.firstOrNull { it.ref == ref }
            verb == Verb.TypeText || verb == Verb.ClearText -> before?.elements?.firstOrNull { it.focused && it.editable }
            else -> null
        }
        fun num(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.toInt()
        val point = gateView.gateArgs(session, verb, o).let { a -> num(a, "x")?.let { x -> num(a, "y")?.let { y -> x to y } } }
        val region = el?.bounds?.takeIf { it.size == 4 } ?: point?.let { (x, y) ->
            val d = EffectTuning.POINT_REGION
            listOf((x - d).coerceAtLeast(0), (y - d).coerceAtLeast(0), (x + d).coerceAtMost(999), (y + d).coerceAtMost(999))
        }
        // 滚动看的是滚的那一块,认不出是哪一块(树是空的)就看手指划过的那一片:弹层后面的轮播图在动不算滚了
        val scrolled = if (verb == Verb.Scroll && el == null && before != null) {
            val vertical = o.argStr("direction") !in setOf("left", "right")
            ScrollSpan.pick(before.elements, vertical, point?.first, point?.second)?.bounds ?: ScrollSpan.swept(vertical, point?.first, point?.second)
        } else null
        return el to (scrolled ?: region)
    }

    /**
     * 点按、打字同一个目标给了两种指法时,能无歧义认出是同一个控件的去掉多余那份(见 [ArgReconcile]);
     * 编号按工具 [tool] 那块屏、参数里的 snapshotId 找。不用消解或认不出为 null。
     */
    fun reconcile(tool: AgentTool?, args: JsonObject): ArgReconcile.Result? {
        if (tool?.capability?.let(sessions::containsKey) != true) return null
        val session = sessionFor(tool)
        fun byRef(a: JsonObject): UiElement? {
            val ref = a.argStr("ref") ?: return null
            val id = a.argStr("snapshotId") ?: return null
            return session.recentSnapshots.lastOrNull { it.snapshotId == id }?.elements?.firstOrNull { it.ref == ref }
        }
        return ArgReconcile.reconcile(tool.verb, args, ::byRef)
    }

    /**
     * 执行前把目标落到此刻屏上的一个控件或一个点:编号参数放错、漏了一半的先补齐(见 [MisplacedRef]),
     * 再按描述找、按屏上文字对准(见 [aim])。没什么要改的为 null。
     */
    suspend fun described(tool: AgentTool?, args: JsonObject, within: Pair<Int, Int>? = null): Described? {
        val session = tool?.capability?.let(sessions::get) ?: return aim(tool, args, within)
        val fixed = MisplacedRef.fix(tool.def.allowed, args, session::owns) { ref ->
            // 稳定编号开着,编号在一个任务里不重复,哪一屏有它就是哪一屏;关着时每次读屏都从 @e1 编起,只认模型写这次调用时看到的最近一屏,写了别的 snapshotId 的不猜
            val seen = if (session.stabilizer != null) session.recentSnapshots.lastOrNull { s -> s.elements.any { it.ref == ref } }
                else session.lastSeen()?.takeIf { args.argStr("snapshotId") in setOf(null, it.snapshotId) }
            seen?.elements?.firstOrNull { it.ref == ref }?.let { seen to it }
        } ?: return aim(tool, args, within)
        return when (val d = aim(tool, fixed.args, within)) {
            null -> Described.Resolved(fixed.args, null, fixed.note)
            is Described.Resolved -> Described.Resolved(d.args, d.element, listOfNotNull(fixed.note, d.note).takeIf { it.isNotEmpty() }?.reduce { a, b -> JsonObject(a + b) })
            is Described.Failed -> d
        }
    }

    /**
     * 按描述指目标的点击、打字([DESCRIBED_ELEMENT] 参数,没有编号和坐标):此刻重读一屏(登记编号),找唯一对上的元素,
     * 把参数换成它的 ref + snapshotId,之后的判定、审批、执行、核实都和按编号的一样。
     * 打字时树缺了一块或不能用、里面没有对得上的输入框,就看图找(见 [bySight])。
     * 不是这类调用为 null;找不到、不止一个、参数冲突时是给模型的失败结果,不执行。
     * [within]:另给过坐标、已由 [reconcile] 去掉时的那个点(千分位):找到的元素边框要包住它,对上好几个时取唯一包住它的那个;
     * 包不住、或没找到,照旧按参数冲突退回。
     */
    private suspend fun aim(tool: AgentTool?, args: JsonObject, within: Pair<Int, Int>? = null): Described? {
        val verb = tool?.verb
        if (verb == Verb.PhoneDrag) return dragAims(tool, args)
        if (verb != Verb.Tap && verb != Verb.TypeText) return null
        val session = tool.capability?.let(sessions::get) ?: return null
        val text = args.argStr(DESCRIBED_ELEMENT)
        if (text == null) {
            if (DESCRIBED_ROLE in args) return Described.Failed(fail("invalid_arguments", "$DESCRIBED_ROLE: only used together with $DESCRIBED_ELEMENT"))
            return if (verb == Verb.Tap) snapped(session, args) else null
        }
        DESCRIBED_CONFLICTS.firstOrNull { it in args }?.let {
            return Described.Failed(fail("invalid_arguments", "$DESCRIBED_ELEMENT: give either $DESCRIBED_ELEMENT or $it, not both"))
        }
        val role = args.argStr(DESCRIBED_ROLE)?.trim()?.ifEmpty { null }
        // 内部读的一屏:模型没看到,不算它读过(不清掉「手里那屏已过时」);这一屏留给接着的动作当「动作前」
        val snap = screenAttempt { session.snapshot(internal = true) }
            ?: return Described.Failed(fail("screen_unavailable", Feedback["screen_unavailable"]))
        // 页面弹框挂着:页面停着,什么都点不到
        if (snap.web?.dialog != null) {
            session.clearPrimed()
            return Described.Failed(failCode(DIALOG_OPEN_CODE))
        }
        val observe = session.surface.family.tool("observe")
        val shown = text.trim().take(80)
        val matched = DescribedTarget.match(snap.elements, ElementQuery(text, role, field = verb == Verb.TypeText))
        val m = if (within == null) matched else when (matched) {
            is DescribedMatch.Found -> if (ArgReconcile.inside(matched.element, within)) matched else null
            is DescribedMatch.Ambiguous -> matched.candidates.filter { ArgReconcile.inside(it, within) }.singleOrNull()?.let { DescribedMatch.Found(it, exact = false) }
            DescribedMatch.None -> null
        }
        if (m !is DescribedMatch.Found) session.clearPrimed()
        if (m == null) return Described.Failed(fail("invalid_arguments", "$DESCRIBED_ELEMENT: give either $DESCRIBED_ELEMENT or x, not both"))
        return when (m) {
            is DescribedMatch.Found -> Described.Resolved(
                JsonObject(args.filterKeys { it != DESCRIBED_ELEMENT && it != DESCRIBED_ROLE } +
                    mapOf("ref" to JsonPrimitive(m.element.ref), "snapshotId" to JsonPrimitive(snap.snapshotId))),
                m.element,
                // 不是完全相同的名字:如实说出按描述对上的是哪个
                if (m.exact) null else JsonObject(mapOf("resolvedFrom" to JsonPrimitive(shown), "matched" to JsonPrimitive(m.element.name.take(80)),
                    "matchedRef" to JsonPrimitive(m.element.ref), "snapshotId" to JsonPrimitive(snap.snapshotId))),
            )
            is DescribedMatch.Ambiguous -> Described.Failed(fail("element_ambiguous", Feedback.format("described.ambiguous",
                "text" to shown, "count" to m.candidates.size, "snapshot" to snap.snapshotId,
                "candidates" to m.candidates.take(DESCRIBED_LISTED).joinToString("; ") { e ->
                    val near = DescribedTarget.neighbour(e, snap.elements)?.let { " near 「${it.take(30)}」" }.orEmpty()
                    val off = if (DescribedTarget.usable(e, verb == Verb.TypeText)) "" else " (not actionable)"
                    "${e.ref} ${e.role} 「${e.name.take(40)}」 at ${e.bounds}$near$off"
                })))
            DescribedMatch.None -> {
                // 打字而这一屏的树缺了一块或不能用:树里对不上不等于屏上没有,改看图找这个框
                val locator = session.locator
                if (verb == Verb.TypeText && locator != null && session.treeBlind(snap)) bySight(session, locator, args, shown)
                // 点击而树里没有:此刻屏上文字里有唯一对上的一行,就按那一行的中心点(和模型照 visibleText 的中心给坐标一样)
                else if (verb == Verb.Tap) byText(session, snap, args, shown) ?: Described.Failed(fail("element_not_found", Feedback.format("described.none",
                    "text" to shown, "role" to (role?.let { " with role $it" } ?: ""), "observe" to observe)))
                else Described.Failed(fail("element_not_found", Feedback.format("described.none",
                    "text" to shown, "role" to (role?.let { " with role $it" } ?: ""), "observe" to observe)))
            }
        }
    }

    /**
     * 按住拖动(phone_drag)的各点:写法放宽(见 [DragArgs]),控件引用和控件名对着此刻重读的一屏换成它边界的中心,
     * 参数一律改写成 `[x,y]`——之后的守卫、不可逆判定、执行和模型自己给坐标完全一样。
     * 顺带把按下处、松手处此刻是什么写进结果(pressedOn / releasedOn:控件名,或 blank):只是告诉模型,按在空白上照样执行。
     * 这一屏留给接着的动作当「动作前」(同 [described]),不多读一次。引用不在此刻的屏上、名字对不上或不止一个时不执行。
     */
    private suspend fun dragAims(tool: AgentTool, args: JsonObject): Described? {
        val session = tool.capability?.let(sessions::get) ?: return null
        val parsed = try {
            DragArgs.parse(args)
        } catch (e: ai.xianhuang.agent.core.tool.ArgError) {
            return Described.Failed(fail("invalid_arguments", e.message ?: e.field))
        }
        // 稳定编号关着时每屏的编号各算各的:按模型说的那一屏(没说就是它手里最新的一屏)认
        val named = args.argStr("snapshotId")?.let { id -> session.recentSnapshots.lastOrNull { it.snapshotId == id } } ?: session.lastSnapshot
        var snap = screenAttempt { session.snapshot(internal = true) }
        if (snap == null) {
            if (!parsed.onlyPoints || parsed.toPage != null) return Described.Failed(fail("screen_unavailable", Feedback["screen_unavailable"]))
            return Described.Resolved(dragArgs(args, parsed.all.map { (k, a) -> k to (a as DragArgs.Aim.Point) }, null, parsed.toPage), null, null)
        }
        session.noteHome(snap)
        val observe = session.surface.family.tool("observe")
        fun failed(code: String, message: String): Described.Failed { session.clearPrimed(); return Described.Failed(fail(code, message)) }
        val ledger = session.home
        fun here(s: ScreenSnapshot, name: String) = ScreenBoxes.of(s).filter { HomeNames.same(it.name, name) }
        /** 别的页上叫这个名字的东西(底栏每页都在,不算)。 */
        fun elsewhere(name: String) = ledger.find(name).filter { it.page != HomeLedger.DOCK }
        fun spots(l: List<HomeLedger.Entry>) = l.joinToString(", ") { "${ledger.shownPage(it.page)} ${it.spot}" }
        var wentTo: String? = null
        // 桌面上按名字拿、按名字放:东西不在眼前这一页时工具自己找(复验3 vivo 归类:模型说的就是「抖音 → 抖音精选」,
        // 工具只认当前页,回了「屏上没有」,它改用坐标跨页乱拖)。页面布局任务开始时逐页记过;没记全就现在翻一遍
        if (snap.launcher) {
            val wanted = listOfNotNull((parsed.from as? DragArgs.Aim.Named)?.name, (parsed.to as? DragArgs.Aim.Named)?.name, parsed.item)
            if (!session.homeSurveyed && wanted.any { here(snap!!, it).isEmpty() && elsewhere(it).isEmpty() }) {
                session.surveyHome()
                snap = screenAttempt { session.snapshot(internal = true) } ?: return failed("screen_unavailable", Feedback["screen_unavailable"])
                session.noteHome(snap)
            }
            val from = parsed.from
            if (from is DragArgs.Aim.Named && here(snap, from.name).isEmpty()) {
                val at = elsewhere(from.name)
                if (at.isEmpty()) return failed("element_not_found", "from: nothing named 「${from.name.take(40)}」 on the home pages (${ledger.pagesKnown.size} read). " +
                    "If it sits inside a folder, open the folder first; otherwise check the name with $observe.")
                if (at.map { it.page }.distinct().size > 1) return failed("element_ambiguous", "from: 「${from.name.take(40)}」 is on several pages (${spots(at)}). Go to the page of the one you mean and drag it there.")
                HomePages.goTo(session.homePager(), ledger, at[0].page)
                    ?: return failed(DRAG_NOT_DONE_CODE, "from: could not turn to ${ledger.shownPage(at[0].page)} where 「${from.name.take(40)}」 was last seen; nothing was pressed. Read the home screen and try again.")
                snap = screenAttempt { session.snapshot(internal = true) } ?: return failed("screen_unavailable", Feedback["screen_unavailable"])
                session.noteHome(snap)
                wentTo = ledger.shownPage(at[0].page)
            }
        }
        val boxes = ScreenBoxes.of(snap)
        val namedBoxes = boxes.filter { it.name.isNotEmpty() }
        // 目标页:已经在那一页的当成同页(复验3 vivo:图标已在第 5 页还写 toPage 5,被拒了一次);读不到页码的桌面逐页翻全过就按那时数的页认
        var toPage = parsed.toPage
        // 文件夹开着时这一屏认不出是第几页,按打开它之前读到的那一页算(荣耀 m4b-honor-desk n6:文件夹在第 2 页,写 toPage 2 被拒,模型改写 previous,带去了第 1 页)
        val thisPage = ledger.thisPage ?: ledger.lastPage?.takeIf { HomeFolder.panelOpen(snap, "", ledger.dock) }
        if (toPage != null && !snap.launcher) return failed("invalid_arguments", "toPage: only for the home screen (dragging an icon or widget to another home page).")
        (toPage as? DragArgs.Page.Absolute)?.let { p ->
            val page = HomeGrid.page(snap)
            val now = page?.number ?: thisPage?.let(ledger::numberOf)
                ?: return failed("invalid_arguments", "toPage: this launcher does not expose page numbers and the pages have not all been read, so a page number cannot be used here. Use \"next\" or \"previous\" (or \"+2\", \"-1\") relative to the page shown now.")
            toPage = when {
                p.number == now -> null
                page == null -> DragArgs.Page.Relative(p.number - now)
                else -> p
            }
        }
        // 格子按这家桌面正常铺开时的那一份认(各页一样):此刻这一屏推得出就用它,开着文件夹时用会话里记着的
        val grid = HomeGrid.of(snap)?.takeIf { !it.shrunk && (it.dock.isNotEmpty() || session.homeGeometry?.dock.isNullOrEmpty()) } ?: session.homeGeometry
        var previous: DragArgs.Aim.Point? = null
        var target: HomeDrag.Target? = null
        var ontoName: String? = null
        var pressedName: String? = null
        val points = ArrayList<Pair<String, DragArgs.Aim.Point>>()
        fun edge(from: DragArgs.Aim.Point, forward: Boolean) = DragArgs.Aim.Point(if (forward) 985 else 14, from.y.coerceIn(260, 740))
        for ((key, aim) in parsed.all) {
            val point = when (aim) {
                is DragArgs.Aim.Point -> {
                    if (key == "from" && snap.launcher) {
                        // 按坐标拿:要说拿的是什么,按下前核对那一点上确实是它(复验3 vivo 建文件夹:没读这一页就按坐标拖,
                        // 抓起的是「相册精选」小组件,挤开 4 个图标)。不是就不按,告诉它那一点上是什么、它要的东西在哪
                        val under = ScreenBoxes.at(namedBoxes, aim.x, aim.y)?.name
                        val shownUnder = under?.let { "「${it.take(40)}」" } ?: "blank"
                        val item = parsed.item ?: return failed("invalid_arguments", "from: on the home screen say what you are picking up: pass its name as `from` " +
                            "(the tool finds it, on any page), or keep the coordinates and add item:\"its name\". At [${aim.x},${aim.y}] now: $shownUnder. Nothing was pressed.")
                        if (under == null || !HomeNames.same(under, item)) {
                            val where = here(snap, item).firstOrNull()?.let { b -> "on this page at " + (grid?.where(b.centerX, b.centerY) ?: "[${b.centerX},${b.centerY}]") }
                                ?: elsewhere(item).takeIf { it.isNotEmpty() }?.let { "at " + spots(it) }
                            return failed(ITEM_NOT_THERE, "from: [${aim.x},${aim.y}] is $shownUnder, not 「${item.take(40)}」, so nothing was pressed. " +
                                (where?.let { "「${item.take(40)}」 is $it: pass from:\"${item.take(40)}\" and the tool picks it up there." }
                                    ?: "「${item.take(40)}」 was not found on the home pages read; check the name with $observe."))
                        }
                    }
                    if (key == "to" && snap.launcher && toPage == null) {
                        // 没点名的落点上有东西:不按,告诉它那里是什么(落上去会并成文件夹;S23 同页挪动把「提示」并进了「应用商店」)
                        val under = ScreenBoxes.at(namedBoxes.filter { it.name != pressedName }, aim.x, aim.y)?.name
                        if (under != null) return failed("invalid_arguments", "to: [${aim.x},${aim.y}] is on 「${under.take(40)}」, so nothing was pressed. " +
                            "For a free spot pass \"empty\" or a cell homeGrid lists as empty. (Passing 「${under.take(40)}」 as `to` would merge the two into a folder: only when a folder is what the user asked for.)")
                    }
                    aim
                }
                is DragArgs.Aim.Ref -> {
                    val e = (if (session.stabilizer != null) snap else named ?: snap).elements.firstOrNull { it.ref == aim.ref }
                    val x = e?.midX; val y = e?.midY
                    if (x == null || y == null) return failed("ref_expired", "$key: ${aim.ref} is not on the screen now. Read it again with $observe and use a current ref or [x,y].")
                    if (key == "to") ontoName = ScreenBoxes.at(namedBoxes, x, y)?.name
                    DragArgs.Aim.Point(x, y, aim.pauseMs)
                }
                is DragArgs.Aim.Named -> {
                    val found = boxes.filter { it.name == aim.name }.ifEmpty { here(snap, aim.name) }
                    // 桌面上一样东西常读出几块同名的(13r 的文件夹:整格、图标、底下的字各一块):都在最大那块的范围里就是同一样,取它
                    val one = found.takeIf { snap.launcher }?.let(HomeNames::oneThing)
                    val hits = (one?.let(::listOf) ?: found).map { it.centerX to it.centerY }
                        .ifEmpty { snap.elements.filter { it.name.trim() == aim.name }.mapNotNull { e -> e.midX?.let { x -> e.midY?.let { y -> x to y } } } }.distinct()
                    if (hits.size == 1) {
                        if (key == "to") ontoName = found.firstOrNull()?.name ?: aim.name
                        // 拿的那样东西中间压着别家的悬浮球:换它露着的地方按
                        val (x, y) = (one ?: found.singleOrNull())?.takeIf { key == "from" }?.let { b -> ScreenCover.clear(snap.covers, b.left, b.top, b.right, b.bottom) } ?: hits[0]
                        DragArgs.Aim.Point(x, y, aim.pauseMs)
                    } else if (hits.isEmpty() && key == "to" && snap.launcher) {
                        // 落点在别的页:带过去再落(页由工具按记着的布局算,模型写的 toPage 不用)。说的是文件夹的名字而还没有这个文件夹:说明白怎么建
                        val at = elsewhere(aim.name).ifEmpty { parsed.folder?.takeIf { it != aim.name }?.let(::elsewhere).orEmpty() }
                        if (at.isEmpty()) return failed("element_not_found", "to: no item or folder named 「${aim.name.take(40)}」 on the home pages. " +
                            "To make a new folder, drop onto another app by name and pass folder:\"the folder's name\".")
                        if (at.map { it.page }.distinct().size > 1) return failed("element_ambiguous", "to: 「${aim.name.take(40)}」 is on several pages (${spots(at)}).")
                        val delta = thisPage?.let { ledger.steps(it, at[0].page) }?.takeIf { it != 0 }
                            ?: return failed(DRAG_NOT_DONE_CODE, "to: 「${aim.name.take(40)}」 was last seen at ${spots(at)}, and the way there from this page is not known; nothing was pressed. Read the home screen and try again.")
                        toPage = DragArgs.Page.Relative(delta)
                        target = HomeDrag.Target.Named(at[0].name)
                        ontoName = at[0].name
                        edge(previous!!, delta > 0)
                    } else return failed(if (hits.isEmpty()) "element_not_found" else "element_ambiguous",
                        "$key: ${if (hits.isEmpty()) "nothing" else "${hits.size} elements"} on the screen now named 「${aim.name.take(40)}」. Use an @eN ref from $observe or [x,y].")
                }
                is DragArgs.Aim.Cell -> {
                    if (!snap.launcher || grid == null) return failed("invalid_arguments", "$key: r${aim.row}c${aim.column} is a home-screen cell, and no home-screen grid has been read here. Use [x,y], or read the home screen first.")
                    val c = grid.cells.firstOrNull { it.row == aim.row && it.column == aim.column }
                        ?: return failed("invalid_arguments", "$key: there is no cell r${aim.row}c${aim.column}; this home screen is ${grid.columns} columns x ${grid.rows} rows.")
                    if (key == "to") target = HomeDrag.Target.Cell(aim.row, aim.column)
                    DragArgs.Aim.Point(c.x, c.y, aim.pauseMs)
                }
                // 只写了停留:在上一个点原地停
                is DragArgs.Aim.Stay -> (previous ?: return failed("invalid_arguments", "$key: a pause needs a point before it")).copy(pauseMs = aim.pauseMs)
                DragArgs.Aim.Empty -> {
                    if (!snap.launcher) return failed("invalid_arguments", "to: \"empty\" only works on the home screen. Give [x,y] or an element ref.")
                    target = HomeDrag.Target.Empty
                    // 落在哪格到了再看;给守卫、判定看的这一点:去别的页是屏幕边缘,在这一页是此刻读到的第一个空格
                    val from = previous!!
                    val forward = (toPage as? DragArgs.Page.Relative)?.let { it.delta > 0 }
                        ?: (toPage as? DragArgs.Page.Absolute)?.let { p -> HomeGrid.page(snap)?.let { p.number > it.number } }
                    when {
                        forward != null -> edge(from, forward)
                        else -> HomeGrid.of(snap)?.empty?.firstOrNull()?.let { DragArgs.Aim.Point(it.x, it.y) } ?: DragArgs.Aim.Point(500, 130)
                    }
                }
            }
            if (key == "from") pressedName = ScreenBoxes.at(namedBoxes, point.x, point.y)?.name
            previous = point
            points += key to point
        }
        val from = points.first().second
        val to = points.last().second
        val onto = parsed.to is DragArgs.Aim.Named || parsed.to is DragArgs.Aim.Ref
        session.dragIntent = DragIntent(snap, target ?: HomeDrag.Target.Point(to.x, to.y), toPage, ontoNamed = onto,
            item = pressedName, ontoName = ontoName.takeIf { onto }, folder = parsed.folder.takeIf { snap.launcher })
        // 按下处、松手处此刻是什么;被别家的悬浮球盖着时如实说按在球上(见 ScreenCover)
        fun what(p: DragArgs.Aim.Point): String {
            val under = ScreenBoxes.at(boxes, p.x, p.y)?.name?.takeIf { it.isNotEmpty() }?.let { "「${it.take(40)}」" }
            return ScreenCover.at(snap.covers, p.x, p.y)?.let { ScreenCover.describe(it, under) } ?: under ?: DRAG_BLANK
        }
        // 去别的页、落在「空位」上的松手处到了才知道:由工具在结果里写(drop)
        val knownDrop = toPage == null && target !is HomeDrag.Target.Empty && target !is HomeDrag.Target.Named
        val resolved = points.zip(parsed.all).filter { (p, a) -> a.second !is DragArgs.Aim.Point && a.second !is DragArgs.Aim.Empty && !(p.first == "to" && target is HomeDrag.Target.Named) }
        val note = JsonObject(listOfNotNull(
            wentTo?.let { "wentToPage" to JsonPrimitive(it) },
            "pressedOn" to JsonPrimitive(what(from)), ("releasedOn" to JsonPrimitive(what(to))).takeIf { knownDrop },
            ("resolvedPoints" to JsonObject(resolved.associate { (p, _) -> p.first to DragArgs.json(p.second.x, p.second.y) })).takeIf { resolved.isNotEmpty() },
        ).toMap())
        return Described.Resolved(dragArgs(args, points, snap.snapshotId, toPage), null, note)
    }

    /**
     * 改写后的 phone_drag 参数:各点都是 `[x,y]`(途经点可带停留),snapshotId 指动手前刚读的那一屏;目标页写成这里认好的
     * (已在那一页的去掉)。模型常带的两种多余写法顺手收下:`durationMs` 当成 `moveMs`,`target`(想说拿的是什么)不用。
     */
    private fun dragArgs(args: JsonObject, points: List<Pair<String, DragArgs.Aim.Point>>, snapshotId: String?, toPage: DragArgs.Page?): JsonObject {
        fun json(p: DragArgs.Aim.Point) = DragArgs.json(p.x, p.y, p.pauseMs)
        val via = points.drop(1).dropLast(1).map { json(it.second) }
        val move = (args["durationMs"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { "moveMs" !in args }?.toInt()?.coerceIn(100, 3_000)
        val page = when (toPage) {
            null -> null
            is DragArgs.Page.Absolute -> JsonPrimitive(toPage.number)
            is DragArgs.Page.Relative -> JsonPrimitive(if (toPage.delta > 0) "+${toPage.delta}" else "${toPage.delta}")
        }
        return JsonObject(args - "via" - "snapshotId" - FLAT_DRAG_KEYS - LOOSE_DRAG_KEYS - DragArgs.TO_PAGE + listOfNotNull(
            "from" to json(points.first().second), "to" to json(points.last().second),
            ("via" to JsonArray(via)).takeIf { via.isNotEmpty() },
            snapshotId?.let { "snapshotId" to JsonPrimitive(it) },
            move?.let { "moveMs" to JsonPrimitive(it) },
            page?.let { DragArgs.TO_PAGE to it },
        ).toMap())
    }

    /**
     * 按描述点、树里对不上时,在此刻的屏上文字(OCR)里找唯一对上的一行(见 [TextAim.described]),参数换成它中心的 x/y,
     * target 写描述的字;之后的判定、审批、执行和模型自己给坐标一样。读不到字、没对上或不止一处为 null。
     */
    private suspend fun byText(session: ScreenSession, snap: ScreenSnapshot, args: JsonObject, shown: String): Described? {
        val lines = session.ocrLinesNow(snap) ?: return null
        val m = TextAim.described(lines, shown) as? TextAim.Match.Found ?: return null
        val b = m.line.bounds
        val x = (b[0] + b[2]) / 2
        val y = (b[1] + b[3]) / 2
        return Described.Resolved(
            JsonObject(args.filterKeys { it != DESCRIBED_ELEMENT && it != DESCRIBED_ROLE && it != "target" } +
                mapOf("x" to JsonPrimitive(x), "y" to JsonPrimitive(y), "target" to JsonPrimitive("「$shown」"))),
            null,
            JsonObject(mapOf("resolvedFrom" to JsonPrimitive(shown), "foundInText" to JsonPrimitive(m.line.text.take(80)),
                "point" to JsonArray(listOf(JsonPrimitive(x), JsonPrimitive(y))))),
        )
    }

    /**
     * 坐标点击带了 target:点击点紧挨着 target 里引着的那段字的框、又没落进去时,挪到框的中心(见 [TextAim.snap]);
     * 按模型最近看到的那一屏(元素和屏上文字)判。不挪为 null,照模型给的点。
     * 读屏之后模型又截图、看过图:它给的点按的是那张画面;读到的那一屏和此刻不一样(用户接管换了页、页面变了)就不按旧屏挪,
     * 免得挪到旧屏上那段字的位置(0.7.3.10:交回后截了图就点,这时最近一次读屏还是交回前那一屏)。
     */
    private suspend fun snapped(session: ScreenSession, args: JsonObject): Described? {
        if (args.argStr("ref") != null) return null
        val x = (args["x"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt() ?: return null
        val y = (args["y"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt() ?: return null
        // 看过画面描述之后的坐标点击要说明点的是什么(见 Tap):屏上文字里认不出时,模型为这一步写的用意就是
        val said = if (session.described && args.argStr("target") == null) args.argStr("reason")?.trim()?.take(TARGET_FROM_REASON_MAX)?.ifEmpty { null } else null
        fun bySaid(): Described? = said?.let { Described.Resolved(JsonObject(args + ("target" to JsonPrimitive(it))), null) }
        val last = session.lastSnapshot ?: return bySaid()
        if (session.lookedAfter(last) && !ai.xianhuang.agent.core.action.HandbackScreen.unchanged(last, session.peek())) return bySaid()
        val lines = session.ocrLinesFor(last.snapshotId)
        // 树读不到的屏上坐标点击没写 target(农场 12-23、12-24:566 次运行里 99 次;0.7.3.19 起不再退回,见 Tap):
        // 点正好落在屏上文字的一行里时,那行字就是「点的是什么」,替它写上——之后的判定、审批、路线记录看到的和模型自己写的一样。
        // 点在图标、空白上的没有字可写,照模型给的发
        if (args.argStr("target") == null) {
            if (!session.treeBlind(last) && !session.described) return null
            val text = TextAim.under(x, y, lines)?.take(TARGET_FROM_SCREEN_MAX)?.takeIf { it.isNotEmpty() } ?: return bySaid()
            return Described.Resolved(
                JsonObject(args + ("target" to JsonPrimitive("「$text」"))), null,
                JsonObject(mapOf("targetFromScreen" to JsonPrimitive("「$text」"))),
            )
        }
        val s = TextAim.snap(x, y, args.argStr("target"), lines, last.elements) ?: return null
        return Described.Resolved(
            JsonObject(args + mapOf("x" to JsonPrimitive(s.x), "y" to JsonPrimitive(s.y))),
            null,
            JsonObject(mapOf("aimedAt" to JsonPrimitive("「${s.text.take(40)}」"), "movedFrom" to JsonArray(listOf(JsonPrimitive(x), JsonPrimitive(y))),
                "point" to JsonArray(listOf(JsonPrimitive(s.x), JsonPrimitive(s.y))))),
        )
    }

    /**
     * 看图找按描述指的输入框(和 find_visually 同一套核对:红框复看,没佐证的标出来),参数换成找到的 @vN:
     * 之后和模型自己传 @vN 一样,先核对画面没变、那一下点击过不可逆判定,粘贴后按屏上文字核对点没点中。
     */
    private suspend fun bySight(session: ScreenSession, locator: Locator, args: JsonObject, shown: String): Described =
        when (val r = locator.locate(shown, null)) {
            // 看了没找到(或看图这一下出错):换个说法或给点;画面拿不到、不能看(受保护、还没开 App)照 find_visually 的说明
            is LocateResult.NotFound -> Described.Failed(fail("element_not_found", Feedback.format("described.not_seen",
                "text" to shown, "reason" to r.reason,
                "next" to if (r.reason in SIGHT_MISSED) Feedback["described.not_seen.retry"] else r.message)))
            is LocateResult.Found -> {
                session.locatedInfo[r.ref] = Located(shown, null, r.seen, r.unverified)
                Described.Resolved(
                    JsonObject(args.filterKeys { it != DESCRIBED_ELEMENT && it != DESCRIBED_ROLE } +
                        mapOf("ref" to JsonPrimitive(r.ref), "snapshotId" to JsonPrimitive(r.snapshotId))),
                    null,
                    JsonObject(listOfNotNull("resolvedFrom" to JsonPrimitive(shown), "foundBySight" to JsonPrimitive(true),
                        r.seen?.let { "seen" to JsonPrimitive(it) }).toMap()),
                )
            }
        }

    /** 执行入口看的这一步的目标(见 [ActionTarget]);只读,不执行任何动作。 */
    fun actionTarget(tool: AgentTool?, args: JsonObject): ActionTarget {
        val session = sessionFor(tool)
        val verb = tool?.verb
        val checked = gateView.gateArgs(session, verb, args)
        val aimed = gateView.snapshotFor(session, checked)
        return ActionTarget(checked, aimed, gateView.visionSourced(session, verb, args),
            gateView.confirmedSeen(session, verb, args), snapshotAgeMs(args.argStr("snapshotId")), ::peek,
            aimed?.let { session.ocrLinesFor(it.snapshotId) } ?: session.lastOcrLines, session::ocrNow)
    }

    /**
     * 现读一次工具 [tool] 那块屏上的文字(OCR),记到 [aimed] 那一屏名下:之后 [actionTarget] 的 visibleText 就带着它(0.7.3.11 N4)。
     * 只在手机上读;受保护、读不到、没字返回 false。不执行任何动作。
     */
    suspend fun readLandingText(tool: AgentTool?, aimed: ScreenSnapshot): Boolean {
        val session = sessionFor(tool)
        val lines = session.ocrLinesNow(aimed)?.takeIf { it.isNotEmpty() } ?: return false
        session.keepOcrLines(aimed.snapshotId, lines)
        return true
    }

    /** 模型最近一次看工具 [tool] 那块屏的画面(截图、看图)的时刻,和 [readAtMs] 同一个钟;没看过为 null。 */
    fun lookedAtMs(tool: AgentTool?): Long? = sessionFor(tool).lookedAt

    /** [snapshot] 那次读屏的时刻(System.currentTimeMillis);不在任何一块屏最近几次里为 null。 */
    fun readAtMs(snapshot: ScreenSnapshot): Long? = sessions.values.firstNotNullOfOrNull { it.readAt[snapshot.snapshotId] }

    /** 那次读屏距今多少毫秒;不在任何一块屏最近几次里为 null。 */
    private fun snapshotAgeMs(snapshotId: String?): Long? = sessions.values.firstNotNullOfOrNull { s ->
        s.recentSnapshots.firstOrNull { it.snapshotId == snapshotId }?.let { snap -> s.readAt[snap.snapshotId]?.let { System.currentTimeMillis() - it } }
    }

    /** 在工具 [tool] 那块屏的端口上跑一条只读的系统命令(电话守卫读通话状态用);端口不支持为 null。 */
    suspend fun systemCommand(tool: AgentTool?, command: String): SystemCommandResult? = sessionFor(tool).screen.systemCommand(command)

    /** 那次读屏(按工具 [tool] 那块屏、参数里的 snapshotId 找);不在最近几次里为 null。 */
    fun snapshotFor(tool: AgentTool?, args: JsonObject): ScreenSnapshot? = gateView.snapshotFor(sessionFor(tool), args)

    /**
     * 动作报了编号过期:此刻重读一屏,找同一个控件(见 [RefRebind]),换成它的编号;认不出、不止一个为 null。
     * 只读一屏、不做动作;这一屏留给接着重做的那一下当「动作前」。[pinned]:一批开头钉住的那几屏,最近几次读屏里没有时用。
     * 编号和 snapshotId 不是同一屏的(模型把前一屏的编号配上了新一屏的 snapshotId):编号在一个任务里不重复,按编号自己那一屏认。
     */
    suspend fun rebind(tool: AgentTool?, args: JsonObject, pinned: Map<String, ScreenSnapshot> = emptyMap()): Rebound? {
        val session = tool?.capability?.let(sessions::get) ?: return null
        val ref = args.argStr("ref")?.takeUnless(LOCATED_REF::matches) ?: return null
        val sid = args.argStr("snapshotId")
        if (sid != null && session.retired(sid)) return null
        fun ScreenSnapshot.has(r: String) = elements.any { it.ref == r }
        val before = (session.recentSnapshots.lastOrNull { it.snapshotId == sid } ?: sid?.let(pinned::get))?.takeIf { it.has(ref) }
            ?: session.stabilizer?.let { session.recentSnapshots.lastOrNull { it.has(ref) } } ?: return null
        val target = before.elements.first { it.ref == ref }
        val fromLastSeen = session.lastShown(before.snapshotId)
        val now = screenAttempt { session.snapshot(internal = true) } ?: return null
        val hit = if (now.web?.dialog != null) null else RefRebind.find(target, before, now, fromLastSeen)
        if (hit == null || (hit.element.ref == ref && now.snapshotId == sid)) { session.clearPrimed(); return null }
        return Rebound(JsonObject(args + mapOf("ref" to JsonPrimitive(hit.element.ref), "snapshotId" to JsonPrimitive(now.snapshotId))), hit.element, hit.renamed)
    }

    /** 运行记录用:模型编号此刻对应的端口编号;稳定编号关着、没有 @eN 或编号已过期时为空。 */
    override fun portRecord(tool: AgentTool?, args: JsonObject): JsonObject = gateView.portRecord(sessionFor(tool), args)

    /** 上一次调用是写操作时,它的目标元素(没有或认不出为 null)与动作前锚点;否则为 null。 */
    fun lastActionTarget(): Pair<Selector?, Anchors>? = gateView.capture?.let { it.target to it.before }

    /** 上一次写操作点的是 @vN 时,find_visually 登记的说明(target / label / seen);不是为空。 */
    fun lastActionLocated(): JsonObject = gateView.capture?.located ?: JsonObject(emptyMap())

    /** 上一次写操作的目标元素本身(认卡片控件用);不是写操作或认不出为 null。 */
    fun lastActionElement(): UiElement? = gateView.capture?.element

    /** 上一次写操作前的那一屏(取目标元素时用的);不是写操作为 null。 */
    fun lastActionSnapshot(): ScreenSnapshot? = gateView.capture?.snapshot

    /** 上一次写操作前的那一屏受系统防截屏保护。 */
    fun lastActionProtected(): Boolean = gateView.capture?.snapshot?.protected == true

    /** 上一次写操作之后此刻读一屏(不登记编号),取动作后新出现的文字;不是写操作或读不到为 null。 */
    suspend fun actionAfter(): Anchors? {
        if (gateView.capture == null) return null
        return peek()?.let(::anchorsAfter)
    }

    /** 同上,用调用方已经读好的动作后一屏。 */
    fun anchorsAfter(after: ScreenSnapshot): Anchors? = gateView.anchorsAfter(after)

    /** 此刻重新读最近操作的那块屏,不登记编号、不改模型手里的读屏;读不到为 null。 */
    suspend fun peek(): ScreenSnapshot? = session.peek()

    /** 等最近操作的那块屏稳定,最多 [timeoutMs];读不到状态也照常返回。 */
    override suspend fun settle(timeoutMs: Long) {
        screenAttempt { session.screen.waitStable(timeoutMs) }
    }

    /** 最近操作的那块屏此刻的一帧(原图)和它的画面编号,登记进回看;受保护页面、付款页不截,截不到为 null。 */
    override suspend fun visibleText(): List<String> = peek()?.elements?.map { it.name }.orEmpty()

    override suspend fun waitUntil(until: Until, clock: () -> Long, interrupted: () -> Boolean): UntilOutcome =
        UntilWait(session.screen, ::peek, clock, interrupted).run(until)

    override suspend fun imageNow(only: ai.xianhuang.agent.core.observation.Place?): Pair<ByteArray, Int>? = session.currentFrame(only)

    /** 主模型能看图时动作之后发的一屏:画面和元素表是同一时刻的;屏上还没有 App 时为 null。 */
    override suspend fun viewNow(): ToolDispatcher.Glance? = session.currentView()

    /** 模型此刻还看得到哪些读屏(裁剪、压缩之后);差异的 base 不在其中时发全量。 */
    override fun setVisible(ids: Set<String>) { sessions.values.forEach { it.visible = ids } }

    override fun compacted(keepVisible: Set<String>) { sessions.values.forEach { it.compacted(keepVisible) } }

    override fun retiredRef(tool: AgentTool, args: JsonObject): ToolExecution? {
        val session = tool.capability?.let(sessions::get) ?: return null
        val sid = args.argStr("snapshotId") ?: return null
        if (!session.retired(sid)) return null
        return fail("ref_expired", Feedback["ref_expired_compacted"])
    }

    /** 运行状态里写的这块屏此刻的版本(网页的手机版、电脑版);没有或读不到为 null。 */
    override suspend fun mode(): String? = focus.surfaces.firstNotNullOfOrNull { it.mode }?.invoke()
}

private val APP_TARGET_VERBS = setOf(Verb.LaunchApp, Verb.OpenLink, Verb.ShareText, Verb.SetAlarm, Verb.SetTimer, Verb.ShowAlarms, Verb.AddCalendarEvent, Verb.ComposeSms)

/** 顶层的 fromX/fromY/toX/toY(等同 from / to,见 [DragArgs.parse]):换成 from / to 之后去掉。 */
private val FLAT_DRAG_KEYS = setOf("fromX", "fromY", "toX", "toY")
private val LOOSE_DRAG_KEYS = setOf("durationMs", "target", "fromPage")
/** 桌面上按坐标拿东西,那一点上不是说的那一样:没有按下。 */
internal const val ITEM_NOT_THERE = "item_not_there"
/** 同 PhoneDrag.DRAG_NOT_DONE(没办成、桌面没变)。 */
internal const val DRAG_NOT_DONE_CODE = "drag_not_completed"

/** phone_drag 结果里按下处 / 松手处没有带名字的控件时的说法。 */
internal const val DRAG_BLANK = "blank (no named element there)"
