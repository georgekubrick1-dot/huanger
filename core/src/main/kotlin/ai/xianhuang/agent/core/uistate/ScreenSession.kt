package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.tool.StepTimer
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.visual.FrameDiff
import ai.xianhuang.agent.core.visual.FrameGrid
import ai.xianhuang.agent.core.visual.Recall
import ai.xianhuang.agent.core.visual.Shots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt
import ai.xianhuang.agent.core.vision.LocateRegistry
import ai.xianhuang.agent.core.vision.Locator
import ai.xianhuang.agent.core.vision.VisionService
import ai.xianhuang.agent.core.observation.InputHints
import ai.xianhuang.agent.core.observation.Look
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.observation.Trust
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.HINT_PROTECTED
import ai.xianhuang.agent.core.tool.HINT_DISPLAY_CAPTURE
import ai.xianhuang.agent.core.tool.MAX_READ_CHARS
import ai.xianhuang.agent.core.tool.NOTE_CHANGED_DURING_READ
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.okObj
import ai.xianhuang.agent.core.net.UrlHost
import ai.xianhuang.agent.core.cap.phone.pagerule.CardsMode
import ai.xianhuang.agent.core.cap.phone.pagerule.PageCardMatcher
import ai.xianhuang.agent.core.cap.phone.pagerule.PageCardsPort
import ai.xianhuang.agent.core.cap.phone.pagerule.PageMatch

internal const val MAX_ELEMENTS = 200
/** 一次全量屏幕之后最多接几次差异。 */
private const val MAX_CHAIN_DIFFS = 8
/** 写操作后读屏前等界面稳定的上限。 */
private const val INLINE_SETTLE_MS = 1500L
/**
 * 刚打开 App 读不出按钮时:每 [LAUNCH_POLL_MS] 看一眼,一读出按钮马上继续;最多等 [LAUNCH_WAIT_MAX_MS]
 * (用户 11-17 定的:0.5 秒看一次,最多 8 秒;到点还没好不乱点,告诉模型页面还在加载)。
 */
internal const val LAUNCH_POLL_MS = 500L
internal const val LAUNCH_WAIT_MAX_MS = 8000L
/** 运行记录里工具结果上记这次等待的字段名;同时另记一条 launch_wait 状态。 */
const val LAUNCH_WAIT_RECORD = "launchWait"
/** 运行记录里工具结果上记「动作后附的屏为什么发了全量」的字段名(0.7.3.7 C6)。 */
const val SCREEN_FULL_RECORD = "screenFull"
/** 读屏结果里副屏加速认出的页面(一行提示,档位 hint 以上才有)。 */
const val PAGE_FIELD = "page"
/** 运行记录里认页面与影子对照的字段名。 */
const val PAGE_RECORD = "pageCard"

/**
 * 一次「刚打开先等一等」:看了几眼、按停顿算等了多久、实际过了多久、最后读没读出按钮,
 * 读出按钮之后连着两眼页面样子没变([steady],C5)。只进运行记录,不给模型。
 */
internal data class LaunchWait(val polls: Int, val waitedMs: Long, val elapsedMs: Long, val ready: Boolean, val steady: Boolean = ready) {
    fun toJson(): JsonObject = buildJsonObject {
        put("polls", polls); put("waitedMs", waitedMs); put("elapsedMs", elapsedMs); put("ready", ready); put("steady", steady)
    }
}
/** 打开 App 后几次读屏算「刚打开」:动作后带回的那一屏 + 下一次读屏。 */
private const val LAUNCH_READS = 2
/** OCR 是读屏补充，不能无限期挡住下一次模型调用。 */
private const val OCR_WAIT_MS = 2000L
/** 树够用的屏上补给模型的「树里没有的字」最多这么多行(商品图、封面上印的字也在里面)。 */
private const val OFF_TREE_LINES = 30
/** 随这些字一起给模型的一句:它们是什么(feedback/ 的字节有上限,这句是字段说明,放在这里)。 */
private const val OFF_TREE_NOTE = "on-screen text the tree lacks, read right after this action (e.g. the app's brief notice for it, or a newer number)"
/** 树不够用时屏上文字就是主要材料:多等一会儿(端口要先等画面停稳再认)。 */
private const val OCR_WAIT_POOR_MS = 5000L
/** 不可逆判定要按 ref 所属的那次读屏找元素,留最近几次。 */
private const val RECENT_SNAPSHOTS = 8
/** 记住多少个发出过的 snapshotId。 */
private const val ISSUED_MEMORY = 256
/** 结果里「到上限了」那句话最多留这么长。 */
private const val LIMIT_TEXT_MAX = 120
/** 结果里 App 弹过的提示条(见 [ScreenSession.withToasts])。 */
internal const val TOAST_FIELD = "toast"
/** 一次就读到空树时等这么久再重读一次:窗口刚切走、正在重绘、无障碍还没吐出节点,都会让这一屏暂时是空的(移植 Mika #810)。 */
private const val BLANK_RETRY_MS = 300L

/** find_visually 找到的一个点:找的是什么、给的原文、视觉模型看到的字;不可逆判定都要看。[unverified]:只靠看图、没有佐证。 */
internal class Located(val target: String, val text: String?, val seen: String?, val unverified: Boolean = false)

/**
 * 一块屏的读屏状态:稳定编号、模型最近拿到的屏幕与差异链、最近几次读屏、看图找到的点。每块屏一份,
 * 那一套屏幕工具只用自己的这份;画面编号与回看几块屏共用([shots])。
 */
