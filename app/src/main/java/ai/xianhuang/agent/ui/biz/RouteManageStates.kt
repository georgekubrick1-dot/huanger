package ai.xianhuang.agent.ui.biz

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/*
 * 免费找搭子(需求 28)的人工入口:发布页、报名管理、成员名单。接口都在 BizPages 里,AI 工具做的事这里人也能点。
 */

/** 发布页的输入(都是用户打的字,提交时再校验)。集合地点:选了站点就用站点的名字和坐标,否则手填名字再查坐标。 */
data class PublishInput(
    val maxParticipants: String = "4",
    val stopIndex: Int? = null,
    val meetingName: String = "",
    val meetingAt: String = "",
    val deadline: String = "",
    val requirements: String = "",
    val requiresApproval: Boolean = true,
)

object PublishRules {
    val ZONE: ZoneId = ZoneId.of("Asia/Shanghai")
    val FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    const val MIN = 2
    /** 含发起人 2–6 人,同后端和 RN 发布页(设计库人数步进器只到 6)。 */
    const val MAX = 6
    const val REQ_MAX = 200
    const val NAME_MAX = 120
    private val ISO_SECONDS: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")

    /** 默认值:人数 4;集合时间是路线日期第一站的时间(没有就当天 09:00);截止比集合早 2 小时。 */
    fun defaults(r: RouteItem, now: LocalDateTime = LocalDateTime.now(ZONE)): PublishInput {
        val first = r.nodes.firstOrNull()?.startAt?.let { runCatching { java.time.Instant.parse(it).atZone(ZONE).toLocalDateTime() }.getOrNull() }
        val day = r.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val meet = (first ?: day?.atTime(9, 0) ?: now.plusDays(1).withHour(9).withMinute(0)).withSecond(0).withNano(0)
        val stop = r.nodes.indexOfFirst { it.lat != null && it.lng != null }.takeIf { it >= 0 }
        return PublishInput(
            maxParticipants = (r.maxParticipants ?: 4).coerceIn(MIN, MAX).toString(), stopIndex = stop,
            meetingAt = meet.format(FMT), deadline = meet.minusHours(2).format(FMT),
            requirements = r.requirements.orEmpty(),
        )
    }

    /** 校验并转成要发的内容;不对返回错误文字。[coords] 是手填地名查到的坐标(选站点时不用)。 */
    fun build(r: RouteItem, i: PublishInput, coords: GeoPoint?, now: LocalDateTime = LocalDateTime.now(ZONE)): Result<PublishForm> {
        val n = i.maxParticipants.trim().toIntOrNull() ?: return fail("人数要填数字")
        if (n !in MIN..MAX) return fail("人数要在 $MIN–$MAX 人之间（含你自己）")
        val meet = parse(i.meetingAt) ?: return fail("集合时间格式是 2026-11-08 09:00")
        val dl = parse(i.deadline) ?: return fail("报名截止时间格式是 2026-11-08 07:00")
        if (!meet.isAfter(now)) return fail("集合时间要晚于现在")
        if (dl.isAfter(meet)) return fail("报名截止不能晚于集合时间")
        if (!dl.isAfter(now)) return fail("报名截止要晚于现在")
        if (i.requirements.trim().length > REQ_MAX) return fail("报名要求最多 $REQ_MAX 个字")
        val stop = i.stopIndex?.let { r.nodes.getOrNull(it) }
        val (name, at) = if (stop?.lat != null && stop.lng != null) stop.title to GeoPoint(stop.lat, stop.lng) else {
            val name = i.meetingName.trim().ifEmpty { return fail("请选一个站点或填写集合地点") }
            if (name.length > NAME_MAX) return fail("集合地点名字太长")
            name to (coords ?: return fail("没找到「$name」的位置，换个更具体的名字试试"))
        }
        return Result.success(PublishForm(n, name.take(NAME_MAX), at.lat, at.lng, iso(meet), iso(dl), i.requirements.trim().ifEmpty { null }, i.requiresApproval))
    }

    fun parse(s: String): LocalDateTime? = runCatching { LocalDateTime.parse(s.trim(), FMT) }.getOrNull()
    /** 带秒和时区,如 2026-11-08T09:00:00+08:00(后端要求必须有秒;OffsetDateTime.toString() 秒为 0 时会省掉)。 */
    fun iso(t: LocalDateTime): String = t.atZone(ZONE).toOffsetDateTime().format(ISO_SECONDS)
    private fun fail(msg: String) = Result.failure<PublishForm>(IllegalArgumentException(msg))
}

