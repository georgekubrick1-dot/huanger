package ai.xianhuang.agent.ui

/**
 * 「你在操作，晃儿已暂停」那张卡(用户在小窗里接管副屏,或在借出的网页上亲手操作)跟着谁走。纯逻辑,单测见 TakeoverPauseTest。
 *
 * 这张卡只跟着「此刻是不是你在操作」走,不跟着执行层此刻的状态走:接管时晃儿可能正好问你一句(决策卡),
 * 执行层的状态就从「已暂停」换成「等你回答」。0.6.16 按执行层状态记卡,一换就把暂停卡关成只读的死卡,
 * 「继续」「取消任务」都灰着,交回后也一直挂着(0.6.16.2 用户反馈)。现在:
 * - 你在操作(单屏小窗接管 = `TaskRun.handControl`,多屏某块屏接管 = `ComparisonScreen.handControl`,
 *   或执行层显示着这种暂停)→ 卡开着,「继续」= 交回、晃儿接着做,「取消任务」随时能点;
 * - 交回了(小窗「交回」、卡上「继续」、退出接管)→ 卡收起成一行「你已交回，晃儿继续」;
 *   任务结束 / 取消时卡还开着的,不写这行,直接不画;
 * - 同一轮里有没答的决策卡时两张各管各的:交回后这一轮回到等决策卡的状态(决策卡的状态在执行层,这里不碰)。
 * 卡按任务编号记在 [CardLedger](id 见 [id]),杀进程重开、转屏、换深色都按记下的结局画,不靠界面里的临时状态。
 *
 * 0.6.18.1:「你已交回，晃儿继续」这一行按交回的时刻([CardRecord.closedAt])排进对话流(见 bodyRows 的 marks),
 * 不再挂在一轮末尾跟着最底下走;同一轮里每接管一次记一张(第一次 [id],之后 [id]`-2`、`-3`…),每次交回各留一行在各自的时刻。
 */
internal object TakeoverPause {
    const val KIND = "paused"
    /** 交回了:卡收起成一行。 */
    const val HANDED_BACK = "handed_back"
    /** 任务结束 / 取消时卡还开着:不画。 */
    const val ENDED = "ended"

    fun id(runId: String) = "paused-$runId-takeover"

    /** 同一轮里第 [n] 次接管(从 1 数)的记录 id;第一次就是 [id],和 0.6.18 记下的对得上。 */
    fun id(runId: String, n: Int) = if (n <= 1) id(runId) else "${id(runId)}-$n"

    /** [recordId] 是不是 [runId] 这一轮的某次接管。 */
    fun isTakeover(recordId: String, runId: String): Boolean =
        recordId == id(runId) || recordId.startsWith(id(runId) + "-")

    /**
     * 交回后这么短的时间里又成了「你在操作」:认作同一次接管(交回那一下关卡还没放开、状态来回抖了一次),
     * 把刚关上的那张重新打开,不多出一行「已交回」。真的又接管一次总要比这久。
     */
    const val REGRAB_MS = 1_500L

    private val TAKEOVER_ID = Regex("-takeover(-\\d+)?$")

    /**
     * 此刻是不是你在操作。[handControl] 单屏小窗接管;[screenHandControl] 多屏并行时有一块屏在接管;
     * [recording] 正在录制路书(那是「你在示范」,有自己的「录完了」,不出这张卡);
     * [pausedForUserOnPage] 执行层正显示着「你在操作，晃儿已暂停」(借出的网页上动了手)。
     */
    fun live(handControl: Boolean, recording: Boolean, pausedForUserOnPage: Boolean, screenHandControl: Boolean = false): Boolean =
        !recording && (handControl || screenHandControl || pausedForUserOnPage)

    /**
     * 卡上(或胶囊上)的「继续」是不是就等于交回:小窗接管中是;多屏并行时有一块屏在接管([screenHandControl])也是,交回的是那块屏;
     * 录制路书时不是(那要点「录完了」)。
     * 不是的时候「继续」照旧只放开任务关卡(`TaskRun.resume`)。
     */
    fun resumeHandsBack(handControl: Boolean, recording: Boolean, screenHandControl: Boolean = false): Boolean =
        (handControl || screenHandControl) && !recording

    /**
     * 此刻的「你在操作」是你自己在小窗里抢的屏(单屏 [handControl] 或多屏某块屏 [screenHandControl]),不是晃儿发了接管卡
     * (见 [ai.xianhuang.agent.task.TakeoverNotes.byCard];[interactions] 是这一轮的来回)。
     * 自己抢屏时对话里只留一行灰字「你已接管<App>，等待交回」,不开「接管卡·已暂停(取消任务 / 继续)」:
     * 交回和停止由小窗里的「交回」和停止键承担(0.7.1,r4/r5 V2357A 复现 608ca8ed5 没修全)。
     * 借出的网页上动了手(两个都是 false)不算,照旧开卡。
     */
    fun selfGrab(handControl: Boolean, screenHandControl: Boolean, interactions: List<ai.xianhuang.agent.core.agent.Interaction>): Boolean =
        (handControl || screenHandControl) && !ai.xianhuang.agent.task.TakeoverNotes.byCard(interactions)

