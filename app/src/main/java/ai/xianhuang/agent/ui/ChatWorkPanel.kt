package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.agent.Conversation
import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.core.record.merged
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.i18n.trPlural
import ai.xianhuang.agent.task.SteerNote
import ai.xianhuang.agent.task.SteerState

/**
 * 对话页顶部固定的「工作进度」区:标题栏下面、不随对话流滚动,只放这个对话最新一轮的工作过程
 * (进度行、最近几步、途中说明、插话去向、「查看过程」)。对话流里只留用户的话和晃儿给用户的话、问答与要你处理的卡片、结果。
 * 这里是纯逻辑(显示不显示、收起那一行写什么、正文与顶部区各放哪些条目),单测直接测;画法在 ChatScreen.kt 的 WorkPanel。
 */
object WorkPanel {
    private val ITEM_KEY = Regex("""^[tuqpdrvbfaim](\d+)(?:-|$)""")

    /** 对话流里一项属于第几轮:各项的 key 都以「类型字母 + 轮次」开头(u3、r3、q3-1、a3-…);不属于任何一轮的(空态、卡片)为 null。 */
    fun exchangeOf(key: Any?): Int? = (key as? String)?.let { ITEM_KEY.find(it)?.groupValues?.get(1)?.toIntOrNull() }

    /**
     * 顶部「工作进度」区跟哪一轮。对话长、有好几个话题时,往上翻到哪一轮就显示哪一轮的过程,不总是最新一轮。
     * [visibleKeys] 是标题区下面露出来的各项(从上往下);跟着底部([atTail])或看不出来时用最新一轮 [lastIndex]。
     * 取露出来的第一项所在的那一轮:用户读的是这一轮的话题。
     */
    fun focusedIndex(visibleKeys: List<Any?>, lastIndex: Int, atTail: Boolean): Int {
        if (lastIndex < 0) return lastIndex
        if (atTail) return lastIndex
        return visibleKeys.firstNotNullOfOrNull(::exchangeOf)?.coerceIn(0, lastIndex) ?: lastIndex
    }

    /**
     * 顶部区显示的那一个「运行过程」(0.6.14):[root] 是用户发起的那一轮,[members] 是它和并进它的跟进各轮,
     * [shown] 是拿来画状态的那一轮(有一轮在跑时是在跑的那一轮,否则是最后一轮——结局写的是最近的进展),
     * [records] 是这一组全部的运行记录(合成小结用),[openRunId] 是「查看过程」打开的那条(第一轮的,运行过程页再并上其余各段)。
     */
    data class Group(val root: Int, val members: List<Int>, val shown: Exchange, val records: List<String>, val openRunId: String?)

    /**
     * 第 [index] 轮所在的那一组;没有这一轮为 null。[topicStarts] 是这个对话各话题开始的轮次(见 [RunGroups]),
     * 给了就把同一个任务里用户接着说的各轮也并进来;[found] 是读到的运行小结(在跑时前面几轮的步数、用时按它接上)。
     */
    fun group(exchanges: List<Exchange>, index: Int, topicStarts: List<Int>? = null, found: Map<String, RunMetrics> = emptyMap(), owners: List<Int>? = null,
        /** 「从断点继续：」前缀:续跑那一轮的「你说」写最近那件事(见 [ResumeAsks.said]);不给时写原话。 */
        resumePrefix: String = ""): Group? {
        if (index !in exchanges.indices) return null
        val root = RunGroups.rootIndex(exchanges, index, topicStarts, owners)
        val members = RunGroups.members(exchanges, root, topicStarts, owners)
        val live = members.lastOrNull { exchanges[it].status.active }
        val shownAt = live ?: members.last()
        val shown = exchanges[shownAt]
        val records = RunGroups.recordIds(exchanges, root, topicStarts, owners)
        // 只有一轮时照旧画它自己(运行编号也是它的);并了跟进时,收起那一行写这一组合起来的
        val ex = if (members.size == 1 && exchanges[root].stageRuns.isEmpty()) shown
            else combined(exchanges, members.filter { it <= shownAt }, found, resumePrefix).copy(runId = shown.runId ?: records.firstOrNull())
        return Group(root, members, ex, records, records.firstOrNull() ?: ex.runId)
    }

