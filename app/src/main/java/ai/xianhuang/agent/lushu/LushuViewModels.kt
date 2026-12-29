package ai.xianhuang.agent.lushu

import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.account.MyLushu
import ai.xianhuang.agent.account.MyShare
import ai.xianhuang.agent.account.PlazaDetail
import ai.xianhuang.agent.account.PlazaItem
import ai.xianhuang.agent.account.PlazaSort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 一页数据的三种样子:读取中、读到了、出错(带原因,可重试)。[refreshing] 是下拉刷新中(已有数据时)。 */
sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Ready<T>(val data: T, val refreshing: Boolean = false) : Load<T>
    data class Error(val message: String?, val signedOut: Boolean = false) : Load<Nothing>
}

private fun Throwable.signedOut() = this is HuangerError && status == 401

/**
 * 「补分享」里的一条:最近 [PendingShares.DAYS] 天办成、记了能分享的路线、还没分享过(也没点过「不了」)的一轮。
 * [goal] 是那一轮的原话,只在本机显示,上传前照样经过脱敏和预览。
 */
data class PendingShare(
    val conversationId: String, val runId: String, val routeId: String?, val goal: String, val at: Long,
    /** 列表里显示的(用户的原话);[goal] 可能并上了追问的回答。 */
    val title: String = goal,
) {
    fun target() = ShareTarget(conversationId, runId, routeId, goal)
}

/**
 * 「我的路书」:汇总、开路人勋章等级、补分享、分享过的列表;撤回一条、全部撤回并关闭分享(撤销 lushu-v1 授权)。
 * [pending] 读本机对话记录里能补分享的任务(见 [PendingShares]);[levels] 记住看过的勋章等级(这里看到的不再庆祝)。
 */
