package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.decision.ClosedJudgment
import ai.xianhuang.agent.core.decision.Decider
import ai.xianhuang.agent.core.decision.DecisionPrompts
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.replay.TemplateSlots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** 选中的路书、本次原话或已授权记忆里的槽值(空字符串表示待询问)和代入后的步骤清单。 */
data class ReferencePick(val book: ReferenceBook, val slots: List<String>, val steps: List<String>) {
    val missingSlots: List<Int> get() = slots.indices.filter { slots[it].isEmpty() }.map { it + 1 }
    /** 给主模型的参考文字(进上下文,见 [RouteReference.render])。 */
    val text: String get() = RouteReference.render(this)
}

/**
 * 路书参考:任务开始时从路书(自己分享或录制的、别人分享的,都经服务器下发)里挑一本最像的,把步骤清单作为参考交给主模型。
 * 不照着执行——模型每一步仍看当前屏幕自己决定,路书只让它少走弯路。
 * 本机办成后记下的路线只是分享路书的底稿,不单独参与参考。
 *
 * 选法:先按 App(知识库从原话推出的包名,见 [KnowledgeStore.matchTask])与字面相似度粗筛,
 * 有候选才用一次轻量模型调用选定一本(或不选)并抽出槽值;代码复核值来自本次原话或本账号已授权记忆。
 * 缺少的参数保留占位符,主模型先询问,不能使用分享者的旧值。
 * 任何一步出错都当没有路书,不影响任务。
 *
 * [books]:按候选包名取路书(App 侧带缓存,离线用旧的;取不到返回空)。
 * [onReferenceOutcome]:任务结束时告诉调用方用过的那本(和那条路径)办没办成、走了几步;失败由调用方忽略。
 * 一本路书有多条路径时,参考的是步数最少的那条(见 [ReferenceBook.parse])。
 */
