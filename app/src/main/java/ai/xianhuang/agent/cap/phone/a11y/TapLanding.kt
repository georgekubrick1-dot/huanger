package ai.xianhuang.agent.cap.phone.a11y

/**
 * 按坐标打字先点那一处,点完看焦点落在哪。
 *
 * 点的常是假搜索栏:App 换到自己的搜索页(新窗口),新页和里面的框都要晚一会儿才接住焦点。这时拿点之前那个控件去比,
 * 窗口号必然不同,不能因此说「没拿到焦点」;也不能只看一眼就下结论。0.7.3.20 荣耀转转的结果页:点一下已经开出搜索页,
 * 字没打进去就报 input_not_sent,同一道题从 7–12 步变成 30 步。
 */
internal object TapLanding {
    /** [field] 拿着焦点的框;[astray] 焦点明确落在点的那一处之外,或新页上没有框接住焦点:这次不能打。 */
    class Landed<F>(val field: F, val astray: Boolean)

    /**
     * 等到能下结论为止,最多 [limitMs]。[follow] 后面的输入改认 App 自己的新窗口,认了为 true(见 [AndroidDispatchBoundary.followOwnWindow]);
     * [none] 没有框拿着焦点;[astray] 这时焦点是不是偏了(第一个参数:认过新窗口没有);
     * [idle] 没弹键盘,拿着焦点的也不是点的那一处(什么都没拿着,或只是外面那层容器拿着):多半是新页还没开出来,也等。
     * 这时马上发字,新页随后一开就停在 dispatch_target_changed(荣耀豆瓣、转转首页真机)。
     * 认了新页、上面还没有框接住焦点的同样等。焦点已经落好的,看一眼就回,不多等。
     */
    suspend fun <F> settle(
        limitMs: Long, pollMs: Long, now: () -> Long, sleep: suspend (Long) -> Unit,
        follow: () -> Boolean, focused: () -> F, none: (F) -> Boolean, astray: (Boolean, F) -> Boolean, idle: () -> Boolean,
    ): Landed<F> {
        val deadline = now() + limitMs
        var own = false
        while (true) {
            own = follow() || own
            val field = focused()
            val off = astray(own, field)
            val settled = !off && !(none(field) && (own || idle()))
            if (now() >= deadline) return Landed(field, off)
            // 上面几样是先后看的,新页可能正好在中间开出来(荣耀豆瓣:前一眼是旧页,后一眼是还读不到内容的新页):再认一次,换了就重看
            if (settled && !follow().also { own = it || own }) return Landed(field, off)
            sleep(pollMs)
        }
    }

    /**
     * 焦点是不是偏了。拿着焦点的窗口([focusedWindow])已经不是点的那一处所在的窗口([anchorWindow])时:是 App 自己的新页([own])
     * 而且上面有框接住了焦点([none] 为 false)才算落好。焦点还在原来的窗口里时一律照旧比控件([elsewhere]),不管冒没冒出新窗口:
     * App 自己的小浮窗也是新窗口,它不拿焦点,焦点可能一直在旁边另一个框上(荣耀 PointEditorFocusTest 抓到过,字写进了那个框)。
     */
    fun astray(anchorWindow: Int, focusedWindow: Int, own: Boolean, none: Boolean, elsewhere: () -> Boolean): Boolean =
        if (focusedWindow != anchorWindow) !own || none else elsewhere()
}
