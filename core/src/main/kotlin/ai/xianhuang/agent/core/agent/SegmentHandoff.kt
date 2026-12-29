package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.RouteRecorder
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.lushu.LushuReference
import ai.xianhuang.agent.core.tool.ToolIndex
import kotlinx.coroutines.CancellationException

/**
 * 路书分段取在循环里的那一半(拆段见 [TaskSegments]):
 *
 * - 开局([start]):在上下文里说明分几段、每段办完写段结果块;第 1 段的路书按第 1 段的原话、只在它的 App 里挑。
 * - 切 App([enter] → 规则引擎 → [afterRules]):前台到了还没进过的那一段的 App,
 *   ① 撤掉上一段的路书参考、之前几段的屏全换成摘要(段与段之间只传结果，不传点击历史);
 *   ② 有这一段 App 的路线就照它回放(可从当前页中途接入);③ 规则引擎照常按这一段的原话推意图接手;
 *   ④ 没回放过就换上这一段的路书参考。每段只交接一次，记一条 [RouteRecorder.SEGMENT_EVENT]。
 * - 段结果([noteDone]):模型写的 `<segment_done>`;ok="no" 且不是最后一段时 [failed] 给出停下的说明(循环收尾交给用户)。
 *
 * 0.7.2 起段计划也可以从外面给(路书卡片的步骤链,见 [ai.xianhuang.agent.core.lushu.CardRun.plan]),每段带 [preferIds]。
 *
 * 安全闸(禁点、提交、禁区页、付款)都在回放和规则引擎自己里面，这里不放松任何一道。
 */