    /**
     * 一组里几轮合成吊顶上画的那一份(0.6.16.1):状态是最后一轮的;步骤接着往下编号(和运行过程页并段时一样,前一轮的最大步号往后接),
     * 途中说明、插话去向连成一份;后面每一轮用户说的那句作为「你说 · 已加入当前任务」接在它开始的地方。
     * 在跑时开始时刻往前挪前面几轮用过的时间,吊顶上的用时就是这个任务合起来的,不从 0 重新数。
     * 只有一轮时原样返回。
     */
    fun combined(exchanges: List<Exchange>, members: List<Int>, found: Map<String, RunMetrics> = emptyMap(), resumePrefix: String = ""): Exchange {
        val parts = members.mapNotNull { exchanges.getOrNull(it) }
        if (parts.size <= 1) return parts.firstOrNull() ?: exchanges[members.first()]
        val last = parts.last()
        var base = 0
        var spent = 0L
        val bases = IntArray(parts.size)
        val narrations = mutableListOf<String>()
        val narrationTimes = mutableListOf<Long>()
        val steers = mutableListOf<SteerNote>()
        val replies = mutableListOf<ai.xianhuang.agent.task.BodyReply>()
        parts.forEachIndexed { i, p ->
            val m = p.runId?.let(found::get)
            bases[i] = base
            // 后面几轮:用户这一句是接着当前任务说的
            if (i > 0 && !p.system && p.goal.isNotBlank())
                steers += SteerNote("turn-goal-${members[i]}", ResumeAsks.said(exchanges, members[i], resumePrefix) ?: p.goal, SteerState.Joined, at = p.startedAt)
            narrations += p.narrations
            narrationTimes += p.narrations.indices.map { p.narrationTimes.getOrElse(it) { 0L } }
            steers += p.steers
            replies += p.replies
            if (p !== last) {
                // 历史各轮没有界面跟到的步骤:按运行小结里的最大步号接(和运行过程页并段时一样)
                base += stepCount(p).takeIf { it > 0 } ?: m?.steps?.takeIf { it > 0 } ?: m?.displaySteps ?: 0
                spent += m?.totalMs ?: p.elapsedMs ?: (p.endedAt - p.startedAt).takeIf { p.startedAt > 0 && p.endedAt > p.startedAt } ?: 0L
            }
        }
        val (steps, actions, activities) = mergedSteps(parts, bases)
        val lastSteps = stepCount(last)
        val ended = !last.status.active
        return last.copy(
            steps = steps, stepActions = actions, activities = activities,
            narrations = narrations, narrationTimes = narrationTimes, steers = steers, replies = replies,
            lastStep = if (lastSteps > 0) base + lastSteps else base,
            startedAt = if (!ended && last.startedAt > 0) last.startedAt - spent else last.startedAt,
            elapsedMs = if (ended) last.elapsedMs?.let { it + spent } else last.elapsedMs,
            line = last.line,
            // 估的是这一轮的总数;吊顶写的是合起来的,前面几轮的步数和用时加上
            eta = last.eta?.let { e -> e.copy(shown = e.shown?.let { ai.xianhuang.agent.core.eta.EtaShown.plus(it, base, spent) }) },
        )
    }

    /**
     * 几轮的步骤、动作、做过的事接着编号连成一份。吊顶每次重组(在跑时模型每写一个字)都会合一遍,
     * 几百步时每次都是 O(步数) 的新列表、吊顶跟着整块重算;各轮的这三样和起始编号都没变时给上一次那一份(0.7.0.1)。
     */
    internal fun mergedSteps(parts: List<Exchange>, bases: IntArray): Triple<List<StepRow>, Map<Int, List<StepAction>>, List<RunEvent.Activity>> {
        val key = parts.mapIndexed { i, p -> MergeKey(p.steps, p.stepActions, p.activities, bases[i]) }
        synchronized(this) { mergedLast?.takeIf { it.first == key }?.let { return it.second } }
        val steps = mutableListOf<StepRow>()
        val actions = mutableMapOf<Int, List<StepAction>>()
        val activities = mutableListOf<RunEvent.Activity>()
        parts.forEachIndexed { i, p ->
            val b = bases[i]
            steps += p.steps.map { it.copy(step = b + it.step) }
            p.stepActions.forEach { (k, v) -> actions[b + k] = v }
            activities += p.activities.map { it.copy(step = b + it.step) }
        }
        val built = Triple<List<StepRow>, Map<Int, List<StepAction>>, List<RunEvent.Activity>>(steps, actions, activities)
        synchronized(this) { mergedLast = key to built }
        return built
    }

    /** 按身份比的一轮输入:同一份列表就是没变(界面层的列表一旦给出不再改)。 */
    private class MergeKey(val steps: List<StepRow>, val actions: Map<Int, List<StepAction>>, val activities: List<RunEvent.Activity>, val base: Int) {
        override fun equals(other: Any?) = other is MergeKey && steps === other.steps && actions === other.actions &&
            activities === other.activities && base == other.base
        override fun hashCode() = System.identityHashCode(steps) * 31 + base
    }

    private var mergedLast: Pair<List<MergeKey>, Triple<List<StepRow>, Map<Int, List<StepAction>>, List<RunEvent.Activity>>>? = null

    /** 吊顶里「看全部」时最多画这么多行;更早的收成「前面还有 n 步」,完整的在「查看过程」(0.7.0.1 长任务卡顿)。 */
    const val MAX_DRAWN_LINES = 100

    /**
     * 吊顶内容区前面收起几行:在跑时只露最近 [ChatCopy.VISIBLE_STEPS] 行;点开「看全部」([all])也只画最近 [MAX_DRAWN_LINES] 行——
     * 内容区不是懒加载的列表,几百步全画出来每次重组、量高都是几百行,整页跟着卡。
     */
    fun hiddenLines(size: Int, all: Boolean): Int = (size - if (all) MAX_DRAWN_LINES else ChatCopy.VISIBLE_STEPS).coerceAtLeast(0)