class MyLushuViewModel(
    private val scope: CoroutineScope,
    private val backend: LushuBackend,
    private val consent: ConsentGate,
    private val signedIn: () -> Boolean,
    private val levels: LevelTracker? = null,
    private val pending: suspend () -> List<PendingShare> = { emptyList() },
    /**
     * 上次取到的「我的路书」(按账号,内存 + 本机文件,见 [AccountSnapshot]):进页面先摆上它,等级、徽章、列表不再先闪占位;
     * 后台取到新的整份换掉。没给(测试、预览)时照旧从「加载中」开始。
     */
    private val cache: AccountSnapshot<MyLushu>? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** 最近一次补分享列表(进程内):进页面先摆上,免得「待分享」条数从 0 跳到 N。 */
    private val pendingMemo: MutableStateFlow<List<PendingShare>>? = null,
) {
    private val _pendingShares = pendingMemo ?: MutableStateFlow(emptyList())
    val pendingShares: StateFlow<List<PendingShare>> = _pendingShares.asStateFlow()

    private val _state = MutableStateFlow<Load<MyLushu>>(
        cache?.takeIf { signedIn() }?.peek()?.let { Load.Ready(it) } ?: Load.Loading,
    )
    val state: StateFlow<Load<MyLushu>> = _state.asStateFlow()
    private val _notices = MutableSharedFlow<Notice>(extraBufferCapacity = 4)
    val notices: SharedFlow<Notice> = _notices.asSharedFlow()
    val granted: StateFlow<Boolean> get() = consent.granted
    private var job: Job? = null

    sealed interface Notice {
        data class Withdrawn(val count: Int) : Notice
        /** 手动分享了一条待分享。 */
        data object Shared : Notice
        /**
         * 手动分享时服务器回 409(not_pending 等):[message] 是服务端说的为什么没分享,原样给用户看(0.7.3.8 起不只是「已经分享过了」,
         * 还有「里面有下单、删除这类操作,要先检查一下」「用到的路线还在检查」 第 2 条);服务端没给文案时为 null,
         * 界面说「这条已经分享过了」。
         */
        data class NotPending(val message: String? = null) : Notice

        companion object {
            /** 409 回包里服务端的文案;没给(HuangerError 用的是通用的「请求失败」)为 null。 */
            fun conflict(e: HuangerError): NotPending =
                NotPending(e.message?.takeIf { it.isNotBlank() && it != ai.xianhuang.agent.account.HuangerAccount.httpFailed(e.status) })
        }
        data class Failed(val message: String?) : Notice
    }

    /**
     * 取一次。[pull] 是用户下拉刷新:显示刷新圈;进页面、分享完、撤回后的重取是后台换数据,已有数据(含缓存)时不转圈、
     * 不动布局。还没有数据时先读本机缓存,读到就摆上,读不到才是「加载中」。
     */
    fun load(pull: Boolean = false) {
        scope.launch { _pendingShares.value = runCatching { pending() }.getOrDefault(emptyList()) }
        if (!signedIn()) { _state.value = Load.Error(null, signedOut = true); return }
        job?.cancel()
        job = scope.launch {
            var prior = (_state.value as? Load.Ready)?.data
            if (prior == null && cache != null) {
                prior = runCatching { withContext(io) { cache.read() } }.getOrNull()
            }
            _state.value = prior?.let { Load.Ready(it, refreshing = pull) } ?: Load.Loading
            _state.value = try {
                val mine = backend.mine()
                // 在这里看到的等级算看过了,分享后不再为它庆祝
                levels?.levelUp(mine.pioneerLevel)
                cache?.let { c -> runCatching { withContext(io) { c.write(mine) } } }
                Load.Ready(mine)
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                // 后台换数据失败:留着摆着的,只有用户自己下拉时才提示
                if (prior != null && !e.signedOut()) { if (pull) _notices.tryEmit(Notice.Failed(e.message)); Load.Ready(prior) }
                else Load.Error(e.message, e.signedOut())
            }
        }
    }

    fun withdraw(share: MyShare) {
        scope.launch {
            try {
                val n = backend.withdraw(share.id)
                _state.update { s -> if (s is Load.Ready) s.copy(data = s.data.copy(items = s.data.items.map { if (it.id == share.id) it.copy(status = WITHDRAWN) else it })) else s }
                _notices.tryEmit(Notice.Withdrawn(n))
                load()
            } catch (e: CancellationException) { throw e } catch (e: Exception) { _notices.tryEmit(Notice.Failed(e.message)) }
        }
    }

    /**
     * 手动分享一条待分享(POST /me/lushu/:id/share):成功后这一条就地改成已分享再重取;服务端回 409 not_pending 的
     * 把服务端的文案说给用户([Notice.NotPending])并重取,不当失败;不在本机先改成已分享(可能是扣住等写操作检查,还在待分享)。
     */
    fun share(item: MyShare) {
        scope.launch {
            try {
                val after = backend.shareMine(item.id)
                markShared(item, after)
                _notices.tryEmit(Notice.Shared)
            } catch (e: CancellationException) { throw e } catch (e: HuangerError) {
                if (e.status == 409 || e.code == LushuShareFlow.NOT_PENDING) _notices.tryEmit(Notice.conflict(e))
                else _notices.tryEmit(Notice.Failed(e.message))
            } catch (e: Exception) { _notices.tryEmit(Notice.Failed(e.message)) }
            load()
        }
    }

    private fun markShared(item: MyShare, after: MyShare?) = _state.update { s ->
        if (s !is Load.Ready) s else s.copy(data = s.data.copy(items = s.data.items.map {
            if (it.id == item.id) after ?: it.copy(status = ai.xianhuang.agent.account.ShareResult.STATUS_SHARED) else it
        }))
    }

    /** 仅撤回当前账号的全部云端贡献;保留本机路书、授权和所有开关。 */
    fun withdrawAll() {
        scope.launch {
            try {
                val n = backend.withdraw("*")
                _notices.tryEmit(Notice.Withdrawn(n))
                load()
            } catch (e: CancellationException) { throw e } catch (e: Exception) { _notices.tryEmit(Notice.Failed(e.message)) }
        }
    }

    /** 补分享走完(或关掉)后重读一遍列表。 */
    fun refreshPending() { scope.launch { _pendingShares.value = runCatching { pending() }.getOrDefault(emptyList()) } }

    companion object {
        const val WITHDRAWN = "withdrawn"
        /** 列表里能撤回的:待分享和已分享(服务端只给这两态)。 */
        fun canWithdraw(s: MyShare) = s.pending || s.shared
    }
}