internal class ScreenSession(
    val surface: Surface,
    stableRefs: Boolean,
    private val visionEnabled: Boolean,
    private val recordFrames: Boolean,
    /** 最近一次读到的界面文字(几块屏共用);动作之后读到的和它一样就不再记一遍。 */
    private val lastRead: () -> String?,
    val shots: Shots,
    vision: VisionService? = null,
    private val adaptiveVision: Boolean = false,
    /** 新屏瘦身:全量屏的元素表只留编号和点按中心(有窗口树时)。 */
    private val slim: Boolean = false,
    /** 副屏加速的页面卡片;为空或档位为关时不认页面。 */
    private val pageCards: PageCardsPort? = null,
    /** 评测落盘读屏树(见 [ai.xianhuang.agent.core.tool.ToolConfig.screenTrees]);只在手机上。 */
    private val screenTrees: ((ScreenSnapshot) -> Unit)? = null,
) {
    /** 模型此刻声明的意图(phone_intent);act 档的 page 行据此不再提示已声明的流。 */
    var declaredIntent: () -> String? = { null }

    /** 最近一次读屏认出的页面(只在手机上、卡片档位不为关时);没认出为 null。 */
    var page: PageMatch? = null
        private set
    /** 认页面的记录(影子数据),工具调用结束时由调度取走写进运行记录。 */
    private val pageReads = mutableListOf<JsonObject>()

    fun drainPageReads(): List<JsonObject> = pageReads.toList().also { pageReads.clear() }

    /** 动作后附的屏发了全量的原因(见 [InterfaceUpdate.withReason],另加 chain_limit),工具调用结束时由调度取走写进运行记录(0.7.3.7 C6)。 */
    private val fullReasons = mutableListOf<String>()

    fun drainFullReasons(): List<String> = fullReasons.toList().also { fullReasons.clear() }

    /** 此刻生效的卡片档位(没接卡片、不是手机为关)。 */
    val cardsMode: CardsMode get() {
        val port = pageCards ?: return CardsMode.Off
        if (surface.id != "phone") return CardsMode.Off
        return try { port.mode.invoke() } catch (e: Exception) { CardsMode.Off }
    }

    /** 认这一屏;档位到 hint 以上时返回给模型的一行提示。认页面出错不影响读屏。 */
    private fun recognize(s: ScreenSnapshot): String? {
        val mode = cardsMode
        if (mode == CardsMode.Off) { page = null; return null }
        val started = System.nanoTime()
        val m = runCatching { s.packageName?.let { pkg -> PageCardMatcher.match(pageCards!!.set.invoke().cardsFor(pkg), s) } }.getOrNull()
        page = m
        pageReads += buildJsonObject {
            put("snapshotId", s.snapshotId); put("package", s.packageName); put("mode", mode.wire)
            put("card", m?.card?.id); put("type", m?.card?.type)
            m?.let { put("controls", JsonArray(it.controls.keys.sorted().map(::JsonPrimitive))) }
            put("matchUs", (System.nanoTime() - started) / 1000)
        }
        return when {
            m == null || mode < CardsMode.Hint -> null
            mode == CardsMode.Act -> runCatching { m.hint(pageCards!!.set.invoke().flowsFor(m.card.packageName), declaredIntent()) }.getOrElse { m.hint() }
            else -> m.hint()
        }
    }

    /** 手机模型结果不按元素数量截断;网页仍沿用自己的输出预算。 */
    private val modelElementsLimit get() = if (surface.id == "phone") Int.MAX_VALUE else MAX_ELEMENTS
    val screen: ScreenPort get() = surface.screen
    private var textOnlyDepth = 0

    /** 复合手机命令内部只留文字与状态,图片需要时再由模型请求。 */
    suspend fun <T> textOnly(block: suspend () -> T): T {
        textOnlyDepth++
        try { return block() } finally { textOnlyDepth-- }
    }

    val stabilizer = if (stableRefs) RefStabilizer(surface.family.snapshotPrefix) else null
    /** 模型最近一次拿到的屏幕(observe 或写操作结果里的 screen),差异的 base。 */
    private var shown: ModelSnapshot? = null
    /** 最近一次全量屏幕及其后各次差异的 snapshotId:差异要靠这整条链才看得懂,缺一条就发全量。 */
    private val chain = mutableListOf<String>()
    /** 模型此刻还看得到的读屏 snapshotId(从早到晚);null 表示循环还没告诉过(都看得到)。 */
    var visible: Set<String>? = null
    var lastSnapshot: ScreenSnapshot? = null
    val recentSnapshots = ArrayDeque<ScreenSnapshot>()
    val readAt = mutableMapOf<String, Long>()
    /**
     * 模型最近一次看这块屏的画面(截图、看图描述、看图找点)的时刻,和 [readAt] 同一个钟;没看过为 null。
     * 按坐标点的一步按的是模型看到的画面,不一定是最近一次读屏(0.7.3.10 回归 F2:交回后截了图再点,仍按读屏时刻判成没看过新屏)。
     */
    @Volatile var lookedAt: Long? = null
        private set

    /** 模型刚看过这块屏的画面(见 [lookedAt])。 */
    fun noteLook() { lookedAt = System.currentTimeMillis() }

    /** 读到 [snapshot] 之后模型又看过画面:它此刻给的坐标按的是那张画面。 */
    fun lookedAfter(snapshot: ScreenSnapshot): Boolean {
        val looked = lookedAt ?: return false
        return readAt[snapshot.snapshotId]?.let { looked > it } ?: true
    }
    /** 这块屏发出过的 snapshotId(比 [RECENT_SNAPSHOTS] 长:模型可能拿很早的编号来用)。 */
    private val issued = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > ISSUED_MEMORY
    }

    /** find_visually 在这块屏上找到的点(@vN);这块屏上任何写操作后清空。 */
    val located = LocateRegistry()
    val locatedInfo = mutableMapOf<String, Located>()
    /** 上次写操作之后看过 describe:这期间的坐标点击按看图得来的点对待。 */
    var described = false
    val locator = vision?.let { Locator(screen, it, located, surface.family) }

    fun clearLocated() { located.clear(); locatedInfo.clear(); described = false }

    /** 跨翻页/跨压缩结构化工作记忆(Wave 2-A): 零逐轮历史改写，仅在压缩后向新屏带出保留事实。 */
    internal val workingMemory = WorkingMemory()

    /** 当前工作记忆摘要(纯只读查询，不修改历史)。 */
    fun workingMemorySummary(maxChars: Int = WorkingMemory.DEFAULT_SUMMARY_CHARS): String? =
        workingMemory.summary(maxChars)

    private var accessRevision = screen.appAccess.current().revision

    suspend fun checkAppAccess(current: Boolean = true) {
        val state = screen.appAccess.current()
        if (state.revision != accessRevision) {
            clearLocated()
            clearPrimed()
            workingMemory.clear()
            lastSnapshot = null
            recentSnapshots.clear()
            readAt.clear()
            lookedAt = null
            shown = null
            chain.clear()
            stale = true
            accessRevision = state.revision
        }
        if (current) screen.checkAppAccess()
    }

    /** 这个 snapshotId(读屏的,或看图找到的点的)是这块屏发出的。 */
    fun owns(snapshotId: String): Boolean = snapshotId in issued || located.has(snapshotId)

    /** 模型写这次调用时看到的最近一屏:发给它的历史里最后一次这块屏的读屏。循环还没发过、或那一屏已不在最近几次读屏里为 null。 */
    fun lastSeen(): ScreenSnapshot? = visible?.lastOrNull(issued::containsKey)?.let { id -> recentSnapshots.lastOrNull { it.snapshotId == id } }

    /** 历史压缩前发出的读屏编号:之后拿它们来点一律按过期处理(见 [compacted])。 */
    private val retired = HashSet<String>()

    /**
     * 历史刚被压缩(C-4):只把已不在可见上下文([keepVisible])里的读屏编号作废;仍在 [keepVisible] 中的快照保留有效,
     * 避免压缩后模型拿仍可见的 snapshotId 操作时误报 ref_expired_compacted。
     */
    fun compacted(keepVisible: Set<String> = emptySet()) {
        for (id in issued.keys) {
            if (id !in keepVisible) retired += id
        }
        retired -= keepVisible
        workingMemory.markCompacted()
        if (keepVisible.isEmpty()) clearLocated()
    }

    /** [snapshotId] 是压缩前发出的(已作废)。 */
    fun retired(snapshotId: String): Boolean = snapshotId in retired

    /** 这块屏读过几次屏(登记编号的读);判效果时据此知道动作之后有没有读过。 */
    var reads = 0
        private set

    /**
     * 模型手里的最近一屏已经过时:动作之后界面变了,而结果里没有带回动作之后的屏幕。下次读屏前一直为 true。
     */
    var stale = false
        private set

    /** [snapshotId] 就是模型最近看到的那一屏,之后也没有改过界面的动作。 */
    fun lastShown(snapshotId: String): Boolean = !stale && shown?.snapshotId == snapshotId

    /** Huanger 自己动过这块屏(停留里轻轻滚了几下):模型手里那一屏的位置已不准,标成过时。 */
    fun movedByHuanger() { stale = true }

    /**
     * 读一屏并登记编号。[internal]:不是给模型看的(按描述找目标时),模型手里那屏过没过时照旧;
     * 端口原样的这一屏留作接着那个动作的「动作前」([probe] 用它,不再读一次)。
     * 一次就读到空树时会等 [BLANK_RETRY_MS] 再读一次,用读到内容的那一次:瞬时读不到不该被当成这一屏真的空。
     */
    suspend fun snapshot(internal: Boolean = false): ScreenSnapshot = screen.snapshot().let { first ->
        // 两次都空才交给判定,免得瞬时读不到就把整屏判 unusable、赶模型去整页 OCR
        // 刚打开 App 的那一阵由 [waitReadable] 按自己的节拍轮询,这里不再多读
        val second = if (!launchPolling && launchReads <= 0 && blankTree(first)) {
            delay(BLANK_RETRY_MS)
            screenAttempt { screen.snapshot() }
        } else null
        (if (second != null && !blankTree(second)) second else first).let { p ->
            (stabilizer?.next(p)?.screen ?: p).also { primed = if (internal) it.snapshotId to p else null }
        }
    }.also {
        reads++
        if (!internal) stale = false
        lastSnapshot = it
        recentSnapshots.addLast(it)
        readAt[it.snapshotId] = System.currentTimeMillis()
        issued[it.snapshotId] = Unit
        while (recentSnapshots.size > RECENT_SNAPSHOTS) recentSnapshots.removeFirst().snapshotId.let { id -> readAt.remove(id) }
        if (surface.id == "phone") screenTrees?.let { dump -> runCatching { dump(it) } }
    }

    /**
     * 这一屏的树里一个带名字的元素都没有:多半是刚切走/正在重绘/节点还没吐出来,值得再读一次。
     * 窗口读不到(unreadableApp)不重试:那是无障碍服务或权限层面的持续状态,重读也读不到,会在每次读屏上白等(Mika #816)。
     */
    private fun blankTree(s: ScreenSnapshot): Boolean {
        if (s.protected) return false
        if (s.unreadableApp != null) return false
        // 到点没读全:再读一次一样慢
        if (s.readCut) return false
        if (!s.hasWindow) return false
        val named = s.elements.count { it.name.isNotBlank() }
        return s.elements.isEmpty() || (named == 0 && s.elements.size <= 1)
    }

    /** 此刻重新读一屏,不登记编号、不改模型手里的读屏;读不到为 null。 */
    suspend fun peek(): ScreenSnapshot? = screenAttempt { screen.peek() }

    /**
     * 刚打开 App(或用链接打开页面)后,接下来几次读屏还算「刚打开」:App 冷启动时(多块副屏一起开时更慢)
     * 头几步常读不出按钮,模型只能按位置点,容易点偏(0.6.16 多屏比价点进了淘宝「充值中心」)。
     */
    private var launchReads = 0
    /** [waitReadable] 正在按自己的节拍轮询(这期间读到空树不另外重读)。 */
    private var launchPolling = false

    /** 打开 App、打开链接成功后调:接下来的读屏读不出按钮时先等一等再读,见 [waitReadable]。 */
    fun justLaunched() { launchReads = LAUNCH_READS }

    /** 等过、还没写进运行记录的那几次(工具调用结束时由调度取走,见 [drainLaunchWaits])。 */
    private val launchWaits = mutableListOf<LaunchWait>()

    /** 取走这次调用里等过的记录。 */
    fun drainLaunchWaits(): List<LaunchWait> = launchWaits.toList().also { launchWaits.clear() }

    /** 上一轮等到上限还没读出按钮:下一次给模型的这一屏要说「页面还在加载」(说一次)。 */
    private var stillLoading = false

    /**
     * 刚打开 App 时读不出按钮([TreeCheck.poor]):每 [LAUNCH_POLL_MS] 看一眼,读得出、而且再看一眼页面样子没变([shape])才用;
     * 最多等 [LAUNCH_WAIT_MAX_MS]。一打开就读得出的完全不等。只在刚打开那一阵、只在手机上;等过一轮就不再等(本来就读不出的 App 不必每步都慢)。
     * 等了就记一笔(见 [LaunchWait]);等到上限还没好不替模型做决定,读屏结果里说页面还在加载,由模型决定再等还是换办法。
     * C5(0.7.3.7 需求清单,复盘 R3-3):以前第一眼读得出就放行,这时首页常还在往上加东西,「等到了」那组接着的第一个动作
     * 失败 34.4%(没等的 16.9%)。到上限时最后一眼读得出就算好了,只是没等到不变(记 steady=false)。
     */
    private suspend fun waitReadable(first: ScreenSnapshot): ScreenSnapshot {
        if (launchReads <= 0 || surface.id != "phone") return first
        launchReads--
        if (!TreeAdequacy.ofTree(first).poor) return first
        val started = System.nanoTime()
        fun elapsed() = (System.nanoTime() - started) / 1_000_000
        var s = first
        var polls = 0
        var ready = false
        var steady = false
        // 上一眼读得出时的页面样子;读不出为 null
        var last: String? = null
        launchPolling = true
        try {
            while (polls * LAUNCH_POLL_MS < LAUNCH_WAIT_MAX_MS && elapsed() < LAUNCH_WAIT_MAX_MS) {
                delay(LAUNCH_POLL_MS)
                s = snapshot()
                polls++
                ready = !TreeAdequacy.ofTree(s).poor
                val now = if (ready) shape(s) else null
                if (now != null && now == last) { steady = true; break }
                last = now
            }
        } finally {
            launchPolling = false
        }
        launchReads = 0
        launchWaits += LaunchWait(polls, polls * LAUNCH_POLL_MS, elapsed(), ready, steady)
        stillLoading = !ready
        return s
    }

    /**
     * 页面的样子(C5):包名,加上每个元素的角色、资源名、能不能点、能不能输入、有没有名字。不看字和位置:
     * 轮播换图、倒计时、时钟换字不算没好;控件还在一个个加出来、名字还在填上,才算没好。
     */
    private fun shape(s: ScreenSnapshot): String = buildString {
        append(s.packageName)
        for (e in s.elements) append('|').append(e.role).append(',').append(e.resourceId).append(',')
            .append(if (e.clickable) 'c' else '-').append(if (e.editable) 'e' else '-').append(if (e.name.isNotBlank()) 'n' else '-')
    }

    /** 等到上限还没读出按钮时,给模型的这一屏加上「页面还在加载」(只加一次)。 */
    private fun withLoadingNote(o: JsonObject): JsonObject {
        if (!stillLoading) return o
        stillLoading = false
        val note = Feedback.format("launch_still_loading", "seconds" to (LAUNCH_WAIT_MAX_MS / 1000).toString())
        val hint = listOfNotNull(note, (o["hint"] as? JsonPrimitive)?.content).joinToString(" ")
        return JsonObject(o + ("pageLoading" to JsonPrimitive(true)) + ("hint" to JsonPrimitive(hint)))
    }

    suspend fun observe(withImage: Boolean, adaptiveImage: Boolean = false, recordFrame: Boolean = true): ToolExecution {
        val s = waitReadable(snapshot())
        val (tree, ocr, ocrStatus) = readTree(s)
        val imageReason = if (adaptiveImage && tree.poor) tree.reason else null
        val sendImage = withImage || imageReason != null
        stabilizer?.latest?.let { shown = it; chain.clear(); chain += it.snapshotId }
        val seen = interfaceRead(s, ocr.orEmpty())
        workingMemory.record(s, ocr.orEmpty())
        val compactMemory = workingMemory.consumeCompactionSummary()
        val compactPhone = surface.id == "phone" && s.windows.isNotEmpty()
        // 瘦身时电商列表的商品卡片合成一条(见 CardMerge),卡片里的小控件不单列
        val cards = if (slim && compactPhone) CardMerge.cards(s) else emptyList()
        val listed = if (cards.isEmpty()) s else s.copy(elements = s.elements.filterNot { CardMerge.hidden(cards, it) })
        val (elements, hidden) = if (compactPhone) UiTreeCompact.elements(listed, modelElementsLimit)
            else ScreenJson.elements(listed, modelElementsLimit, slim)
        val shotId = shots.next()
        val content = okObj {
            val w = s.web
            if (w == null) put("currentApp", s.packageName ?: s.unreadableApp)
            else { put("currentSite", UrlHost.of(w.url)); put("url", w.url); put("title", w.title); put("tabId", w.tabId) }
            w?.dialog?.let { put("dialog", dialogJson(it)) }
            put("snapshotId", s.snapshotId)
            put("screenshotId", shotId)
            recognize(s)?.let { put(PAGE_FIELD, it) }
            imageReason?.let { put("imageReason", it) }
            quality(tree)?.let { put("treeQuality", it) }
            ocrStatus?.let { put("ocr", it) }
            put("screenChangedDuringRead", s.changedDuringRead)
            if (s.changedDuringRead) put("note", NOTE_CHANGED_DURING_READ)
            if (s.readCut) put("readCut", true)
            s.opened?.let { put("opened", openedJson(it)) }
            if (s.captureError != null) {
                put("captureError", s.captureError)
                put("hint", HINT_DISPLAY_CAPTURE)
            }
            else if (s.protected) { put("protected", true); put("hint", HINT_PROTECTED) }
            else if (blind(s) != null) { put("readable", false); put("hint", blind(s)!!) }
            else if (unreadable(s) != null && ocr.isNullOrEmpty()) {
                put("readable", false)
                // 窗口不可读不等于画面不可用:有截图和视觉定位时,不能把它盖成只能 Back 或交用户。
                put("hint", unreadableHint(s, tree, ocrStatus))
            }
            else if (s.packageName == null && s.elements.isEmpty() && !s.hasWindow) put("hint", Feedback[surface.family.emptyHint])
            else treeHint(tree, ocrStatus)?.let { put("hint", it) }
            put("viewport", buildJsonObject { put("width", s.width); put("height", s.height) })
            put("elements", elements)
            if (compactPhone || (slim && s.windows.isNotEmpty())) put("elementsFormat", ScreenJson.SLIM_FORMAT)
            if (compactPhone) put("tree", UiTreeCompact.windows(s, cards))
            val readOnly = readOnlyVisibleTexts(s)
            if (readOnly.isNotEmpty()) put("readOnlyText", JsonArray(boundedReadOnlyForJson(readOnly).map(::JsonPrimitive)))
            val gridRows = GridRowGrouper.formatRows(s, ocr.orEmpty())
            if (gridRows.isNotEmpty()) put("gridRows", JsonArray(gridRows.map(::JsonPrimitive)))
            homeGrid(s)?.let { put(HomeGrid.FIELD, it) }
            homeChanges(s)?.let { put(HomeLedger.FIELD, it) }
            if (compactMemory.isNotEmpty()) put("workingMemory", JsonArray(compactMemory.map(::JsonPrimitive)))
            ocr?.let { put("visibleText", VisibleText.json(it)) }
            if (surface.id == "phone") ScreenMap.json(s, ocr.orEmpty())?.let { put("screenMap", it) }
            val omitted = s.web?.omitted ?: 0
            put("truncated", hidden > 0 || omitted > 0)
            if (omitted > 0) put("omitted", hidden + omitted)
        }
            .let { if (slim) capped(it, listed) else it }
            .let(::withLoadingNote)
        // 受保护或持续全黑的帧都不给视觉模型;后者仍保留可读控件供降级操作。
        val png = if ((sendImage && textOnlyDepth == 0 || (recordFrames && recordFrame && textOnlyDepth == 0)) &&
            !s.protected && s.captureError == null) screen.screenshotPng() else null
        // 只有主模型能看图才留图；付款页和普通页面按同一规则处理
        val kept = png?.takeIf { visionEnabled }
        shots.remember(Recall(shotId, shots.step, s.packageName, kept, observationText(s, ocr.orEmpty()), imageBoxes(s)))
        val image = png.takeIf { sendImage }
        // 防卡住守卫按完整元素表比画面(生成时紧凑元素表省去了冗余名字)
        return ToolExecution(content, image = image, frame = png, imageIds = listOfNotNull(image?.let { shotId }), observations = listOf(seen),
            screenElements = if (compactPhone || slim) ScreenJson.elements(s, modelElementsLimit).first else null)
    }

    /**
     * 瘦身时一屏超过约 [CardMerge.SCREEN_CHAR_CAP] 字:不发窗口树和整张元素表,只发带名字的元素(按屏上顺序到字数够为止),
     * 并告诉模型下面还有、可以下滑。只限一次读多少,不限看几件商品。
     */
    private fun capped(content: JsonObject, s: ScreenSnapshot): JsonObject {
        if (content.toString().length <= CardMerge.SCREEN_CHAR_CAP) return content
        val rest = JsonObject(content.filterKeys {
            it != "tree" && it != "elements" && it != "elementsFormat" && it != "screenMap" &&
                it != "visibleText" && it != "readOnlyText" && it != "gridRows" && it != HomeGrid.FIELD && it != HomeLedger.FIELD && it != "workingMemory"
        })
        val budget = (CardMerge.SCREEN_CHAR_CAP - rest.toString().length - 400).coerceAtLeast(1_000)
        val cards = CardMerge.cards(s)
        val cardRows = JsonArray(cards.map { c -> buildJsonObject { put("ref", c.ref); put("role", "card"); put("name", c.title + " " + c.price) } })
        val all = JsonArray(cardRows + ScreenJson.elements(s, modelElementsLimit).first)
        return JsonObject(rest + mapOf("elements" to CardMerge.capElements(all, budget), "truncated" to JsonPrimitive(true),
            "moreBelow" to JsonPrimitive(CardMerge.MORE_BELOW)))
    }

    /**
     * 主模型能看图时此刻屏幕的一帧(原图)和它的 screenshotId,登记进回看。和读屏同样的规则:
     * 受保护页面不截；屏上还没有 App、截不到、给了 [only] 而此刻是别的 App 时为 null。
     */
    suspend fun currentFrame(only: Place? = null): Pair<ByteArray, Int>? {
        if (!visionEnabled) return null
        val s = screenAttempt { screen.peek() } ?: return null
        if (s.protected || s.captureError != null) return null
        if (s.packageName == null && s.elements.isEmpty() && !s.hasWindow) return null
        if (only != null && only.name != (s.packageName ?: s.unreadableApp)) return null
        val png = screenAttempt { if (screen.isProtected()) null else screen.screenshotPng() } ?: return null
        val shotId = shots.next()
        shots.remember(Recall(shotId, shots.step, s.packageName, png, screenText(s), imageBoxes(s)))
        return png to shotId
    }

    /**
     * 主模型能看图时动作之后发的一屏:画面和元素表必须是同一时刻的,模型按元素表里的 ref/snapshotId 操作,画面只用来看懂。
     * 和 observe 同一套：受保护页面不发画面；屏上还没有 App 时为 null。
     */
    suspend fun currentView(): ToolDispatcher.Glance? {
        if (!visionEnabled && !adaptiveVision) return null
        val peeked = screenAttempt { screen.peek() } ?: return null
        if (peeked.packageName == null && peeked.elements.isEmpty() && !peeked.hasWindow) return null
        if (textOnlyDepth > 0) {
            val obs = screenAttempt { observe(withImage = false, recordFrame = false) } ?: return null
            val shotId = (obs.content["screenshotId"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return null
            return ToolDispatcher.Glance(JsonObject(obs.content - "ok"), null, shotId, obs.observations)
        }
        if (adaptiveVision) {
            val obs = screenAttempt { observe(withImage = false, adaptiveImage = visionEnabled) } ?: return null
            val shotId = (obs.content["screenshotId"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return null
            return ToolDispatcher.Glance(JsonObject(obs.content - "ok"), obs.image, shotId, obs.observations)
        }
        // 先读元素表(登记 snapshotId),再按这一屏判能不能截:受保护页面不截
        val obs = screenAttempt { observe(withImage = false) } ?: return null
        val s = lastSnapshot ?: return null
        val shotId = (obs.content["screenshotId"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return null
        val png = if (s.protected || s.captureError != null) null else screenAttempt { obs.frame ?: if (screen.isProtected()) null else screen.screenshotPng() }
        // 回看里这一张补上画面
        val recalls = shots.recalls
        if (png != null) recalls.indexOfLast { it.id == shotId }.takeIf { it >= 0 }?.let { i ->
            val r = recalls[i]; recalls[i] = Recall(r.id, r.step, r.app, png, r.elementsText, r.images)
        }
        return ToolDispatcher.Glance(JsonObject(obs.content - "ok"), png, shotId, obs.observations)
    }

    /** 动作成功后附上此刻的一屏(端口在动作里已等过界面变化):元素表放进 screen 字段,画面另附,结果里写上它的 screenshotId。 */
    suspend fun withFrame(r: ToolExecution): ToolExecution {
        val v = currentView() ?: return r
        return r.with(content = JsonObject(r.content + ("screen" to v.content) + ("screenshotId" to JsonPrimitive(v.imageId))), images = listOfNotNull(v.image),
            screenElements = (if (slim) lastSnapshot?.let { ScreenJson.elements(it, modelElementsLimit).first } else null)
                ?: v.content["elements"] as? JsonArray ?: r.screenElements, imageIds = if (v.image != null) listOf(v.imageId) else emptyList(),
            observations = r.observations + v.observations)
    }

    /**
     * 写操作成功后:等界面稳定(上限 [INLINE_SETTLE_MS])再读一屏,和模型上次拿到的屏幕比,差异放进 screen 字段。
     * base 或最近一次全量屏幕模型已看不到时发全量。读不到屏幕就照原样返回动作结果。
     */
    suspend fun withScreen(r: ToolExecution): ToolExecution {
        val cur = try {
            StepTimer.settle { screen.waitStable(INLINE_SETTLE_MS) }
            waitReadable(snapshot())
            stabilizer!!.latest!!
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.rethrowAppAccess()

            return r
        }
        val v = visible
        // 连续差异最多 MAX_CHAIN_DIFFS 次就发一次全量:链越长越难读,压缩时要保留的往返也越多
        val seen = chain.isNotEmpty() && chain.size - 1 < MAX_CHAIN_DIFFS && (v == null || chain.all { it in v })
        val s = cur.screen
        val treeRead = readTree(s, afterAction = true)
        val (tree, ocr, ocrStatus) = treeRead
        // 树够用、但动作后回到了读过的同一屏:屏上有而树里没有的字(一闪而过的提示、比树里新的角标数字)
        val offTree = treeRead.offTree
        workingMemory.record(s, ocr.orEmpty())
        val compactMemory = workingMemory.consumeCompactionSummary()
        val shotId = shots.next()
        val diff = if (s.protected) {
            // 受保护页面看不到画面和元素；下一次从全量重新开始
            shown = null; chain.clear()
            buildJsonObject {
                put("snapshotId", cur.snapshotId); put("currentApp", s.packageName); put("full", false)
                put("protected", true); put("hint", HINT_PROTECTED)
                put("screenshotId", shotId)
            }
        } else {
            val (d, why) = InterfaceUpdate.withReason(shown, cur, seen, modelElementsLimit, slim, compact = surface.id == "phone")
            // 看不到基准的里面再分出「连续差异到了上限」(MAX_CHAIN_DIFFS)
            (if (why == InterfaceUpdate.FULL_BASE_NOT_VISIBLE && chain.isNotEmpty() && chain.size - 1 >= MAX_CHAIN_DIFFS) "chain_limit" else why)?.let(fullReasons::add)
            shown = cur
            if (d["full"] == JsonPrimitive(true)) chain.clear()
            chain += cur.snapshotId
            val readOnly = readOnlyVisibleTexts(s)
            val gridRows = GridRowGrouper.formatRows(s, ocr.orEmpty())
            JsonObject(d + ("screenshotId" to JsonPrimitive(shotId)) +
                (recognize(s)?.let { mapOf(PAGE_FIELD to JsonPrimitive(it)) } ?: emptyMap()) +
                (if (readOnly.isNotEmpty()) mapOf("readOnlyText" to JsonArray(boundedReadOnlyForJson(readOnly).map(::JsonPrimitive))) else emptyMap()) +
                (if (gridRows.isNotEmpty()) mapOf("gridRows" to JsonArray(gridRows.map(::JsonPrimitive))) else emptyMap()) +
                (homeGrid(s)?.let { mapOf(HomeGrid.FIELD to it) } ?: emptyMap()) +
                (homeChanges(s)?.let { mapOf(HomeLedger.FIELD to it) } ?: emptyMap()) +
                (if (compactMemory.isNotEmpty()) mapOf("workingMemory" to JsonArray(compactMemory.map(::JsonPrimitive))) else emptyMap()) +
                (ocr?.let { mapOf("visibleText" to VisibleText.json(it)) } ?: emptyMap()) +
                (offTree?.let { mapOf("visibleText" to VisibleText.json(it), "visibleTextIs" to JsonPrimitive(OFF_TREE_NOTE)) } ?: emptyMap()) +
                (if (surface.id == "phone") ScreenMap.json(s, ocr.orEmpty())?.let { mapOf("screenMap" to it) } ?: emptyMap() else emptyMap()) +
                (if (s.changedDuringRead) mapOf("note" to JsonPrimitive(NOTE_CHANGED_DURING_READ)) else emptyMap()) +
                (s.opened?.let { mapOf("opened" to openedJson(it)) } ?: emptyMap()) +
                (s.web?.dialog?.let { mapOf("dialog" to dialogJson(it)) } ?: emptyMap()) +
                (quality(tree)?.let { mapOf("treeQuality" to JsonPrimitive(it)) } ?: emptyMap()) +
                (ocrStatus?.let { mapOf("ocr" to JsonPrimitive(it)) } ?: emptyMap()) +
                (s.captureError?.let { mapOf("captureError" to JsonPrimitive(it), "hint" to JsonPrimitive(HINT_DISPLAY_CAPTURE)) } ?:
                    (blind(s)?.let { mapOf("readable" to JsonPrimitive(false), "hint" to JsonPrimitive(it)) } ?:
                    unreadable(s)?.takeIf { ocr.isNullOrEmpty() }?.let {
                        mapOf("readable" to JsonPrimitive(false), "hint" to JsonPrimitive(unreadableHint(s, tree, ocrStatus)))
                    } ?: treeHint(tree, ocrStatus)?.let { mapOf("hint" to JsonPrimitive(it)) } ?: emptyMap())))
        }
        val seenText = ocr ?: offTree.orEmpty()
        val text = observationText(s, seenText)
        // 和上一次读到的一样就不再记一遍,免得把较早的读屏挤出去
        val read = if (lastRead() != text) interfaceRead(s, seenText) else null
        // 和 observe 同样的规则:不可用画面不截;只有主模型能看图才留图回看
        val imageReason = if (adaptiveVision && visionEnabled && tree.poor) tree.reason else null
        val sendImage = visionEnabled && (!adaptiveVision || imageReason != null)
        val png = if ((recordFrames || sendImage) && textOnlyDepth == 0 && !s.protected && s.captureError == null) {
            screenAttempt { screen.screenshotPng() }
        } else null
        val kept = png?.takeIf { visionEnabled }
        shots.remember(Recall(shotId, shots.step, s.packageName, kept, text, imageBoxes(s)))
        // 旧模式总附画面；分级模式只在元素明显不足时附画面。
        val attach = kept?.takeIf { sendImage && r.images.isEmpty() }
        // 瘦身时动作后附的整屏同样有上限(真机 XH2-013:拼多多商品页每次点完附的整屏带窗口树和 visibleText,一次请求到 5 万多字):
        // 超了只发看得见的部分;模型没看全这一屏,下一次从整屏重新开始,不按它算差异
        val bounded = if (slim && diff["full"] == JsonPrimitive(true) && diff.toString().length > CardMerge.SCREEN_CHAR_CAP) {
            shown = null; chain.clear()
            capped(diff, s)
        } else diff
        val shownDiff = withLoadingNote(if (imageReason == null) bounded else JsonObject(bounded + ("imageReason" to JsonPrimitive(imageReason))))
        return r.with(content = JsonObject(r.content + ("screen" to onSurface(shownDiff))),
            frame = r.frame ?: png?.takeIf { recordFrames }, images = attach?.let { listOf(it) } ?: r.images,
            screenElements = ScreenJson.elements(s, modelElementsLimit).first, imageIds = if (attach != null) listOf(shotId) else r.imageIds).observing(read)
    }

    /** 这一屏是桌面程序时的网格(列、行、每格中心、空格、底栏、页码,见 [HomeGrid]);不是桌面、推不出来为 null。 */
    private fun homeGrid(s: ScreenSnapshot): JsonObject? = if (surface.id == "phone" && s.launcher) HomeGrid.json(s) else null

    /** 这次任务里桌面相对第一次读到时的变动(见 [HomeLedger]);任务结束的核查也拿这一份([freshLook])。 */
    val home = HomeLedger()

    /** 这家桌面正常铺开时的格子(最近一次读到的;各页的格子位置一样):开着文件夹、拖到别的页时按它认格子。 */
    var homeGeometry: HomeGrid.Grid? = null
        private set

    /** 上一次拖动推出的「拿起后整页挪了位置」的换算(见 [GridShift]);从文件夹里往外拿时这一次推不出来,用它。 */
    var homeShift: GridShift.Map? = null

    /** 执行入口替 phone_drag 认好的落点、目标页和动手前的一屏([Interfaces.dragAims] 放,工具取走)。 */
    internal var dragIntent: DragIntent? = null
    internal fun takeDragIntent(): DragIntent? = dragIntent.also { dragIntent = null }

    /** 活的拖动实际松手的点(千分位):工具放,判效果时取走(前后布局对比里「松手处原来是什么」按它认)。 */
    internal var lastDrop: Pair<Int, Int>? = null
    internal fun takeDrop(): Pair<Int, Int>? = lastDrop.also { lastDrop = null }
    internal var lastDropTurns = 0
    private fun takeDropTurns(): Int = lastDropTurns.also { lastDropTurns = 0 }

    /** 读到一屏桌面:记格子、记进变动账本。不是桌面程序的屏不管。 */
    fun noteHome(s: ScreenSnapshot) {
        if (surface.id != "phone" || !s.launcher) return
        // 没有底栏的网格(vivo 打开着的文件夹)不顶掉记着的桌面页格子
        HomeGrid.of(s)?.takeIf { !it.shrunk && (it.dock.isNotEmpty() || homeGeometry?.dock.isNullOrEmpty()) }?.let { homeGeometry = it }
        home.note(s)
    }

    /** 翻桌面页的手和眼(见 [HomePages]):主屏上的一次横滑、等停稳读一屏(不登记编号)、按 HOME。 */
    internal fun homePager(): HomePager = object : HomePager {
        private var w = lastSnapshot?.width ?: 1080
        private var h = lastSnapshot?.height ?: 2400
        override suspend fun look(): ScreenSnapshot? {
            screenAttempt { screen.waitStable(PAGER_SETTLE_MS) }
            return screenAttempt { screen.peek() }?.also { w = it.width; h = it.height }
        }
        override suspend fun turn(forward: Boolean, attempt: Int) {
            val y = h * (if (attempt % 2 == 0) 45 else 30) / 100
            val a = w * 85 / 100; val b = w * 15 / 100
            screenAttempt { if (forward) screen.swipe(a, y, b, y, PAGER_SWIPE_MS) else screen.swipe(b, y, a, y, PAGER_SWIPE_MS) }
            delay(PAGER_AFTER_MS)
        }
        override suspend fun home() { screenAttempt { screen.homeScreen() }; delay(PAGER_HOME_MS) }
    }

    /** 闲晃自己逐页读过一遍了(任务第一次回桌面时,见 [surveyHome])。 */
    var homeSurveyed = false
        private set

    /** 逐页把桌面读一遍,记进变动账本(基线、页序),回到开始的那一页;模型手里的那一屏算过时(翻过页了)。 */
    suspend fun surveyHome(fromHome: Boolean = false): HomePages.Survey? {
        if (surface.id != "phone") return null
        val r = HomePages.survey(homePager(), home, fromHome)
        if (r.pages > 0) homeSurveyed = true
        return r
    }

    /**
     * 收尾核对用(见 [HomeAudit]):这次任务动过桌面(拖过东西,或读到的变动不为空)时,按 HOME 回到正常状态把各页重读一遍,
     * 返回此刻相对任务开始的变动。编辑态(整页缩小)、开着菜单时读到的不拿来比。没动过桌面、不在手机上为 null。
     * [reread] 为 false:不动屏,只拿已经读到的(用户叫停之后)。
     */
    suspend fun homeAudit(reread: Boolean = true): HomeLedger.Diff? {
        if (surface.id != "phone" || !home.started) return null
        if (!homeTouched && home.diff().none) return null
        if (reread) {
            // 只在桌面上才翻:任务最后停在别处(用户要它打开的换壁纸页、某个 App)不为核对把人带走,拿已经读到的比。
            // 桌面不在正常状态(编辑态、开着文件夹或菜单)先按 HOME 收起再读
            val pager = homePager()
            val now = pager.look()
            if (now != null && now.launcher) { HomePages.survey(pager, home, fromHome = !home.readable(now)); stale = true }
        }
        return home.diff()
    }

    /** 随桌面读屏给模型的变动清单([HomeLedger.FIELD]);先把这一屏记进去。 */
    private fun homeChanges(s: ScreenSnapshot): JsonObject? {
        if (surface.id != "phone" || !s.launcher) return null
        noteHome(s)
        return home.json()
    }

    /** 动作之前的界面状态(不登记编号)和一帧画面,判效果用;读不到的为 null。 */
    class EffectProbe internal constructor(before: ScreenSnapshot?, frame: FrameGrid?) {
        var before: ScreenSnapshot? = before
            internal set
        var frame: FrameGrid? = frame
            internal set
        /** 动作之前就有还没给模型看过的提示条:之后再看到有,不能算这次动作引出来的。 */
        internal var toastedBefore: Boolean = false
    }

    /** 这次动作前看的那一眼,动作判完效果前留着:动作开始之前 Huanger 自己又动过界面时由 [reprobe] 重看。 */
    private var pendingProbe: EffectProbe? = null

    /** 这次动作的效果判完了(或不判了)。 */
    fun probeDone() { pendingProbe = null }

    /**
     * 动作开始之前 Huanger 自己动过界面(网页停留里轻轻滚了页面):重看一眼当作动作前的样子,免得把这点滚动算成动作的效果;
     * 模型手里那一屏的位置也已不准,标成过时。没有在等判效果的动作时什么也不做。
     */
    suspend fun reprobe() {
        val p = pendingProbe ?: return
        stale = true
        withTimeoutOrNull(EffectTuning.PROBE_MS) { p.before = peek(); p.frame = grid() }
    }

    /** 刚为按描述找目标读的一屏:给模型的 snapshotId 和端口原样的一屏;被 [probe] 取走或作废前有效。 */
    private var primed: Pair<String, ScreenSnapshot>? = null

    fun clearPrimed() { primed = null }

    /**
     * 动作前看一眼,最多花 [EffectTuning.PROBE_MS];来不及的部分为 null(之后只按端口的事实判)。
     * 动作用的正是刚按描述读的那一屏([snapshotId] 对得上)就用它,不再读一次。
     */
    suspend fun probe(snapshotId: String? = null): EffectProbe {
        val ready = primed?.takeIf { it.first == snapshotId }?.second
        primed = null
        if (ready != null) {
            var frame: FrameGrid? = null
            withTimeoutOrNull(EffectTuning.PROBE_MS) { frame = grid() }
            return EffectProbe(ready, frame).also { pendingProbe = it; it.toastedBefore = toastPending(ready) }
        }
        var before: ScreenSnapshot? = null
        var frame: FrameGrid? = null
        withTimeoutOrNull(EffectTuning.PROBE_MS) { before = peek(); frame = grid() }
        return EffectProbe(before, frame).also { pendingProbe = it; it.toastedBefore = toastPending(before) }
    }

    private suspend fun grid(): FrameGrid? = screenAttempt { screen.frameGrid() }

    /**
     * 动作成功之后判它对界面状态的实际效果(见 [ActionEffect]),写进结果的 effect 字段,并按效果给提示;结果的 changed 跟着效果走。
     * 动作之后已经读过([readsAtAction] 之后又读过,即结果里带了界面)就用那一份。否则:端口在动作里已等过界面(报了变没变或页面静没静)
     * 就直接看一眼,没等过才等界面稳定(上限 [EffectTuning.SETTLE_MS])。看起来没变时再等 [EffectTuning.RECHECK_MS] 重看一次(异步更新)。
     * 整个判断最多多花 [EffectTuning.BUDGET_MS],到了就按端口的事实下结论。只读界面、取画面,不做任何动作。
     * 界面变了而结果里没有新的界面时,标记模型手里的那份已过时([stale])。
     */
    suspend fun withEffect(
        r: ToolExecution, probe: EffectProbe, verb: Verb, readsAtAction: Int, target: UiElement?, region: List<Int>?, typed: String?,
        /** 按住拖动的按下点(千分位):给了就在结果里写这一下前后布局变了什么(见 [LayoutChange])。 */
        dragFrom: Pair<Int, Int>? = null,
        /** 按住拖动的松手点(千分位;跨页、落在「空位」上的由工具到了再定,这里是它实际松手的点)。 */
        dragTo: Pair<Int, Int>? = null,
    ): ToolExecution {
        val c = r.content
        val opened = c["opened"] as? JsonObject
        val port = PortFacts(
            changed = r.changed,
            switchedTo = (c["app_switched"] as? JsonPrimitive)?.content,
            verified = c["verification"] == JsonPrimitive("match"),
            loading = c["settled"] == JsonPrimitive(false),
            onUserScreen = opened?.takeIf { it["onUserScreen"] == JsonPrimitive(true) }?.let { (it["package"] as? JsonPrimitive)?.content },
        )
        val portWaited = r.changed != null || "settled" in c
        val fresh = reads > readsAtAction
        suspend fun judge(after: ScreenSnapshot?, frame: FrameGrid?) = ActionEffect.classify(
            verb, probe.before, after, port.copy(answered = !probe.toastedBefore && toastPending(after ?: probe.before)), FrameDiff.compare(probe.frame, frame, region), target, typed,
            pressedEnter = c["pressedEnter"] == JsonPrimitive(true), secret = c["secret"] == JsonPrimitive(true),
        )
        var effect: ActionEffect? = judge(null, null)
        // 动作之后看到的界面里新出现的「到上限了」的说法(看过两次时任一次有就算:提示条一会儿就消失)
        var limit: String? = null
        // 判效果时最后看到的那一屏:拖动的前后布局对比用它
        var seenAfter: ScreenSnapshot? = null
        withTimeoutOrNull(EffectTuning.BUDGET_MS) {
            if (!fresh && !portWaited) settle(EffectTuning.SETTLE_MS)
            val after = if (fresh) lastSnapshot else peek()
            seenAfter = after
            limit = LimitNotice.find(probe.before, after)
            effect = judge(after, grid())
            if (effect?.kind == EffectKind.NoEffect) {
                // 界面可能是异步更新的:再等一会儿重看一次,仍没变才算没效果
                delay(EffectTuning.RECHECK_MS)
                val again = peek()
                seenAfter = again ?: seenAfter
                limit = limit ?: LimitNotice.find(probe.before, again)
                effect = judge(again, grid())
            }
        }
        val layout = dragFrom?.let { (x, y) ->
            val before = probe.before ?: return@let null
            val after = seenAfter ?: return@let null
            val boxes = ScreenBoxes.of(before)
            val released = dragTo?.let { (tx, ty) -> ScreenBoxes.at(boxes.filter { it.name.isNotEmpty() }, tx, ty) }
            // 拖完读到的这一屏也记进变动账本(结果里没附整屏时模型看不到 homeChanges,下一次读屏会带)
            noteHome(after)
            LayoutChange.json(before, after, ScreenBoxes.at(boxes, x, y), released, takeDropTurns())
        }
        // 树读不出点的那一处(只在手机上判:网页没有树够不够用这回事):看不出变化不等于没点上
        val e = effect?.let { judged ->
            if (surface.id != "phone") return@let judged
            // 这次动作前读到的树优先;上一次读不到不能盖过这次读得到
            val quality = probe.before?.let { TreeAdequacy.ofTree(it).quality } ?: lastTree?.quality
            if (judged.kind == EffectKind.NoEffect && ActionEffect.treeBlind(verb, quality, probe.before, target, region)) judged.copy(treeBlind = true) else judged
        }?.let { judged ->
            // 树读不到、画面又只动了一点(改了一个数字):对一下落点那一行的屏上文字,变了就算小变化(0.7.0 上报 0cfd1094)
            if (!judged.treeBlind) return@let judged
            val beforeRow = lastOcrLines
            if (beforeRow.isEmpty()) return@let judged
            val afterRow = try {
                withTimeoutOrNull(OCR_WAIT_MS) { screen.readVisibleText() }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            if (OcrRowChange.changed(beforeRow, afterRow.orEmpty(), region) == true) judged.copy(kind = EffectKind.SmallChange, treeBlind = false) else judged
        } ?: return r
        if ("screen" !in c && e.kind != EffectKind.NoEffect) stale = true
        val changed = e.kind != EffectKind.NoEffect
        val hint = listOfNotNull(limit?.let { Feedback.format("effect.limit_reached", "text" to it.take(LIMIT_TEXT_MAX)) },
            EffectFeedback.hint(e, verb, portSwitched = "app_switched" in c || opened != null),
            Feedback["effect.stale"].takeIf { stale && e.kind != EffectKind.SmallChange }, (c["hint"] as? JsonPrimitive)?.content)
        val content = JsonObject(c - "hint" + ("effect" to e.toJson()) +
            (if ("changed" in c) mapOf("changed" to JsonPrimitive(changed)) else emptyMap()) +
            (if (verb == Verb.Scroll && e.kind == EffectKind.NoEffect) mapOf("atEnd" to JsonPrimitive(true)) else emptyMap()) +
            (if (stale) mapOf("interfaceStale" to JsonPrimitive(true)) else emptyMap()) +
            (limit?.let { mapOf("limitReached" to JsonPrimitive(it.take(LIMIT_TEXT_MAX))) } ?: emptyMap()) +
            (layout?.let { mapOf(LayoutChange.FIELD to it) } ?: emptyMap()) +
            (if (hint.isNotEmpty()) mapOf("hint" to JsonPrimitive(hint.joinToString(" "))) else emptyMap()))
        return r.with(content = content, changed = changed)
    }

    /** 模型上一次看到结果时屏上的 App:换了页之后,前一个 App 弹的提示条仍算它的。 */
    private var toastApp: String? = null

    private suspend fun toasts(packageName: String?, take: Boolean): List<String> =
        packageName?.let { p -> screenAttempt { screen.toasts(p, take) } }.orEmpty()

    private suspend fun toastPending(s: ScreenSnapshot?): Boolean = toasts(s?.packageName, take = false).isNotEmpty()

    /**
     * App 弹过、还没给模型看过的提示条(Toast)写进结果的 [TOAST_FIELD]。它不在控件树里,过几秒画面上也没了,
     * 事后截图、再读屏都看不到,只能在这里给。来得晚的(网络返回后才弹)随下一次结果给。
     */
    suspend fun withToasts(r: ToolExecution): ToolExecution {
        if (surface.id != "phone") return r
        val now = lastSnapshot?.packageName
        val texts = listOfNotNull(toastApp, now).distinct().flatMap { toasts(it, take = true) }.distinct()
        toastApp = now ?: toastApp
        if (texts.isEmpty()) return r
        return r.with(content = JsonObject(r.content + (TOAST_FIELD to JsonArray(texts.map(::JsonPrimitive)))))
    }

    /**
     * 树不够用时读到的屏上文字(OCR 行),按读屏编号留最近几屏;树够用的屏记空。路线锚点用它补字(见 RouteAnchors.before/after)。
     * [ocrSeq] 每读一屏加一:动作之后有没有新读过一屏。
     */
    private val ocrBySnapshot = object : LinkedHashMap<String, List<String>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?) = size > RECENT_SNAPSHOTS
    }
    var ocrSeq = 0
        private set
    var lastOcr: List<String> = emptyList()
        private set
    /** 同 [ocrBySnapshot],带位置(0–999 网格):先问关卡在树读不到的授权框上按落点认按钮(0.6.18 N1 rfy98a)。 */
    private val ocrLinesBySnapshot = object : LinkedHashMap<String, List<VisibleTextLine>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<VisibleTextLine>>?) = size > RECENT_SNAPSHOTS
    }
    var lastOcrLines: List<VisibleTextLine> = emptyList()
        private set

    /** 读过的最近几屏的样子:动作后是不是回到了读过的同一屏。 */
    private val seenScreens = SeenScreens()

    private fun rememberOcr(s: ScreenSnapshot, lines: List<VisibleTextLine>) {
        if (surface.id != "phone") return
        ocrBySnapshot[s.snapshotId] = lines.map { it.text }
        ocrLinesBySnapshot[s.snapshotId] = lines
        lastOcr = lines.map { it.text }
        lastOcrLines = lines
        ocrSeq++
    }

    /**
     * 此刻屏上的文字(OCR,去掉认错的行),不登记、不改模型手里的读屏。只在手机上读;受保护、读不到、超时为 null。
     * 购买名额结算用:树残缺的确认订单页上「立即支付」只在屏上文字里(0.7.2.0 13R 淘宝闪购)。
     */
    suspend fun ocrNow(s: ScreenSnapshot?, waitMs: Long = OCR_WAIT_MS): List<String>? = ocrLinesNow(s, waitMs)?.map { it.text }

    /** 同 [ocrNow],带位置(0–999 网格):按描述点、树里对不上时按屏上文字的框点(见 [TextAim.described])。 */
    suspend fun ocrLinesNow(s: ScreenSnapshot?, waitMs: Long = OCR_WAIT_MS): List<VisibleTextLine>? {
        if (surface.id != "phone" || s == null || s.protected || s.captureError != null || !s.hasWindow) return null
        val raw = try {
            withTimeoutOrNull(waitMs) { screen.readVisibleText() }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { e.rethrowAppAccess(); null } ?: return null
        return VisibleText.legible(raw)
    }

    /**
     * 把现读到的屏上文字记到 [snapshotId] 那一屏名下(0.7.3.11 N4):那一屏当时树够用、没读过屏上文字,
     * 可这一下落在没名字的大块区域上、又可能花钱,执行入口现读了一次。只补空的,不改读屏序号和路线锚点用的那几份。
     */
    fun keepOcrLines(snapshotId: String, lines: List<VisibleTextLine>) {
        if (surface.id == "phone" && lines.isNotEmpty() && ocrLinesBySnapshot[snapshotId].isNullOrEmpty()) ocrLinesBySnapshot[snapshotId] = lines
    }

    /** 那一屏树不够用时读到的屏上文字,带位置;没读过或树够用为空。 */
    fun ocrLinesFor(snapshotId: String?): List<VisibleTextLine> = snapshotId?.let { ocrLinesBySnapshot[it] }.orEmpty()

    /** 那一屏(按读屏编号)树不够用时读到的屏上文字;没读过或树够用为空。 */
    fun ocrFor(snapshotId: String?): List<String> = snapshotId?.let { ocrBySnapshot[it] }.orEmpty()

    /** 读屏序号 [seq] 之后又读过一屏:那一屏的屏上文字(树够用为空);没再读过为空。 */
    fun ocrSince(seq: Int): List<String> = if (ocrSeq > seq) lastOcr else emptyList()

    /** 最近一次读屏判的树够不够用;判效果时据此说「看不出变化」还是「没点上」。 */
    private var lastTree: TreeCheck? = null

    /**
     * 这一屏的树缺了一块或不能用(只在手机上判,和读屏结果里的 treeQuality 同一口径):光看树判不准时按最近一次读屏(读过屏上文字)的判断。
     * 按描述找输入框在树里找不到时,据此改看图找。
     */
    fun treeBlind(s: ScreenSnapshot): Boolean = surface.id == "phone" &&
        (TreeAdequacy.ofTree(s).quality ?: lastTree?.quality).let { it == TreeQuality.Partial || it == TreeQuality.Unusable }

    private suspend fun settle(ms: Long) {
        screenAttempt { screen.waitStable(ms) }
    }

    /** 读屏前刚从用户主屏挪回来的 App:和动作结果里的 opened 同样的字段,另带那句说明。 */
    private fun openedJson(o: OpenedElsewhere): JsonObject = JsonObject(o.toJson() + ("note" to JsonPrimitive(openedHint(o))))

    /**
     * 前台 App 打开着、窗口却读不到时给模型的说明(不是「没打开」,不要再启动);读得到或不知道前台是谁时为 null。
     */
    private fun unreadable(s: ScreenSnapshot): String? {
        val app = s.unreadableApp ?: return null
        if (s.elements.any { it.meaningful }) return null
        return Feedback.format("unreadable_window", "app" to app)
    }

    /**
     * 读不到是因为无障碍服务在哪块屏上都读不到窗口([ScreenSnapshot.accessibilityBlind])时的说明:照实说是闲晃的无障碍连接出了问题,
     * 不说成 App 的窗口受保护,也不引到「按截图坐标点」(点按同样发不出去)。截图上认得出字也用这一句:认得出字不等于点得动。
     * 0.7.2.1 Redmi Note 13R(13r-t1-zfb-bill-q0-X1-092843):模型照旧提示按截图点「我的」4 次全被拦,最后告诉用户
     * 「支付宝窗口被保护,请你手动点」——原因说错了,用户点完也读不到。
     */
    private fun blind(s: ScreenSnapshot): String? {
        if (!s.accessibilityBlind || s.elements.any { it.meaningful }) return null
        return Feedback.format(blindKey(s), "app" to (s.unreadableApp ?: s.packageName ?: "the app"))
    }

    /** 窗口不可读但截图可用时,保留「不要重复启动」,后续路线改用这棵树的 OCR/视觉回退。 */
    private fun unreadableHint(s: ScreenSnapshot, tree: TreeCheck, ocrStatus: String?): String {
        val fallback = treeHint(tree, ocrStatus) ?: return unreadable(s)!!
        return Feedback.format("unreadable_window.fallback", "app" to s.unreadableApp!!, "fallback" to fallback)
    }

    /** 这一次读到的界面状态:可读元素的文字、在哪、网页标题、输入框里的字。 */
    private fun interfaceRead(s: ScreenSnapshot, ocr: List<VisibleTextLine> = emptyList()): Observation {
        val f = inputFields(s)
        val place = s.web?.url?.let(Place::page) ?: s.packageName?.let(Place::app)
        return Observation(ObsKind.Read, observationText(s, ocr), source = surface.id, place = place, title = s.web?.title,
            trust = if (s.web != null) Trust.Untrusted else Trust.Trusted, inputs = InputHints(f.names, f.focused))
    }

    /**
     * 这一屏的树够不够用([TreeAdequacy]),和要补上的屏上文字(OCR,只留树里没有的、去掉认错的行)。
     * 树明显够用、受保护时不读字;判不准时读字再定;树不够用时一定读字:看不到图的主模型靠它,
     * 能看图的主模型也拿它的位置去点,证据账本(回答来源、核查)和 phone_collect 也只能从这里拿到屏上写着什么。
     */
    /**
     * [afterAction]:这次读屏是附在一个动作后面的。树够用时本来不认字;但动作后回到的是读过的同一屏(树和之前一个样)时,
     * 树说不出这一下做了什么,这时也认一次,把屏上有、树里没有的字交出去([TreeRead.offTree])。
     * 正式服上报 c55c344b(小米 14 淘宝买书):加购成功只弹了一个应用自己画的气泡,树里没有,购物车角标在树里还是旧数,
     * 模型以为没加上,同一本书反复加了四遍。
     */
    private suspend fun readTree(s: ScreenSnapshot, afterAction: Boolean = false): TreeRead {
        val tree = TreeAdequacy.ofTree(s)
        val lean = ai.xianhuang.agent.core.tool.LeanStep.on()
        val back = afterAction && !lean && tree.quality == TreeQuality.Adequate && seenScreens.seen(s)
        seenScreens.record(s)
        // 回放读屏核对页面只看树,认出的字没人用(见 LeanStep):不认字;交还模型时那次读屏照常认
        if (tree.quality == TreeQuality.Adequate || tree.quality == TreeQuality.Protected || lean) {
            rememberOcr(s, emptyList())
            val offTree = if (back) visibleText(s, OCR_WAIT_MS).first?.take(OFF_TREE_LINES)?.takeIf { it.isNotEmpty() } else null
            return TreeRead(tree, null, null, offTree).also { lastTree = it.tree }
        }
        val (ocr, status) = visibleText(s, if (tree.poor) OCR_WAIT_POOR_MS else OCR_WAIT_MS)
        val checked = TreeAdequacy.withText(tree, ocr)
        lastTree = checked
        rememberOcr(s, if (checked.poor) ocr.orEmpty() else emptyList())
        // 树不够用、屏上文字也一行没有:照实说为什么,模型才知道该看图找,而不是再读一次
        return TreeRead(checked, ocr, status.takeIf { quality(checked) != null && ocr.isNullOrEmpty() })
    }

    /**
     * 屏上树里没有的文字,和一行也没读到时的原因:empty(画面上没认出字)、illegible(认出的都是认错的)、
     * timeout(时限内没认完)、unavailable(端口给不出:没有画面、画面一直在大变)、failed(识别出错)。
     * 不读(网页、受保护、没窗口)时都为 null。树在读的过程中变了也照样读:字的位置来自画面本身,
     * 端口自己会等画面停稳,认的过程中整页变了会重认。
     */
    private suspend fun visibleText(s: ScreenSnapshot, waitMs: Long): Pair<List<VisibleTextLine>?, String?> {
        if (surface.id != "phone" || s.protected || s.captureError != null || !s.hasWindow) return null to null
        var timedOut = true
        val raw = try {
            withTimeoutOrNull(waitMs) { screen.readVisibleText().also { timedOut = false } }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { e.rethrowAppAccess(); return null to "failed" }
        if (raw == null) return null to if (timedOut) "timeout" else "unavailable"
        if (raw.isEmpty()) return raw to "empty"
        val legible = VisibleText.legible(raw)
        if (legible.isEmpty()) return legible to "illegible"
        return VisibleText.missing(s, legible) to null
    }

    /** 写进读屏结果的 treeQuality:只在手机上、树不够用时写(网页没有屏上文字可补)。 */
    private fun quality(tree: TreeCheck): String? = tree.quality?.takeIf { surface.id == "phone" && tree.poor }?.wire

    /** 树不够用时给模型的说明:屏上文字从哪来、怎么点;配了看图模型时再说没有字的图标怎么找;连字也读不到时说为什么、该怎么找。 */
    private fun treeHint(tree: TreeCheck, ocrStatus: String? = null): String? = when {
        quality(tree) == null -> null
        ocrStatus != null && locator != null -> Feedback.format("tree_poor.no_text.visual", "ocr" to ocrStatus)
        ocrStatus != null -> Feedback.format("tree_poor.no_text", "ocr" to ocrStatus)
        locator != null -> Feedback.format("tree_poor.visual", "tree_poor" to Feedback["tree_poor"])
        else -> Feedback["tree_poor"]
    }

    /**
     * 核查前再看一眼:此刻重新读这块屏(不登记编号,模型手里的 ref 不受影响),[withImage] 时另截一张图(防截屏页面不截);
     * 读到了时再加上能力另给的 [extra](网页正文的开头:读屏只有视口里的元素)。读不到也照样返回(没有观察)。
     */
    suspend fun freshLook(withImage: Boolean, extra: (suspend () -> Observation?)? = null): Look {
        val s = screenAttempt { screen.snapshot() }
        val png = if (withImage && s != null && !s.protected && s.captureError == null) {
            screenAttempt { screen.screenshotPng() }
        } else null
        // 树不够用时照样读屏上文字:核查要看的是屏上写着什么
        val seen = s?.let { interfaceRead(it, readTree(it).ocr.orEmpty()) }?.takeIf { it.text.isNotEmpty() }
        val more = if (s != null) extra?.invoke() else null
        // 这次任务动过桌面:核查拿到和模型同一份「相对任务开始时的变动」(复验:6 次报告说错,核查手里只有最后一屏)
        if (s != null) noteHome(s)
        val homeDelta = home.takeIf { it.started }?.let { h ->
            val lines = h.lines()
            if (lines.isEmpty() && !homeTouched) return@let null
            Observation(ObsKind.Read, if (lines.isEmpty()) HOME_UNCHANGED else HOME_CHANGED + "\n" + lines.joinToString("\n"), source = surface.id,
                place = s?.packageName?.let(Place::app), trust = Trust.Trusted)
        }
        return Look(listOfNotNull(seen, more, homeDelta), png, s?.protected == true)
    }

    /** 这次任务在桌面上拖过东西(phone_drag 在桌面程序上执行过):核查才需要那份变动清单。 */
    var homeTouched = false

    /** 「在哪」按这块屏的说法报(网页上是站点):和 observe 一样,手机与网页的「在哪」不混。 */
    private fun onSurface(o: JsonObject): JsonObject {
        val key = surface.family.placeKey
        if (key == ScreenFamily.APP_PLACE || ScreenFamily.APP_PLACE !in o) return o
        return JsonObject(o.filterKeys { it != ScreenFamily.APP_PLACE } + (key to (o[ScreenFamily.APP_PLACE] ?: JsonNull)))
    }
}

private const val PAGER_SETTLE_MS = 700L
private const val PAGER_SWIPE_MS = 220L
private const val PAGER_AFTER_MS = 350L
private const val PAGER_HOME_MS = 700L

/** 给核查的「桌面相对任务开始时的变动」那一条观察的开头(闲晃逐页读屏对比得出,不是模型说的)。 */
internal const val HOME_CHANGED = "桌面布局相对本次任务第一次读到时的变动(闲晃逐页读屏对比;只含读过的页):"
internal const val HOME_UNCHANGED = "桌面布局相对本次任务第一次读到时:读过的各页没有变动。"

/** 执行入口替 phone_drag 认好的东西:动手前的一屏、落点(点 / 格子 / 空位)、目标页。 */
internal class DragIntent(
    val before: ScreenSnapshot, val to: HomeDrag.Target, val toPage: DragArgs.Page?, val ontoNamed: Boolean = false,
    /** 按下处那样东西的名字(空白、读不到名字为 null)。 */
    val item: String? = null,
    /** 点名要落在上面的那样东西读到的名字。 */
    val ontoName: String? = null,
    /** 放进的文件夹该叫什么(参数 `folder`)。 */
    val folder: String? = null,
)

/** 这一屏输入框(不是提示语、不是密码框)里的字,和有输入焦点的那个;证据账本据此分辨输入框回显、接管时用户填的字。 */
internal fun inputFields(s: ScreenSnapshot): InputFields {
    val fields = s.elements.filter { it.editable && !it.hint && !it.secret && it.name.isNotBlank() }
    return InputFields(fields.map { it.name.replace('\n', ' ') }, fields.firstOrNull { it.focused }?.name?.replace('\n', ' '))
}

internal class InputFields(val names: List<String>, val focused: String?)

/**
 * 无障碍读不到窗口时用哪条说明:端口自愈过仍读不到([ScreenSnapshot.accessibilityLost])说「断了、马上停」,
 * 只是新页的窗口还没出来([ScreenSnapshot.windowPending])说「再看一次」,否则说「连接不正常、等一下再看」。
 */
internal fun blindKey(s: ScreenSnapshot): String =
    when {
        s.accessibilityLost -> "unreadable_window.accessibility_lost"
        s.windowPending -> "unreadable_window.pending"
        else -> "unreadable_window.accessibility"
    }

/** 一次读屏的树判断、补上的屏上文字,和树不够用而文字一行也没有时的原因(见 ScreenSession.visibleText)。 */
internal data class TreeRead(
    val tree: TreeCheck, val ocr: List<VisibleTextLine>?, val ocrStatus: String?,
    /** 树够用、动作后回到读过的同一屏时认出的、树里没有的字(见 ScreenSession.readTree);别的时候为 null。 */
    val offTree: List<VisibleTextLine>? = null,
)

/** C-1/C-15 配额常数:防止密集控件把只读可见文本或本机 OCR 挤出 6,000 字上限。 */
internal const val READ_ONLY_RESERVE_CHARS = 1_500
internal const val OCR_RESERVE_CHARS = 1_500
private const val READ_ONLY_JSON_MAX_ITEMS = 80
private const val READ_ONLY_JSON_MAX_CHARS = 1_500

/**
 * 提取非交互只读可见文本(C-1):
 * 1. 优先取端口直出的 [ScreenSnapshot.readOnlyTexts] (isVisibleToUser=true 但 bounds=[0,0,0,0]/<5px 的文本);
 * 2. 补充扫描 [ScreenSnapshot.windows] 中未生成可点击 ref(ref==null) 且非密码(secret==false) 的可见节点文本/描述;
 * 3. 与 [ScreenSnapshot.elements] 已有文本及自身重复项去重，避免导航栏/重复模板词饿死正文。
 */
internal fun readOnlyVisibleTexts(s: ScreenSnapshot): List<String> {
    val elementNames = HashSet<String>()
    for (e in s.elements) {
        if (!e.secret && e.name.isNotBlank()) elementNames += normalizeReadLine(e.name)
    }
    val out = LinkedHashSet<String>()
    fun addIfNew(raw: String?) {
        val clean = raw?.let(::normalizeReadLine)?.takeIf { it.isNotEmpty() } ?: return
        if (clean in elementNames) return
        out += clean
    }
    for (t in s.readOnlyTexts) addIfNew(t)
    fun walk(node: UiTreeNode) {
        if (!node.secret && node.ref == null) {
            addIfNew(node.text)
            addIfNew(node.description)
        }
        for (c in node.children) walk(c)
    }
    for (w in s.windows) {
        for (n in w.nodes) walk(n)
    }
    return out.toList()
}

private fun normalizeReadLine(raw: String): String =
    raw.replace('\n', ' ').replace('\r', ' ').trim()

private fun boundedReadOnlyForJson(lines: List<String>): List<String> {
    val out = mutableListOf<String>()
    var chars = 0
    for (line in lines) {
        if (out.size >= READ_ONLY_JSON_MAX_ITEMS) break
        val cost = line.length + if (out.isEmpty()) 0 else 1
        if (chars + cost > READ_ONLY_JSON_MAX_CHARS && out.isNotEmpty()) break
        out += if (line.length > READ_ONLY_JSON_MAX_CHARS) line.take(READ_ONLY_JSON_MAX_CHARS) else line
        chars += cost
    }
    return out
}

private val SPACES = Regex("\\s+")

/** 里面的小节点允许比外面那块多出这么一点(0–999 网格,取整误差)。 */
private const val INSIDE_SLACK = 2

/**
 * 屏上元素的文字,按界面顺序一行一个。能点的一整块(商品卡、订单行)的名字是里面各段字连起来的,里面每个小节点又各有一份:
 * 位置在它里面、字已经是它那一行里完整一段的不再写一遍。别处再出现的同样的字照写:「月经来了」「¥19.9」每一行各有一份,
 * 整屏只留第一份的话,后面那几行就缺了这一格(pld-meiyou-11:「11月14日」那天的「月经来了」只剩在底部按钮上)。
 * 输入框自己那一行一直写:账本靠它认出哪行是打进去的字(见 EvidenceLedger)。没有位置的(部分网页元素)照旧整屏去重。
 */
private fun elementLines(s: ScreenSnapshot): List<ElementLine> {
    val lines = ArrayList<ElementLine>()
    val unplaced = HashSet<String>()
    for (e in s.elements) {
        if (!e.meaningful || e.secret) continue
        val text = SPACES.replace(e.name, " ").trim()
        if (text.isEmpty()) continue
        val b = e.bounds
        if (b.size != 4) {
            if (!unplaced.add(text)) continue
        } else if (!e.editable && lines.any { o ->
                val a = o.bounds
                a.size == 4 && b[0] >= a[0] - INSIDE_SLACK && b[1] >= a[1] - INSIDE_SLACK && b[2] <= a[2] + INSIDE_SLACK && b[3] <= a[3] + INSIDE_SLACK &&
                    " $text " in " ${o.text} "
            }) continue
        lines += ElementLine(e.ref, text, b)
    }
    return lines
}

private class ElementLine(val ref: String, val text: String, val bounds: List<Int>)

/**
 * 只读文本([readOnlyVisibleTexts])插回控件树里的原位:每段写在树里排它后面的第一个元素行前面,树里没有的(端口直出、排在最后的)照旧放末尾。
 * 全堆在末尾时,滚到顶边、只剩一条线的日期会和它那条记录脱开:美柚记录页「11月14日 周六」落到屏末,上面只剩「18:17 月经来了」,
 * 看屏判分就说「11月14日没有对应的月经来了」,把答对的判成错(0.7.3.20 OPPO 实测)。
 */
private fun inPlace(s: ScreenSnapshot, names: List<ElementLine>, readOnly: List<String>): Pair<List<String>, List<String>> {
    if (readOnly.isEmpty()) return names.map { it.text } to readOnly
    val refs = names.mapTo(HashSet()) { it.ref }
    val left = readOnly.toMutableSet()
    val before = HashMap<String, MutableList<String>>()
    val waiting = ArrayList<String>()
    fun walk(n: UiTreeNode) {
        val ref = n.ref
        if (ref == null) {
            if (!n.secret) for (t in listOfNotNull(n.text, n.description)) normalizeReadLine(t).let { if (left.remove(it)) waiting += it }
        } else if (ref in refs && waiting.isNotEmpty()) {
            before.getOrPut(ref) { ArrayList() } += waiting
            waiting.clear()
        }
        for (c in n.children) walk(c)
    }
    for (w in s.windows) for (n in w.nodes) walk(n)
    return names.flatMap { before[it.ref].orEmpty() + it.text } to readOnly.filter { it in left || it in waiting }
}

/** 读屏的元素文字 + 只读可见文本 + 布局保真日历/网格行,一行一个(见 [elementLines]、[inPlace]);第一行是前台 App。没有文字时为空串。密码框里的字不记。 */
internal fun screenText(s: ScreenSnapshot): String {
    val lines = elementLines(s)
    val readOnly = readOnlyVisibleTexts(s)
    val gridRows = GridRowGrouper.formatRows(s)
    // 网页标题不在元素里,也是这一屏的事实(页面给的,和元素文字一样是待核对的材料);没有可读元素的网页也照样留着
    val title = s.web?.title?.takeIf { it.isNotBlank() }?.let { "网页标题:${it.replace('\n', ' ')}" }
    val dialog = s.web?.dialog?.let { "网页弹框(${it.kind}):${it.message.replace('\n', ' ')}" }
    if (lines.isEmpty() && readOnly.isEmpty() && gridRows.isEmpty() && title == null && dialog == null) return ""
    val where = s.web?.let { "当前网页:${it.url}" } ?: "当前 App:${s.packageName ?: "未知"}"
    val head = listOfNotNull(where, title, dialog)
    fun join(names: List<String>, tail: List<String>) = (head + names).joinToString("\n") to buildList {
        if (gridRows.isNotEmpty()) add("网格/日历行:\n" + gridRows.joinToString("\n"))
        if (tail.isNotEmpty()) add(tail.joinToString("\n"))
    }.joinToString("\n")
    val (placed, tail) = inPlace(s, lines, readOnly)
    join(placed, tail).let { (primary, extra) ->
        val whole = if (extra.isEmpty()) primary else "$primary\n$extra"
        if (whole.length <= MAX_READ_CHARS) return whole
    }
    // 装不下时只读文本照旧单独留一份配额,不跟着元素一起被截掉
    val (primary, extra) = join(lines.map { it.text }, readOnly)
    if (extra.isEmpty()) return primary.take(MAX_READ_CHARS)
    val extraQuota = minOf(extra.length, maxOf(READ_ONLY_RESERVE_CHARS, MAX_READ_CHARS - primary.length - 1)).coerceAtMost(MAX_READ_CHARS)
    val primaryQuota = (MAX_READ_CHARS - 1 - extraQuota).coerceAtLeast(0)
    return if (primaryQuota == 0) extra.take(MAX_READ_CHARS) else "${primary.take(primaryQuota)}\n${extra.take(extraQuota)}"
}

/** 一屏读屏文字里,文字识别补的那几行前面的小标题;看屏判分按它分开树读出的字和识别出的字。 */
internal const val OCR_HEAD = "屏幕可见文字(OCR):"

/** 无障碍文字(含只读文本通道)仍是主证据；本机 OCR 预留独立字符配额(C-15)，防 6,000 字截断抹零 OCR。 */
internal fun observationText(s: ScreenSnapshot, ocr: List<VisibleTextLine>): String {
    val tree = screenText(s)
    if (ocr.isEmpty()) return tree
    val ocrLines = LinkedHashSet<String>()
    for (line in ocr) {
        val clean = normalizeReadLine(line.text)
        if (clean.isNotEmpty()) ocrLines += clean
    }
    if (ocrLines.isEmpty()) return tree
    val ocrBlock = "$OCR_HEAD\n" + ocrLines.joinToString("\n")
    if (tree.isEmpty()) return ocrBlock.take(MAX_READ_CHARS)
    if (tree.length + 1 + ocrBlock.length <= MAX_READ_CHARS) return "$tree\n$ocrBlock"
    val ocrQuota = minOf(ocrBlock.length, maxOf(OCR_RESERVE_CHARS, MAX_READ_CHARS - tree.length - 1)).coerceAtMost(MAX_READ_CHARS)
    val treeQuota = (MAX_READ_CHARS - 1 - ocrQuota).coerceAtLeast(0)
    return if (treeQuota == 0) ocrBlock.take(MAX_READ_CHARS) else "${tree.take(treeQuota)}\n${ocrBlock.take(ocrQuota)}"
}

internal fun toPx(n: Int, size: Int) = (n * (size - 1) / 999.0).roundToInt()

/** 读屏结果里的页面弹框:模型要先用 web_interact 的 dialog 回话,页面才会接着跑。 */
internal fun dialogJson(d: PageDialog): JsonObject = buildJsonObject {
    put("kind", d.kind)
    put("message", d.message.take(PageDialog.MAX_MESSAGE))
    d.defaultText?.let { put("defaultText", it.take(PageDialog.MAX_MESSAGE)) }
    put("hint", Feedback["page_dialog"])
}
