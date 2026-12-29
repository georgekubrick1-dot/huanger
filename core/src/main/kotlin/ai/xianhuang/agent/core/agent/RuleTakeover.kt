package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.tool.StatusRead

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.cap.phone.PHONE
import ai.xianhuang.agent.core.cap.phone.pagerule.CardsMode
import ai.xianhuang.agent.core.cap.phone.pagerule.FlowIntent
import ai.xianhuang.agent.core.cap.phone.pagerule.PageMatch
import ai.xianhuang.agent.core.cap.phone.pagerule.RuleFlowRunner
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.observation.tag
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.interfaces
import ai.xianhuang.agent.core.uistate.sessions
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 副屏提速 L2 接线(DESIGN §3):路书回放之后、模型每次动作之后,看当前任务有没有声明意图(phone_intent)、此刻那一页是不是
 * 某个页面流的一步;是就由 [RuleFlowRunner] 在后台连续做,经执行入口([Origin.Rule]),做完把经过和**一份**当前屏交还模型
 * (§5.1:中间的屏一律不发)。判断全由引擎做,模型不调任何工具。
 *
 * 只在手机这块屏、档位 act、开了页面卡片时工作;其余情况什么都不做(不读屏),和没有这项功能完全一样。
 */
internal class RuleTakeover(
    private val tools: ToolDispatcher,
    private val executor: ActionExecutor,
    private val emit: (RunEvent) -> Unit,
    private val clock: () -> Long,
    /** 用户这次要做的事(原话);模型没声明意图时引擎据此推意图(见 [FlowIntent])。 */
    private val goal: () -> String = { "" },
    /**
     * 路书分段取:[pkg] 那一段的原话(见 [TaskSegments]);不分段、或这个 App 不属于任何一段时为 null,照旧用整句 [goal]。
     * 推意图、抽槽值都只看这一段:先在美团查火锅、再用滴滴打车去那里,滴滴不会拿到「火锅」当目的地。
     */
    private val clauseFor: (String) -> String? = { null },
    /** 引擎节拍(开关 SpeedFlags.fastSettle,默认关):见 [RuleFlowRunner] 的 fast。 */
    private val fastSettle: () -> Boolean = { false },
    /** 每次规则流交还时报一下(成本分解记等待和读屏用);只读,不改交还的内容。 */
    private val onHandback: (RuleFlowRunner.Handback) -> Unit = {},
    /** 读取由引擎给值(开关 SpeedFlags.engineRead,默认关):见 [handBack]。 */
    private val engineRead: () -> Boolean = { false },
    /** 收尾时附给模型的那张画面存进运行记录(同单步的画面:判分和任务回看都从记录里取)。 */
    private val keepFrame: (ByteArray, Place?) -> Unit = { _, _ -> },
) {
    private val port get() = tools.ctx.config.pageCards
    private var seq = 0
    /** 最近一次引擎读屏的结果(交还时就把它作为当前屏给模型)。 */
    internal var lastRead: JsonObject? = null
    /** 上一次「引擎给值」交还的那条消息(同一屏一步没走又来交还时不重复给)。 */
    private var lastGiven: Message? = null
    /** 最近一次读到的那一屏(交还时看是不是停在登录墙上)。 */
    private var lastSnap: ScreenSnapshot? = null
    private var lastReadTags: List<ai.xianhuang.agent.core.observation.ReadTag> = emptyList()
    /** 最近一次读到的那一屏在哪(画面记录里写「在哪个 App」)。 */
    private var lastPlace: Place? = null

    private val runner = RuleFlowRunner(
        set = { port?.set?.invoke() ?: ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet.EMPTY },
        read = ::read,
        act = { call -> executor.run(call, Origin.Rule) },
        routine = { tools.ctx.config.routineOrders },
        said = { tools.utterances?.asked.orEmpty() },
        emit = { name, detail -> emit(RunEvent.State(clock(), name, RunEvent.clip(detail))) },
        clock = clock,
        fast = fastSettle,
        // 等手机这块屏的下一次界面变化(无障碍事件);屏还没接上时按时限等满
        awaitChange = { ms -> tools.ctx.sessions[PHONE]?.screen?.awaitChange(ms) ?: run { kotlinx.coroutines.delay(ms); false } },
    )

    private val offered = HashSet<String>()

    /**
     * 卡片档位 act 时,规则文件里这些 App 的直达入口([ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet.links]):
     * 登记进 phone_open_link 的放行名单,返回给模型的一段说明(每条只给一次;没有返回 null)。
     */
    fun offerLinks(packages: Collection<String>): String? {
        val p = port ?: return null
        if (tools.ctx.sessions[PHONE]?.cardsMode != CardsMode.Act) return null
        val links = runCatching { p.set().linksFor(packages) }.getOrDefault(emptyList()).filter { offered.add(it.uri) }
        if (links.isEmpty()) return null
        tools.allowLinks(links)
        return links.joinToString("\n", LINKS_HEAD) { "- ${it.name}: ${it.uri} (package ${it.packageName})" }
    }

    /** 推意图记过一次的(意图名+包名),同一个不重复记事件。 */
    private val inferredLogged = HashSet<String>()

    /**
     * act 档时把这些 App 已开着的页面流里的直达链接(link 步)登记进放行名单,不打开、不读屏。
     * 路书回放在开局直达之前跑:路书里记下的开局直达那一步要用同一条链接,不先登记回放会以「链接不在参考资料里」交还
     * (0.7.1.2 s45)。返回登记了几条。
     */
    fun allowFlowLinks(packages: Collection<String>): Int {
        val p = port ?: return 0
        if (tools.ctx.sessions[PHONE]?.cardsMode != CardsMode.Act) return 0
        val set = runCatching { p.set() }.getOrNull() ?: return 0
        val links = packages.distinct().flatMap { pkg -> set.flowsFor(pkg).filter { it.enabled } }
            .flatMap { f -> f.steps.filter { it.action == "link" && it.uri != null && it.linkPackage != null } }
            .map { ai.xianhuang.agent.core.knowledge.Link(it.on, it.uri!!, it.linkPackage) }.distinctBy { it.uri to it.packageName }
        tools.allowLinks(links)
        return links.size
    }

    /**
     * 此刻用哪个意图:模型声明过就用声明的(strict=false);没声明时按原话和这个 App 的流推(strict=true,更保守)。
     * 推不出为 null。不读屏。
     */
    private fun intentFor(pkg: String): Triple<String, Map<String, String>, Boolean>? {
        val p = port ?: return null
        val flows = p.set().flowsFor(pkg).filter { it.enabled }
        val clause = clauseFor(pkg)
        // 分段时声明的意图只管声明时所在的 App;别的 App 也有这个意图的流时照用(淘宝和京东比价,两边都是 search)。
        // 不分段(clause 为 null)时和以前一样,声明过就一直用
        tools.ctx.intent?.let { (i, slots) ->
            val at = tools.ctx.intentPackage
            if (clause == null || at == null || at == pkg || flows.any { it.intent == i }) return Triple(i, slots, false)
        }
        val inf = FlowIntent.infer(clause ?: goal(), flows)?.takeIf { ai.xianhuang.agent.core.rules.Rules.fires("flow.intent_infer", true) } ?: return null
        if (inferredLogged.add("${inf.intent}|$pkg"))
            emit(RunEvent.State(clock(), EVENT_INFERRED, RunEvent.clip("${inf.intent} $pkg slots=${inf.slots.keys.sorted()} hits=${inf.hits.joinToString(",")}")))
        return Triple(inf.intent, inf.slots, true)
    }

    /** 引擎此刻可能接手:档位 act、手机上一屏的 App 有这个意图的流(声明的或推出来的)。不读屏。 */
    private fun armed(): Triple<String, Map<String, String>, Boolean>? {
        val p = port ?: return null
        val sess = tools.ctx.sessions[PHONE] ?: return null
        if (sess.cardsMode != CardsMode.Act) return null
        val pkg = sess.lastSnapshot?.packageName ?: return null
        val it = intentFor(pkg) ?: return null
        return it.takeIf { (intent) -> p.set().flowsFor(pkg).any { f -> f.enabled && f.intent == intent } }
    }

    private val dumpTool: String? get() = tools.index.nameOf(Verb.ListElements, PHONE)

    /** 本任务里引擎为「刚打开 App、还没读过屏 / 还在加载」多读的屏次数(见 [probe]、[maybeRun])。 */
    private var probes = 0

    /**
     * 按上一屏推不出可接手的流时(典型:模型刚 phone_launch_app,下一步本来要 wait + 读屏),引擎自己读一屏看是哪个 App,
     * 有流就接手(0.7.1.0 S2:B 组 launch → wait → observe 三次模型调用后引擎才接手)。每个任务最多 [MAX_PROBES] 次,
     * 模型还没调过工具时不探。
     */
    private suspend fun probe(history: List<Message>): Triple<String, Map<String, String>, Boolean>? {
        val sess = tools.ctx.sessions[PHONE] ?: return null
        if (port == null || sess.cardsMode != CardsMode.Act || probes >= MAX_PROBES) return null
        // 开局(模型还没做过任何事)不探:那时屏上是桌面或上一个任务的 App
        if (history.none { m -> m.role == Role.Tool }) return null
        probes++
        read() ?: return null
        return armed()
    }

    private suspend fun read(): Pair<ScreenSnapshot, PageMatch?>? = try {
        val dump = dumpTool ?: return null
        val r = tools.executeRead(Part.ToolCall("rule-read-${++seq}", dump, "{}"), 0)
        if (!StatusRead.executed(r.content, readTool = true)) null else {
            lastRead = r.content
            lastReadTags = r.observations.map { it.tag }
            lastPlace = r.place
            val snap = (r.content["snapshotId"] as? JsonPrimitive)?.contentOrNull?.let {
                tools.interfaces.snapshotFor(tools.declared(dump), JsonObject(mapOf("snapshotId" to JsonPrimitive(it))))
            }
            lastSnap = snap
            snap?.let { it to tools.ctx.sessions[PHONE]?.page }
        }
    } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    /**
     * 开局(第一次调模型之前)直达:原话点名的 App 有带 link 步的页面流、能从原话推出意图和槽值时,引擎直接经 phone_open_link
     * 打开那条直达搜索链接(冷启动也行,不用先开首页),然后照常从落到的页往下跑流。省掉模型「开 App → 看首页 → 找入口」这几轮。
     * 只在 act 档;模型声明过意图时不做(那时已经过了开局)。做了返回 true,并把经过和当前屏放进 [history]。
     */
    suspend fun kickoff(packages: List<String>, history: MutableList<Message>): Boolean {
        val p = port ?: return false
        if (tools.ctx.sessions[PHONE]?.cardsMode != CardsMode.Act || tools.ctx.intent != null) return false
        val set = p.set()
        for (pkg in packages.distinct()) {
            val flows = set.flowsFor(pkg).filter { it.enabled }
            val goalText = clauseFor(pkg) ?: goal()
            val inf = FlowIntent.infer(goalText, flows) ?: continue
            // 同意图几条流:带 link 步的里面按 FlowPick 选(关键词命中 → priority → id),不取规则文件里的第一条
            val linked = flows.filter { f -> f.intent == inf.intent && f.steps.any { it.action == "link" && it.uri != null && it.linkPackage != null } }
            val flow = ai.xianhuang.agent.core.cap.phone.pagerule.FlowPick.best(linked, goalText)
            if (flow == null) {
                // 没有直达链接的流(如读经期):无槽的按页面中途接入
                val plain = ai.xianhuang.agent.core.cap.phone.pagerule.FlowPick.best(flows.filter { it.intent == inf.intent && it.slots.isEmpty() }, goalText)
                if (plain != null && launchAndRun(pkg, plain, inf, history)) return true
                continue
            }
            val link = flow.steps.firstOrNull { it.action == "link" && it.uri != null && it.linkPackage != null } ?: continue
            // 这条流或这条链接本任务里落过错页:不再开
            if (runner.disabled(flow.id) || (link.uri!! to link.linkPackage) in tools.ctx.deadLinks) continue
            val kw = link.slot?.let { inf.slots[it] }?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (inferredLogged.add("${inf.intent}|$pkg"))
                emit(RunEvent.State(clock(), EVENT_INFERRED, RunEvent.clip("${inf.intent} $pkg slots=${inf.slots.keys.sorted()} hits=${inf.hits.joinToString(",")}")))
            tools.allowLinks(listOf(ai.xianhuang.agent.core.knowledge.Link(link.on, link.uri!!, link.linkPackage)))
            emit(RunEvent.State(clock(), EVENT_KICKOFF, RunEvent.clip("${flow.id} ${link.linkPackage} kw=$kw")))
            val call = Part.ToolCall("rule-kickoff-${++seq}", tools.index.nameOf(Verb.OpenLink, PHONE) ?: return false,
                kotlinx.serialization.json.buildJsonObject {
                    put("uri", JsonPrimitive(link.uri)); put("package", JsonPrimitive(link.linkPackage)); put("keyword", JsonPrimitive(kw))
                }.toString())
            val out = try { executor.run(call, Origin.Rule) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            val ok = (out as? ai.xianhuang.agent.core.action.ActionOutcome.Ran)?.let { it.exec.outcome == null && StatusRead.executed(it.exec.content) } == true
            if (!ok) { emit(RunEvent.State(clock(), EVENT_KICKOFF, "failed")); return false }
            // 落页常要等一下才认得出来
            var first = read()
            var tries = 0
            var permission = false
            while ((first?.second == null) && tries++ < 4) {
                // 冷启动的系统权限框(抖音每次冷启都要定位):引擎不替用户拒绝(G-7),停下交还模型,由模型按任务决定或问用户
                if (first?.first?.packageName == PERMISSION_CONTROLLER) {
                    permission = true
                    emit(RunEvent.State(clock(), EVENT_KICKOFF, "permission_dialog_handback"))
                    break
                }
                kotlinx.coroutines.delay(1_200); first = read()
            }
            val head = "Engine opened the direct search link for 「$kw」 (${link.linkPackage}) instead of tapping through the home page.\n" + inferredNote(inf.intent, inf.slots)
            // 落页不是这一步预期的页(认不出、报错页、限频页、还在首页):这条流和这条链接本任务里不再用,交还的话说清楚
            val landed = first?.second?.card
            val missed = !permission && (link.expect?.let { exp -> landed == null || (landed.id != exp && landed.type != exp) } ?: (landed == null))
            if (missed) {
                runner.linkFailed(flow.id, link.expect, landed?.id, first?.first?.packageName ?: first?.first?.unreadableApp)
                tools.blockLink(link.uri!!, link.linkPackage)
                emit(RunEvent.State(clock(), EVENT_KICKOFF, RunEvent.clip("${RuleFlowRunner.BAD_LINK} ${flow.id} landed=${landed?.id ?: "unknown"}")))
            }
            val h = if (missed || permission) null else first?.let { f -> try { runner.run(inf.intent, inf.slots, f, true)?.also(onHandback) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } }
            h?.badLink?.let { tools.blockLink(it.first, it.second) }
            val text = loginNote(when {
                missed -> head + "\n" + RuleFlowRunner.BAD_LINK_NOTE
                permission -> head + "\n" + PERMISSION_NOTE
                h != null -> head + "\n" + RuleFlowRunner.handbackText(h)
                else -> "$head\nRead the current screen and continue."
            })
            val dump = dumpTool
            val screen = lastRead
            if (dump != null && screen != null) {
                val id = "rule_handback_${seq}"
                history += Message(Role.Assistant, listOf(Part.Text(text), Part.ToolCall(id, dump, "{}")), Author.Huanger)
                history += Message(Role.Tool, listOf(Part.ToolResult(id, screen.toString(), isError = false, lastReadTags)), Author.Huanger)
                attachFrame(history, h)
            } else history += Message(Role.User, listOf(Part.Text(text)), Author.Huanger)
            return true
        }
        return false
    }

    /**
     * 试一次接手;做了至少一步(或停在安全闸前)就把交还说明和当前屏追加进 [history],返回 true。没接手返回 false,history 不动。
     */
    /** 路书回放经过的页上,规则流 read 抄下的值(回放替流走了这些页,值照样要交给模型)。 */
    private val replayReads = LinkedHashMap<String, String>()

    /**
     * 路书回放每读到一屏调一次:认得出页、这页在某个流里有 read 的,把值抄下来,留到 [maybeRun] 交还时一起给模型。
     * 只读:不点、不输入,护栏不变。
     */
    fun noteReplayScreen(snap: ScreenSnapshot) {
        val p = port ?: return
        readsOn(p.set(), snap)?.let { (card, line) -> replayReads[card] = line }
    }

    /**
     * 开局按页面中途接入(无槽、无直达链接的流,如读经期):原话点名的 App 由引擎直接打开,等开屏过去、认出页面,
     * 从认出的那一页(流里任何一步的 `on`)接着跑,不从第 0 步起。省掉模型「查已装 App → 打开」两次调用。
     * 认不出页(开屏太久、上次停在别处)就只交还打开经过,模型照常接着做。
     */
    private suspend fun launchAndRun(pkg: String, flow: ai.xianhuang.agent.core.cap.phone.pagerule.RuleFlow,
                                     inf: FlowIntent.Inferred, history: MutableList<Message>): Boolean {
        val launch = tools.index.nameOf(Verb.LaunchApp, PHONE) ?: return false
        if (inferredLogged.add("${inf.intent}|$pkg"))
            emit(RunEvent.State(clock(), EVENT_INFERRED, RunEvent.clip("${inf.intent} $pkg slots=${inf.slots.keys.sorted()} hits=${inf.hits.joinToString(",")}")))
        emit(RunEvent.State(clock(), EVENT_LAUNCH, RunEvent.clip("${flow.id} $pkg")))
        val call = Part.ToolCall("rule-kickoff-${++seq}", launch, kotlinx.serialization.json.buildJsonObject { put("package", JsonPrimitive(pkg)) }.toString())
        val out = try { executor.run(call, Origin.Rule) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        val ok = (out as? ai.xianhuang.agent.core.action.ActionOutcome.Ran)?.let { it.exec.outcome == null && StatusRead.executed(it.exec.content) } == true
        if (!ok) { emit(RunEvent.State(clock(), EVENT_LAUNCH, "failed")); return false }
        var first = read()
        var tries = 0
        while (runner.candidate(first?.second, inf.intent) == null && tries++ < LAUNCH_READS) {
            kotlinx.coroutines.delay(PROBE_WAIT_MS); first = read()
        }
        val app = labelOf(pkg)
        val head = "Engine opened $app ($pkg) for you (page flow ${flow.id}).\n" + inferredNote(inf.intent, inf.slots)
        val h = first?.takeIf { runner.candidate(it.second, inf.intent) != null }?.let { f ->
            try { runner.run(inf.intent, inf.slots, f, true)?.also(onHandback)?.also { hb -> hb.badLink?.let { tools.blockLink(it.first, it.second) } } } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        }
        if (h == null) {
            emit(RunEvent.State(clock(), EVENT_LAUNCH, "page_not_recognized ${first?.second?.card?.id ?: "unknown"}"))
            val dump = dumpTool; val screen = lastRead
            val text = loginNote("$head\nRead the current screen and continue.")
            if (dump != null && screen != null) {
                val id = "rule_handback_${seq}"
                history += Message(Role.Assistant, listOf(Part.Text(text), Part.ToolCall(id, dump, "{}")), Author.Huanger)
                history += Message(Role.Tool, listOf(Part.ToolResult(id, screen.toString(), isError = false, lastReadTags)), Author.Huanger)
            } else history += Message(Role.User, listOf(Part.Text(text)), Author.Huanger)
            return true
        }
        handBack(history, h, inf.intent, head)
        return true
    }

    /**
     * 交还时屏上是登录墙(有「登录」「一键登录」一类按钮):说明末尾提醒登录要先问用户(0.7.1.2 S23,cards=act 开局直达后落在登录墙,
     * 模型照「接着做」点了登录)。执行入口的登录先问照样拦,这里只是让模型先问,不去撞卡。
     */
    private fun loginNote(text: String): String =
        if (lastSnap?.let(ai.xianhuang.agent.core.action.LoginAsk::wallShown) == true) text + "\n" + ai.xianhuang.agent.core.prompt.Feedback["rule_handback_login"] else text

    private fun labelOf(pkg: String): String = runCatching { tools.ctx.evidence.appLabels[pkg] }.getOrNull() ?: pkg

    /**
     * 试一次接手;做了至少一步(或停在安全闸前)就把交还说明和当前屏追加进 [history],返回 true。没接手返回 false,history 不动。
     */
    suspend fun maybeRun(history: MutableList<Message>): Boolean {
        val (intent, slots, strict) = armed() ?: probe(history) ?: return false
        var first = read() ?: return false
        // 刚打开 App 还在开屏/加载:在探屏额度内等一下再认(省掉模型的 wait + 读屏两次调用)
        while (runner.candidate(first.second, intent) == null && first.second == null && probes < MAX_PROBES) {
            probes++
            kotlinx.coroutines.delay(PROBE_WAIT_MS)
            first = read() ?: return false
        }
        val flow = runner.candidate(first.second, intent) ?: return false
        // 流里的直达链接(link 步)由引擎经 phone_open_link 打开:登记进本任务放行名单(和参考资料里的搜索链接同一套)
        flow.steps.filter { it.action == "link" && it.uri != null }.forEach { tools.allowLinks(listOf(ai.xianhuang.agent.core.knowledge.Link(it.on, it.uri!!, it.linkPackage))) }
        val h = try { runner.run(intent, slots, first, strict)?.also(onHandback) } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: return false
        // 流里的直达链接落到了错页:从放行名单拿掉,本任务不再开(流已在 runner 里停用)
        h.badLink?.let { tools.blockLink(it.first, it.second) }
        // 回放经过的页上抄下的值并进交还说明(回放替流走过的页,流自己没机会抄)
        val hb = withCarried(h, replayReads.values.toList().also { replayReads.clear() }) ?: return false
        handBack(history, hb, intent, if (strict) inferredNote(intent, slots) else null)
        return true
    }

    /** 交还说明(读类意图带引擎结论行)+ 当前屏;读不到屏只交说明。 */
    internal suspend fun handBack(history: MutableList<Message>, hb: RuleFlowRunner.Handback, intent: String, head: String? = null) {
        val concl = conclusion(intent, hb)
        fun say(screenAttached: Boolean) = loginNote(listOfNotNull(head, RuleFlowRunner.handbackText(hb, screenAttached), concl).joinToString("\n"))
        val text = say(true)
        val dump = dumpTool
        val screen = lastRead
        // 引擎给值(开关 engineRead):读天气、读经期的流停在结果页,只交引擎抄下的字(经期带结论),不贴整屏、不附画面。
        // 抄不到、算不出结论、停在登录墙、屏已经贴在上面了:照旧走下面的老路。引擎读过的屏照常在证据里,核查不受影响
        if (engineRead() && engineReadCandidate(intent, hb) && !(hb.steps == 0 && (lastIs(history, "rule_handback") || freshDump(history)))) {
            if (hb.steps == 0 && lastGiven != null && history.lastOrNull() === lastGiven) return
            val lean = say(false)
            val why = engineReadRefusal(intent, hb, concl != null)
                ?: "login_wall".takeIf { lastSnap?.let(ai.xianhuang.agent.core.action.LoginAsk::wallShown) == true }
            if (why == null) {
                val m = Message(Role.User, listOf(Part.Text(lean)), Author.Huanger)
                history += m
                lastGiven = m
                emit(RunEvent.State(clock(), EVENT_ENGINE_READ, RunEvent.clip(
                    "${hb.flowId} intent=$intent lines=${hb.lines.count { READ_MARK in it }} chars=${lean.length} saved=${screen?.toString()?.length ?: 0}")))
                return
            }
            emit(RunEvent.State(clock(), EVENT_ENGINE_READ_FALLBACK, "${hb.flowId} reason=$why"))
        }
        // 流一步没走(停在读数页)、上一条就是刚交还的整屏读屏(路书回放交还):不再贴第二遍同一屏,只补说明和结论
        // 开局刚交还过(上一条就是这次的交还读屏):一步没走的再交一遍只是重复,不加(荣耀冒烟:同一屏贴两次、结论两遍)
        if (hb.steps == 0 && lastIs(history, "rule_handback")) return
        if (hb.steps == 0 && freshDump(history)) { history += Message(Role.User, listOf(Part.Text(text)), Author.Huanger); return }
        if (dump != null && screen != null) {
            val id = "rule_handback_${seq}"
            history += Message(Role.Assistant, listOf(Part.Text(text), Part.ToolCall(id, dump, "{}")), Author.Huanger)
            history += Message(Role.Tool, listOf(Part.ToolResult(id, screen.toString(), isError = false, lastReadTags)), Author.Huanger)
            attachFrame(history, hb)
        } else history += Message(Role.User, listOf(Part.Text(text)), Author.Huanger)
    }

    private fun lastIs(history: List<Message>, prefix: String): Boolean =
        history.lastOrNull()?.let { m -> m.role == Role.Tool && m.parts.any { it is Part.ToolResult && it.callId.startsWith(prefix) } } == true

    /** 历史最后一条是读屏结果(回放交还、上一次交还时贴的整屏),之后没有别的动作。 */
    private fun freshDump(history: List<Message>): Boolean {
        val last = history.lastOrNull() ?: return false
        if (last.role == Role.Tool) return last.parts.any { it is Part.ToolResult && (it.callId.startsWith("replay_handback") || it.callId.startsWith("rule_handback")) }
        // 能看图的主模型:回放交还后还跟了一张画面(User 消息),再往前一条是读屏结果
        val prev = history.getOrNull(history.size - 2) ?: return false
        return last.role == Role.User && last.parts.none { it is Part.Text && it.text.length > 400 } &&
            prev.role == Role.Tool && prev.parts.any { it is Part.ToolResult && it.callId.startsWith("replay_handback") }
    }

    /** 停在读数页的读经期流:引擎按抄下的读数算出结论并写明出处(见 [PeriodConclusion]);算不出为 null。 */
    private fun conclusion(intent: String, hb: RuleFlowRunner.Handback): String? {
        val r = periodConclusion(intent, hb) ?: return null
        emit(RunEvent.State(clock(), EVENT_CONCLUSION, RunEvent.clip("${hb.flowId} start=${r.start} cycle=${r.cycleDays} src=${r.cycleSource}")))
        return r.line()
    }

    /**
     * 流停在读数页(`stop:`)交还时,能看图的主模型和回放交还一样再看到此刻的画面:有的值只画在图上、树里没有
     * (美团搜索结果的「人均 ¥18」,0.7.1.2 scenes x4 B 组 4/8 答成「列表没显示人均」)。不是读数停下(半路被闸拦下、认不出页)
     * 时不附,省一张图的 token;受保护页面、付款页 [ToolDispatcher.imageNow] 本来就不给。
     */
    private suspend fun attachFrame(history: MutableList<Message>, h: RuleFlowRunner.Handback?) {
        if (!framesHandback(h)) return
        val (png, shotId) = try { tools.imageNow() } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: return
        keepFrame(png, lastPlace)
        history += Message(Role.User, listOf(Part.Text(ai.xianhuang.agent.core.prompt.Feedback["action_frame_note"]), tools.modelImage(png, shotId)), Author.Huanger)
    }

    companion object {
        /**
         * 引擎按客户端从原话推出的意图/搜索词动手后,交还说明里附的一句(G-5/G-6):写明这是客户端推断、可能不对,
         * 让模型先对照用户原话,不对就自己重搜或改走别的路。只改说明,不改开局直达和接管本身。
         */
        internal fun inferredNote(intent: String, slots: Map<String, String>): String {
            val words = slots.entries.sortedBy { it.key }.joinToString(", ") { "${it.key}=「${it.value}」" }
            return "Client inference (客户端推断): the intent \"$intent\"" + (if (words.isEmpty()) "" else " and $words") +
                " were guessed by the app from the user's words, not stated by the user, and may be wrong. " +
                "Check them against the user's original request first; if they do not match, search again yourself or take another route."
        }

        /** 交还时要不要附此刻的画面:只在流正常停在读数页(`stop:`)时。 */
        internal fun framesHandback(h: RuleFlowRunner.Handback?): Boolean = h != null && h.ok && h.reason.startsWith("stop:")

        /** [snap] 认得出页、这页在某个流里带 read 时抄下的值:(卡片 id, 「页名 读到：…」);没有为 null。 */
        internal fun readsOn(set: ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet, snap: ScreenSnapshot): Pair<String, String>? {
            val pkg = snap.packageName ?: return null
            val m = ai.xianhuang.agent.core.cap.phone.pagerule.PageCardMatcher.match(set.cardsFor(pkg), snap) ?: return null
            for (f in set.flowsFor(pkg)) {
                val sel = f.stepFor(m.card)?.read ?: continue
                val got = ai.xianhuang.agent.core.cap.phone.pagerule.PageCardMatcher.readTexts(sel, snap)
                if (got.isNotEmpty()) return m.card.id to "${m.card.name} 读到：${got.joinToString(" | ")}"
            }
            return null
        }

                /** G-9:回放经过页抄下的值的前后缀,和当前屏的读数分开。 */
        internal const val REPLAY_READ_PREFIX = "Read earlier while the lushu replay passed this page, not on the current screen: "
        internal const val REPLAY_READ_SUFFIX = " (the page may have changed since; check the current screen before quoting it)"

/**
         * 交还说明并上回放经过页抄下的值 [carried];该不该交还:一步没做又没东西可说(缺槽值)时为 null,不打扰模型。
         * 停在读数页(`stop:`,路书回放把流走完了只剩这一步)或带着抄来的值时照样交还,读数说明要给到模型。
         */
        internal fun withCarried(h: RuleFlowRunner.Handback, carried: List<String>): RuleFlowRunner.Handback? {
            // G-9:回放经过的旧页上抄下的值不当成当前屏的值:标明出处和「之后可能变了」
            val hb = if (carried.isEmpty()) h else h.copy(lines = carried.map { REPLAY_READ_PREFIX + it + REPLAY_READ_SUFFIX } + h.lines)
            return if (hb.steps == 0 && hb.ok && carried.isEmpty() && !hb.reason.startsWith("stop:")) null else hb
        }

        /** 读经期结论:只在流按 stop 停下(走到了读数页)时算。 */
        internal fun periodConclusion(intent: String, hb: RuleFlowRunner.Handback): ai.xianhuang.agent.core.cap.phone.pagerule.PeriodConclusion.Result? =
            if (intent == READ_PERIOD && hb.ok && hb.reason.startsWith("stop:")) ai.xianhuang.agent.core.cap.phone.pagerule.PeriodConclusion.from(hb.lines) else null

        const val READ_PERIOD = "read_period"
        const val READ_WEATHER = "read_weather"
        /** 引擎抄下的读数行里的记号(RuleFlowRunner 写的「页名 读到：…」)。 */
        const val READ_MARK = "读到："
        /** 引擎给值:这次交还只给了抄下的字,没贴整屏。detail:`<流 id> intent=<意图> lines=<抄下几行> chars=<交给模型多少字> saved=<没贴的整屏多少字>`。 */
        const val EVENT_ENGINE_READ = "engine_read"
        /** 引擎给值开着但这次退回贴整屏。detail:`<流 id> reason=no_reads|no_conclusion|verify|login_wall`。 */
        const val EVENT_ENGINE_READ_FALLBACK = "engine_read_fallback"

        /** 这次交还归不归「引擎给值」管:只管读天气、读经期,而且流是正常停在读结果处。 */
        internal fun engineReadCandidate(intent: String, hb: RuleFlowRunner.Handback): Boolean =
            (intent == READ_PERIOD || intent == READ_WEATHER) && RuleFlowRunner.readStop(hb)

        /** 归它管但这次给不了值的原因;给得了为 null。[hasConclusion]:经期结论算出来了没有。 */
        internal fun engineReadRefusal(intent: String, hb: RuleFlowRunner.Handback, hasConclusion: Boolean): String? = when {
            hb.verify.isNotEmpty() -> "verify"
            hb.lines.none { READ_MARK in it } -> "no_reads"
            intent == READ_PERIOD && !hasConclusion -> "no_conclusion"
            else -> null
        }
        const val EVENT_CONCLUSION = "rule_conclusion"
        /** 开局由引擎打开 App 的流(无槽、无直达链接,见 [kickoff])。 */
        const val EVENT_LAUNCH = "rule_kickoff_launch"
        /** 开局打开 App 后等开屏/加载认页的次数(每次 [PROBE_WAIT_MS])。 */
        const val LAUNCH_READS = 6

        /** 引擎从原话推出了意图(模型没声明)。 */
        const val EVENT_INFERRED = "rule_intent_inferred"
        /** 每个任务最多多读几屏等 App 加载;每次间隔 [PROBE_WAIT_MS]。 */
        const val MAX_PROBES = 4
        const val PROBE_WAIT_MS = 1_200L
        /** 开局直达(见 [kickoff])。 */
        const val EVENT_KICKOFF = "rule_kickoff"
        const val PERMISSION_CONTROLLER = "com.android.permissioncontroller"
        /** 开局直达落在系统权限框上时交还的话(G-7):引擎没按返回、没替用户拒绝。 */
        const val PERMISSION_NOTE = "A system permission dialog is on screen. The engine did not answer it. " +
            "Decide from the user's request whether the permission is needed (e.g. location for nearby results); if unsure, ask the user. Then continue."
        const val LINKS_HEAD = "Direct entries checked on this device (page rules): open with phone_open_link, pass the uri unchanged and the search words in keyword. " +
            "It lands on the app's search results with a readable list, skipping home pages the screen reader cannot see into. Prefer it over tapping through the home page; if it fails, navigate as usual.\n"
    }
}
