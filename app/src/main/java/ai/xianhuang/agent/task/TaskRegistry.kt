package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.run.MemoryRunStore
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunPhase
import ai.xianhuang.agent.core.run.RunStore
import ai.xianhuang.agent.core.run.StoredRun
import ai.xianhuang.agent.core.uistate.AppWait
import kotlinx.coroutines.CompletableDeferred

sealed interface StartResult<out R> {
    data class Started<R>(val run: R) : StartResult<R>
    /** 超出并行上限,排在队里第 [position] 个。 */
    data class Queued<R>(val run: R, val position: Int) : StartResult<R>
    /** 这个对话已经有任务(在跑或在排队):照 M1 规则不收,由对话自己排队。 */
    data object AlreadyRunningInConversation : StartResult<Nothing>
}

/**
 * 按对话索引的运行中任务、并行上限与跨任务的全局锁。
 *
 * 两层名额(0.7.1.2):
 * - 开跑名额 [activeCap]:同时在跑(含不碰手机的问答、读日程、网页搜索)的任务最多几个,超出的在 [queued] 里排着,
 *   收尾时放出来。这是防模型调用和内存被打满的安全上限,不是并行上限。
 * - 屏名额 [limit](并行上限,见 [ParallelCapability]):任务第一次要建副屏(打开、点 App、截屏读屏)时经 [awaitScreen] 占一块,
 *   满了就在那一步等,别的任务收尾交还时按先后放给等着的。不操作手机的任务从头到尾不占。
 * 没给 [activeCap] 时它就等于 [limit],即旧的「开跑就占名额」。
 * [create] 在登记时建任务对象;R 在产品里是 [TaskRun],测试里换成普通对象。
 */
