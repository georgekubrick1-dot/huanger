package ai.xianhuang.agent.routebook

import ai.xianhuang.agent.account.cardui.CardOutcome
import ai.xianhuang.agent.account.cardui.CardPage
import ai.xianhuang.agent.account.cardui.CardQuery
import ai.xianhuang.agent.account.cardui.CardReportReason
import ai.xianhuang.agent.account.cardui.CardSort
import ai.xianhuang.agent.account.cardui.CardUse
import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.account.LikeState
import ai.xianhuang.agent.account.cardui.MyCardsPage
import ai.xianhuang.agent.account.cardui.ReportView
import ai.xianhuang.agent.account.cardui.RouteCard
import ai.xianhuang.agent.account.cardui.RoutebookCardClient
import ai.xianhuang.agent.account.cardui.SceneList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 路书卡片接口(见 [RoutebookCardClient]);单测换成假的。 */
interface CardBackend {
    suspend fun cards(query: CardQuery, cursor: String?): CardPage
    suspend fun detail(shareId: String): RouteCard
    suspend fun like(shareId: String, on: Boolean): LikeState
    suspend fun use(shareId: String): CardUse
    suspend fun report(shareId: String, reason: CardReportReason, description: String?): ReportView
    suspend fun scenes(): SceneList
    suspend fun mine(): MyCardsPage
    suspend fun used(): CardPage
    suspend fun shareMine(shareId: String)
    suspend fun withdraw(shareId: String): Int
}

class ClientCardBackend(private val c: RoutebookCardClient, private val old: RoutebookBackend) : CardBackend {
    override suspend fun cards(query: CardQuery, cursor: String?) = c.cards(query, cursor)
    override suspend fun detail(shareId: String) = c.detail(shareId)
    override suspend fun like(shareId: String, on: Boolean) = c.like(shareId, on)
    override suspend fun use(shareId: String) = c.use(shareId)
    override suspend fun report(shareId: String, reason: CardReportReason, description: String?) = c.report(shareId, reason, description)
    override suspend fun scenes() = c.scenes()
    override suspend fun mine() = c.mine()
    override suspend fun used() = c.used()
    // 待分享 → 已分享、撤回仍走 /me/routes/:id(契约 §3.8 复用),id 就是卡片 shareId
    override suspend fun shareMine(shareId: String) { old.shareMine(shareId) }
    override suspend fun withdraw(shareId: String) = old.withdraw(shareId)
}

private fun Throwable.signedOutCard() = this is HuangerError && status == 401

/** 广场一屏:分类条、App 筛选、结果筛选(默认只看办成的)、排序、卡片流和打开的详情。 */
data class CardPlazaUi(
    val query: CardQuery = CardQuery(),
    val scenes: SceneList? = null,
    val items: Load<List<RouteCard>> = Load.Loading,
    val next: String? = null,
    val loadingMore: Boolean = false,
    /** 出现过的 App(包名 → 名字),给 App 下拉;只增不减。 */
    val apps: Map<String, String> = emptyMap(),
    val detail: Load<RouteCard>? = null,
) {
    /** 选了场景、这类一张也没有:列表画「还没有这类路书」。 */
    val sceneEmpty: Boolean get() = query.scene != null && (items as? Load.Ready)?.data?.isEmpty() == true
}