/** 路书广场的一屏:路书列表(热门/最新、按 App、搜索)。 */
data class PlazaUi(
    val tab: PlazaTab = PlazaTab.Hot,
    val query: String = "",
    val app: String? = null,
    val items: Load<List<PlazaItem>> = Load.Loading,
    val next: String? = null,
    val loadingMore: Boolean = false,
    /** 列表里出现过的 App(包名 → 显示名),给筛选用;只增不减,换了筛选也还在。 */
    val apps: Map<String, String> = emptyMap(),
    val detail: Load<PlazaDetail>? = null,
    /** 选中的手机品牌(小写标准值);null = 全部品牌。 */
    val brand: String? = null,
    /**
     * 可选品牌(服务端 0.6.15 GET /lushu/plaza/brands,本机品牌排最前);null = 服务端还不支持,不显示品牌筛选。
     */
    val brands: List<ai.xianhuang.agent.account.PlazaBrand>? = null,
    /** 选了品牌,但服务端返回的书不带品牌字段(筛选没生效):界面提示一句。 */
    val brandIgnored: Boolean = false,
)

enum class PlazaTab(val sort: PlazaSort) { Hot(PlazaSort.Hot), New(PlazaSort.New), Likes(PlazaSort.Likes) }

class PlazaViewModel(
    private val scope: CoroutineScope,
    private val backend: LushuBackend,
    /** 本机品牌(小写标准值,见 [DeviceBrand]);品牌选项里排最前。测试里不给。 */
    private val localBrand: String? = null,
    /**
     * 上次各筛选下取到的第一页(按账号,进程内,见 [PlazaMemo]):进广场、换回看过的页签先摆上,后台再取,不闪「加载中」。
     * 没给(测试)时照旧从加载中开始。
     */
    private val memo: PlazaMemo? = null,
    private val signedIn: () -> Boolean,
) {
    private val _ui = MutableStateFlow(PlazaUi().let { u -> memo?.get(memoKey(u))?.let { u.copy(items = Load.Ready(it.items), apps = apps(it.items)) } ?: u })
    val ui: StateFlow<PlazaUi> = _ui.asStateFlow()
    private var job: Job? = null

    fun start() {
        refresh()
        loadBrands()
    }

    /** 拉一次可选品牌;老服务端(null)或失败都不显示品牌筛选,不影响列表。 */
    private fun loadBrands() {
        if (!signedIn()) return
        scope.launch {
            val list = try { backend.plazaBrands() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            _ui.update { it.copy(brands = list?.let { l -> DeviceBrand.localFirst(l, localBrand) }?.takeIf { l -> l.isNotEmpty() }) }
        }
    }

    /** 选品牌(null = 全部品牌)。默认全部:老路书品牌是未知,默认只看本机品牌会把它们都藏起来。 */
    fun filterBrand(brand: String?) {
        if (_ui.value.brand == brand) return
        _ui.update { it.copy(brand = brand) }
        refresh()
    }

    fun select(tab: PlazaTab) {
        if (_ui.value.tab == tab) return
        _ui.update { it.copy(tab = tab) }
        refresh()
    }

    fun search(q: String) { _ui.update { it.copy(query = q) } }
    fun submitSearch() = refresh()

    fun filterApp(pkg: String?) {
        if (_ui.value.app == pkg) return
        _ui.update { it.copy(app = pkg) }
        refresh()
    }

    fun refresh() {
        if (!signedIn()) {
            _ui.update { it.copy(items = Load.Error(null, true)) }
            return
        }
        val u = _ui.value
        job?.cancel()
        val sort = u.tab.sort
        val key = memoKey(u)
        val cached = memo?.get(key)
        // 有上次这组筛选的第一页:直接摆上,后台换(不转圈);没有才显示刷新 / 加载中
        _ui.update {
            it.copy(items = cached?.let { c -> Load.Ready(c.items) } ?: (it.items as? Load.Ready)?.copy(refreshing = true) ?: Load.Loading,
                next = cached?.cursor)
        }
        job = scope.launch {
            try {
                val page = backend.plaza(u.app, u.query.trim().ifEmpty { null }, sort, null, u.brand)
                memo?.put(key, PlazaMemo.Page(page.items, page.cursor))
                val ignored = u.brand != null && page.items.any { it.brand == null }
                _ui.update { it.copy(items = Load.Ready(page.items), next = page.cursor, apps = merge(it.apps, apps(page.items)), brandIgnored = ignored) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                // 摆着缓存时后台重取失败:留着(退出登录的除外)
                _ui.update { if (cached != null && !e.signedOut()) it.copy(items = Load.Ready(cached.items)) else it.copy(items = Load.Error(e.message, e.signedOut())) }
            }
        }
    }

    private fun memoKey(u: PlazaUi) = listOf(u.tab.name, u.app.orEmpty(), u.query.trim(), u.brand.orEmpty()).joinToString("\u0001")

    fun more() {
        val u = _ui.value
        val cursor = u.next ?: return
        val have = (u.items as? Load.Ready)?.data ?: return
        if (u.loadingMore) return
        _ui.update { it.copy(loadingMore = true) }
        scope.launch {
            try {
                val page = backend.plaza(u.app, u.query.trim().ifEmpty { null }, u.tab.sort, cursor, u.brand)
                val ids = have.map { it.id }.toSet()
                _ui.update { it.copy(items = Load.Ready(have + page.items.filter { p -> p.id !in ids }), next = page.cursor, loadingMore = false, apps = merge(it.apps, apps(page.items))) }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                _ui.update { it.copy(loadingMore = false) }
            }
        }
    }

    fun open(item: PlazaItem) {
        // 详情没回来前先用列表里那条的摘要
        _ui.update { it.copy(detail = Load.Ready(PlazaDetail(item), refreshing = true)) }
        scope.launch {
            val r = try { Load.Ready(backend.plazaDetail(item.id)) } catch (e: CancellationException) { throw e } catch (_: Exception) {
                Load.Ready(PlazaDetail(item))
            }
            _ui.update { if (it.detail != null) it.copy(detail = r) else it }
        }
    }

    fun closeDetail() = _ui.update { it.copy(detail = null) }

    private var liking: Job? = null

    /**
     * 点赞 / 取消:先在界面上改(乐观更新),服务器回来以它为准;失败退回原样。连点只算最后一次(前一次请求取消)。
     * 列表里同一本书的计数跟着改。
     */
    fun toggleLike() {
        val d = (_ui.value.detail as? Load.Ready)?.data ?: return
        val b = d.book
        val on = !b.likedByMe
        fun apply(count: Int, liked: Boolean) = _ui.update { u ->
            val det = (u.detail as? Load.Ready)?.let { r ->
                if (r.data.book.id != b.id) r else r.copy(data = r.data.copy(book = r.data.book.copy(likeCount = count, likedByMe = liked)))
            } ?: u.detail
            val items = (u.items as? Load.Ready)?.let { r -> r.copy(data = r.data.map { if (it.id == b.id) it.copy(likeCount = count) else it }) } ?: u.items
            u.copy(detail = det, items = items)
        }
        apply((b.likeCount + if (on) 1 else -1).coerceAtLeast(0), on)
        liking?.cancel()
        liking = scope.launch {
            try {
                val r = backend.like(b.id, on)
                apply(r.likeCount, r.likedByMe)
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                apply(b.likeCount, b.likedByMe)
            }
        }
    }

    /**
     * 广场上方的 App 筛选:按显示名去重(各品牌的系统组件服务器都叫「系统设置」,只给一个选项,
     * 服务器按显示名把同名的包一起筛出来)。
     */
    private fun apps(items: List<PlazaItem>): Map<String, String> =
        items.mapNotNull { i -> i.packageName?.takeIf { it.isNotBlank() }?.let { it to (i.appName?.takeIf(String::isNotBlank) ?: it) } }
            .distinctBy { it.second }.toMap()

    /** 已有的选项在前;新来的同名(不同包)不再加。 */
    private fun merge(have: Map<String, String>, more: Map<String, String>): Map<String, String> =
        have + more.filter { (pkg, name) -> pkg !in have && name !in have.values }
}

/**
 * 本机对话记录里能补分享的任务:最近 [DAYS] 天办成、还没分享过也没点过「不了」的;新的在前。
 * 办成按两种认:记了能分享的路线([Turn.shareRoute]),或交出了回答(succeeded)、结局不是办不成([Turn.result] 不是 not_possible,只办了一部分的也列)——后者结束时没记下路线
 * (中途问过用户、步数判得少等),点进去时再从运行记录现做草稿([PendingShare.routeId] 为 null)。
 *
 * 本机拒绝过、记在这一轮上的([ai.xianhuang.agent.core.agent.Turn.shareReject]),和列表加载时离线预判([PendingCheck])
 * 就知道做不成草稿的(记不下路线、步数不够、脱敏过不了、路线已不在)不列:0.6.19.0 起没有「无法分享」,用户只看得到待分享、已分享。最多 [MAX] 条。
 * 中途问过用户的,用户的回答并进 [PendingShare.goal](见 [goalWithAnswers]),好让回答里的字也能记成槽。
 */
object PendingShares {
    const val DAYS = 7L
    const val MAX = 20
    /** 判下来办不成的不列;只办了一部分、没判成、没来得及判(收尾时进程被杀)的照列,预览里由 GoalJudge 再判一次达没达成。 */
    private val NOT_DONE = setOf("not_possible")

    /** 加载一次最多预判这么多轮(新的在前);记不下路线的多也不会一直往下翻运行记录。 */
    const val MAX_CHECKED = 3 * MAX

    /** [check] 预判这一轮点开后做不做得成草稿(见 [PendingCheck.checker],只用本机运行记录、不调模型);预判过 [MAX_CHECKED] 轮就停。默认都算能分享。 */
    fun from(
        conversations: List<Pair<String, List<ai.xianhuang.agent.core.agent.Turn>>>, now: Long,
        check: (PendingShare) -> Boolean = { true },
    ): List<PendingShare> {
        val since = now - DAYS * 24L * 60 * 60 * 1000
        return candidates(conversations, since).take(MAX_CHECKED).filter(check).take(MAX).toList()
    }

    private fun candidates(conversations: List<Pair<String, List<ai.xianhuang.agent.core.agent.Turn>>>, since: Long): Sequence<PendingShare> =
        conversations.flatMap { (cid, turns) ->
            turns.mapNotNull { t ->
                val run = t.runId ?: return@mapNotNull null
                val route = t.shareRoute
                if (route == null && t.result in NOT_DONE) return@mapNotNull null
                val at = t.endedAt.takeIf { it > 0 } ?: t.at
                // 直达工具一步办成、不用路书的(Turn.shareOneStep)不列
                // 录制的草稿不看这一轮怎么收尾(录完后晃儿多问一句被判没做成,回归第 28 条)
                val recordedDraft = route?.let(ai.xianhuang.agent.core.lushu.RecordedLushu::isRecorded) == true
                if (t.status != "succeeded" && !recordedDraft || (t.shareState != null && t.shareState != ai.xianhuang.agent.lushu.ShareState.AUTO) || t.shareOneStep || t.shareReject != null || at < since) null
                // 结果卡片记下的底稿(0.6.10 起)也按并上回答的原话记;以前的底稿只在没问过时记,并上回答也就是原话
                else PendingShare(cid, run, route, goalWithAnswers(t), at, title = t.userText)
            }
        }.sortedByDescending { it.at }.distinctBy { it.runId }.asSequence()

    /**
     * 原话后面接上中途追问里用户答的话(「汉口火车站打车费用(天源公馆1号楼)」);没答过的就是原话。
     * 与结果卡片记分享底稿、点开分享入口时同一句([ai.xianhuang.agent.core.lushu.ShareGoal])。
     */
    fun goalWithAnswers(t: ai.xianhuang.agent.core.agent.Turn): String =
        ai.xianhuang.agent.core.lushu.ShareGoal.of(t.userText, t.interactions)
}

/**
 * 手机品牌(与后端 @xianhuang/shared device-brand 同一张表的 App 侧用法):本机厂商名归一成小写标准值,
 * 给人看的名字优先用服务端给的 label。
 */
object DeviceBrand {
    const val UNKNOWN = "unknown"
    private val ALIAS = mapOf(
        "hihonor" to "honor", "荣耀" to "honor", "redmi" to "xiaomi", "poco" to "xiaomi", "mi" to "xiaomi",
        "iqoo" to "vivo", "zuk" to "lenovo", "moto" to "motorola", "华为" to "huawei", "小米" to "xiaomi",
    )

    /** Build.MANUFACTURER → 标准值;空为 unknown。表外品牌原样小写(服务端会归成 other,本机只用来排序)。 */
    fun normalize(raw: String?): String {
        val k = raw.orEmpty().trim().lowercase().replace(Regex("[\\s_-]+"), "")
        return if (k.isEmpty()) UNKNOWN else ALIAS[k] ?: k
    }

    /** 本机品牌排最前,其余保持服务端顺序(本数降序、未知在最后)。 */
    fun localFirst(list: List<ai.xianhuang.agent.account.PlazaBrand>, local: String?): List<ai.xianhuang.agent.account.PlazaBrand> =
        list.filter { it.brand.isNotBlank() }.sortedByDescending { local != null && it.brand == local }

    private val LABELS = mapOf(
        "honor" to "荣耀", "huawei" to "华为", "xiaomi" to "小米", "vivo" to "vivo", "oppo" to "OPPO", "oneplus" to "一加",
        "realme" to "真我", "meizu" to "魅族", "lenovo" to "联想", "motorola" to "摩托罗拉", "samsung" to "三星",
        "google" to "Google", "nubia" to "努比亚", "zte" to "中兴", "other" to "其他品牌", UNKNOWN to "未知品牌",
    )

    /** 详情里显示的品牌名;认不出的原样。 */
    fun label(brand: String): String = LABELS[brand] ?: brand
}

/**
 * 路书广场各筛选的第一页(进程内,按账号):换号读不到旧的,退出登录 [clear]。最多留 [MAX] 组。
 */
class PlazaMemo(private val account: () -> String?) {
    data class Page(val items: List<PlazaItem>, val cursor: String?)
    private val map = LinkedHashMap<String, Page>(8, 0.75f, true)

    @Synchronized fun get(key: String): Page? = account()?.let { map["$it\u0002$key"] }

    @Synchronized fun put(key: String, page: Page) {
        val a = account() ?: return
        map["$a\u0002$key"] = page
        while (map.size > MAX) map.remove(map.keys.first())
    }

    @Synchronized fun clear() = map.clear()

    companion object { const val MAX = 16 }
}