/** 发布页:取路线 → 填表 → 手填地点先查坐标 → 发布;成功后 [published] 置 true,页面退回详情。 */
class RoutePublishState(private val pages: BizPages, scope: CoroutineScope, val id: String) : Noticing(scope) {
    private val _info = MutableStateFlow<Loadable<RouteInfo>>(Loadable.Loading)
    val info: StateFlow<Loadable<RouteInfo>> = _info.asStateFlow()
    private val _input = MutableStateFlow(PublishInput())
    val input: StateFlow<PublishInput> = _input.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _published = MutableStateFlow(false)
    val published: StateFlow<Boolean> = _published.asStateFlow()
    /** 同一份内容重试用同一个幂等键;改了内容换新的。 */
    private var key = pages.newIdempotencyKey()

    fun load() = scope.launch {
        _info.value = Loadable.Loading
        _info.value = try {
            pages.route(id).also { _input.value = PublishRules.defaults(it.route) }.let { Loadable.Ready(it) }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e } catch (e: Exception) { Loadable.Failed(e.asBizError()) }
    }

    fun edit(f: (PublishInput) -> PublishInput) { _input.value = f(_input.value); key = pages.newIdempotencyKey() }

    fun publish() {
        val r = (_info.value as? Loadable.Ready)?.value?.route ?: return
        if (_busy.value) return
        _busy.value = true
        scope.launch {
            val i = _input.value
            val stop = i.stopIndex?.let { r.nodes.getOrNull(it) }
            val needGeo = stop?.lat == null || stop.lng == null
            val coords = if (needGeo && i.meetingName.isNotBlank()) runCatching { pages.geocode(i.meetingName.trim(), r.cityName) }.getOrNull() else null
            PublishRules.build(r, i, coords).fold(
                onSuccess = { form -> if (attempt { pages.publishRoute(id, form, key) }) { say("已发布，开始招募"); _published.value = true } },
                onFailure = { say(it.message ?: "请检查填写的内容") },
            )
            _busy.value = false
        }
    }
}

/** 报名管理的页签。 */
enum class ApplicationTab(val label: String, val status: String) { Pending("待审核", "PENDING"), Approved("已通过", "APPROVED"), Rejected("已拒绝", "REJECTED") }

/** 报名管理:按页签分页取报名;通过、拒绝后从当前列表拿掉。 */
class RouteApplicationsState(private val pages: BizPages, scope: CoroutineScope, val routeId: String) : Noticing(scope) {
    private val _tab = MutableStateFlow(ApplicationTab.Pending)
    val tab: StateFlow<ApplicationTab> = _tab.asStateFlow()
    private val _list = MutableStateFlow(newPager(ApplicationTab.Pending))
    val list: StateFlow<Pager<ApplicationItem>> = _list.asStateFlow()
    private val _busyId = MutableStateFlow<String?>(null)
    val busyId: StateFlow<String?> = _busyId.asStateFlow()

    fun select(t: ApplicationTab) {
        if (t == _tab.value) return
        _tab.value = t
        _list.value = newPager(t).also { it.loadMore() }
    }

    fun approve(a: ApplicationItem) = decide(a, "已通过「${a.applicantName}」") { pages.approveApplication(a.id) }
    fun reject(a: ApplicationItem, reason: String?) = decide(a, "已拒绝「${a.applicantName}」") { pages.rejectApplication(a.id, reason?.trim()?.ifEmpty { null }) }

    private fun decide(a: ApplicationItem, done: String, block: suspend () -> Unit) {
        if (_busyId.value != null) return
        _busyId.value = a.id
        scope.launch {
            if (attempt(block)) { say(done); _list.value.remove { it.id == a.id } }
            _busyId.value = null
        }
    }

    private fun newPager(t: ApplicationTab) = Pager(scope) { c, l -> pages.applications(routeId, t.status, c, l) }
}

/** 成员名单:发起人可以移出成员。 */
class RouteMembersState(private val pages: BizPages, scope: CoroutineScope, val routeId: String) : Noticing(scope) {
    private val _members = MutableStateFlow<Loadable<List<MemberItem>>>(Loadable.Loading)
    val members: StateFlow<Loadable<List<MemberItem>>> = _members.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    fun load() = loadCached(_members, pages.myAccountId, "route-members:$routeId") { pages.members(routeId) }

    /** 我是不是发起人(名单里 OWNER 是我)。 */
    fun iAmOwner(list: List<MemberItem>): Boolean = list.any { it.role == "OWNER" && it.accountId == pages.myAccountId }

    fun remove(m: MemberItem) {
        if (_busy.value) return
        _busy.value = true
        scope.launch {
            if (attempt { pages.removeMember(routeId, m.accountId) }) {
                say("已移出「${m.displayName}」")
                (_members.value as? Loadable.Ready)?.let { r -> _members.value = Loadable.Ready(r.value.filterNot { it.accountId == m.accountId }) }
            }
            _busy.value = false
        }
    }
}