    /**
     * 吊顶内容区一开始是不是「看全部」:一律 false(0.7.2.1 起已结束的和在跑的一样,只露最近 [ChatCopy.VISIBLE_STEPS] 行,
     * 可点「显示全部」;原实验开关「已结束任务的过程卡只显示最近 5 步」删掉,旧偏好值不迁移)。[live] 留着只为调用处可读。
     */
    @Suppress("UNUSED_PARAMETER")
    fun startsShowingAll(live: Boolean): Boolean = false

    /** 展开块最多能露的过程行数下限(0.7.2.1 验收:看全部时至少能浏览 8 行,横屏也一样)。 */
    const val BODY_MIN_ROWS = 8
    /** 展开块的 dp 上限:竖屏大屏也不盖过这么高。 */
    const val BODY_MAX_DP = 420
    /** 一行过程(正文行高 20sp + 行间 6dp)。 */
    private const val ROW_SP = 20f
    private const val ROW_GAP_DP = 6f
    /** 行以外的固定高度:上下留白 14+14、标题行 20sp、标题行下 8dp。 */
    private const val BODY_CHROME_DP = 36f
    private const val BODY_CHROME_SP = 20f

    /**
     * 展开块(标题行以下)的最高高度,单位 dp:min(屏高 × 0.5, [BODY_MAX_DP]),再抬到至少能放下 [BODY_MIN_ROWS] 行。
     * 0.7.2.1 前是屏高 1/4(至少 120dp),横屏只剩 3 行多,看全部基本没法浏览。[fontScale] 是系统字号倍率,大字时下限跟着抬。
     */
    fun bodyMaxHeightDp(screenHeightDp: Int, fontScale: Float = 1f): Int {
        val minRows = BODY_CHROME_DP + BODY_CHROME_SP * fontScale + BODY_MIN_ROWS * (ROW_SP * fontScale + ROW_GAP_DP)
        val byScreen = minOf(screenHeightDp * 0.5f, BODY_MAX_DP.toFloat())
        return kotlin.math.ceil(maxOf(byScreen, minRows)).toInt()
    }

    /** 结束的一轮展开时从运行记录里补的步数:取最近这么多步(吊顶里默认只露最近 [ChatCopy.VISIBLE_STEPS] 步,其余点「更早」看)。 */
    const val RECORDED_KEEP = 20

    /**
     * 结束的一轮界面没跟到步骤时(对话重新读过,[ChatViewModel.fromTurn] 里步骤是空的),按运行记录补最近几步(0.7.0.1)。
     * [records] 是这一组各段的记录读出的时间线步骤,按先后排;各段步号接着往下编,和「运行过程」页一样。没有记录时为空。
     */
    fun recordedRows(records: List<List<TimelineStep>>, keep: Int = RECORDED_KEEP): List<StepRow> {
        var base = 0
        val all = records.flatMap { rows ->
            val b = base
            base += rows.maxOfOrNull { it.step } ?: 0
            rows.map { r -> StepRow(b + r.step, r.title, "", StepState.Ok, reason = r.said) }
        }
        return all.takeLast(keep)
    }

    /** 吊顶要不要去运行记录补步骤:这一轮结束了、界面没跟到任何一步、有运行记录。 */
    fun needsRecordedSteps(ex: Exchange): Boolean = !ex.status.active && ex.steps.isEmpty() && ex.recordedRun != null

    /** 几段的小结合成一个([ai.xianhuang.agent.core.record.merged]);一段都没读到为 null。 */
    fun metrics(records: List<String>, found: Map<String, RunMetrics>): RunMetrics? =
        // 读到几段合几段:被清理掉的旧记录读不回来,不能因此让整组没有小结;晚到的一段随后补齐
        RunMetrics.merged(records.mapNotNull(found::get))

    /** 几轮的点数加起来;都没有为 null。 */
    fun sum(points: List<Double?>): Double? = points.filterNotNull().takeIf { it.isNotEmpty() }?.sum()

    /**
     * 吊顶上这一组的点数([turnPoints] 是各轮的):已经结束的各轮加起来。在跑的那一轮还没算完不计,
     * 所以同一个任务接着做时,前面几轮的点数留在吊顶上、不清零,这一轮结束后再加上(0.6.16.1)。都没有为 null。
     */
    fun groupPoints(members: List<Int>, turnPoints: List<Double?>?, exchanges: List<Exchange>): Double? =
        sum(members.filter { exchanges.getOrNull(it)?.status?.active == false }.map { turnPoints?.getOrNull(it) })

    enum class Mode {
        /** 在跑、等你处理、排队:默认展开。 */
        Live,
        /** 结束了:收成一行「做了 N 步 · 用时 · 点数」,点开还能看过程和「查看过程」;一直留着,下一轮开始时换成新的一轮。 */
        Ended,
    }