class CardPlazaViewModel(
    private val scope: CoroutineScope,
    private val backend: CardBackend,
    private val signedIn: () -> Boolean,
) {
    private val _ui = MutableStateFlow(CardPlazaUi())
    val ui: StateFlow<CardPlazaUi> = _ui.asStateFlow()
    private val _notices = MutableSharedFlow<Notice>(extraBufferCapacity = 4)
    val notices: SharedFlow<Notice> = _notices.asSharedFlow()
    private var job: Job? = null
    private var liking: Job? = null

    sealed interface Notice {
        data object Reported : Notice
        data object AlreadyReported : Notice
        data class Failed(val message: String?) : Notice
    }

    private var scenesJob: Job? = null

    fun start() {
        refresh()
    }

    /** 场景清单:取一次;没取到(没登录、网络失败)场景条不显示,下次刷新再取。 */
    private fun loadScenes() {
        if (!signedIn() || _ui.value.scenes != null || scenesJob?.isActive == true) return
        scenesJob = scope.launch {
            val s = try { backend.scenes() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (s != null) _ui.update { it.copy(scenes = s) }
        }
    }

    fun scene(code: String?) = change { it.copy(scene = code) }
    fun apps(pkgs: List<String>) = change { it.copy(apps = pkgs.distinct().take(CardQuery.MAX_APPS)) }
    fun outcome(o: String) = change { it.copy(outcome = o) }
    fun sort(s: CardSort) = change { it.copy(sort = s) }

    private fun change(f: (CardQuery) -> CardQuery) {
        val q = f(_ui.value.query)
        if (q == _ui.value.query) return
        _ui.update { it.copy(query = q) }
        refresh()
    }

    /** 刷新(含下拉刷新):保留当前的场景和其它筛选,只重取列表;场景清单没取到时顺带再取。 */
    fun refresh() {
        if (!signedIn()) { _ui.update { it.copy(items = Load.Error(null, true)) }; return }
        loadScenes()
        val q = _ui.value.query
        job?.cancel()
        _ui.update { it.copy(items = (it.items as? Load.Ready)?.copy(refreshing = true) ?: Load.Loading, next = null) }
        job = scope.launch {
            try {
                val page = backend.cards(q, null)
                _ui.update { it.copy(items = Load.Ready(page.items), next = page.nextCursor, apps = it.apps + appsOf(page.items).filterKeys { k -> k !in it.apps }) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                _ui.update { it.copy(items = Load.Error(e.message, e.signedOutCard())) }
            }
        }
    }

    fun more() {
        val u = _ui.value
        val cursor = u.next ?: return
        val have = (u.items as? Load.Ready)?.data ?: return
        if (u.loadingMore) return
        _ui.update { it.copy(loadingMore = true) }
        scope.launch {
            try {
                val page = backend.cards(u.query, cursor)
                val ids = have.map { it.shareId }.toSet()
                _ui.update { it.copy(items = Load.Ready(have + page.items.filter { c -> c.shareId !in ids }), next = page.nextCursor, loadingMore = false) }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { _ui.update { it.copy(loadingMore = false) } }
        }
    }

    /** 打开详情:先摆列表里那张的摘要,详情回来再换;不在了(404/410)显示出错。 */
    fun open(card: RouteCard) {
        _ui.update { it.copy(detail = Load.Ready(card, refreshing = true)) }
        scope.launch {
            val r: Load<RouteCard> = try { Load.Ready(backend.detail(card.shareId)) } catch (e: CancellationException) { throw e } catch (e: HuangerError) {
                if (e.status == 404 || e.status == 410) Load.Error(e.message) else Load.Ready(card)
            } catch (_: Exception) { Load.Ready(card) }
            _ui.update { if (it.detail != null) it.copy(detail = r) else it }
        }
    }

    fun closeDetail() = _ui.update { it.copy(detail = null) }

    /** 点赞:乐观更新,服务器为准,失败退回;连点只算最后一次。 */
    fun toggleLike() {
        val d = (_ui.value.detail as? Load.Ready)?.data ?: return
        val on = !d.likedByMe
        fun apply(count: Int, liked: Boolean) = _ui.update { u ->
            val det = (u.detail as? Load.Ready)?.let { r -> if (r.data.shareId != d.shareId) r else r.copy(data = r.data.copy(likedByMe = liked, stats = r.data.stats.copy(likes = count))) } ?: u.detail
            val items = (u.items as? Load.Ready)?.let { r -> r.copy(data = r.data.map { if (it.shareId == d.shareId) it.copy(stats = it.stats.copy(likes = count)) else it }) } ?: u.items
            u.copy(detail = det, items = items)
        }
        apply((d.stats.likes + if (on) 1 else -1).coerceAtLeast(0), on)
        liking?.cancel()
        liking = scope.launch {
            try { val r = backend.like(d.shareId, on); apply(r.likeCount, r.likedByMe) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { apply(d.stats.likes, d.likedByMe) }
        }
    }

    fun report(card: RouteCard, reason: CardReportReason, description: String?) {
        scope.launch {
            try {
                val r = backend.report(card.shareId, reason, description)
                _notices.tryEmit(if (r.created) Notice.Reported else Notice.AlreadyReported)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { _notices.tryEmit(Notice.Failed(e.message)) }
        }
    }

    private fun appsOf(items: List<RouteCard>): Map<String, String> =
        items.flatMap { it.apps }.filter { it.packageName.isNotBlank() }.associate { it.packageName to it.name.ifBlank { it.packageName } }
}

/** 我的路书:我分享的(办成 / 卡住,待分享可一键分享)、我用过的(可以再用一次);顶上两条线的等级也从这里来。 */
/**
 * 我的路书筛完场景后的两组卡([shared]、[used] 为 null = 那组还没读到或读失败)。
 * [allEmpty]:选了场景且两组都读到、都是空 → 整页只画一句「你还没有这类路书」,不画两组;
 * 只有一组空时,在那组标题下画小字(还没分享过 / 还没用过这类路书),不画整页空状态。
 */
data class MineSceneView(val shared: List<RouteCard>?, val used: List<RouteCard>?, val allEmpty: Boolean)

data class MyCardsUi(
    val shared: Load<MyCardsPage> = Load.Loading,
    val used: Load<List<RouteCard>> = Load.Loading,
    /** 场景条选中的场景 code;null =「全部」。按卡片自己的场景本机筛,切页签、下拉刷新都不丢。 */
    val scene: String? = null,
)

class MyCardsViewModel(
    private val scope: CoroutineScope,
    private val backend: CardBackend,
    private val signedIn: () -> Boolean,
) {
    private val _ui = MutableStateFlow(MyCardsUi())
    val ui: StateFlow<MyCardsUi> = _ui.asStateFlow()
    private val _notices = MutableSharedFlow<MyRoutesViewModel.Notice>(extraBufferCapacity = 4)
    val notices: SharedFlow<MyRoutesViewModel.Notice> = _notices.asSharedFlow()

    fun load() {
        if (!signedIn()) { _ui.update { it.copy(shared = Load.Error(null, true), used = Load.Error(null, true)) }; return }
        scope.launch {
            val r: Load<MyCardsPage> = try { Load.Ready(backend.mine()) } catch (e: CancellationException) { throw e } catch (e: Exception) { Load.Error(e.message, e.signedOutCard()) }
            _ui.update { it.copy(shared = r) }
        }
        scope.launch {
            val r: Load<List<RouteCard>> = try { Load.Ready(backend.used().items) } catch (e: CancellationException) { throw e } catch (e: Exception) { Load.Error(e.message, e.signedOutCard()) }
            _ui.update { it.copy(used = r) }
        }
    }

    fun scene(code: String?) = _ui.update { it.copy(scene = code?.takeIf { c -> c.isNotBlank() }) }

    fun share(card: RouteCard) {
        scope.launch {
            try { backend.shareMine(card.shareId); _notices.tryEmit(MyRoutesViewModel.Notice.Shared) }
            catch (e: CancellationException) { throw e } catch (e: HuangerError) {
                if (e.status == 409) _notices.tryEmit(MyRoutesViewModel.Notice.AlreadyShared) else _notices.tryEmit(MyRoutesViewModel.Notice.Failed(e.message))
            } catch (e: Exception) { _notices.tryEmit(MyRoutesViewModel.Notice.Failed(e.message)) }
            load()
        }
    }

    fun withdraw(card: RouteCard) {
        scope.launch {
            try { _notices.tryEmit(MyRoutesViewModel.Notice.Withdrawn(backend.withdraw(card.shareId))) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { _notices.tryEmit(MyRoutesViewModel.Notice.Failed(e.message)) }
            load()
        }
    }

    companion object {
        /** 待分享 / 已分享。 */
        fun pending(c: RouteCard) = c.status == "pending"
        /** 作者看到「被举报，复核中」。 */
        fun suspended(c: RouteCard) = c.moderation == "suspended"
        /** 「用这个」之后算办成的回报(停在收银台、等你确认也算)。 */
        fun usedOk(c: RouteCard) = c.lastResult in setOf(CardOutcome.ACHIEVED, "pay_stop", "wait_user")

        /**
         * 场景条筛选(本机):[scene] 为 null 时全部;否则按卡片自己的主场景或次场景(和广场接口同一口径),不看标题。
         * 没有场景的卡只在「全部」里。
         */
        fun inScene(cards: List<RouteCard>, scene: String?): List<RouteCard> =
            if (scene == null) cards else cards.filter { it.scene.isNotBlank() && (it.scene == scene || scene in it.scenes2) }

        /** 我的路书按场景筛完后怎么画空状态(见 [MineSceneView])。 */
        fun sceneView(ui: MyCardsUi): MineSceneView {
            val shared = (ui.shared as? Load.Ready)?.data?.items?.let { inScene(it, ui.scene) }
            val used = (ui.used as? Load.Ready)?.data?.let { inScene(it, ui.scene) }
            return MineSceneView(shared, used, ui.scene != null && shared?.isEmpty() == true && used?.isEmpty() == true)
        }
    }
}
