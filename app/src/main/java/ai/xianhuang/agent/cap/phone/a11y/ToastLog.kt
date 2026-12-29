package ai.xianhuang.agent.cap.phone.a11y

/**
 * 最近弹过的 Toast(App 一闪而过的提示条)。它不在任何窗口的控件树里,几秒就没了,只有弹出那一刻的无障碍事件带着原文;
 * 有的 App 只用它回话(航旅纵横查不到航班:「很抱歉，没有为您找到符合条件的航班」,页面不动),读不到就会当成没点上反复点。
 * 只在内存里留最近 [CAPACITY] 条、[KEEP_MS] 以内的;按包名取,各任务各记自己取到第几条([after] 的序号)。
 */
internal class ToastLog(private val now: () -> Long) {
    /** [windowId]:App 自己画的提示条是哪个窗口(见 [isDrawnToast]);系统 Toast 为空。 */
    class Entry(val seq: Long, val packageName: String, val text: String, val atMs: Long, val windowId: Int? = null)

    private val entries = ArrayDeque<Entry>()
    private var seq = 0L

    @Synchronized
    fun add(packageName: String?, text: String, windowId: Int? = null) {
        val t = text.trim().take(MAX_CHARS)
        if (packageName.isNullOrBlank() || t.isEmpty()) return
        prune()
        entries.addLast(Entry(++seq, packageName, t, now(), windowId))
        while (entries.size > CAPACITY) entries.removeFirst()
    }

    /** 到此刻为止的序号:从这里往后取就只取新弹的。 */
    @Synchronized
    fun mark(): Long = seq

    /** 序号 [mark] 之后 [packageName] 弹的,按先后。 */
    @Synchronized
    fun after(mark: Long, packageName: String): List<Entry> {
        prune()
        return entries.filter { it.seq > mark && it.packageName == packageName }
    }

    private fun prune() {
        val oldest = now() - KEEP_MS
        while (entries.isNotEmpty() && entries.first().atMs < oldest) entries.removeFirst()
    }

    companion object {
        private const val CAPACITY = 16
        private const val KEEP_MS = 60_000L
        private const val MAX_CHARS = 200
        private const val TOAST_CLASS = "android.widget.Toast"
        private const val WIDGETS = "android.widget."

        /** 通知类事件里哪些是 Toast:类名是 Toast(老系统是它的内部类 Toast$TN),通知栏的通知是 android.app.Notification。 */
        fun isToast(className: CharSequence?): Boolean = className?.toString().let { it == TOAST_CLASS || it?.startsWith("$TOAST_CLASS$") == true }

        /**
         * 「窗口出现」事件里哪些可能是 App 自己画的提示条:App 没拿到通知权限时系统 Toast 弹不出来,不少 App 改成直接加一个小窗口
         * (航旅纵横的 ToastWithoutNotification,不可触摸,无障碍窗口列表里没有它)。这时类名是裸控件(android.widget.LinearLayout 一类);
         * 页面、对话框报的是自己的类名,弹出菜单是 PopupWindow。窗口列表里有的(树上读得到)由取的一方去掉。
         */
        fun isDrawnToast(className: CharSequence?): Boolean =
            className?.toString()?.let { it.startsWith(WIDGETS) && "PopupWindow" !in it } == true
    }
}
