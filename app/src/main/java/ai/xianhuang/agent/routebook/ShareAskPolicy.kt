package ai.xianhuang.agent.routebook

import android.content.Context

/**
 * 结果卡片上多久问一次「分享成路书」(产品方案 5.2):每天最多问 [PER_DAY] 轮;连着点「不了」[DISMISS_LIMIT] 次后
 * [SNOOZE_DAYS] 天内不再问;在设置里关掉路书分享后不再问,重新同意后照常问。
 * 同一轮已经问过的,再显示(滚动、重开对话)不算新的一次。
 */
class ShareAskPolicy internal constructor(private val store: Store, private val clock: () -> Long = System::currentTimeMillis) {
    constructor(context: Context) : this(PrefsStore(context.applicationContext))

    internal interface Store {
        fun getLong(key: String): Long
        fun getString(key: String): String?
        fun put(key: String, value: Long)
        fun put(key: String, value: String?)
    }

    private class PrefsStore(context: Context) : Store {
        private val p = context.getSharedPreferences("routebook-ask", Context.MODE_PRIVATE)
        override fun getLong(key: String) = p.getLong(key, 0L)
        override fun getString(key: String): String? = p.getString(key, null)
        override fun put(key: String, value: Long) { p.edit().putLong(key, value).apply() }
        override fun put(key: String, value: String?) { p.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply() }
    }

    /** 本机时区的第几天。 */
    private fun day(ms: Long) = (ms + java.util.TimeZone.getDefault().getOffset(ms)) / DAY_MS

    /** 用户在设置里关掉了分享(撤销授权)。 */
    val optedOut: Boolean @Synchronized get() = store.getLong(K_OPTED_OUT) == 1L

    @Synchronized fun setOptedOut(off: Boolean) {
        store.put(K_OPTED_OUT, if (off) 1L else 0L)
        if (!off) { store.put(K_DISMISSES, 0L); store.put(K_SNOOZE, 0L) }
    }

    /** [runId] 这一轮现在可以问吗;可以的话记成今天问过的一轮。 */
    @Synchronized fun mayAsk(runId: String): Boolean {
        if (optedOut) return false
        val now = clock()
        if (now < store.getLong(K_SNOOZE)) return false
        val today = day(now)
        val asked = store.getString(K_ASKED)?.split(',')?.filter { it.isNotEmpty() }.orEmpty()
        val todays = if (store.getLong(K_ASKED_DAY) == today) asked else emptyList()
        if (runId in todays) return true
        if (todays.size >= PER_DAY) return false
        store.put(K_ASKED_DAY, today)
        store.put(K_ASKED, (todays + runId).joinToString(","))
        return true
    }

    /** 点了「不了」:连着第 [DISMISS_LIMIT] 次时歇 [SNOOZE_DAYS] 天。 */
    @Synchronized fun dismissed() {
        val n = store.getLong(K_DISMISSES) + 1
        if (n >= DISMISS_LIMIT) {
            store.put(K_SNOOZE, clock() + SNOOZE_DAYS * DAY_MS)
            store.put(K_DISMISSES, 0L)
        } else store.put(K_DISMISSES, n)
    }

    /** 分享了:「不了」重新数。 */
    @Synchronized fun shared() = store.put(K_DISMISSES, 0L)

    companion object {
        const val PER_DAY = 2
        const val DISMISS_LIMIT = 3
        const val SNOOZE_DAYS = 30L
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val K_OPTED_OUT = "optedOut"
        private const val K_SNOOZE = "snoozeUntil"
        private const val K_DISMISSES = "dismisses"
        private const val K_ASKED = "askedRuns"
        private const val K_ASKED_DAY = "askedDay"
    }
}
