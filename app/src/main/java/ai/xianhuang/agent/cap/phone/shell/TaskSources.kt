package ai.xianhuang.agent.cap.phone.shell

/**
 * 一个任务里各页面是谁开的:读 `dumpsys activity activities`(shell 有 DUMP 权限,各版本都打这几行),
 * 每个页面一行 `* Hist #i: ActivityRecord{… t<任务号>}`,其后有 `launchedFromPackage=<包>` 和
 * `lastLaunchTime=<相对此刻的时长>`(页面真正建起来的时刻;从最近任务、手势切回去的旧页面不会更新)。
 * 同一个任务里页面从上到下排。纯逻辑。
 */
internal object TaskSources {
    const val KEY_FROM = "from"
    const val KEY_AT = "at"

    /** 一个页面:[launchedFrom] 开它的包(读不到为 null),[agoMs] 建起来距今多少毫秒(读不到或为 0 时为 null)。 */
    data class Page(val launchedFrom: String?, val agoMs: Long?)

    private val HIST = Regex("""Hist\s+#\d+:\s+ActivityRecord\{[^}]*\st(-?\d+)(?:\s[^}]*)?\}""")
    private val FROM = Regex("""\blaunchedFromPackage=(\S+)""")
    private val LAST = Regex("""\blastLaunchTime=(\S+)""")
    private val PART = Regex("""(\d+)(ms|d|h|m|s)""")

    /** [dump] 里任务 [taskId] 的页面,最上面的在前;找不到这个任务为空。 */
    fun parse(dump: String, taskId: Int): List<Page> {
        val out = ArrayList<Page>()
        var inTask = false
        var from: String? = null
        var ago: Long? = null
        fun flush() { if (inTask) out += Page(from, ago) }
        for (line in dump.lineSequence()) {
            val hist = HIST.find(line)
            if (hist != null) {
                flush()
                inTask = hist.groupValues[1].toIntOrNull() == taskId
                from = null
                ago = null
                continue
            }
            if (!inTask) continue
            FROM.find(line)?.let { m -> from = m.groupValues[1].takeIf { it != "null" } }
            LAST.find(line)?.let { m -> ago = duration(m.groupValues[1]) }
        }
        flush()
        return out
    }

    /**
     * `TimeUtils.formatDuration(time, now)` 打出来的时长(如 `-5s123ms`、`-1h2m3s4ms`、`+0ms`)的绝对值,毫秒;`0`(从没建起来)
     * 或认不出为 null。
     */
    fun duration(s: String): Long? {
        val body = s.trimStart('-', '+')
        if (body.isEmpty() || body == "0") return null
        var total = 0L
        var matched = 0
        for (m in PART.findAll(body)) {
            val n = m.groupValues[1].toLong()
            total += when (m.groupValues[2]) {
                "d" -> n * 86_400_000
                "h" -> n * 3_600_000
                "m" -> n * 60_000
                "s" -> n * 1_000
                else -> n
            }
            matched += m.value.length
        }
        return if (matched == body.length) total else null
    }
}
