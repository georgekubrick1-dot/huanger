package ai.xianhuang.agent.ui.biz

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/** 业务页面上的说法与格式化(纯函数,单测覆盖)。闲晃业务目前只有中文界面。 */
object BizCopy {
    const val COMING_SOON = "即将上线，敬请期待"

    fun errorText(e: BizError): String = when (e.code) {
        "NETWORK" -> "网络不通，请检查网络后重试"
        "UNAUTHENTICATED", "ACCESS_TOKEN_EXPIRED" -> "登录已失效，请重新登录"
        "NOT_FOUND" -> "内容不存在或已下架"
        else -> e.message.ifBlank { "出了点问题，请稍后再试" }
    }

    /** 1234 米写「1.2km」,不到一公里写「850m」。 */
    fun distance(m: Double?): String? = when {
        m == null || m < 0 -> null
        m < 1000 -> "${m.roundToInt()}m"
        else -> "%.1fkm".format(m / 1000)
    }

    /** 人均价:整数不带小数。 */
    fun price(v: Double?): String? = v?.takeIf { it > 0 }?.let { if (it % 1.0 == 0.0) it.toInt().toString() else "%.1f".format(it) }

    fun rating(v: Double?): String? = v?.takeIf { it > 0 }?.let { "%.1f".format(it) }

    /** 店铺卡上「类别 · 商圈」那一行(商圈没有用区)。 */
    fun shopLocation(s: ShopItem): String = listOfNotNull(
        s.category?.takeIf(String::isNotBlank),
        (s.businessArea ?: s.district)?.takeIf(String::isNotBlank),
        distance(s.distanceM),
    ).joinToString(" · ")

    /** 店铺卡上的标签:匹配特点优先,最多两个。 */
    fun shopTags(s: ShopItem): List<String> = s.features.filter(String::isNotBlank).take(2)

    fun spotLine(s: SpotItem): String = listOfNotNull(
        s.level?.takeIf(String::isNotBlank),
        s.category?.takeIf(String::isNotBlank),
        s.district?.takeIf(String::isNotBlank),
        distance(s.distanceM),
    ).joinToString(" · ")

    /** 路线的名额:「已报 3/8」,不限人数时「已报 3 人」。 */
    fun seats(r: RouteItem): String = r.maxParticipants?.let { "已报 ${r.memberCount}/$it" } ?: "已报 ${r.memberCount} 人"

    fun recruitment(status: String?): String? = when (status) {
        "OPEN" -> "招募中"
        "FULL" -> "已满员"
        "CLOSED" -> "已截止"
        else -> null
    }

    /** 路线状态:草稿、已发布(有招募状态时用招募状态)、已取消、已下架。 */
    fun routeStatus(status: String?, recruitmentStatus: String? = null): String? = when (status) {
        "DRAFT", "SAVED" -> DRAFT
        "PUBLISHED" -> recruitment(recruitmentStatus) ?: "已发布"
        "CANCELLED" -> "已取消"
        "OFFLINE" -> "已下架"
        "ONGOING" -> "进行中"
        "FINISHED" -> "已结束"
        else -> recruitment(recruitmentStatus)
    }

    const val DRAFT = "草稿"
    const val NO_DATE = "未定日期"
    const val TBD = "待确认"

    /** 对话里路线大卡的一行:「武汉 · 2026-11-08 · 5 个地点」;没日期写「未定日期」。 */
    fun routeCardLine(cityName: String?, date: String?, stopCount: Int?): String = listOfNotNull(
        cityName?.takeIf(String::isNotBlank),
        date?.takeIf(String::isNotBlank) ?: NO_DATE,
        stopCount?.takeIf { it > 0 }?.let { "$it 个地点" },
    ).joinToString(" · ")

    /** 时长:不到一小时「约45分钟」,否则「约2.5小时」;没有为「待确认」(同小程序 formatRouteDuration)。 */
    fun duration(min: Int?): String = when {
        min == null || min <= 0 -> TBD
        min < 60 -> "约${min}分钟"
        else -> "约${trim1(min / 60.0)}小时"
    }