    /**
     * 开着的「你在操作，晃儿已暂停」卡画不画:你在操作([takeoverLive])且不是自己抢屏([selfGrab])。
     * 自己抢屏时账本里照样记一张(不画),交回时收成一行「你已交回，晃儿继续」排在交回的时刻;
     * 执行层那张「已暂停」状态卡也照样不画(见 exchange 里的 StatusCard 条件,跟着 [takeoverLive] 走)。
     */
    fun showCard(takeoverLive: Boolean, selfGrab: Boolean): Boolean = takeoverLive && !selfGrab

    /** 卡不再等你时记下的结局:任务已不在进行算 [ENDED],否则就是交回了。 */
    fun outcome(taskActive: Boolean): String = if (taskActive) HANDED_BACK else ENDED

    /**
     * 把这一轮([runId],[taskActive] 任务还在进行)的接管暂停卡记进 [ledger]:[liveRun] 是此刻你在操作的那一轮
     * (没有为 null)。是这一轮 → 开着;不是了 → 记下结局关上(交回 / 任务停了)。重进、转屏后重放也只得到同一结果。
     */
    fun sync(ledger: CardLedger, conversationId: String, runId: String, taskActive: Boolean, liveRun: String?, why: String) {
        val mine = ledger.of(conversationId).filter { it.kind == KIND && isTakeover(it.id, runId) }
        if (runId == liveRun) {
            if (mine.any { !it.closed }) return
            val last = mine.maxByOrNull { it.at }
            // 交回那一下抖回来:还是那一张,重新开着
            if (last != null && last.outcome == HANDED_BACK && last.closedAt > 0 && ledger.now() - last.closedAt < REGRAB_MS) {
                ledger.reopen(conversationId, last.id)
                return
            }
            ledger.open(conversationId, id(runId, mine.size + 1), KIND, question = why)
        } else mine.filter { !it.closed }.forEach { ledger.decide(conversationId, it.id, outcome = outcome(taskActive)) }
    }

    enum class Shape {
        /** 收起成一行「你已交回，晃儿继续」。 */
        Line,
        /** 只读的旧暂停卡(别的原因的暂停,点过了 / 过去了)。 */
        ReadOnlyCard,
        /** 不画。 */
        None,
    }

    /**
     * 一条记下的、已经不在等你的暂停卡怎么画(此刻开着的那张由界面按 [live] 直接画,不走这里)。
     * 0.6.16 留下的旧记录(id 按原因的哈希,关上时没记结局)里原因是「你在操作」的,也收成一行,不再画成灰卡;
     * 别的原因的旧暂停卡(挪到主屏、助手不可用……)照旧是只读的卡。
     */
    fun shape(r: CardRecord, userOnPageWhy: String): Shape = when {
        r.kind != KIND || !r.closed -> Shape.None
        TAKEOVER_ID.containsMatchIn(r.id) -> if (r.outcome == ENDED) Shape.None else Shape.Line
        r.question == userOnPageWhy -> Shape.Line
        else -> Shape.ReadOnlyCard
    }

    /**
     * 这张过去了的暂停卡在对话流里排在哪个时刻(见 bodyRows 的 marks):收成一行的按交回那一刻([CardRecord.closedAt]),
     * 只读的旧暂停卡按它出现的那一刻([CardRecord.at]),和提问卡按提出的时刻排一样。
     * 不画的、没记下关上时刻的(0.6.18 之前的记录)为 null:照旧画在一轮末尾。
     */
    fun placeAt(r: CardRecord, userOnPageWhy: String): Long? = when (shape(r, userOnPageWhy)) {
        Shape.Line -> r.closedAt.takeIf { it > 0 }
        Shape.ReadOnlyCard -> r.at.takeIf { it > 0 && r.closedAt > 0 }
        Shape.None -> null
    }

    /**
     * 这一轮([runId])记下的、过去了的暂停卡里要画的那些(按出现先后)。[takeoverLive] 此刻你又在操作、账本还没跟上
     * (交回后关卡还没放开的那一下,或刚又接管、新的一张还没记下)时,最近那张接管不画,只画开着的那张,不同时留一行「已交回」。
     */
    fun past(runId: String?, records: List<CardRecord>?, takeoverLive: Boolean, userOnPageWhy: String): List<CardRecord> {
        if (runId == null) return emptyList()
        val mine = records.orEmpty().filter { it.kind == KIND && it.id.startsWith("paused-$runId-") }
        val catchingUp = takeoverLive && mine.none { isTakeover(it.id, runId) && !it.closed }
        val latest = mine.filter { isTakeover(it.id, runId) }.maxByOrNull { it.at }?.id
        return mine.filter { it.closed && shape(it, userOnPageWhy) != Shape.None && !(catchingUp && it.id == latest) }.sortedBy { it.at }
    }

    /** [past] 里按时刻排进对话流的那些(见 [placeAt]),给 bodyRows。 */
    fun marks(runId: String?, records: List<CardRecord>?, takeoverLive: Boolean, userOnPageWhy: String): List<BodyMark> =
        past(runId, records, takeoverLive, userOnPageWhy).mapNotNull { r -> placeAt(r, userOnPageWhy)?.let { BodyMark(r.id, it) } }
}