    /**
     * 最新一轮此刻该不该在顶部显示、以什么样子;不显示为 null。
     * 在跑(含等你处理、排队)时一定显示;结束了的,只要这一轮有过程可说(做过步骤或有运行记录)就一直留着。
     */
    fun mode(last: Exchange?): Mode? {
        last ?: return null
        if (last.status.active) return Mode.Live
        if (last.steps.isEmpty() && last.runId == null) return null
        return Mode.Ended
    }

    /**
     * 收起时那一行。在跑:「正在比价 · 第 32 步」,有估算时「正在比价 · 第 32 步，估计共 40 步」(用时每秒变,只画不进无障碍,见 [ElapsedClock]);
     * 结束:和「运行过程」页同一口径的步数和用时([stepsSummary],读到小结 [metrics] 就以它为准),后面接这一轮的用量 [usage]。
     */
    /** 第 [index] 轮属于哪个话题:取开始轮次不超过它的最后一个话题的标题(和历史记录里列的同一个名字);没有为 null。 */
    fun topicTitle(topics: List<ai.xianhuang.agent.chat.Topic>, index: Int, owners: List<Int>? = null): String? {
        // 回到旧话题的那几轮(0.7.2.3)按记下的归属取标题
        val owner = owners?.getOrNull(index)?.let { s -> topics.firstOrNull { it.start == s } }
        return (owner ?: topics.filter { it.start <= index }.maxByOrNull { it.start })?.title?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** 在跑时任务名拿不到话题名时,取这一轮用户原话([ChatCopy.plainTitle])的前这么多个字。 */
    const val GOAL_HEAD = 12
    private const val TRAILING_PUNCT = "，,。.、；;：:！!？?…～~—-"

    /** 这一轮用户原话的前 [max] 个字(按码点截,不把 emoji 截成半个);没有字为 null。 */
    fun goalHead(goal: String, max: Int = GOAL_HEAD): String? {
        val plain = ChatCopy.plainTitle(goal)
        if (plain.isBlank()) return null
        var end = 0
        var taken = 0
        while (end < plain.length && taken < max) { end += Character.charCount(plain.codePointAt(end)); taken++ }
        // 截在标点后面时去掉末尾的标点(「去中山公园，」→「去中山公园」)
        return plain.substring(0, end).trim().trimEnd { it in TRAILING_PUNCT }.trim().takeIf { it.isNotEmpty() }
    }

    /**
     * 顶部区那一行开头的任务名(XH1-002):在跑时也写,看得出是哪个任务。
     * 先用历史记录里的话题名([topicTitle]);在跑时拿不到就用这一轮原话的前 [GOAL_HEAD] 个字;已结束的只用话题名(和以前一样)。
     */
    fun headTitle(mode: Mode?, topics: List<ai.xianhuang.agent.chat.Topic>?, index: Int, goal: String, owners: List<Int>? = null): String? {
        val topic = topics?.let { topicTitle(it, index, owners) }
        return when (mode) {
            Mode.Live -> topic ?: goalHead(goal)
            Mode.Ended -> topic
            null -> null
        }
    }

    /**
     * 新一轮开始(轮数变多、最后一轮在跑)时把列表停到这一轮的用户消息:滚到底后,这条消息的顶边([userTop],
     * 和 LazyList 的 offset 同一套坐标)要是被顶出了内容区上沿([contentTop]),往回滚这么多(负数);不用动为 0。
     */
    fun roundStartShift(userTop: Int?, contentTop: Int): Int = if (userTop != null && userTop < contentTop) userTop - contentTop else 0

    /** 轮数从 [before] 变成 [now] 且最后一轮在跑:新一轮开始了。[before] 小于 0 表示还没记过(刚进页面),不算。 */
    fun newRoundStarted(before: Int, now: Int, lastActive: Boolean): Boolean = before >= 0 && now > before && lastActive

    fun summary(ex: Exchange, mode: Mode, metrics: RunMetrics? = null, usage: String? = null, title: String? = null): String = when (mode) {
        // 在跑:任务名 · 进展 · 第几步,如「叫车比价 · 点终点输入框 · 第 5 步」
        Mode.Live -> listOfNotNull(title, ChatCopy.progressLine(ex) + stepCount(ex).takeIf { it > 0 }?.let { " · " + EtaCopy.spoken(it, ex.eta) }.orEmpty())
            .joinToString(" · ")
        // 已有结果:先写任务名(复用历史记录里的话题名),再是步数、用时、点数
        Mode.Ended -> (listOfNotNull(title) + listOfNotNull(
            stepsSummary(ex, metrics).takeIf { hasStepsSummary(ex, metrics) },
            usage,
        ).ifEmpty { listOf(endedWord(ex.status)) }).joinToString(" · ")
    }

    /**
     * 过程展开那一块的粗体首行(定稿「● 正在处理 · 第 4 步」):在跑时是此刻进展 + 第几步;
     * 结束后是「已完成 / 没做完 / 已停止」加做了几步,任务名、用时和点数留在上面那一条里。
     */
    fun processHead(ex: Exchange, mode: Mode): String = when (mode) {
        // 定稿写「正在处理 · 第 4 步」:此刻那句进展已经是下面列表的最后一行(主色),首行不再重复;停下来等你时写「已暂停」
        Mode.Live -> tr(if (ChatCopy.paused(ex.status)) R.string.chat_paused else if (ex.stopping) R.string.task_stopping else R.string.chat_working) +
            stepCount(ex).takeIf { it > 0 }?.let { " · " + tr(R.string.chat_work_step, it) }.orEmpty()
        Mode.Ended -> endedWord(ex.status)
    }

    /**
     * 吊顶标题栏的「步数 · 用时」(定稿「34 步 · 15分0秒」;在跑时有估算的用 [stripHeads]):结束了以运行小结 [metrics] 为准(和运行过程页同一口径),
     * 在跑时步数是界面跟到的、用时是 [elapsedMs](取整到秒,不跳小数);两样都没有为 null。
     * 在跑时读屏用的那份不传 [elapsedMs]:用时每秒变,进无障碍会让界面永远不空闲(见 [ElapsedClock])。
     */
    fun stats(ex: Exchange, mode: Mode, metrics: RunMetrics? = null, elapsedMs: Long? = null): String? {
        val ended = mode == Mode.Ended
        val steps = if (ended) doneSteps(ex, metrics) else stepCount(ex)
        val time = if (ended) metrics?.totalMs ?: ex.elapsedMs else elapsedMs?.let { it / 1000 * 1000 }
        return listOfNotNull(
            steps.takeIf { it > 0 }?.let { trPlural(R.plurals.chat_steps_n, it) },
            time?.let(RunMetricsCopy::duration),
        ).joinToString(" · ").ifEmpty { null }
    }

    /**
     * 吊顶标题栏左边那一段(定稿 5a96a255:收起、展开都是「34 步 · 15分 0秒」,不写任务名——任务名只进读屏那一句 [summary])。
     * 步数用时都没有时写进展词([processHead]),不留空行。
     */
    fun stripHead(ex: Exchange, mode: Mode, stats: String?): String = stats ?: processHead(ex, mode)

    /**
     * 吊顶标题栏左边那一段此刻的几种写法,从长到短,画的时候取头一种放得下的(0.7.3.20):在跑、有估算时
     * 「第 3 步/约 8 步 · 25 秒/约 1 分钟」([EtaCopy.head]);没有估算(聊天、讲解)和结束了的照旧只有 [stripHead] 一种。
     */
    fun stripHeads(ex: Exchange, mode: Mode, metrics: RunMetrics? = null, elapsedMs: Long? = null): List<String> =
        shownEta(ex, mode)?.let { EtaCopy.head(stepCount(ex), elapsedMs, it) }
            ?: listOf(stripHead(ex, mode, stats(ex, mode, metrics, elapsedMs)))

    /** 这一行此刻要写的估算;结束了的、不写估算的为 null。 */
    fun shownEta(ex: Exchange, mode: Mode): ai.xianhuang.agent.core.eta.EtaView? = ex.eta?.takeIf { mode == Mode.Live }

    /**
     * 吊顶的步数(0.6.16):取最大步号,不是步骤列表的行数。列表里一步可能有几行(几个动作),连着看同一处会合成一行,
     * 核对结果这类没有动作记录的步不出行——按行数数会和下面列到的「第 N 步」、运行过程页的「共 N 步」对不上。
     */
    fun stepCount(ex: Exchange): Int =
        maxOf(ex.lastStep, ex.steps.maxOfOrNull { it.step } ?: 0, ex.activities.maxOfOrNull { it.step } ?: 0)

    /**
     * 一轮结束后给用户看的「做了几步」(0.7.1 统一口径):有运行小结按「运行过程」页列出的步数([RunMetrics.displaySteps]),
     * 没有才用界面跟到的最大步号([stepCount])。吊顶「做了 N 步」、收起那一行、「从断点继续」的「上次做到第 N 步」都用这一个,
     * 不再一处按小结、一处按最大步号(停止时正在做、没列进过程的那一步会让后者多 1,r5-chat 34-resumed「做了 5 步 / 第 6 步」)。
     */
    fun doneSteps(ex: Exchange, metrics: RunMetrics? = null): Int = metrics?.displaySteps ?: stepCount(ex)

    /** 吊顶标题栏中间的用量「消耗 111 点」;没有用量为 null。 */
    fun usageLabel(usage: String?): String? = usage?.takeIf { it.isNotBlank() }?.let { tr(R.string.chat_work_usage, it) }

    /** 吊顶内容区的一行:途中说明、插话去向、做过的一步(都按时间排,最新的在最下面)。 */
    sealed interface Line {
        val at: Long
        data class Said(val text: String, override val at: Long) : Line
        data class Steer(val note: ProcessNote) : Line { override val at get() = note.at }
        /** [index] 是这一步在 [Exchange.steps] 里的下标(点开看动作用)。 */
        data class Step(val index: Int, val row: StepRow) : Line { override val at get() = row.at }
    }

    /** 一步在吊顶里的短说法:优先工具记下的短标题([StepRow.title],如「看了支付宝」),没有才用模型写的用意;不另外调模型。 */
    fun stepLabel(row: StepRow): String = row.title.ifBlank { row.reason }

    /**
     * 吊顶内容区逐行列出的条目(定稿:较早的次要色、最新一条主色)。途中说明、插话和步骤按时间合在一起;
     * 旧记录里步骤没有时刻(为 0)时排不出先后,照以前的摆法:说明在前、步骤在后。
     */
    fun lines(ex: Exchange): List<Line> {
        val said: List<Line> = feed(ex).map { f ->
            when (f) {
                is Feed.Said -> Line.Said(f.text, f.at)
                is Feed.Steer -> Line.Steer(f.note)
            }
        }
        val steps: List<Line> = ex.steps.mapIndexed { i, r -> Line.Step(i, r) }
        val all = said + steps
        return if (all.all { it.at > 0 }) all.sortedBy { it.at } else all
    }

    /**
     * 对话页顶栏头像下面那一行在最后一轮已经结束时写什么(定稿:头像下面是状态,不是对话合计点数):
     * 「已完成 / 没有完成 / 已停止」,配灰点;最后一轮还在跑(交给 [ChatCopy.subtitle])或没有轮次时为 null。
     */
    fun endedTitleStatus(last: Exchange?): Pair<String, ChatCopy.Tone>? =
        last?.takeIf { !it.status.active }?.let { endedWord(it.status) to ChatCopy.Tone.Done }

    private fun endedWord(status: ExchangeStatus): String = when (status) {
        is ExchangeStatus.Failed -> tr(R.string.chat_not_done)
        is ExchangeStatus.Elsewhere -> status.line
        // 决策卡上点了「暂停」的:吊顶、顶栏写「已暂停」,不写已停止 / 没做完(0.7.1.2)
        is ExchangeStatus.Cancelled -> if (status.paused) tr(R.string.chat_paused) else tr(R.string.chat_stopped).trimEnd('。', '.')
        // 0732 修法 E1:按判定写,不一律「已完成」
        is ExchangeStatus.Done -> when (status.verdict) {
            Verdict.Checking -> tr(R.string.chat_verdict_checking)
            Verdict.Unconfirmed -> tr(R.string.chat_verdict_unconfirmed)
            Verdict.NotDone -> tr(R.string.chat_not_done)
            Verdict.ExternalSource -> VerdictView.externalSourceLine(status.judged) ?: tr(R.string.chat_work_done)
            Verdict.UserStopped -> tr(R.string.chat_verdict_user_stopped)
            else -> tr(R.string.chat_work_done)
        }
        else -> tr(R.string.chat_work_done)
    }

    /**
     * 正文里这一轮按时间排的条目:途中说明([TimelineEntry.Narration])不进正文,搬到顶部区;
     * 插话(用户气泡)、问答卡片、给用户的回复留在正文。
     */
    fun bodyEntries(ex: Exchange, steers: List<ai.xianhuang.agent.task.SteerNote>): List<TimelineEntry> =
        ChatTimeline.entries(ex, narrations = emptyList(), steers = steers)

    /** 顶部区里的一条过程:途中说明(淡色一句话)或用户插话的去向摘要。 */
    sealed interface Feed {
        val at: Long
        data class Said(val text: String, override val at: Long) : Feed
        data class Steer(val note: ProcessNote) : Feed { override val at get() = note.at }
    }

    /**
     * 顶部区的过程条目,按时间正序(最新的在最下面,和步骤一样)。
     * 问答不在这里:它们是正文里的问答卡片。「运行过程」详情页仍是最新的在上,不归这里管。
     */
    fun feed(ex: Exchange): List<Feed> {
        // 首行只写「正在处理 · 第 N 步」,此刻那句进展就是这里的最后一行,不再去掉
        return ChatTimeline.entries(ex, narrations = ex.narrations).mapNotNull { e ->
            when (e) {
                is TimelineEntry.Narration -> Feed.Said(e.text, e.at)
                is TimelineEntry.Steer -> Feed.Steer(
                    ProcessNote(
                        tr(R.string.chat_work_you_said) + (steerLabel(e.note.state)?.let { " · $it" } ?: ""),
                        ChatCopy.plainTitle(e.note.text).ifEmpty { e.note.text }, e.at,
                    ),
                )
                is TimelineEntry.Ask, is TimelineEntry.Reply -> null
            }
        }
    }
}

/**
 * 长按的是哪一轮的回答(`r<轮次>`,含停止后补的交代)、那一轮已经结束且有运行记录时,给出它的运行编号:
 * 长按菜单据此多一个「查看这一轮的过程」。过程不再排在正文里,历史各轮从这里进。
 */
internal fun processRunOf(exchanges: List<Exchange>, key: String, topicStarts: List<Int>? = null, owners: List<Int>? = null): String? {
    if (!key.startsWith("r")) return null
    val index = key.removePrefix("r").toIntOrNull() ?: return null
    val ex = exchanges.getOrNull(index) ?: return null
    if (ex.status.active || ex.runId == null) return null
    // 跟进、接着说的那一轮长按:打开它并进的那一组(运行过程页从第一轮起把各段并上)
    return RunGroups.recordIds(exchanges, RunGroups.rootIndex(exchanges, index, topicStarts, owners), topicStarts, owners).firstOrNull() ?: ex.runId
}

/** 这一轮还没结束(在跑、等你处理、排队、等解锁)。 */
internal val ExchangeStatus.active: Boolean
    get() = this !is ExchangeStatus.Done && this !is ExchangeStatus.Failed && this !is ExchangeStatus.Cancelled && this !is ExchangeStatus.Elsewhere

/**
 * 「从断点继续」发出去的那句话:只发「从断点继续：原话」(0.7.1.2 问题 6,安全项)。
 * 以前(0.7.0.3)在后面拼「上次做到第 N 步：晃儿最后一句旁白」,旁白是晃儿自己写的,续跑后被当成了要求
 * (0.7.1.1 淘宝:写出「必须用之前允许的免密支付直接扣款」),界面是中文时还可能是英文旁白。
 * 上次做到哪儿、卡片上答过什么,由 core 的 ResumeCarry 从这件事的各轮记录里分来源交给模型(要求 / 操作记录 / 只对当次有效的卡片回答)。
 * 原话本身就是一句「从断点继续:…」(连着续了几次)时只取最里面的原话,不叠前缀、不带旧版本拼的进展行。
 */
/**
 * 决策卡上点「暂停」停下的那一轮(0.7.1.2)的断点:停在第几步([step],同吊顶口径;不知道为 0)、等的是哪一问([question])。
 * 断点续跑卡据此写明;不是暂停停下的为 null。纯逻辑。
 */
internal data class PausedCheckpoint(val step: Int, val question: String?) {
    companion object {
        fun of(ex: Exchange): PausedCheckpoint? {
            val st = ex.status as? ExchangeStatus.Cancelled ?: return null
            if (!st.paused) return null
            return PausedCheckpoint(WorkPanel.doneSteps(ex), st.question?.substringBefore('\n')?.trim()?.ifEmpty { null })
        }
    }
}

internal object ResumeRequest {
    /** [resumePrefix] 是「从断点继续：」去掉占位后的前缀,用来认出嵌套的续跑。 */
    fun originalGoal(goal: String, resumePrefix: String): String {
        var g = goal.trim()
        while (resumePrefix.isNotBlank() && g.startsWith(resumePrefix)) g = g.removePrefix(resumePrefix).lineSequence().first().trim()
        return g.lineSequence().first().trim()
    }