    /** 距离:「约3.2公里」;后端给的是相邻节点直线距离之和,所以加「直线」。 */
    fun routeDistance(km: Double?): String = if (km == null || km < 0) TBD else "直线约${trim1(km)}公里"

    /** 集合时间:今天写「今日 09:30」,明天「明日 09:30」,别的写「11月8日 09:30」;没有为「待确认」。 */
    fun meetingTime(iso: String?, now: Instant = Instant.now(), zone: ZoneId = ZoneId.of("Asia/Shanghai")): String {
        val at = iso?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return TBD
        val t = at.atZone(zone)
        val days = t.toLocalDate().toEpochDay() - now.atZone(zone).toLocalDate().toEpochDay()
        val hm = "%02d:%02d".format(t.hour, t.minute)
        return when (days) {
            0L -> "今日 $hm"
            1L -> "明日 $hm"
            else -> "${t.monthValue}月${t.dayOfMonth}日 $hm"
        }
    }

    /** ISO 时刻的「09:30」;没有或读不出为 null。 */
    fun clock(iso: String?, zone: ZoneId = ZoneId.of("Asia/Shanghai")): String? =
        iso?.let { runCatching { Instant.parse(it) }.getOrNull() }?.atZone(zone)?.let { "%02d:%02d".format(it.hour, it.minute) }

    /** 交通方式(从上一站过来)。 */
    fun transport(mode: String?): String? = when (mode?.lowercase()) {
        "walk", "walking" -> "步行"
        "transit", "bus", "subway" -> "公交地铁"
        "drive", "driving", "taxi" -> "驾车"
        "ride", "riding", "bike" -> "骑行"
        null, "" -> null
        else -> null
    }

    /** 时间线上两站之间的一行:「步行 约12分钟」;都没有为 null。 */
    fun leg(mode: String?, minutes: Int?): String? {
        val m = transport(mode)
        val t = minutes?.takeIf { it > 0 }?.let { "约${it}分钟" }
        return listOfNotNull(m, t).joinToString(" ").ifEmpty { null }
    }

    /** 「3小时前发布」(同小程序 formatPublishedAt);没有发布时间为 null。 */
    fun publishedAgo(iso: String?, now: Instant = Instant.now()): String? {
        val at = iso?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
        val min = maxOf(0L, java.time.Duration.between(at, now).toMinutes())
        return when {
            min < 1 -> "刚刚发布"
            min < 60 -> "${min}分钟前发布"
            min < 1440 -> "${min / 60}小时前发布"
            else -> "${min / 1440}天前发布"
        }
    }

    private fun trim1(v: Double): String = "%.1f".format(v).removeSuffix(".0")

    fun tripRole(role: String, applicationStatus: String?): String = when (role) {
        "OWNER" -> "我发起的"
        "MEMBER" -> "已加入"
        else -> applicationLabel(applicationStatus) ?: "已报名"
    }

    /** 我的行程卡上的徽标:草稿写「草稿」,其余按角色。 */
    fun tripBadge(t: TripItem): String = if (t.draft || t.route.isDraft) DRAFT else tripRole(t.role, t.applicationStatus)

    fun applicationLabel(status: String?): String? = when (status) {
        "PENDING" -> "待审核"
        "APPROVED" -> "已通过"
        "REJECTED" -> "未通过"
        "WITHDRAWN" -> "已撤回"
        "EXPIRED" -> "已过期"
        "CANCELLED" -> "已取消"
        else -> null
    }

    /** 关注按钮上的字。 */
    fun followLabel(r: Relation): String = when {
        r.friends -> "互相关注"
        r.following -> "已关注"
        r.followedBy -> "回关"
        else -> "关注"
    }

    /** 计数:过万写「1.2万」。 */
    fun count(n: Int): String = if (n >= 10_000) "%.1f万".format(n / 10_000.0) else n.toString()