class RouteReference(
    private val model: ChatModel,
    private val knowledge: KnowledgeStore?,
    private val books: suspend (packages: List<String>) -> List<ReferenceBook> = { emptyList() },
    /** 回报用过的那本:路书编号、用的那条路径(老路书没有路径为 null)、办没办成、走了几步。 */
    private val onReferenceOutcome: suspend (bookId: String, pathId: String?, ok: Boolean, steps: Int) -> Unit = { _, _, _, _ -> },
    /** 包名 → 界面上的 App 名;步骤里「打开某 App」按它写。 */
    private val appLabel: (String) -> String? = { null },
    /**
     * 带 prefer= 取(0.7.2 执行路书卡片,契约 §3.10):服务端把这些路径排在最前;没给时按 [books] 取、prefer 只在本机排序。
     */
    private val preferBooks: (suspend (packages: List<String>, prefer: List<String>) -> List<ReferenceBook>)? = null,
) {
    /** 本次任务用了的路书;[prepare] 选中后设上,[finish] 之后清掉。 */
    @Volatile var used: ReferencePick? = null
        private set

    /**
     * 路书分段取:本任务各段用过的路书(段号 → 选中的那本),和各段自己的验收结果(见 [segmentOutcome])。
     * 不分段的任务这里总是空的,[used] 照旧是那一本。
     */
    private val segments = LinkedHashMap<Int, ReferencePick>()
    private val segmentOk = HashMap<Int, Boolean>()

    /** 新任务开始:忘掉上一次用过的路书(上一次没调 [finish] 也不会报到这次头上)。 */
    fun reset() { used = null; segments.clear(); segmentOk.clear() }

    /**
     * 路书分段取:给第 [segment] 段挑一本。只在这一段的 App([packages])的路书里挑,按这一段的原话([clause])比;
     * 挑选规则不变(同一件事、同一个 App)。挑中了 [used] 换成这一本(之前几段的照样记着,收尾时各报各的)。
     */
    suspend fun prepareSegment(segment: Int, clause: String, packages: List<String>, decider: Decider = Decider.NONE,
        authorizedMemory: List<String> = emptyList(), preferIds: List<String> = emptyList()): ReferencePick? {
        if (packages.isEmpty()) return null
        val shared = fetch(packages, preferIds)
        val pick = choose(clause, shared, packages, decider, authorizedMemory, preferIds) ?: return null
        used = pick
        segments[segment] = pick
        return pick
    }

    /** 第 [segment] 段单独验收的结果(模型写的段结果块,见 [ai.xianhuang.agent.core.agent.SegmentDone])。 */
    fun segmentOutcome(segment: Int, ok: Boolean) { segmentOk[segment] = ok }

    /** 从原话推出的 App 包名(已安装的优先);取路书和粗筛都按它。 */
    fun packagesFor(goal: String, installed: List<Pair<String, String>> = emptyList()): List<String> =
        knowledge?.matchTask(goal, Int.MAX_VALUE, installed)?.flatMap { it.packages }?.distinct().orEmpty()

    /**
     * 任务开始时调用:取路书、挑一本。没挑中(没候选、模型不选、槽值对不上)返回 null。
     * 网络与模型的错误都吞掉。
     */
    suspend fun prepare(goal: String, installed: List<Pair<String, String>> = emptyList(), decider: Decider = Decider.NONE,
        authorizedMemory: List<String> = emptyList()): ReferencePick? {
        used = null
        val packages = packagesFor(goal, installed)
        if (packages.isEmpty()) return null
        val shared = safe { books(packages) }.orEmpty()
        val pick = choose(goal, shared, packages, decider, authorizedMemory) ?: return null
        used = pick
        return pick
    }

    /**
     * 粗筛:包名对得上或字面足够像的,按相似度、成功率排,最多 [limit] 本。
     * [preferIds](0.7.2 卡片这一段的 knowledgeRefs):含这些路径的书不看相似度、排在最前,参考换成那条路径([ReferenceBook.preferring])。
     */
    fun candidates(goal: String, list: List<ReferenceBook>, packages: List<String>, limit: Int = MAX_CANDIDATES,
        preferIds: List<String> = emptyList()): List<ReferenceBook> {
        val apps = packages.toSet()
        val g = bigrams(goal)
        return list.asSequence()
            .distinctBy { it.id }
            .map { b -> b.preferring(preferIds).let { it to jaccard(g, bigrams(SLOT.replace(it.task, "\u0000"))) } }
            .filter { (b, sim) -> b.hasAny(preferIds) || sim >= MIN_SIMILARITY || (b.packages.any(apps::contains) && sim >= MIN_SIMILARITY_SAME_APP) }
            .sortedWith(compareByDescending<Pair<ReferenceBook, Double>> { it.first.hasAny(preferIds) }
                .thenByDescending { it.second }.thenByDescending { it.first.successRate ?: 0.0 })
            .take(limit)
            .map { it.first }
            .toList()
    }

    /** 取路书;有 [preferIds] 且接了 [preferBooks] 时带上 prefer=。出错当没有。 */
    private suspend fun fetch(packages: List<String>, preferIds: List<String>): List<ReferenceBook> {
        val ids = preferIds.distinct().take(MAX_PREFER)
        val pb = preferBooks
        // 带 prefer 取不到(没网、老服务端)时退回缓存那份,prefer 只在本机排序
        if (ids.isNotEmpty() && pb != null) safe { pb(packages, ids) }?.takeIf { it.isNotEmpty() }?.let { return it }
        return safe { books(packages) }.orEmpty()
    }

    /**
     * 粗筛后选一本并抽槽值;没有候选不调模型。[decider] 按模式接决策模型(见 [ClosedJudgment]):
     * 代码先按路书的说法从原话里抽槽值,只有能唯一抽出、过了 [parse] 复核的路书才交给决策模型(state 带上槽值和工具),
     * 它只挑书;一本都抽不出就不问它,直接问大模型。启用档有把握时直接用,否则回落到大模型;关着时只问大模型。
     */
    suspend fun choose(goal: String, list: List<ReferenceBook>, packages: List<String>, decider: Decider = Decider.NONE,
        authorizedMemory: List<String> = emptyList(), preferIds: List<String> = emptyList()): ReferencePick? {
        val shortlist = candidates(goal, list, packages, preferIds = preferIds)
        if (shortlist.isEmpty()) return null
        val bound = bindable(shortlist, goal)
        val picked = if (bound.isEmpty()) askModel(goal, shortlist, authorizedMemory) ?: return null
        else ClosedJudgment.judge(
            decider, ROLE,
            state = { state(goal, bound) },
            questions = { mapOf(QUESTION to DecisionPrompts.candidates(ROLE, bound.indices.map { i -> option(i) to mapOf("option" to option(i)) })) },
            adopt = ClosedJudgment.single(QUESTION) { c -> adopt(c, bound) },
            label = { p -> label(p, bound) },
        ) { askModel(goal, shortlist, authorizedMemory) } ?: return null
        val (book, slots) = picked
        val steps = describe(book, slots, appLabel)
        if (steps.isEmpty()) return null
        return ReferencePick(book, slots, steps)
    }

    private suspend fun askModel(goal: String, shortlist: List<ReferenceBook>, authorizedMemory: List<String>): Pair<ReferenceBook, List<String>>? {
        val input = Feedback.format("routebook.pick_input",
            "goal" to goal,
            "memory" to authorizedMemory.joinToString("\n"),
            "books" to shortlist.withIndex().joinToString("\n") { (i, b) ->
                Feedback.format("routebook.pick_book", "n" to i + 1, "task" to b.task, "slots" to b.slots,
                    "steps" to describe(b, emptyList(), appLabel).filter { SLOT.containsMatchIn(it) }.joinToString("; "))
            },
        )
        val reply = safe {
            withTimeoutOrNull(TIMEOUT_MS) { model.complete(PROMPT, listOf(Message(Role.User, listOf(Part.Text(input)), Author.Huanger)), emptyList()) }
        } ?: return null
        return parse(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }, shortlist, goal, authorizedMemory)
    }

    /** 任务结束时调用一次:用过路书就回调 [onReferenceOutcome];回调出错忽略。 */
    suspend fun finish(ok: Boolean, steps: Int) {
        if (segments.isNotEmpty()) {
            // 分段:每段用的那本各报各的;这段自己验收过就按它,没写段结果的按整个任务的结局
            val done = segments.toList()
            segments.clear(); used = null
            for ((n, pick) in done) safe { onReferenceOutcome(pick.book.id, pick.book.pathId, segmentOk[n] ?: ok, steps) }
            segmentOk.clear()
            return
        }
        val pick = used ?: return
        used = null
        safe { onReferenceOutcome(pick.book.id, pick.book.pathId, ok, steps) }
    }

    private suspend fun <T> safe(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    companion object {
        const val MIN_SIMILARITY = 0.3
        /** 同一个 App 的路书门槛低一些,但字面也要沾边(避免同 App 里毫不相干的事)。 */
        const val MIN_SIMILARITY_SAME_APP = 0.1
        const val MAX_CANDIDATES = 5
        /** prefer= 最多几个路径 id(契约 §3.10)。 */
        const val MAX_PREFER = 10
        const val TIMEOUT_MS = 20_000L
        /** 给模型的步骤最多这么多行,超出的截掉并说明。 */
        const val MAX_STEPS = 30
        private const val MAX_LINE = 160
        private const val MAX_VISUAL_LINE = 160

        val PROMPT: String by lazy { Prompts.role("routebook_pick") }

        /** 决策模型的调用场景与问题文件(prompts/decision/routebook_pick.md)。 */
        const val ROLE = "routebook_pick"
        const val QUESTION = "book"
        /** 不选任何路书的选项。 */
        const val NONE = "none"

        /** 第 [i] 个候选(0 起)的选项名,也是 state 里 books 的键(b1、b2…,和离线题集同一写法);路书本身的编号不发。 */
        fun option(i: Int) = "b${i + 1}"

        /** 大模型选了一本没交给决策模型的路书(槽值代码抽不出)时,记录里写的结论;和任何选项都不一致。 */
        const val UNBOUND = "unbound"
        /** state 里每本路书最多列这么多个工具(按第一次出现的先后、去重)。 */
        const val MAX_TOOLS = 12

        /** 代码能从原话里唯一抽出槽值、并过了 [parse] 复核的候选,按原来的先后。 */
        internal fun bindable(list: List<ReferenceBook>, goal: String): List<Pair<ReferenceBook, List<String>>> = list.mapNotNull { b ->
            val slots = (TemplateSlots.bind(b.task, goal) as? TemplateSlots.Binding.Unique)?.values ?: return@mapNotNull null
            val json = buildJsonObject { put("book", 1); putJsonArray("slots") { slots.forEach { add(it) } } }
            parse(json.toString(), listOf(b), goal)
        }

        /** 路书用到的工具名(步骤里带 tool 的,去重)。 */
        internal fun tools(book: ReferenceBook): List<String> =
            book.steps.mapNotNull { (it as? JsonObject)?.str("tool") }.distinct().take(MAX_TOOLS)

        /** 决策模型的 state:scenario、request、books(b1… → 说法、抽好的槽值、用到的工具)。 */
        internal fun state(goal: String, bound: List<Pair<ReferenceBook, List<String>>>): JsonObject = DecisionPrompts.state(ROLE, buildJsonObject {
            put("request", goal)
            putJsonObject("books") {
                bound.forEachIndexed { i, (b, slots) ->
                    putJsonObject(option(i)) {
                        put("task", b.task)
                        putJsonArray("slots") { slots.forEach { add(it) } }
                        putJsonArray("tools") { tools(b).forEach { add(it) } }
                    }
                }
            }
        })

        /** 决策模型选的选项换成结论:none 采用「不选」;选了路书就用代码已经抽好、复核过的槽值。认不出的选项名回落。 */
        internal fun adopt(choice: String, bound: List<Pair<ReferenceBook, List<String>>>): ClosedJudgment.Adopted<Pair<ReferenceBook, List<String>>?>? {
            if (choice == NONE) return ClosedJudgment.Adopted(null)
            val idx = bound.indices.firstOrNull { option(it) == choice } ?: return null
            return ClosedJudgment.Adopted(bound[idx])
        }

        /** 大模型的结论写成选项名:不选是 none;选的书在候选里是它的 bN,不在(槽值代码抽不出)是 [UNBOUND]。 */
        internal fun label(picked: Pair<ReferenceBook, List<String>>?, bound: List<Pair<ReferenceBook, List<String>>>): String =
            picked?.let { p -> bound.indexOfFirst { it.first.id == p.first.id }.takeIf { it >= 0 }?.let(::option) ?: UNBOUND } ?: NONE

        private val SLOT = Regex("\\{\\d+\\}")
        private val SLOT_N = Regex("\\{(\\d+)\\}")

        /**
         * 读模型的回复 `{"book": 编号或 null, "slots": [...]}`。代码复核:编号在范围内、槽值个数和路书一致、
         * 非空值逐字来自本次原话或已授权记忆,且本次原话优先;空值表示需要询问。不给编造的值。
         */
        internal fun parse(text: String, list: List<ReferenceBook>, goal: String,
            authorizedMemory: List<String> = emptyList()): Pair<ReferenceBook, List<String>>? {
            val start = text.indexOf('{'); val end = text.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            val o = try { Json.parseToJsonElement(text.substring(start, end + 1)) as? JsonObject } catch (e: Exception) { null } ?: return null
            val pick = o["book"]
            if (pick == null || pick is JsonNull) return null
            val idx = (pick as? JsonPrimitive)?.intOrNull ?: return null
            val book = list.getOrNull(idx - 1) ?: return null
            val slots = (o["slots"] as? JsonArray ?: JsonArray(emptyList())).map {
                (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull?.trim() ?: return null
            }
            if (slots.size != book.slots) return null
            if (slots.any { it.isNotEmpty() && it !in goal && authorizedMemory.none { memory -> it in memory } }) return null
            val explicit = TemplateSlots.extract(book.task, goal)
            if (explicit != null && explicit.withIndex().any { (i, value) -> slots.getOrNull(i) != value }) return null
            val bound = slots.filter { it.isNotEmpty() }
            if (bound.toSet().size != bound.size) return null
            return book to slots
        }

        /** 把 `{n}` 换成本次的槽值;未绑定的参数保留编号,由主模型先询问。 */
        internal fun fill(s: String, slots: List<String>): String =
            SLOT_N.replace(s) { m -> slots.getOrNull(m.groupValues[1].toInt() - 1)?.takeIf { it.isNotEmpty() } ?: m.value }

        /** 路书的步骤写成一行一步的清单(槽代入本次值);写不出的步骤跳过。 */
        fun describe(book: ReferenceBook, slots: List<String>, appLabel: (String) -> String? = { null }): List<String> {
            val v = book.visual ?: return book.steps.mapNotNull { step(it, slots, appLabel) }.map { it.take(MAX_LINE) }
            // 视觉说明按原步号优先；普通步骤照留，未覆盖的盲点明确缺失，不能成为直接照点的指令。
            val byIndex = v.steps.associateBy { it.i }
            return book.steps.withIndex().mapNotNull { (i, e) ->
                byIndex[i]?.let { visualStep(v, it) }
                    ?: if (uncoveredBlindTap(e)) Feedback["routebook.step_unidentified"] else step(e, slots, appLabel)
            }.map { it.take(MAX_VISUAL_LINE) }
        }

        private fun uncoveredBlindTap(e: JsonElement): Boolean {
            val step = e as? JsonObject ?: return false
            val target = step["target"] as? JsonObject
            return BlindSteps.blind(step.str("tool").orEmpty(), target?.str("role"), target?.str("name"), target?.bounds(),
                step.anchorTexts("before"), step.anchorTexts("after"), target != null)
        }

        /** 视觉路书的一步:在哪一页、用 find_visually 找什么(外观 + 区域 + 第几个)、字是什么、点后去哪、应出现什么。 */
        private fun visualStep(v: VisualRoute, s: VisualStep): String {
            val where = s.region + (s.order?.let { "第${it}个" } ?: "")
            val page = v.page(s.page)?.name ?: s.page
            val target = listOf(s.look, where).filter { it.isNotEmpty() }.joinToString(",")
            val tap = if (s.label.isEmpty()) Feedback.format("routebook.visual_step", "page" to page, "target" to target)
                else Feedback.format("routebook.visual_step_text", "page" to page, "target" to target, "label" to s.label)
            val to = s.to?.takeIf { it != s.page }?.let { v.page(it)?.name }?.let { Feedback.format("routebook.visual_to", "page" to it) }
            val expect = s.expect.takeIf { it.isNotEmpty() }?.let { e -> Feedback.format("routebook.visual_expect", "signs" to quoted(e)) }
            return listOfNotNull(tap, to, expect).joinToString(" ")
        }

        private fun quoted(xs: List<String>) = xs.joinToString("") { "「$it」" }

        /** 视觉路书的页面地图(一页一行)。 */
        private fun visualPages(v: VisualRoute): String = v.pages.joinToString("\n") { p ->
            when {
                p.signs.isEmpty() -> Feedback.format("routebook.visual_page_bare", "name" to p.name)
                p.looks.isEmpty() -> Feedback.format("routebook.visual_page", "name" to p.name, "signs" to quoted(p.signs))
                else -> Feedback.format("routebook.visual_page_looks", "name" to p.name, "signs" to quoted(p.signs), "looks" to p.looks)
            }
        }

        /** 走不通的地方、干扰、办成的样子:有的才写,一段一行。 */
        private fun visualMore(v: VisualRoute): String {
            val dead = v.deadEnds.takeIf { it.isNotEmpty() }?.joinToString("; ") { d ->
                val note = d.note.takeIf { it.isNotEmpty() }?.let { "($it)" } ?: ""
                Feedback.format("routebook.visual_dead_end", "page" to (v.page(d.page)?.name ?: d.page), "region" to d.region,
                    "label" to d.label.takeIf { it.isNotEmpty() }?.let { "「$it」" }.orEmpty(), "what" to (when (d.kind) {
                        "empty" -> Feedback["routebook.visual_kind.empty"]
                        "wrong" -> Feedback["routebook.visual_kind.wrong"]
                        "exit" -> Feedback["routebook.visual_kind.exit"]
                        "paid" -> Feedback["routebook.visual_kind.paid"]
                        "ad" -> Feedback["routebook.visual_kind.ad"]
                        else -> Feedback["routebook.visual_kind.popup"]
                    }) + note)
            }?.let { Feedback.format("routebook.visual_dead_ends", "items" to it) }
            val noise = v.noise.takeIf { it.isNotEmpty() }?.let { n -> Feedback.format("routebook.visual_noise", "items" to n.joinToString("; ") { it.note }) }
            val done = (quoted(v.done.signs) + v.done.note.takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()).takeIf { it.isNotBlank() }
                ?.let { Feedback.format("routebook.visual_done", "signs" to it.trim()) }
            return listOfNotNull(dead, noise, done).joinToString("\n")
        }

        private fun step(e: kotlinx.serialization.json.JsonElement, slots: List<String>, appLabel: (String) -> String?): String? {
            if (e is JsonPrimitive) return e.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { fill(it, slots) }
            val o = e as? JsonObject ?: return null
            o.str("text")?.takeIf { o["tool"] == null }?.let { return fill(it, slots) }
            val tool = o.str("tool") ?: return null
            val args = o.str("argsJson")?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: (o["args"] as? JsonObject) ?: JsonObject(emptyMap())
            // 服务器存的步骤和本机路线一样:{tool, argsJson, target:{role,name,…}, before, after};没有控件名时用看图描述的 element
            val selector = o["target"] as? JsonObject
            val target = (selector?.str("name")?.takeIf { it.isNotBlank() } ?: args.str("element")?.takeIf { it.isNotBlank() })
                ?.let { fill(it, slots) }
            val typed = args.str("text")?.let { fill(it, slots) }
            val pkg = args.str("package")
            val verb = tool.substringAfter('_')
            return when (verb) {
                "launch_app" -> pkg?.let { Feedback.format("routebook.step_open", "app" to (appLabel(it) ?: it)) }
                "open_link" -> Feedback["routebook.step_link"]
                "tap", "long_press", "double_tap" -> target?.let {
                    if (it == ai.xianhuang.agent.core.privacy.Pii.MASK) Feedback["routebook.step_tap_result"] else Feedback.format("routebook.step_tap", "target" to it)
                }
                    ?: RouteDraft.unnamedTap(selector?.str("role"), selector?.bounds(), args, o.anchorTexts("before"), o.anchorTexts("after"), forModel = true)
                "type_text" -> typed?.let {
                    if (target != null) Feedback.format("routebook.step_type_in", "target" to target, "text" to it) else Feedback.format("routebook.step_type", "text" to it)
                }
                "scroll", "swipe" -> Feedback.format("routebook.step_scroll", "direction" to (args.str("direction") ?: "down"))
                "back" -> Feedback["routebook.step_back"]
                "press_key" -> Feedback.format("routebook.step_key", "key" to (args.str("key") ?: "?"))
                else -> listOfNotNull(target?.let { "「$it」" }, typed?.let { "「$it」" }).joinToString(" ").let {
                    Feedback.format("routebook.step_other", "tool" to if (it.isEmpty()) tool else "$tool $it")
                }
            }
        }

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

        private fun JsonObject.bounds(): List<Int>? = (get("bounds") as? JsonArray)?.map {
            (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.intOrNull ?: return null
        }

        private fun JsonObject.anchorTexts(key: String): List<String> =
            ((get(key) as? JsonObject)?.get("texts") as? JsonArray)?.mapNotNull {
                (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull
            }.orEmpty()

        /** 给主模型的参考文字:谁走过、步骤清单,以及「以当前屏幕为准」的规矩(文字在 feedback/loop.md)。 */
        fun render(pick: ReferencePick): String {
            val shown = pick.steps.take(MAX_STEPS)
            val lines = buildList {
                shown.withIndex().forEach { (i, s) -> add("${i + 1}. $s") }
                if (pick.steps.size > shown.size) add(Feedback.format("routebook.more_steps", "n" to (pick.steps.size - shown.size)))
            }.joinToString("\n")
            val who = when {
                pick.book.contributors > 0 -> Feedback.format("routebook.by_others", "n" to pick.book.contributors)
                else -> Feedback["routebook.by_someone"]
            }
            val v = pick.book.visual
            val reference = if (v != null) {
                Feedback.format("routebook.visual", "who" to who, "task" to fill(pick.book.task, pick.slots), "steps" to lines,
                    "pages" to visualPages(v), "more" to visualMore(v)).replace("\n\n\n", "\n\n")
            } else {
                Feedback.format("routebook.reference", "who" to who, "task" to fill(pick.book.task, pick.slots), "steps" to lines)
            }
            return if (pick.missingSlots.isEmpty()) reference else listOf(reference,
                Feedback.format("routebook.missing_parameters", "slots" to pick.missingSlots.joinToString { "{$it}" }))
                .joinToString("\n\n")
        }

        /** 字符二元组;占位符(\u0000)切断前后。 */
        internal fun bigrams(s: String): Set<String> =
            s.lowercase().filterNot { it.isWhitespace() }.windowed(2).filter { '\u0000' !in it }.toSet()

        internal fun jaccard(a: Set<String>, b: Set<String>): Double =
            if (a.isEmpty() || b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.union(b).size
    }
}
