package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.tool.StatusRead

import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.RoutineOrder
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 副屏提速 L2:页面流执行器(DESIGN §2.6、§3)。认出当前页、找到意图对应流里 `on` 是这页的那一步,过安全闸([EngineGuard]),
 * 经执行入口做([act],宿主传 `ActionExecutor.run(…, Origin.Rule)`),做完核对去处,接着下一页;对不上就停,交还模型。
 * 模型这几步不参与。读结果、下结论永远是模型的事:流走到 `stop` 是正常结束。
 *
 * 不变量:
 * - 每一步执行前都重新读屏、重新认页;认不出、控件不唯一、闸门不放就停在这一步之前。
 * - 同一个流在一次任务里最多接手 [MAX_ENTRIES] 次,失败 [FAILS_TO_DISABLE] 次就停用(防震荡)。
 * - 两次动作至少隔流的 actionCd(下限 600ms,不做更快的连击)。
 */
class RuleFlowRunner(
    private val set: () -> PageRuleSet,
    /** 读一屏:返回快照和认出的页面(没认出为 null)。 */
    private val read: suspend () -> Pair<ScreenSnapshot, PageMatch?>?,
    /** 经统一执行入口做一下。 */
    private val act: suspend (Part.ToolCall) -> ActionOutcome,
    private val routine: () -> RoutineOrder.Book?,
    private val said: () -> List<String>,
    private val emit: (name: String, detail: String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val tools: Tools = Tools(),
    private val pause: suspend (Long) -> Unit = { delay(it) },
    /**
     * 引擎节拍(开关 SpeedFlags.fastSettle,默认关):做完一步等下一页时,界面一有变化就认页,前 [FAST_WINDOW_MS] 每 [FAST_POLL_MS]
     * 补查一次,认出预期页立刻走;等待的总上限和关着时一样。关着时按流的 settleMs 固定间隔重读,和 0.7.2.1 一致。
     * 节拍参数借 GKD 的做法(内容变化合并 100ms、补查 300ms、窗口 3s),没有拷它的代码。
     */
    private val fast: () -> Boolean = { false },
    /** 等这块屏的下一次界面变化,最多这么久;等到返回 true(宿主传 ScreenPort.awaitChange)。默认按 [pause] 等满,返回 false。 */
    private val awaitChange: suspend (Long) -> Boolean = { pause(it); false },
) {
    /** 手机这块屏的工具名(测试里可换)。 */
    data class Tools(val tap: String = "phone_tap", val type: String = "phone_type_text", val back: String = "phone_back", val link: String = "phone_open_link", val scroll: String = "phone_scroll")

    /**
     * 一次接手的结果:[lines] 每步一行经过,[reason] 停下原因(`stop:read`、`unexpected_page`、`guard:…`),[screen] 最后一屏(交还时读的)。
     * [verify] 是流声明要模型核对的槽([RuleFlow.verify]),[filled] 是引擎这次真的填进去的槽值,[picked] 是在联想/列表里点中的那一项原文;
     * 没声明 verify 的流这三项都空,交还说明和以前逐字一样。
     */
    data class Handback(
        val flowId: String, val steps: Int, val lines: List<String>, val reason: String, val ok: Boolean, val lastSnapshotId: String?,
        val verify: List<String> = emptyList(),
        val filled: Map<String, String> = emptyMap(),
        val picked: List<String> = emptyList(),
        /** 声明意图时给了值、但这次没填进去的要核对槽(模型说了起点,流却没有改起点那几步时)。 */
        val asked: Map<String, String> = emptyMap(),
        /** 这次接手里引擎为等界面停下的时间(认页重读、停稳、动作间隔、重试前的等待)和读屏次数;只作记录(成本分解用)。 */
        val waitMs: Long = 0,
        val reads: Int = 0,
        /** 这些读屏一共花的时间。 */
        val readMs: Long = 0,
        /** 引擎开的直达链接落到了错页([reason] 是 unexpected_page_after_link)时,是哪条链接(uri 模板和包名);别的为 null。 */
        val badLink: Pair<String, String?>? = null,
    ) {
        /** 要核对、但引擎这次没填的槽:App 那里还是它自己的默认值。 */
        val untouched: List<String> get() = verify.filter { it !in filled }
    }

    private val entries = HashMap<String, Int>()
    private val fails = HashMap<String, Int>()
    private var seq = 0

    fun reset() { entries.clear(); fails.clear() }

    /**
     * 引擎开的直达链接落到了错页(报错页、限频页、认不出的页):这条流本任务里立刻停用,不等第二次——再开一次结果相同,
     * 限频页还是风控信号。11-22 高德驾车链接在 PLD 上开出「你的操作过于频繁」,33 秒后流在首页又开了一次。
     * 开局直达(RuleTakeover.kickoff)落错页也走这里,并补一条 rule_flow_end 供上报:原因码 [BAD_LINK],带预期页、落页卡片和落页包名。
     */
    fun linkFailed(flowId: String, expected: String?, landedCard: String?, landedPackage: String?, emitEnd: Boolean = true) {
        fails[flowId] = FAILS_TO_DISABLE
        if (emitEnd) emit(EVENT_END, "$flowId steps=0 reason=${badLinkReason(expected, landedCard, landedPackage)}")
    }

    /** 这条流本任务里已经停用(失败够数,或直达链接落过错页)。 */
    fun disabled(flowId: String): Boolean = (fails[flowId] ?: 0) >= FAILS_TO_DISABLE

    /**
     * 此刻这一页有可接手的流:意图对得上、流开着、没停用、这页是流里某一步的 on。同意图几条都合格时按 [FlowPick] 选
     * (页面匹配度 → 流关键词命中 → priority → id),不看规则文件里的顺序。
     */
    fun candidate(page: PageMatch?, intent: String?): RuleFlow? {
        val p = page ?: return null
        val want = intent ?: return null
        val ok = set().flowsFor(p.card.packageName).filter { f ->
            f.enabled && f.intent == want && (fails[f.id] ?: 0) < FAILS_TO_DISABLE && (entries[f.id] ?: 0) < MAX_ENTRIES && f.stepFor(p.card) != null
        }
        return FlowPick.best(ok, said().joinToString("\n"), p.card)
    }

    /**
     * 从当前页开始跑意图 [intent] 的流;[first] 是调用方刚读的那一屏(省一次读屏)。没有可接手的流返回 null(什么都没做)。
     */
    suspend fun run(intent: String?, slots: Map<String, String>, first: Pair<ScreenSnapshot, PageMatch?>? = null, strict: Boolean = false): Handback? {
        var cur = first ?: read() ?: return null
        val flow = candidate(cur.second, intent) ?: return null
        entries[flow.id] = (entries[flow.id] ?: 0) + 1
        emit(EVENT_START, "${flow.id} ${cur.second?.card?.id}")
        val started = clock()
        val lines = mutableListOf<String>()
        var done = 0
        var lastAt = Long.MIN_VALUE / 2
        var noEffect = 0
        var retries = 0
        // 流能走到的 App:自己,加上 link 步打开的那个(淘宝首页 → 淘宝闪购搜索结果)
        val apps = mutableSetOf(flow.packageName)
        // 这次真填进去的槽值(按步骤顺序)和点中的列表项原文:交还时如实交给模型核对
        val filled = LinkedHashMap<String, String>()
        val picked = mutableListOf<String>()
        // 带 when 的步骤:可选槽给了值、这次还没填进去才做
        val active = { st: FlowStep -> st.whenSlot == null || (!slots[st.whenSlot].isNullOrBlank() && st.whenSlot !in filled) }
        // 只作记录:这次接手一共等了多久、读了几屏(调用方给的第一屏不算)
        var waitedMs = 0L
        var readCount = 0
        suspend fun pause(ms: Long) { waitedMs += ms; this.pause(ms) }
        var readMs = 0L
        suspend fun read(): Pair<ScreenSnapshot, PageMatch?>? {
            readCount++
            val at = clock()
            try { return this.read.invoke() } finally { readMs += clock() - at }
        }
        fun end(reason: String, ok: Boolean, badLink: Pair<String, String?>? = null): Handback {
            if (!ok) fails[flow.id] = (fails[flow.id] ?: 0) + 1
            if (badLink != null) linkFailed(flow.id, null, null, null, emitEnd = false)
            emit(EVENT_END, "${flow.id} steps=$done reason=$reason")
            return Handback(flow.id, done, lines, reason, ok, cur.first.snapshotId, flow.verify, filled.toMap(), picked.toList(),
                flow.verify.filter { it !in filled }.mapNotNull { n -> slots[n]?.takeIf { it.isNotBlank() }?.let { n to it } }.toMap(),
                waitedMs, readCount, readMs, badLink)
        }
        // 认页重读的间隔和次数:总等待不变(SETTLE_MS×SETTLE_READS),间隔小就多读几次,页一落定就接着做
        val gap = flow.settleMs
        val settleReads = ((SETTLE_MS * SETTLE_READS + gap - 1) / gap).toInt()
        val steadied = HashMap<String, Int>()
        while (true) {
            var (snap, page) = cur
            val card = page?.card ?: return end("page_unknown", false)
            if (card.packageName !in apps) return end("left_app", false)
            val step = flow.stepFor(card, active) ?: return end("no_step_for_page:${card.id}", false)
            step.read?.let { sel -> PageCardMatcher.readTexts(sel, snap).takeIf { it.isNotEmpty() }?.let { lines += "${card.name} 读到：${it.joinToString(" | ")}" } }
            // 已经到了终点页就按停下算(哪怕刚好用满步数或超时),别把走完的流记成失败
            if (step.action == "stop") return end("stop:${step.reason ?: "read"}", true)
            if (done >= flow.maxSteps) return end("max_steps", false)
            if (clock() - started > flow.timeoutMs) return end("timeout", false)
            // 槽值没给(引擎推的意图从原话里抽不出来):停在这一步之前交还模型,绝不编;不算流失败
            missingSlot(step, slots)?.let { return end("need_slot:$it", true) }
            // 这页要停稳才做(落页还在过渡、广告在叠):连读两屏元素一样再动手,省掉一次被吞的点击和三次认页重读
            if (step.steady && (steadied[card.id] ?: 0) < STEADY_TIMES) {
                steadied[card.id] = (steadied[card.id] ?: 0) + 1
                var waited = 0L
                while (waited < STEADY_BUDGET_MS) {
                    pause(gap); waited += gap
                    val again = read() ?: return end("read_failed", false)
                    val same = fingerprint(again.first) == fingerprint(snap)
                    cur = again; snap = again.first; page = again.second
                    if (same) break
                }
                emit(EVENT_STEADY, "${card.id} waited=${waited}ms")
                if (page?.card?.id != card.id) continue
            }
            val wait = flow.actionCdMs - (clock() - lastAt)
            if (wait > 0) pause(wait)
            val (call, el) = build(step, page!!, snap, slots) ?: return end("target_not_unique:${step.control ?: step.list}", false)
            val control = step.control?.let { n -> card.controls.firstOrNull { it.name == n } }
            // strict(意图是引擎从原话推的,不是模型声明的):常规外卖的「提交订单」不按条件放行,一律停下交模型
            when (val v = EngineGuard.check(card, control, el, snap, if (strict) null else routine(), said())) {
                is EngineGuard.Verdict.Deny -> {
                    emit(EVENT_GUARD, "${card.id} ${step.control ?: step.action} ${v.reason}")
                    if (el != null && PageRuleGuard.isClaimRefusal("", el.name)) emit(PageRuleGuard.CLAIM_REFUSED_EVENT, el.name)
                    return end("guard:${v.reason}", false)
                }
                is EngineGuard.Verdict.Allow -> if (v.routine != null) emit(EVENT_ROUTINE, "${card.id} ${el?.name.orEmpty()}")
            }
            lastAt = clock()
            step.linkPackage?.takeIf { step.action == "link" }?.let(apps::add)
            val out = try { act(call) } catch (e: CancellationException) { throw e } catch (e: Exception) { return end("action_error", false) }
            // 页面还在动(编号已换、输入框刚弹出键盘没起来):等一下重新读屏、从这一页重来,整条流最多 [RETRIES] 次(0.7.1.0 S2 高德打车页)
            val err = ((out as? ActionOutcome.Ran)?.exec?.content?.get("error") as? JsonPrimitive)?.contentOrNull
            if ((err == "ref_expired" || err == "editor_not_visible" || err == "dispatch_node_changed") && retries < RETRIES) {
                retries++; pause(gap)
                cur = read() ?: return end("read_failed", false)
                continue
            }
            val ran = when (out) {
                is ActionOutcome.Ran -> out
                is ActionOutcome.Refused -> return end("refused:${out.code}", false)
                is ActionOutcome.Cancelled -> return end("cancelled", false)
            }
            val c = ran.exec.content
            if (ran.exec.outcome != null || !StatusRead.executed(c)) return end("action_failed:${(c["error"] as? JsonPrimitive)?.contentOrNull}", false)
            done++
            if (step.action == "input" || step.action == "link") step.slot?.let { n -> slots[n]?.let { filled[n] = it } }
            if (step.action == "pick") el?.name?.trim()?.takeIf { it.isNotEmpty() }?.let(picked::add)
            var next = read() ?: return end("read_failed", false)
            // 点了要换页的控件/打开链接后读到的还是原页或认不出(转场动画没完、链接落页还在加载或盖着一层弹窗):等一下再读,最多 [SETTLE_READS] 次
            if (step.expect != null && fast()) {
                // 开着:界面一变就认页,前 FAST_WINDOW_MS 每 FAST_POLL_MS 补查一次,之后回到流自己的间隔;等待总上限同关着时(gap × settleReads)
                val budget = gap * settleReads
                var waited = 0L
                var polls = 0
                // 落到预期之外的另一张卡:转场中途可能闪过,连着两次读到同一张才算数(关着时读得稀,闪过的页本来就读不到)
                var other: String? = null
                while (waited < budget) {
                    val landedNow = next.second?.card
                    if (landedNow != null && (landedNow.id == step.expect || landedNow.type == step.expect)) break
                    if (landedNow != null && landedNow.id != card.id) {
                        if (landedNow.id == other) break
                        other = landedNow.id
                    } else other = null
                    val slice = minOf(if (waited < FAST_WINDOW_MS) FAST_POLL_MS else gap, budget - waited)
                    val t0 = clock()
                    val changed = try { awaitChange(slice) } catch (e: CancellationException) { throw e } catch (e: Exception) { this.pause(slice); false }
                    // 界面事件一阵一阵来:醒早了再等一小会儿,合成一次读屏
                    if (changed) this.pause(FAST_MERGE_MS)
                    // 时钟不走(测试、时钟出错)时也一定结束:没等到事件按等满这一段算,等到了至少算合并的那一小会儿
                    val spent = maxOf(clock() - t0, if (changed) FAST_MERGE_MS else slice).coerceAtMost(slice + FAST_MERGE_MS)
                    waited += spent; waitedMs += spent; polls++
                    next = read() ?: return end("read_failed", false)
                }
                emit(EVENT_SETTLE, "${card.id} waited=${waited}ms reads=${polls + 1} landed=${next.second?.card?.id ?: "unknown"}")
            } else {
                var settle = 0
                while (step.expect != null && settle < settleReads && next.second?.card.let { it == null || it.id == card.id }) {
                    settle++; pause(gap); next = read() ?: return end("read_failed", false)
                }
            }
            // 点了要换页的控件,等完还在原页(App 还没准备好就点了,点击被吃掉):从这一页重做这一步,算在 [RETRIES] 里
            if (step.expect != null && step.action == "tap" && next.second?.card?.id == card.id && retries < RETRIES) {
                retries++; cur = next; continue
            }
            val landed = next.second?.card
            lines += "${card.name} → ${describe(step, el, slots)} → ${landed?.name ?: "?"}"
            val changed = c["changed"] != JsonPrimitive(false) || next.first.snapshotId != snap.snapshotId && landed?.id != card.id
            cur = next
            if (!changed) { if (++noEffect >= 2) return end("no_effect", false) } else noEffect = 0
            step.expect?.let { exp ->
                if (landed == null || (landed.id != exp && landed.type != exp)) {
                    // 刚做的是引擎开的直达链接:单独记原因码,这条流和这条链接本任务里不再用
                    if (step.action == "link" && step.uri != null) {
                        return end(badLinkReason(exp, landed?.id, next.first.packageName ?: next.first.unreadableApp), false, step.uri to step.linkPackage)
                    }
                    return end("unexpected_page:$exp/${landed?.id ?: "unknown"}", false)
                }
            }
        }
    }

    /** 这一步的工具调用和要点的元素(没有目标的返回元素为 null);找不到或不唯一为 null。 */
    private fun build(step: FlowStep, page: PageMatch, snap: ScreenSnapshot, slots: Map<String, String>): Pair<Part.ToolCall, UiElement?>? {
        val id = "rule-${++seq}"
        fun tap(e: UiElement) = Part.ToolCall(id, tools.tap, buildJsonObject { put("ref", e.ref); put("snapshotId", snap.snapshotId) }.toString()) to e
        return when (step.action) {
            "tap" -> page.controls[step.control]?.let(::tap)
            "back" -> Part.ToolCall(id, tools.back, "{}") to null
            // 下滑一屏找屏外的入口卡(OPPO 健康首页的生理周期卡);方向固定向下,只读
            "scroll" -> Part.ToolCall(id, tools.scroll, buildJsonObject { put("direction", "down"); put("amount", 4) }.toString()) to null
            "link" -> {
                val kw = step.slot?.let { slots[it] }?.trim()?.trim('「', '」', '“', '”', '"', '『', '』')?.takeIf { it.isNotEmpty() } ?: return null
                Part.ToolCall(id, tools.link, buildJsonObject { put("uri", step.uri); put("package", step.linkPackage); put("keyword", kw) }.toString()) to null
            }
            "input" -> {
                val e = page.controls[step.control] ?: return null
                val text = step.slot?.let { slots[it] } ?: step.text ?: return null
                Part.ToolCall(id, tools.type, buildJsonObject {
                    put("ref", e.ref); put("snapshotId", snap.snapshotId); put("text", text); if (step.submit) put("pressEnter", true)
                }.toString()) to e
            }
            "pick" -> {
                val ctl = page.card.controls.firstOrNull { it.name == step.list } ?: return null
                val items = PageCardMatcher.elementsFor(ctl, snap)
                val m = step.match ?: return null
                val pick = when {
                    m == "first" -> items.firstOrNull()
                    m.startsWith("slot:") -> {
                        val want = slots[m.removePrefix("slot:")]?.let(::norm) ?: return null
                        items.filter { norm(it.name) == want }.singleOrNull()
                    }
                    else -> null
                } ?: return null
                tap(pick)
            }
            else -> null
        }
    }

    /** 这一步要的槽值没给时返回槽名。 */
    private fun missingSlot(step: FlowStep, slots: Map<String, String>): String? {
        val need = when {
            step.action == "input" && step.text == null -> step.slot
            step.action == "link" -> step.slot
            step.action == "pick" && step.match?.startsWith("slot:") == true -> step.match.removePrefix("slot:")
            else -> null
        } ?: return null
        return need.takeIf { slots[it].isNullOrBlank() }
    }

    private fun describe(step: FlowStep, el: UiElement?, slots: Map<String, String>): String = when (step.action) {
        "input" -> "输入「${step.slot?.let { slots[it] } ?: step.text}」"
        "back" -> "返回"
        "scroll" -> "下滑"
        "link" -> "直达搜索「${step.slot?.let { slots[it] }}」"
        else -> "点「${el?.name?.trim()?.take(16) ?: step.control}」"
    }

    private fun norm(s: String) = Hant.fold(s).filterNot(Char::isWhitespace)

    companion object {
        const val MAX_ENTRIES = 3
        /** 认页重读/重试前的等待。S2 取 700ms、s4 取 1200ms(link 落页加载慢),合并取 1200ms。 */
        const val SETTLE_MS = 1_200L
        const val SETTLE_READS = 3
        /** 停稳等待([FlowStep.steady])的上限,和每页最多等几回(被吞重做时再等一回)。 */
        const val STEADY_BUDGET_MS = 3_000L
        const val STEADY_TIMES = 2
        const val EVENT_STEADY = "rule_flow_steady"
        /** 开关 fastSettle 开着时:动作后的补查间隔、按这个间隔补查的窗口、界面事件的合并时间。 */
        const val FAST_POLL_MS = 300L
        const val FAST_WINDOW_MS = 3_000L
        const val FAST_MERGE_MS = 100L
        const val EVENT_SETTLE = "rule_flow_settle"

        /** 判停稳用的一屏指纹:可见元素的名字和位置(编号每次读都会换,不算)。 */
        internal fun fingerprint(s: ScreenSnapshot): Int = s.elements.map { it.name to it.bounds }.hashCode()
        const val RETRIES = 2
        const val FAILS_TO_DISABLE = 2
        /** 引擎开的直达链接落到了预期之外的页(含认不出)。上报的原因码(契约-下发与上报 4.4,服务端加进白名单前报成 other)。 */
        const val BAD_LINK = "unexpected_page_after_link"
        /** `unexpected_page_after_link:<预期页>/<落页卡片>@<落页包名>`;冒号后的不上报。 */
        fun badLinkReason(expected: String?, landedCard: String?, landedPackage: String?): String =
            "$BAD_LINK:${expected ?: "?"}/${landedCard ?: "unknown"}@${landedPackage ?: "unknown"}"
        /** 链接落错页时交还给模型的话(kickoff 落错页用同一句)。 */
        const val BAD_LINK_NOTE = "The engine (not you) opened a direct link and it did not reach the expected page; the screen may be an error, rate-limit or empty page. " +
            "Do not open this link again in this task: it is refused from now on, and opening it again would land on the same page. " +
            "Look at the current screen first: if it already shows what the user asked for, continue from it. " +
            "Otherwise go back to the app's home page and do the task step by step with normal phone tools."
        const val EVENT_START = "rule_flow_start"
        const val EVENT_END = "rule_flow_end"
        /** 停在读结果处(page-rules 里 stop 的 reason 以 read / results are on screen 开头)。 */
        private val READ_STOP = Regex("^stop:(?i:read|results are on screen)")
        /**
         * 停步说明里写了这几个字,就是说用户可能要的某个值在别的页上、怎么过去(OPPO 的下次经期在日历上,高德的逐段路名在「路线详情」里)。
         * 这时「不要点、不要返回」要给它留个口子,不然两句话打架,模型照后一句就地作答(pld-ohealth-2-s3r30a3、pld-amap-11)。
         */
        private const val ELSEWHERE = "not on this page"
        const val EVENT_GUARD = "rule_guard_stop"
        const val EVENT_ROUTINE = "rule_routine_order"

        /** 交还给模型的说明(DESIGN §5.1):每步一行 + 停下原因;屏幕另附。流声明了 verify 时多交代填了什么、没动什么,并要求先核对。 */
        /** 流正常停在读结果处(`stop:read…` / `stop:results are on screen`)。 */
        fun readStop(h: Handback): Boolean = h.ok && READ_STOP.containsMatchIn(h.reason)

        /**
         * [screenAttached] 为 false(开关 SpeedFlags.engineRead,读结果停下且抄到了字时):这次不附整屏,结尾改成照引擎抄下的那几行作答。
         * 默认 true,文字和以前逐字一样。
         */
        fun handbackText(h: Handback, screenAttached: Boolean = true): String = buildString {
            append("Engine ran ${h.steps} step(s) by page flow ${h.flowId}")
            if (h.lines.isNotEmpty()) append(":\n").append(h.lines.mapIndexed { i, l -> "${i + 1}. $l" }.joinToString("\n"))
            if (h.verify.isNotEmpty()) append("\n").append(verifyFacts(h))
            append("\nStopped: ${h.reason}. ")
            append(when {
                h.reason.startsWith(BAD_LINK) -> BAD_LINK_NOTE
                // 要核对的流停在读结果处:不叫模型照屏直接作答,先核对;核对不了、改不对就如实说,不报这一屏的值
                h.verify.isNotEmpty() && h.ok && READ_STOP.containsMatchIn(h.reason) ->
                    "Before answering, check on screen that ${h.verify.joinToString(" and ")} are exactly what the user asked for " +
                        "(the user may have named a place other than the device location). " +
                        "If this screen does not show them, expand the panel, scroll or go back until you can see them. " +
                        "If one is wrong, fix it with normal phone tools and then read the result; if you cannot fix it, tell the user so and do not quote this page's values. " +
                        "Never tap call or pay."
                // 引擎给值:没有整屏可看,照上面抄下的「读到」行作答;里面没有用户要的值才自己读一次屏
                !screenAttached && h.ok && READ_STOP.containsMatchIn(h.reason) ->
                    "The lines marked 读到 above were copied word for word from the screen by the engine; the full screen is not attached this time. " +
                        "Answer the user in this turn from those lines and say which page each value comes from (the engine never answers for you). " +
                        "If a value the user asked for is not in them, read the screen once yourself and answer from what you read; never guess or fill in a value. " +
                        "Do not tap, filter, sort, re-search, go back or open details" + elsewhere(h) + "."
                // 读结果停下(stop:read… / stop:results are on screen):现在就照这一屏作答。
                // 合并 S2(高德报价页:留在原页安全、不点叫车/付款)与 S3(结果列表:不筛选、不进详情、不重搜)两种说法。
                h.ok && READ_STOP.containsMatchIn(h.reason) ->
                    "The screen below is the final page: answer the user in this turn from what is visible (the engine never answers for you). " +
                        "Leaving it as is is safe (the engine never taps call/pay). " +
                        "Do not tap, filter, sort, re-search, go back or open details" + elsewhere(h) + "; scroll at most one screen only if the asked value is not visible."
                h.ok -> "Read the current screen and continue; the engine never answers for you."
                else -> "Continue from the current screen with normal phone tools."
            })
        }

        private fun elsewhere(h: Handback): String = if (ELSEWHERE !in h.reason) "" else
            ", except this: if the user asked for a value the note above says is not on this page, get it the way the note says before answering, and if you still cannot read it, say it is not shown instead of filling it in"

        /** 引擎填了什么、点中了哪一项、哪些要核对的槽没碰过(事实,不下结论)。 */
        private fun verifyFacts(h: Handback): String = buildString {
            val typed = h.filled.entries.joinToString(", ") { (k, v) -> "$k 「$v」" }
            append("Engine filled: ").append(typed.ifEmpty { "nothing" })
            if (h.picked.isNotEmpty()) append("; picked from the list: ").append(h.picked.joinToString(", ") { "「$it」" })
            append(".")
            if (h.untouched.isNotEmpty()) append(" Not touched by the engine: ${h.untouched.joinToString(", ") { n -> h.asked[n]?.let { "$n (asked: 「$it」)" } ?: n }} — the app keeps its own default there " +
                "(for a pickup point usually the device location), not necessarily what the user said.")
        }

        fun handbackJson(h: Handback): JsonObject = buildJsonObject {
            put("flow", h.flowId); put("steps", h.steps); put("reason", h.reason); put("ok", h.ok)
        }
    }
}