internal class SegmentHandoff(
    val segments: List<TaskSegment>,
    private val lushu: LushuReference?,
    private val replay: RouteReplay?,
    private val replayOn: Boolean,
    private val ctx: ContextBuilder,
    private val tools: ToolIndex,
    private val emit: (RunEvent) -> Unit,
    private val clock: () -> Long,
    private val authorizedMemory: () -> List<String> = { emptyList() },
    /** 已经对外发出、提交过东西(收尾时提醒模型别再发)。 */
    private val sentSomething: () -> Boolean = { false },
    /** 按路书卡片执行时每段优先参考的路径(卡片这一段的 knowledgeRefs,见 [LushuReference.prepareSegment]);不是卡片为空。 */
    private val preferIds: (Int) -> List<String> = { emptyList() },
    /** 开局要先用的并行工具(用户明说同时在几个 App 里办,见 [ai.xianhuang.agent.core.tool.ToolDispatcher.parallelPending]);没有为 null。 */
    private val parallelTool: () -> String? = { null },
) {
    /** 正在哪一段(1 起);还没进过任何一段的 App 时为 1(开局按第 1 段准备)。 */
    var current = 1
        private set
    private val visited = mutableSetOf(1)
    private val done = LinkedHashMap<Int, SegmentDone>()
    /** 历史里这一段的路书参考那条消息(换段时按身份撤掉)。 */
    private var reference: Message? = null

    val total get() = segments.size
    val outcomes: Map<Int, Boolean> get() = done.mapValues { it.value.ok }
    fun segment(n: Int) = segments.getOrNull(n - 1)
    fun clauseFor(pkg: String): String? = TaskSegments.of(segments, pkg)?.clause

    fun progress(): RunProgress.Segment = segment(current)!!.let { RunProgress.Segment(current, total, it.display) }

    /** 开局:分段说明 + 第 1 段的路书(没回放过才给;回放由调用方先按 [first] 做)。返回给了路书参考没有。 */
    suspend fun start(history: MutableList<Message>, replayed: Boolean): Boolean {
        // 用户明说同时在这几个 App 里办:段计划只是兜底,先用并行工具(0.7.2.2 q06ib3:段计划写着「一段一个 App 按顺序」,模型就串着跑了)
        history += ctx.notice("segment_plan", Feedback.format("segment_plan",
            "segments" to segments.joinToString("\n") { "${it.index}. ${it.display}: ${it.clause}" }))
        parallelTool()?.let { history += ctx.notice("segment_plan_parallel", Feedback.format("segment_plan_parallel", "tool" to it)) }
        emit(RunEvent.State(clock(), "task_segments", RunEvent.clip(segments.joinToString(" | ") { "${it.index}:${it.app}:${it.clause}" })))
        emit(RunEvent.State(clock(), RouteRecorder.SEGMENT_EVENT, "n=1 pkg=${segments[0].packages.first()} replay=$replayed start"))
        return if (replayed) false else swapReference(history, 1)
    }

    /** 第 1 段:回放和开局直达只看这一段。 */
    val first: TaskSegment get() = segments[0]

    /** 这一次切过来做了什么(给 [afterRules] 用)。 */
    data class Entered(val n: Int, val pkg: String, val replayed: Boolean)

    /**
     * 每步动作之后、规则引擎之前调:[pkg] 是此刻前台 App。到了还没进过的一段就交接(收结果、撤参考、缩旧屏、回放),
     * 返回交接的那一段;没换段为 null,什么都不做。
     */
    suspend fun enter(pkg: String?, history: MutableList<Message>, executor: ActionExecutor, track: StepTrack): Entered? {
        val seg = TaskSegments.of(segments, pkg) ?: return null
        if (seg.index in visited) { current = seg.index; return null }
        visited += seg.index
        current = seg.index
        // 撤掉上一段的参考
        // (运行时状态可能接在那条消息末尾,消息已被复制过:按「是路书参考」认;路书参考只有这一段的那一条)
        if (reference != null) history.removeAll { ContextBuilder.kindOf(it) == ContextKind.Lushu }
        reference = null
        // 之前的屏只留摘要(最新那一屏照旧原样):上一段的点击过程不再整屏发。
        // 但前面有段还没写结果时先不缩:模型切 App 前常忘写 <segment_done>,要让它照着读过的屏补上
        // (真机 aw-S1/S3:屏先缩掉了,模型读不到高德的用时,只好写 ok="no",整件事停下)
        if (earlierAllDone(seg.index)) {
            val kept = ScreenDigest.elideBefore(history, history.lastIndex.coerceAtLeast(0), tools)
            if (kept !== history) { history.clear(); history.addAll(kept) }
        }
        history += ctx.notice("segment_start", Feedback.format("segment_start", "n" to seg.index, "total" to total, "app" to seg.display,
            "clause" to seg.clause, "carry" to carry()))
        val replayed = replayOn && replay != null && try {
            replay.run(seg.clause, history, executor, ctx, track, seg.packages) != null
        } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
        return Entered(seg.index, pkg!!, replayed)
    }

    /** 规则引擎接手之后:没回放过就换上这一段的路书参考,记一条交接事件。 */
    suspend fun afterRules(e: Entered, history: MutableList<Message>, ruled: Boolean) {
        val ref = if (e.replayed) false else swapReference(history, e.n)
        emit(RunEvent.State(clock(), RouteRecorder.SEGMENT_EVENT, "n=${e.n} pkg=${e.pkg} replay=${e.replayed} rules=$ruled lushu=$ref"))
    }

    /** 第 [n] 段之前进过的段都写了结果。 */
    private fun earlierAllDone(n: Int) = (1 until n).filter { it in visited }.all { it in done }

    /** 各段工具结果里读到的关键值(单号、取件码……),段号 → 原文,按先后去重。 */
    private val keyValues = LinkedHashMap<Int, LinkedHashSet<String>>()

    /**
     * 修法 C 第 5 项(r2 M4-06):这一步的工具结果原文。里面带标签的关键值(订单号、快递单号、取件码……)记在当前段下,
     * 换段时和段结果一起带过去:模型写的一句结果里漏了单号或抄错一位,下一段还有代码记下的原值可对。
     */
    fun noteResult(text: String) {
        val found = keyValuesIn(text)
        if (found.isEmpty()) return
        val set = keyValues.getOrPut(current) { LinkedHashSet() }
        for (v in found) if (set.size < MAX_KEY_VALUES) set += v
    }

    /** 之前几段(进过的)的结果;没写结果的那段说一句「没有结果」,让模型先补上。 */
    private fun carry(): String {
        val lines = (1 until current).filter { it in visited }.mapNotNull { n ->
            val s = segment(n) ?: return@mapNotNull null
            val keys = keyValues[n]?.takeIf { it.isNotEmpty() }?.joinToString("; ", " [values read there: ", "]").orEmpty()
            done[n]?.let { "- ${s.index}. ${s.display}: ${if (it.ok) "" else "NOT DONE: "}${it.result}$keys" }
                ?: Feedback.format("segment_no_result", "n" to n, "app" to s.display, "keys" to keys)
        }
        return if (lines.isEmpty()) "" else Feedback.format("segment_carry", "results" to lines.joinToString("\n"))
    }

    private suspend fun swapReference(history: MutableList<Message>, n: Int): Boolean {
        val rb = lushu ?: return false
        val seg = segment(n) ?: return false
        val pick = try {
            rb.prepareSegment(n, seg.clause, seg.packages, authorizedMemory(), preferIds(n))
        } catch (e: CancellationException) { throw e } catch (e: Exception) { null } ?: return false
        val m = ctx.lushu(pick.text)
        history += m
        reference = m
        emit(RunEvent.State(clock(), "lushu_used", pick.book.id))
        return true
    }

    /** 收下模型写的段结果;同一段写多次以最后一次为准。 */
    fun noteDone(blocks: List<SegmentDone>) {
        for (b in blocks) {
            if (segment(b.n) == null) continue
            done[b.n] = b
            lushu?.segmentOutcome(b.n, b.ok)
            emit(RunEvent.State(clock(), "segment_done", RunEvent.clip("n=${b.n} ok=${b.ok} ${b.result}")))
        }
    }

    /** 有一段(不是最后一段)办不成:停下交给用户的那段说明;没有为 null。 */
    fun failed(): String? {
        val f = done.values.firstOrNull { !it.ok && it.n < total } ?: return null
        val s = segment(f.n)!!
        val text = Feedback.format("segment_failed_closeout", "n" to f.n, "app" to s.display, "result" to f.result.ifEmpty { "-" },
            "sent" to if (sentSomething()) Feedback["segment_failed_sent"] else "", "progress" to "")
        // 试用规则 M6-13(TM-5):写死的收尾说明(要模型照此交还);降档时只留第一行事实(哪段、哪个 App、为什么没办成),照样停在这里
        return if (Rules.fires("copy.handback_texts", true)) text else text.lineSequence().first()
    }

    companion object {
        const val MAX_KEY_VALUES = 5
        private val KEY_VALUE = Regex(
            "(订单号|订单编号|运单号|快递单号|物流单号|取件码|取餐码|车次|座位号|预订号|确认号|(?i:order\\s*(?:id|no\\.?|number)|tracking\\s*(?:no\\.?|number)))" +
                "[\\s\"'“”「」]*[:：]?[\\s\"'“”「」]*([A-Za-z0-9][A-Za-z0-9-]{2,39})",
        )

        /** 文字里带标签的关键值,写成「标签 值」;没有为空。 */
        internal fun keyValuesIn(text: String): List<String> =
            KEY_VALUE.findAll(text).map { "${it.groupValues[1]} ${it.groupValues[2]}" }.distinct().toList()
    }
}
