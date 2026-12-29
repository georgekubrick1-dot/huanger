package ai.xianhuang.agent.core.agenda

import java.time.Instant
import java.time.ZoneId

/**
 * 新加的安排是不是已有的同一件事(0.6.18.4:看了两次携程,同一张票建了两条)。
 * 跨对话也查:同一订单号;或同一车次/航班号同一天;或同一开始时间且标题基本一样。
 * 取消、删除的不算;用户给了不同 clientId 的(同一订单里的几张券)不算。纯函数。
 */
object AgendaDedup {
    /** 车次 / 航班号:G1234、D3054、K21、CA1234、MU5101、3U8888。 */
    private val CODE = Regex("(?<![A-Za-z0-9])([GDCZTKYLS]\\d{1,4}|[A-Z]{2}\\d{3,4}|[A-Z]\\d\\d{3,4}|\\d[A-Z]\\d{3,4})(?![A-Za-z0-9])")
    private val NOISE = Regex("[\\s\\p{Punct}·•，。、：；（）【】「」《》！？—～…→←]+")

    fun find(candidate: AgendaItem, existing: List<AgendaItem>, zone: ZoneId = ZoneId.of("Asia/Shanghai")): AgendaItem? =
        existing.firstOrNull { !it.deleted && it.status != AgendaStatus.CANCELLED && it.id != candidate.id && same(candidate, it, zone) }

    fun same(a: AgendaItem, b: AgendaItem, zone: ZoneId = ZoneId.of("Asia/Shanghai")): Boolean {
        // 显式给了不同身份的(同一订单的几张券)是几件事
        if (a.explicitClientId && b.explicitClientId && a.clientId != b.clientId) return false
        val orderA = a.sourceOrderNo?.trim()
        val orderB = b.sourceOrderNo?.trim()
        if (!orderA.isNullOrEmpty() && !orderB.isNullOrEmpty()) return orderA == orderB && compatibleApp(a, b)
        val codes = codes(a.title) intersect codes(b.title)
        if (codes.isNotEmpty() && a.atMs != null && b.atMs != null && day(a.atMs, zone) == day(b.atMs, zone)) return true
        if (a.atMs == null || b.atMs == null || a.atMs != b.atMs) return false
        return similar(a.title, b.title) && compatibleApp(a, b)
    }

    private fun compatibleApp(a: AgendaItem, b: AgendaItem) =
        a.sourceApp.isNullOrBlank() || b.sourceApp.isNullOrBlank() || a.sourceApp.trim() == b.sourceApp.trim()

    private fun day(ms: Long, zone: ZoneId) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    internal fun codes(title: String): Set<String> = CODE.findAll(title.uppercase()).map { it.value }.toSet()

    internal fun norm(s: String) = s.replace(NOISE, "").lowercase()

    /** 去掉空白标点后相同、互相包含,或字符二元组重合 ≥ 0.6。 */
    internal fun similar(x: String, y: String): Boolean {
        val a = norm(x); val b = norm(y)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b || (minOf(a.length, b.length) >= 4 && (a.contains(b) || b.contains(a)))) return true
        val ga = grams(a); val gb = grams(b)
        if (ga.isEmpty() || gb.isEmpty()) return false
        return (ga intersect gb).size.toDouble() / (ga union gb).size >= 0.6
    }

    private fun grams(s: String) = if (s.length < 2) setOf(s) else (0 until s.length - 1).map { s.substring(it, it + 2) }.toSet()
}