    fun text(ex: Exchange, request: (String) -> String): String {
        val prefix = request("\u0000").substringBefore("\u0000")
        return request(originalGoal(ex.goal, prefix))
    }
}

/**
 * 续跑时断的到底是哪件事(0.7.3.21,真机 12-28):「建美国节点组」做完后中途又说了「设置大陆 App 不走 vpn」,断在后一件,
 * 续跑的消息、卡片、吊顶却都写着开头那句。用户在同一件事里先后说过的话按发出时分流的判断([Conversation.STEER_NEW])排:
 * [current] 是最近一件(没有判成另一件事的就是原话);[earlier] 是它之前的几件;[later] 是它之后又说的话(补充,或没判出来的)。
 * 只用来显示:发出去的话照旧只有原话,中途说的由 core ResumeCarry 按要求带给模型。纯逻辑。
 */
internal data class ResumeAsks(val current: String, val earlier: List<String>, val later: List<String>) {
    companion object {
        private const val KEEP = 2
        private const val HEAD = 18

        /** [chain] 是同一件事的各轮,旧的在前,不能为空。 */
        fun of(chain: List<Exchange>, prefix: String): ResumeAsks {
            val goal = ResumeRequest.originalGoal(chain.last().goal, prefix)
            val said = chain.flatMap { it.interactions }.filter { it.kind == "steer" }
                .mapNotNull { x -> ChatCopy.plainTitle(x.answer.orEmpty()).takeIf { it.isNotBlank() }?.let { it to (x.state == Conversation.STEER_NEW) } }
            val at = said.indexOfLast { it.second }
            if (at < 0) return ResumeAsks(goal, emptyList(), said.map { it.first }.distinct().takeLast(KEEP))
            return ResumeAsks(said[at].first, (listOf(goal) + said.take(at).filter { it.second }.map { it.first }).distinct().takeLast(KEEP),
                said.drop(at + 1).map { it.first }.distinct().takeLast(KEEP))
        }

        /** 第 [index] 轮是续跑时,给用户看的那句话(「从断点继续：最近那件」);不是续跑、前面找不到同一件事为 null。 */
        fun said(exchanges: List<Exchange>, index: Int, prefix: String): String? {
            val ex = exchanges.getOrNull(index)?.takeIf { prefix.isNotBlank() && it.goal.trim().startsWith(prefix) } ?: return null
            fun goal(t: String) = ResumeRequest.originalGoal(t, prefix).filterNot(Char::isWhitespace)
            val before = exchanges.take(index).takeLastWhile { goal(it.goal) == goal(ex.goal) }.ifEmpty { return null }
            return prefix + of(before, prefix).current
        }

        /**
         * 第 [index] 轮的任务名:续跑的、或中途换成另一件事的,写最近那件(话题名是整段对话最早那件的名字);别的为 null,照旧用话题名。
         */
        fun title(exchanges: List<Exchange>, index: Int, prefix: String): String? {
            val ex = exchanges.getOrNull(index) ?: return null
            if (prefix.isBlank()) return null
            fun goal(t: String) = ResumeRequest.originalGoal(t, prefix).filterNot(Char::isWhitespace)
            val asks = of(exchanges.take(index + 1).takeLastWhile { goal(it.goal) == goal(ex.goal) }, prefix)
            if (asks.earlier.isEmpty() && !ex.goal.trim().startsWith(prefix)) return null
            return WorkPanel.goalHead(asks.current, HEAD)
        }
    }
}

/**
 * 「从断点继续」那条消息下面给用户看的摘要(0.7.3.21):上次做过什么、停在哪一步、为什么停。只用来显示,不进给模型的话(见 [ResumeRequest])。
 * 每一步的说法同步骤列表([StepRow.text]:晃儿写的用意优先,没有才用动作名;只写动作名时连着几步都是「操作手机 · 系统命令」,看不出做了什么)。
 * 不另外调模型。纯逻辑。
 */
internal data class ResumeDigest(
    /** 停下那一步之前做过的,最近的几件,旧的在前;[more] 为 true 时更早还有。 */
    val done: List<String>,
    val more: Boolean,
    /** 停在第几步、那一步在做什么;一步都没做过时为 0 和 null。 */
    val step: Int,
    val at: String?,
    /** 没做完的原因(只取第一句);用户自己停下的、暂停的为 null。 */
    val why: String?,
    /** 暂停时等着用户回答的那一问;没有为 null。 */
    val asked: String? = null,
) {
    companion object {
        const val KEEP = 3
        private const val STEP_MAX = 40
        private const val WHY_MAX = 80
        private val SENTENCE = Regex("^.*?(?:[。！？!?]|\\.(?=\\s|$))")

        /**
         * 这条续跑消息接的是前面哪几轮:这条消息之前已结束、原话(去掉续跑前缀)相同、连着的,旧的在前;
         * 连着续几次时一起算,不会因为上一次一开始就断网而写成「还没开始操作」。[text] 不是续跑为空。
         */
        fun chain(text: String, atMs: Long, runId: String, exchanges: List<Exchange>, prefix: String): List<Exchange> {
            if (prefix.isBlank() || !text.trim().startsWith(prefix)) return emptyList()
            fun goal(t: String) = ResumeRequest.originalGoal(t, prefix).filterNot(Char::isWhitespace)
            val mine = goal(text)
            return exchanges.filter { !it.status.active && it.runId != runId && (it.endedAt.takeIf { e -> e > 0 } ?: it.startedAt) <= atMs }
                .takeLastWhile { goal(it.goal) == mine }
        }

        fun of(ex: Exchange): ResumeDigest = of(listOf(ex))

        /** [chain] 是同一件事前面各轮,旧的在前;步号接着往下编。 */
        fun of(chain: List<Exchange>): ResumeDigest {
            val rows = mutableListOf<Pair<Int, String>>()
            var base = 0
            for (ex in chain) {
                ex.steps.forEach { r -> r.text.trim().replace(Regex("\\s+"), " ").takeIf { it.isNotEmpty() }?.let { rows += (base + r.step) to it } }
                base += WorkPanel.stepCount(ex)
            }
            val last = rows.lastOrNull()
            // 同一步里的几个动作只算停下那一步;来回做同一件事只列一次(留后一次的位置)
            val before = rows.filter { it.first < (last?.first ?: 0) }.map { it.second }.filter { it != last?.second }
                .asReversed().distinct().asReversed()
            val status = chain.lastOrNull()?.status
            val why = (status as? ExchangeStatus.Failed)?.reason?.trim()?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { SENTENCE.find(it)?.value ?: it }
            val asked = (status as? ExchangeStatus.Cancelled)?.takeIf { it.paused }?.question?.substringBefore('\n')?.trim()?.ifEmpty { null }
            return ResumeDigest(before.takeLast(KEEP).map { cut(it, STEP_MAX) }, before.size > KEEP,
                last?.first ?: 0, last?.let { cut(it.second, STEP_MAX) }, why?.let { cut(it, WHY_MAX) }, asked?.let { cut(it, WHY_MAX) })
        }

        /** 按码点截,不把表情截成半个。 */
        fun cut(t: String, max: Int = STEP_MAX): String =
            if (t.codePointCount(0, t.length) <= max) t else t.substring(0, t.offsetByCodePoints(0, max)).trimEnd() + "…"
    }
}
