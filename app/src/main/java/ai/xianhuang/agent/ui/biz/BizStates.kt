package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.biz.BizCardRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/*
 * 业务页面的状态(相当于各页的 ViewModel)。只依赖 [BizPages] 和协程作用域,单测里用假的 BizPages 跑。
 * 页面从 `state` 读、调方法改;一次性提示(toast)放 `notice`,页面显示后调 `noticeShown()`。
 */

/** 带一次性提示的状态基类。 */
abstract class Noticing(protected val scope: CoroutineScope) {
    private val _notice = MutableStateFlow<String?>(null)
    open val notice: StateFlow<String?> = _notice.asStateFlow()
    open fun noticeShown() { _notice.value = null }
    protected fun say(text: String) { _notice.value = text }

    /** 跑一件事,失败时提示原因;返回是否成功。 */
    protected suspend fun attempt(block: suspend () -> Unit): Boolean = try {
        block(); true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        say(BizCopy.errorText(e.asBizError())); false
    }

    protected fun <T> loadInto(target: MutableStateFlow<Loadable<T>>, block: suspend () -> T) {
        target.value = Loadable.Loading
        scope.launch {
            target.value = try {
                Loadable.Ready(block())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Loadable.Failed(e.asBizError())
            }
        }
    }

    /**
     * 同 [loadInto],但先摆上次取到的([BizMemo],按账号、按 [key]):有就直接是 Ready、后台静默重取,回来整份换掉;
     * 重取失败留着摆着的,不出错页。没有才从加载中开始。已经是 Ready(下拉、做完事重取)时也不退回加载中。
     */
    protected fun <T : Any> loadCached(
        target: MutableStateFlow<Loadable<T>>, account: String?, key: String, block: suspend () -> T,
    ) {
        val shown = (target.value as? Loadable.Ready)?.value ?: BizMemo.get<T>(account, key)
        target.value = shown?.let { Loadable.Ready(it) } ?: Loadable.Loading
        scope.launch {
            target.value = try {
                block().also { BizMemo.put(account, key, it) }.let { Loadable.Ready(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                (target.value as? Loadable.Ready) ?: Loadable.Failed(e.asBizError())
            }
        }
    }
}

/**
 * 业务页「上次取到的样子」(进程内存):进页面先摆上它、后台再取新的,不闪加载中。
 * 只认取的时候的账号:换号、退出后读不到旧的(退出登录时 [clear] 整份清掉);最多留 [MAX] 条,多了丢最早的。
 */
object BizMemo {
    const val MAX = 64
    private val map = LinkedHashMap<Pair<String, String>, Any>(16, 0.75f, true)

    @Synchronized
    @Suppress("UNCHECKED_CAST")
    fun <T> get(account: String?, key: String): T? = account?.let { map[it to key] as? T }

    @Synchronized
    fun put(account: String?, key: String, value: Any) {
        if (account == null) return
        map[account to key] = value
        while (map.size > MAX) map.remove(map.keys.first())
    }

    /** 退出登录、换号:全部丢掉。 */
    @Synchronized
    fun clear() = map.clear()
}

/** 收藏按钮:先改界面,失败再改回来并提示;请求在途时不重复点。 */
class FavoriteToggle(
    private val pages: BizPages,
    scope: CoroutineScope,
    private val type: FavoriteType,
    private val id: String,
) : Noticing(scope) {
    data class State(val on: Boolean = false, val busy: Boolean = false, val known: Boolean = false)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun load() = scope.launch {
        runCatching { pages.favoriteStatus(type, id) }.onSuccess { on -> _state.update { it.copy(on = on, known = true) } }
    }

    fun toggle(title: String?, coverUrl: String?) {
        val s = _state.value
        if (s.busy) return
        val target = !s.on
        _state.value = s.copy(on = target, busy = true)
        scope.launch {
            val ok = attempt { pages.setFavorite(type, id, target, title, coverUrl) }
            _state.update { it.copy(on = if (ok) target else !target, busy = false, known = true) }
            if (ok) say(if (target) "已收藏" else "已取消收藏")
        }
    }
}

// ---------- 发现 ----------

/** 发现页:城市、搜索、排序、三个页签,各自一个分页。换城市、搜索词、排序时从第一页重来。 */
class DiscoverState(private val pages: BizPages, scope: CoroutineScope) : Noticing(scope) {
    data class Filters(
        val tab: DiscoverTab = DiscoverTab.Shops,
        val city: City? = null,
        val query: String = "",
        val sort: PlaceSort = PlaceSort.Recommend,
        /** 「离我最近」定到的位置;定不到时排序退回推荐。 */
        val at: GeoPoint? = null,
    )
    // 下面几个分页在构造时就按它建,所以它要排在最前面
    private val _filters = MutableStateFlow(Filters())
    val filters: StateFlow<Filters> = _filters.asStateFlow()
    private val _cities = MutableStateFlow<List<City>>(emptyList())
    val cities: StateFlow<List<City>> = _cities.asStateFlow()

    private val _shops = MutableStateFlow(newShops())
    val shops: StateFlow<Pager<ShopItem>> = _shops.asStateFlow()
    private val _routes = MutableStateFlow(newRoutes())
    val routes: StateFlow<Pager<RouteItem>> = _routes.asStateFlow()
    private val _people = MutableStateFlow(newPeople())
    val people: StateFlow<Pager<UserItem>> = _people.asStateFlow()

    fun loadCities() = scope.launch { runCatching { pages.cities() }.onSuccess { _cities.value = it } }

    fun selectTab(t: DiscoverTab) = _filters.update { it.copy(tab = t) }

    fun selectCity(c: City?) {
        if (_filters.value.city == c) return
        _filters.update { it.copy(city = c) }
        resetPlaces()
    }

    /** 搜索框提交:三个页签都按这个词重搜(找晃友搜昵称)。 */
    fun search(q: String) {
        val query = q.trim()
        if (_filters.value.query == query) return
        _filters.update { it.copy(query = query) }
        resetPlaces()
        _people.value = newPeople()
    }

    fun selectSort(sort: PlaceSort) {
        if (_filters.value.sort == sort && sort != PlaceSort.Distance) return
        if (sort != PlaceSort.Distance) {
            _filters.update { it.copy(sort = sort, at = null) }
            _shops.value = newShops()
            return
        }
        scope.launch {
            val at = runCatching { pages.location() }.getOrNull()
            if (at == null) {
                // 排序保持原样:没有位置就排不出远近
                say("没有拿到位置，请在系统设置里允许定位后再试")
                return@launch
            }
            _filters.update { it.copy(sort = PlaceSort.Distance, at = at) }
            _shops.value = newShops()
        }
    }

    private fun resetPlaces() {
        _shops.value = newShops()
        _routes.value = newRoutes()
    }

    private fun newShops(): Pager<ShopItem> {
        val f = _filters.value
        return Pager(scope, keyOf = { it.id }) { c, l -> pages.shops(f.city?.code, f.query.ifEmpty { null }, f.sort, f.at, c, l) }
    }

    private fun newRoutes(): Pager<RouteItem> {
        val f = _filters.value
        return Pager(scope, keyOf = { it.id }) { c, l -> pages.routes(f.city?.code, f.query.ifEmpty { null }, c, l) }
    }

    private fun newPeople(): Pager<UserItem> {
        val f = _filters.value
        return Pager(scope, keyOf = { it.accountId }) { c, l -> pages.users(f.query.ifEmpty { null }, c, l) }
    }
}

// ---------- 详情 ----------

class ShopDetailState(private val pages: BizPages, scope: CoroutineScope, val id: String) : Noticing(scope) {
    private val _info = MutableStateFlow<Loadable<ShopInfo>>(Loadable.Loading)
    val info: StateFlow<Loadable<ShopInfo>> = _info.asStateFlow()
    val favorite = FavoriteToggle(pages, scope, FavoriteType.SHOP, id)
    val branches = Pager(scope, pageSize = 10) { c, l -> pages.shopBranches(id, c, l) }
    val deals = Pager(scope, pageSize = 10) { c, l -> pages.shopDeals(id, c, l) }

    fun load() {
        loadCached(_info, pages.myAccountId, "shop:$id") { pages.shop(id) }
        favorite.load()
        deals.loadMore()
        branches.loadMore()
    }
}

class SpotDetailState(private val pages: BizPages, scope: CoroutineScope, val type: SpotType, val id: String) : Noticing(scope) {
    private val _info = MutableStateFlow<Loadable<SpotInfo>>(Loadable.Loading)
    val info: StateFlow<Loadable<SpotInfo>> = _info.asStateFlow()
    val favorite = FavoriteToggle(pages, scope, if (type == SpotType.Hotel) FavoriteType.HOTEL else FavoriteType.SCENIC, id)

    fun load() {
        loadCached(_info, pages.myAccountId, "spot:$type:$id") { pages.spot(type, id) }
        favorite.load()
    }
}

/**
 * 路线详情:报名、撤回按后端给的 `viewer.actions` 显示;做完重取一次详情。
 * 本人的草稿不报名,底部是「发布」(进发布页)和删除;已发布的发起人是「报名管理」、成员名单和取消招募;成员可以退出;
 * 别人的路线可以举报。
 */
class RouteDetailState(private val pages: BizPages, scope: CoroutineScope, val id: String) : Noticing(scope) {
    private val _info = MutableStateFlow<Loadable<RouteInfo>>(Loadable.Loading)
    val info: StateFlow<Loadable<RouteInfo>> = _info.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _deleted = MutableStateFlow(false)
    /** 草稿删掉了,页面该退回去。 */
    val deleted: StateFlow<Boolean> = _deleted.asStateFlow()
    val favorite = FavoriteToggle(pages, scope, FavoriteType.ROUTE, id)
    val map = RouteMapState(pages, scope, id)
    private val _host = MutableStateFlow<UserInfo?>(null)
    /** 发起人(按 ownerId 取用户主页);取不到为 null,发起人卡不显示。 */
    val host: StateFlow<UserInfo?> = _host.asStateFlow()

    fun loadHost(ownerId: String?) {
        if (ownerId == null || _host.value?.accountId == ownerId) return
        scope.launch { runCatching { pages.user(ownerId) }.onSuccess { _host.value = it } }
    }

    fun load() {
        loadCached(_info, pages.myAccountId, "route:$id") { pages.route(id) }
        favorite.load()
        map.loadPoints()
    }

    /** 本人的草稿(DRAFT / SAVED,自己发起的)。 */
    fun isOwnDraft(info: RouteInfo): Boolean {
        val r = info.route
        if (!r.isDraft) return false
        val v = info.viewer ?: return false
        return v.role == "OWNER" || (r.ownerId != null && r.ownerId == pages.myAccountId) || "publish" in v.actions
    }

    /** 底部主按钮该是什么;没有可做的为 null。 */
    fun primaryAction(info: RouteInfo): RouteAction? {
        if (isOwnDraft(info)) return RouteAction.Publish
        val actions = info.viewer?.actions ?: return RouteAction.SignIn
        return when {
            "apply" in actions -> RouteAction.Apply
            "withdraw" in actions && info.viewer.applicationId != null -> RouteAction.Withdraw
            "manage_applications" in actions -> RouteAction.Manage
            "leave" in actions -> RouteAction.Leave
            else -> null
        }
    }

    /** 能不能看成员名单:发起人(已发布)和成员。 */
    fun canSeeMembers(info: RouteInfo): Boolean = info.viewer?.actions?.let { "manage_applications" in it || "leave" in it || "cancel" in it } == true
    /** 发起人能不能取消招募。 */
    fun canCancel(info: RouteInfo): Boolean = info.viewer?.actions?.contains("cancel") == true
    /** 别人的已发布路线可以举报(登录了才行)。 */
    fun canReport(info: RouteInfo): Boolean = info.viewer != null && !info.route.isDraft && info.viewer.role != "OWNER" &&
        (info.route.ownerId == null || info.route.ownerId != pages.myAccountId)

    fun cancel(reason: String?) = act({ pages.cancelRoute(id, reason?.trim()?.ifEmpty { null }) }, "已取消招募")
    fun leave() = act({ pages.leaveRoute(id) }, "已退出这条路线")
    fun report(reason: ReportReason, description: String?) {
        if (_busy.value) return
        _busy.value = true
        scope.launch {
            if (attempt { pages.report("ROUTE", id, reason, description?.trim()?.ifEmpty { null }) }) say("举报已提交，我们会尽快处理")
            _busy.value = false
        }
    }

    /** 草稿能不能删:本人草稿且后端给了 delete。 */
    fun canDelete(info: RouteInfo): Boolean = isOwnDraft(info) && info.viewer?.actions?.contains("delete") == true

    fun apply(message: String?) = act({ pages.applyRoute(id, message?.trim()?.ifEmpty { null }) }, "报名已提交")

    fun withdraw() {
        val app = (_info.value as? Loadable.Ready)?.value?.viewer?.applicationId ?: return
        act({ pages.withdrawApplication(app) }, "已撤回报名")
    }

    fun delete() {
        if (_busy.value) return
        _busy.value = true
        scope.launch {
            if (attempt { pages.deleteRoute(id) }) {
                say("草稿已删除")
                _deleted.value = true
            }
            _busy.value = false
        }
    }

    private fun act(block: suspend () -> Unit, done: String) {
        if (_busy.value) return
        _busy.value = true
        scope.launch {
            if (attempt(block)) {
                say(done)
                runCatching { pages.route(id) }.onSuccess { _info.value = Loadable.Ready(it) }
            }
            _busy.value = false
        }
    }
}

enum class RouteAction(val label: String) {
    Apply("报名参加"), Withdraw("撤回报名"), SignIn("登录后报名"), Publish("发布路线"), Manage("报名管理"), Leave("退出路线"),
}

/**
 * 路线地图:节点点位(全屏页下面列序号和名字)与后端生成的静态图。
 * 图按要的像素尺寸取,同一尺寸取到了不重取;失败可重试。后端没有地图接口时(B4 未部署)停在失败态,显示占位。
 */
class RouteMapState(private val pages: BizPages, private val scope: CoroutineScope, val id: String) {
    private val _points = MutableStateFlow<List<MapPoint>?>(null)
    /** 有坐标的节点;取不到时为 null(全屏页退回用节点名列表)。 */
    val points: StateFlow<List<MapPoint>?> = _points.asStateFlow()
    private val images = mutableMapOf<Pair<Int, Int>, MutableStateFlow<Loadable<ByteArray>>>()

    fun loadPoints() = scope.launch {
        runCatching { pages.routeMap(id) }.onSuccess { _points.value = it.points.sortedBy(MapPoint::sortOrder) }
    }

    /** [w]×[h] 像素的图;第一次要时开始取。 */
    fun image(w: Int, h: Int): StateFlow<Loadable<ByteArray>> {
        val key = w to h
        images[key]?.let { return it }
        val flow = MutableStateFlow<Loadable<ByteArray>>(Loadable.Loading)
        images[key] = flow
        fetch(flow, w, h)
        return flow
    }

    fun retry(w: Int, h: Int) {
        val flow = images[w to h] ?: return run { image(w, h) }
        if (flow.value is Loadable.Failed) fetch(flow, w, h)
    }

    private fun fetch(flow: MutableStateFlow<Loadable<ByteArray>>, w: Int, h: Int) {
        flow.value = Loadable.Loading
        scope.launch {
            flow.value = try {
                Loadable.Ready(pages.routeMapImage(id, w, h))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Loadable.Failed(e.asBizError())
            }
        }
    }
}

// ---------- 人 ----------

/** 用户主页:关注 / 取消关注(先改界面,失败改回);发私聊交给页面跳转。 */
class UserPageState(private val pages: BizPages, scope: CoroutineScope, val accountId: String) : Noticing(scope) {
    private val _info = MutableStateFlow<Loadable<UserInfo>>(Loadable.Loading)
    val info: StateFlow<Loadable<UserInfo>> = _info.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    val isMe: Boolean get() = accountId == "me" || accountId == pages.myAccountId

    fun load() = loadCached(_info, pages.myAccountId, "user:$accountId") { pages.user(accountId) }

    fun toggleFollow() {
        val u = (_info.value as? Loadable.Ready)?.value ?: return
        if (_busy.value || isMe) return
        val target = !u.relation.following
        _info.value = Loadable.Ready(applyFollow(u, target))
        _busy.value = true
        scope.launch {
            val ok = attempt { if (target) pages.follow(u.accountId) else pages.unfollow(u.accountId) }
            if (!ok) _info.value = Loadable.Ready(u)
            _busy.value = false
        }
    }

    companion object {
        /** 关注状态变了以后对方的粉丝数、晃友数跟着变。 */
        fun applyFollow(u: UserInfo, following: Boolean): UserInfo {
            if (u.relation.following == following) return u
            val d = if (following) 1 else -1
            val friendDelta = if (u.relation.followedBy) d else 0
            return u.copy(
                relation = u.relation.copy(following = following),
                counts = u.counts.copy(followers = (u.counts.followers + d).coerceAtLeast(0), friends = (u.counts.friends + friendDelta).coerceAtLeast(0)),
            )
        }
    }
}

/** 列表里一行用户的关注按钮(找晃友、关注/粉丝列表)。 */
class FollowRows(private val pages: BizPages, scope: CoroutineScope, private val pager: () -> Pager<UserItem>) : Noticing(scope) {
    private val _busy = MutableStateFlow<Set<String>>(emptySet())
    val busy: StateFlow<Set<String>> = _busy.asStateFlow()

    fun toggle(u: UserItem) {
        if (u.accountId in _busy.value || u.accountId == pages.myAccountId) return
        val target = !u.relation.following
        val p = pager()
        p.update { if (it.accountId == u.accountId) it.copy(relation = it.relation.copy(following = target)) else it }
        _busy.update { it + u.accountId }
        scope.launch {
            val ok = attempt { if (target) pages.follow(u.accountId) else pages.unfollow(u.accountId) }
            if (!ok) p.update { if (it.accountId == u.accountId) it.copy(relation = it.relation.copy(following = !target)) else it }
            _busy.update { it - u.accountId }
        }
    }
}

/** 编辑资料:改昵称、签名、标签、头像;先在本地核对限制,再一次提交。 */
class EditProfileState(private val pages: BizPages, scope: CoroutineScope) : Noticing(scope) {
    data class Form(
        val name: String = "",
        val signature: String = "",
        val tags: List<String> = emptyList(),
        val avatarUrl: String? = null,
        /** 新换的头像:上传后的 mediaId。 */
        val avatarMediaId: String? = null,
        val loaded: Boolean = false,
        val uploading: Boolean = false,
        val saving: Boolean = false,
        val saved: Boolean = false,
    ) {
        val problem: String? get() = ProfileRules.problem(name, signature, tags)
    }
    private val _form = MutableStateFlow(Form())
    val form: StateFlow<Form> = _form.asStateFlow()
    private val _load = MutableStateFlow<Loadable<UserInfo>>(Loadable.Loading)
    val load: StateFlow<Loadable<UserInfo>> = _load.asStateFlow()

    fun load() {
        _load.value = Loadable.Loading
        scope.launch {
            try {
                val me = pages.user("me")
                _form.value = Form(me.displayName, me.signature.orEmpty(), me.tags, me.avatarUrl, loaded = true)
                _load.value = Loadable.Ready(me)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _load.value = Loadable.Failed(e.asBizError())
            }
        }
    }

    fun setName(v: String) = _form.update { it.copy(name = v) }
    fun setSignature(v: String) = _form.update { it.copy(signature = v) }
    fun addTag(v: String) = _form.update { it.copy(tags = ProfileRules.addTag(it.tags, v)) }
    fun removeTag(v: String) = _form.update { it.copy(tags = it.tags - v) }

    fun uploadAvatar(bytes: ByteArray, mime: String) {
        if (_form.value.uploading) return
        _form.update { it.copy(uploading = true) }
        scope.launch {
            var id: String? = null
            attempt { id = pages.uploadAvatar(bytes, mime) }
            _form.update { it.copy(uploading = false, avatarMediaId = id ?: it.avatarMediaId) }
        }
    }

    fun save() {
        val f = _form.value
        f.problem?.let { say(it); return }
        if (f.saving || f.uploading) return
        _form.update { it.copy(saving = true) }
        scope.launch {
            val ok = attempt { pages.updateProfile(f.name.trim(), f.signature.trim(), f.tags, f.avatarMediaId) }
            _form.update { it.copy(saving = false, saved = ok) }
            if (ok) say("资料已保存")
        }
    }
}

/** 我的收藏:地点(店铺、景区、酒店)和路线两个页签;地点页签依次翻三种类型。 */
class FavoritesState(private val pages: BizPages, scope: CoroutineScope) : Noticing(scope) {
    enum class Tab(val label: String) { Places("宝藏店铺"), Routes("路线") }
    private val _tab = MutableStateFlow(Tab.Places)
    val tab: StateFlow<Tab> = _tab.asStateFlow()
    val places = Pager(scope) { c, l -> placesPage(c, l) }
    val routes = Pager(scope) { c, l -> pages.favorites(FavoriteType.ROUTE, c, l) }

    fun select(t: Tab) { _tab.value = t }

    fun remove(item: FavoriteItem) = scope.launch {
        if (attempt { pages.setFavorite(item.type, item.targetId, false, null, null) }) {
            (if (item.type == FavoriteType.ROUTE) routes else places).remove { it.type == item.type && it.targetId == item.targetId }
            say("已取消收藏")
        }
    }

    /** 地点的游标写成「类型:后端游标」,一种类型翻完接着下一种。 */
    private suspend fun placesPage(cursor: String?, limit: Int): Page<FavoriteItem> {
        val (type, inner) = decodePlaceCursor(cursor)
        val page = pages.favorites(type, inner, limit)
        val next = page.nextCursor?.let { "${type.name}:$it" }
            ?: PLACE_TYPES.getOrNull(PLACE_TYPES.indexOf(type) + 1)?.let { "${it.name}:" }
        return Page(page.items, next)
    }

    companion object {
        val PLACE_TYPES = listOf(FavoriteType.SHOP, FavoriteType.SCENIC, FavoriteType.HOTEL)

        fun decodePlaceCursor(cursor: String?): Pair<FavoriteType, String?> {
            if (cursor == null) return PLACE_TYPES.first() to null
            val type = runCatching { FavoriteType.valueOf(cursor.substringBefore(':')) }.getOrDefault(PLACE_TYPES.first())
            return type to cursor.substringAfter(':', "").ifEmpty { null }
        }
    }
}

/** 安排:我的行程,按出发时间游标分页。 */
class TripsState(private val pages: BizPages, scope: CoroutineScope) : Noticing(scope) {
    val trips = Pager(scope) { c, l -> pages.trips(c, l) }
}

/** 我的:自己的主页资料(计数、签名、标签)和会员信息(总等级、佩戴勋章;取不到不影响资料)。 */
class MeState(private val pages: BizPages, scope: CoroutineScope) : Noticing(scope) {
    companion object {
        /** 会员数据在 [BizMemo] 里的键(我的、会员中心、勋章详情共用一份)。 */
        const val MEMBERSHIP = "membership"
    }
    private val _me = MutableStateFlow<Loadable<UserInfo>>(Loadable.Loading)
    val me: StateFlow<Loadable<UserInfo>> = _me.asStateFlow()
    private val _membership = MutableStateFlow<Loadable<MembershipInfo>>(Loadable.Loading)
    val membership: StateFlow<Loadable<MembershipInfo>> = _membership.asStateFlow()
    fun load() {
        loadCached(_me, pages.myAccountId, "user:me") { pages.user("me") }
        loadCached(_membership, pages.myAccountId, MEMBERSHIP) { pages.membership() }
    }
}

// ---------- 对话里的卡片 ----------

object CardRules {
    const val ROUTE = "route"
    /** 保存(生成)路线的工具:这一轮存好的草稿路线卡才带「发布」。 */
    const val ROUTE_SAVE = "biz_route_save"
    /** 对话路线卡上发布按钮的字:只发到闲晃自己的「发现 › 今日路线」,不是分享到别的平台。 */
    const val PUBLISH = "发布到闲晃找搭子"

    /**
     * 对话里的路线卡带不带「发布」:晃儿这一轮存好的(来源工具 `extra[BizCardRules.SOURCE_TOOL]` 是 `biz_route_save`;
     * 旧对话里自动发的批次看 [CardItem.tool])、还是草稿的路线才带。存好的路线一定是自己的;已发布、已结束的不再给。
     * 点了不进发布页,而是替用户在对话里发这句话,由晃儿接着用 `biz_route_publish` 发布(缺的集合时间、地点等它会问);
     * 返回要发的话,不带按钮时为 null。话里带路线编号,模型不用按标题去猜是哪条。
     */
    fun publishRequest(card: CardItem): String? {
        val saved = card.extra[BizCardRules.SOURCE_TOOL] == ROUTE_SAVE || card.tool == ROUTE_SAVE
        return if (card.entityType == ROUTE && saved && BizCopy.routeStatus(card.extra["status"]) == BizCopy.DRAFT)
            publishText(card.title, card.entityId) else null
    }

    /** 发布话术;RN 路线详情本人草稿的「发布」用同一句(`rn/src/biz/copy.ts` 的 `routePublishRequest`,RN 测试逐字比对这一行)。 */
    fun publishText(title: String, id: String): String = "把路线「${title.trim()}」发布到闲晃找搭子（路线编号 ${id}）"

    /**
     * 一轮里显示哪些卡(docs/dev/chat-biz-cards.md 第四节第 4、5 条):出哪些、什么顺序由模型调 `biz_show_cards` 决定,这里不再挑。
     * 只做两件事:类型不在白名单 [BizCardRules.TYPES] 的去掉(旧对话里自动发的批次有会员、消息等点不开的卡);
     * 团购券卡、高德打车/导航卡只认模型调 `biz_show_cards` 发的批次(旧对话里自动发的没经挑选,不显示);
     * 后面一批里重复了前面已显示的实体去掉,整批都去掉了就不显示。批次的序号和时刻不变。
     */
    /** 只认模型调 `biz_show_cards` 发的批次的类型:团购券、高德打车/导航卡(旧对话里自动发的不显示)。 */
    private val SHOW_ONLY = setOf(BizCardRules.DEAL, BizCardRules.AMAP)

    fun forTurn(batches: List<CardBatchItem>): List<CardBatchItem> {
        val seen = HashSet<Pair<String, String>>()
        return batches.mapNotNull { b ->
            val cards = b.cards.filter {
                (it.entityType in BizCardRules.TYPES && (it.entityType !in SHOW_ONLY || b.tool == BizCardRules.SHOW_TOOL) ||
                    // 结果卡只认各自出卡工具发的批次
                    it.entityType == ai.xianhuang.agent.core.ride.RideResult.TYPE && b.tool == ai.xianhuang.agent.core.ride.RideResult.TOOL ||
                    it.entityType == ai.xianhuang.agent.core.order.DeliveryResult.TYPE && b.tool == ai.xianhuang.agent.core.order.DeliveryResult.TOOL ||
                    it.entityType == ai.xianhuang.agent.core.order.PriceCompareResult.TYPE && b.tool == ai.xianhuang.agent.core.order.PriceCompareResult.TOOL ||
                    it.entityType == ai.xianhuang.agent.core.inquiry.Inquiry.TYPE && b.tool == ai.xianhuang.agent.core.inquiry.Inquiry.TOOL) &&
                    seen.add(it.entityType to it.entityId)
            }
            if (cards.isEmpty()) null else b.copy(cards = cards)
        }
    }
}