class TaskCenter<R : Any>(
    private val limit: () -> ParallelLimit,
    private val conversationOf: (R) -> String,
    /** 任务的唯一编号(通知按钮带着它);同一对话前后两个任务的编号不同。 */
    private val keyOf: (R) -> String,
    val store: RunStore = MemoryRunStore(),
    val resources: ResourceScheduler = ResourceScheduler(),
    private val now: () -> Long = System::currentTimeMillis,
    private val activeCap: (() -> Int)? = null,
    private val create: (conversationId: String, goal: String) -> R,
) {
    /** 等一块屏的运行中任务:[since] 开始等的时刻,[granted] 轮到它时完成。 */
    private class ScreenWait<R>(val run: R, val since: Long, val granted: CompletableDeferred<Unit> = CompletableDeferred())

    private val running = mutableListOf<R>()
    /** 占着屏名额的任务,都在 [running] 里;收尾时交还(只交一次)。 */
    private val holders = mutableListOf<R>()
    private val screenWaiters = mutableListOf<ScreenWait<R>>()
    private val queued = mutableListOf<R>()
    /** 每个排队任务排上的时刻(按对象认);放出来、取消时删掉。 */
    private val queuedSince = java.util.IdentityHashMap<R, Long>()
    private val deferred = ArrayDeque<Pair<String, String>>()
    /** 迁移中的调用方继续从这里拿资源，实际所有权归 [resources]。 */
    val clipLock get() = resources.clipboard
    val takeoverQueue get() = resources.takeoverQueue

    @Synchronized
    /**
     * [epoch] 是创建/入队这一刻对话的持久代次(由调用方从 ConversationStore 取),随运行账本一起存下;
     * 对话随后被删时它的代次加一,这次运行的收尾写回就成了过期的,不会再写回来。
     */
    fun tryStart(conversationId: String, goal: String, queueInConversation: Boolean = false, epoch: Long = 0): StartResult<R> {
        val sameConversation = byConversation(conversationId) != null
        if (sameConversation && !queueInConversation) return StartResult.AlreadyRunningInConversation
        val run = create(conversationId, goal)
        return if (!sameConversation && running.size < cap()) {
            store.save(StoredRun(RunId(keyOf(run)), conversationId, goal, RunPhase.Preparing, epoch = epoch))
            running += run
            StartResult.Started(run)
        } else {
            store.save(StoredRun(RunId(keyOf(run)), conversationId, goal, RunPhase.Queued, epoch = epoch))
            queued += run
            queuedSince[run] = now()
            StartResult.Queued(run, queued.size)
        }
    }

    /** 同时在跑的上限:安全上限,至少和屏名额一样多。 */
    private fun cap(): Int = maxOf(activeCap?.invoke() ?: 0, limit().max).coerceAtLeast(1)

    @Synchronized fun runs(): List<R> = running + queued
    @Synchronized fun screenHolders(): List<R> = holders.toList()
    @Synchronized fun screenWaiting(): List<R> = screenWaiters.map { it.run }
    @Synchronized fun holdsScreen(run: R): Boolean = holders.any { it === run }

    /**
     * 任务 [run] 第一次要用副屏:已经占着、或屏名额有空(且没人排在前面)就当场占下返回;否则排进等屏的队,
     * 先调 [onWait](排在第几个),挂起到前面的任务交还名额。等的时候被取消(停止、暂停)就离开队伍,不占名额。
     * 不在跑的任务(已收尾、或从没登记)不占也不等,直接返回。返回时已占着(或不受管)。
     */
    suspend fun awaitScreen(run: R, onWait: (position: Int) -> Unit = {}) {
        val wait: ScreenWait<R>
        val position: Int
        synchronized(this) {
            // 上限刚变大(设置、会员)时先放给已经在等的
            grantScreens()
            if (holders.any { it === run } || running.none { it === run }) return
            if (screenWaiters.isEmpty() && holders.size < limit().max) { holders += run; return }
            wait = screenWaiters.firstOrNull { it.run === run } ?: ScreenWait(run, now()).also { screenWaiters += it }
            position = screenWaiters.indexOf(wait) + 1
        }
        onWait(position)
        try {
            wait.granted.await()
        } finally {
            synchronized(this) { if (!wait.granted.isCompleted) screenWaiters.remove(wait) }
        }
    }

    /** 屏名额有空就按先后放给等着的。只在锁内调用。 */
    private fun grantScreens() {
        while (screenWaiters.isNotEmpty() && holders.size < limit().max) {
            val w = screenWaiters.removeAt(0)
            holders += w.run
            w.granted.complete(Unit)
        }
    }
    @Synchronized fun running(): List<R> = running.toList()
    @Synchronized fun queued(): List<R> = queued.toList()
    @Synchronized fun isQueued(run: R): Boolean = queued.any { it === run }
    @Synchronized fun byConversation(id: String): R? = runs().firstOrNull { conversationOf(it) == id }
    @Synchronized fun byKey(key: String): R? = runs().firstOrNull { keyOf(it) == key }

    /**
     * 任务 [owner] 要在自己的屏上开 [pkg]:没人占、自己占着、或占着的任务已经不在用它([stillUsed] 为假,
     * 比如 App 自己关掉了)时占下并返回 true;否则另一个任务正在用,返回 false。查与占在同一把锁里,两个任务同时开同一个 App 只有一个能成。
     */
    @Synchronized
    fun reserve(pkg: String, owner: String, stillUsed: () -> Boolean): Boolean {
        return resources.reserveApp(pkg, owner, { byKey(it) != null }, stillUsed)
    }

    /** 任务 [owner] 此刻能不能占 [pkg](只查不占,规则同 [reserve])。 */
    @Synchronized
    fun appFree(pkg: String, owner: String, stillUsed: () -> Boolean): Boolean =
        resources.appFree(pkg, owner, { byKey(it) != null }, stillUsed)

    /**
     * 任务 [owner] 等别的任务放开 [pkg],最多 [timeoutMs](见 [ResourceScheduler.awaitApp]:互相等的不等)。
     * 挂起着等,不拿这里的锁;在不在跑按开始等那一刻的任务名单认。
     */
    suspend fun awaitApp(pkg: String, owner: String, timeoutMs: Long, free: suspend () -> Boolean): AppWait {
        val active = synchronized(this) { runs().map(keyOf).toSet() }
        return resources.awaitApp(pkg, owner, timeoutMs, { it in active }, free)
    }

    /** 还在排队就移出队伍并返回 true(调用方记为已取消);已经开跑返回 false,由任务自己取消。 */
    @Synchronized
    fun cancelIfQueued(run: R): Boolean {
        if (queued.none { it === run }) return false
        store.get(RunId(keyOf(run)))?.let { store.save(it.copy(phase = RunPhase.Ended)) }
        queuedSince.remove(run)
        return queued.removeAll { it === run }
    }

    /**
     * 排队看门狗:两条队(等开跑的 [queued]、等屏的)的队首排了 [waitMs] 以上,挡着它的任务里有已经结束或正在收尾
     * ([ending] 给出开始收尾的时刻)且收尾已超过 [graceMs] 的,返回这些任务(调用方记诊断后对它们调 [onEnded] 强制放行)。
     * 等开跑的被所有在跑的任务挡着,等屏的只被占着屏的挡着。队首没排够久、或挡着的都还在正常干活,返回空。
     */
    @Synchronized
    fun stuckHolders(waitMs: Long, graceMs: Long, ending: (R) -> Long?): List<R> {
        val t = now()
        val startBlocked = queued.firstOrNull()?.let(queuedSince::get)?.let { t - it >= waitMs } == true
        val screenBlocked = screenWaiters.firstOrNull()?.let { t - it.since >= waitMs } == true
        val blockers = when {
            startBlocked -> running
            screenBlocked -> holders
            else -> return emptyList()
        }
        return blockers.filter { r -> ending(r)?.let { t - it >= graceMs } == true }
    }

    /** 有任务在排队(等开跑或等屏):看门狗据此决定要不要接着看。 */
    @Synchronized fun anyWaiting(): Boolean = queued.isNotEmpty() || screenWaiters.isNotEmpty()

    /** 最早排上的那个(等开跑或等屏)排上的时刻;没人排为 null。只用于诊断。 */
    @Synchronized fun oldestWait(): Long? = (queuedSince.values + screenWaiters.map { it.since }).minOrNull()

    /** [run] 排上队的时刻;不在队里为 null。 */
    @Synchronized fun queuedAt(run: R): Long? = queuedSince[run]

    /**
     * 任务结束(或排队时被取消);返回因此从队里放出来、该开始跑的任务。占着屏名额的交还(放给等屏的),
     * 在等屏的离开队伍。同一个任务重复调用(正常收尾和看门狗都来交)只算第一次,不会多交还名额。
     */
    @Synchronized
    fun onEnded(run: R): List<R> {
        if (queued.removeAll { it === run }) { queuedSince.remove(run); return emptyList() }
        if (!running.removeAll { it === run }) return emptyList()
        holders.removeAll { it === run }
        screenWaiters.filter { it.run === run }.forEach { screenWaiters.remove(it); it.granted.cancel() }
        resources.releaseOwner(keyOf(run))
        grantScreens()
        val started = mutableListOf<R>()
        while (queued.isNotEmpty() && running.size < cap()) {
            val index = queued.indexOfFirst { candidate ->
                running.none { conversationOf(it) == conversationOf(candidate) } &&
                    queued.takeWhile { it !== candidate }.none { conversationOf(it) == conversationOf(candidate) }
            }
            if (index < 0) break
            val next = queued.removeAt(index)
            queuedSince.remove(next)
            running += next
            store.get(RunId(keyOf(next)))?.let { store.save(it.copy(phase = RunPhase.Preparing)) }
            started += next
        }
        return started
    }

    @Synchronized fun markRunning(run: R) {
        store.get(RunId(keyOf(run)))?.let { store.save(it.copy(phase = RunPhase.Running, roundInProgress = true)) }
    }

    /** 详细记录已经开出:账本只存它的编号,进程重启后可以读取事件生成交代。 */
    @Synchronized fun markRecord(run: R, recordId: String) {
        store.get(RunId(keyOf(run)))?.let { store.save(it.copy(recordId = recordId)) }
    }

    @Synchronized fun markResult(run: R, reply: String?, deliveryId: String? = null, successful: Boolean? = null) {
        store.get(RunId(keyOf(run)))?.let { store.save(it.copy(phase = RunPhase.Aftercare, reply = reply,
            deliveryId = deliveryId, runSucceeded = successful)) }
    }

    @Synchronized fun markDelivered(run: R) {
        store.get(RunId(keyOf(run)))?.let { store.save(it.copy(phase = RunPhase.Ended, roundInProgress = false)) }
    }

    /**
     * 收尾边界收到、已经不能注入原 Run 的用户原话:这个对话此刻没有任务就返回 true(调用方当场开始);
     * 还有就留下返回 false,等它收尾后由 [takeReady] 交出。查与留在同一把锁里,和 [onEnded] 不会错开。
     */
    @Synchronized fun deferOrStart(threadId: String, text: String): Boolean {
        if (byConversation(threadId) == null) return true
        deferred += threadId to text
        return false
    }

    /** 留下的话里,所在对话已经没有任务的那些(按到的先后),取走。 */
    @Synchronized fun takeReady(): List<Pair<String, String>> {
        val ready = deferred.filter { (threadId, _) -> byConversation(threadId) == null }
        deferred.removeAll { (threadId, _) -> byConversation(threadId) == null }
        return ready
    }
}

/** 迁移期旧名称，现有调用方和测试仍可逐步转到 TaskCenter。 */
typealias TaskRegistry<R> = TaskCenter<R>
