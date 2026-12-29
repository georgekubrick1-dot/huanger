package ai.xianhuang.agent.core.cap.phone.pagerule

/**
 * App 版本号(安卓 longVersionCode)范围。规则文件里卡片、流、清障规则上的 `versionRange`,和服务端按版本下发的开关行,
 * 是同一种写法(docs/dev/rule-standard.md「版本范围」):
 *
 * ```
 * 范围 := 段 ("," 段)*        段之间是「或」
 * 段   := N | N-M | N- | -M   两头都含;N、M 是十进制非负整数(最多 18 位),要求 N <= M
 * ```
 *
 * 写错的不当成「所有版本」:[parse] 返回 null,由调用方把那一条整条丢掉。
 */
class VersionRange private constructor(private val spans: List<LongRange>, val source: String) {
    fun contains(versionCode: Long): Boolean = spans.any { versionCode in it }

    /** 本机已装版本 [installed] 在不在范围里;没装、读不到(null)按不在算。 */
    fun matches(installed: Long?): Boolean = installed != null && contains(installed)

    /** 各段的两头(闭区间;没写下限为 0,没写上限为 [Long.MAX_VALUE])。 */
    val bounds: List<Pair<Long, Long>> get() = spans.map { it.first to it.last }

    override fun toString() = source
    override fun equals(other: Any?) = other is VersionRange && other.spans == spans
    override fun hashCode() = spans.hashCode()

    companion object {
        private val NUM = Regex("^[0-9]{1,18}$")
        const val MAX_SPANS = 16
        const val MAX_LEN = 200

        /** 解析;空串、写错返回 null(「没写这个字段」由调用方区分,不要传进来)。段两侧的空白去掉。 */
        fun parse(text: String): VersionRange? {
            if (text.length > MAX_LEN) return null
            val parts = text.split(',').map { it.trim() }
            if (parts.size > MAX_SPANS || parts.any(String::isEmpty)) return null
            val spans = parts.map { p ->
                val dash = p.indexOf('-')
                if (dash < 0) { val n = num(p) ?: return null; n..n } else {
                    if (p.indexOf('-', dash + 1) >= 0) return null
                    val lo = p.substring(0, dash).trim(); val hi = p.substring(dash + 1).trim()
                    if (lo.isEmpty() && hi.isEmpty()) return null
                    val a = if (lo.isEmpty()) 0L else num(lo) ?: return null
                    val b = if (hi.isEmpty()) Long.MAX_VALUE else num(hi) ?: return null
                    if (a > b) return null
                    a..b
                }
            }
            return VersionRange(spans, parts.joinToString(",") { it.filterNot(Char::isWhitespace) })
        }

        private fun num(s: String): Long? = s.takeIf(NUM::matches)?.toLong()
    }
}