    /** 会话列表和消息盒子里的时间:今天写时刻,昨天写「昨天」,今年写月日,更早写年月日。 */
    fun shortTime(iso: String?, now: Instant = Instant.now(), zone: ZoneId = ZoneId.of("Asia/Shanghai")): String {
        val at = iso?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return ""
        val t = at.atZone(zone)
        val today: LocalDate = now.atZone(zone).toLocalDate()
        val days = today.toEpochDay() - t.toLocalDate().toEpochDay()
        return when {
            days <= 0L -> "%d:%02d".format(t.hour, t.minute)
            days == 1L -> "昨天"
            t.year == today.year -> "${t.monthValue}月${t.dayOfMonth}日"
            else -> "${t.year}/${t.monthValue}/${t.dayOfMonth}"
        }
    }

    /** 精选卡片的一行:「12 家店 · 至 11月30日」(没有截止只写家数)。 */
    fun curationLine(c: CurationItem, zone: ZoneId = ZoneId.of("Asia/Shanghai")): String {
        val end = c.endsAt?.let { runCatching { Instant.parse(it).atZone(zone) }.getOrNull() }?.let { "至 ${it.monthValue}月${it.dayOfMonth}日" }
        return listOfNotNull("${c.shopCount} 家店", end).joinToString(" · ")
    }

    /** ISO 时刻写成「11月8日 09:30」;只有日期的原样。 */
    fun dateTime(iso: String?, zone: ZoneId = ZoneId.of("Asia/Shanghai")): String? {
        if (iso.isNullOrBlank()) return null
        val at = runCatching { Instant.parse(iso) }.getOrNull() ?: return iso
        val t = at.atZone(zone)
        return "${t.monthValue}月${t.dayOfMonth}日 %02d:%02d".format(t.hour, t.minute)
    }

    /** ISO 时刻的日期「2026/11/7」。 */
    fun day(iso: String?, zone: ZoneId = ZoneId.of("Asia/Shanghai")): String? {
        val at = iso?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
        val t = at.atZone(zone)
        return "${t.year}/${t.monthValue}/${t.dayOfMonth}"
    }

    /** 成长线下面一行:「再得 12 分升级」,到顶「已到顶级」。 */
    fun nextLevel(t: TrackInfo): String = t.nextGap?.let { if (it <= 0) "马上升级" else "再得 $it 分升级" } ?: "已到顶级"

    /**
     * 进度条:这一级里走了多少。后端只给差几分([gap]),不给本级门槛,
     * 所以按「已有 / (已有 + 还差)」估;没分时为 0。
     */
    fun progress(points: Int, gap: Int): Float = if (points <= 0) 0f else (points.toFloat() / (points + gap.coerceAtLeast(0))).coerceIn(0f, 1f)
}

/** 编辑资料的限制(与后端 `PATCH /account/me` 一致):签名 ≤60 字,标签 ≤10 个、每个 ≤10 字。 */
object ProfileRules {
    const val NAME_MAX = 20
    const val SIGNATURE_MAX = 60
    const val TAGS_MAX = 10
    const val TAG_MAX = 10

    private fun len(s: String) = s.codePointCount(0, s.length)

    /** 不合规时返回给用户看的一句话;合规为 null。 */
    fun problem(name: String, signature: String, tags: List<String>): String? = when {
        name.isBlank() -> "昵称不能为空"
        len(name.trim()) > NAME_MAX -> "昵称最多 $NAME_MAX 个字"
        len(signature) > SIGNATURE_MAX -> "个性签名最多 $SIGNATURE_MAX 个字"
        tags.size > TAGS_MAX -> "个性标签最多 $TAGS_MAX 个"
        tags.any { len(it) > TAG_MAX } -> "每个标签最多 $TAG_MAX 个字"
        else -> null
    }

    /** 新加一个标签:去空白、去重、到上限不加。 */
    fun addTag(tags: List<String>, raw: String): List<String> {
        val t = raw.trim()
        if (t.isEmpty() || t in tags || tags.size >= TAGS_MAX || len(t) > TAG_MAX) return tags
        return tags + t
    }
}
