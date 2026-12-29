package ai.xianhuang.agent.browser

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Log
import android.view.ViewGroup
import android.webkit.WebView
import ai.xianhuang.agent.cap.web.LoginProbe
import ai.xianhuang.agent.cap.web.LoginState
import ai.xianhuang.agent.cap.web.SiteRegistry
import ai.xianhuang.agent.cap.web.WebSites
import ai.xianhuang.agent.cap.web.WebTab
import ai.xianhuang.agent.core.cap.web.ExternalLink
import ai.xianhuang.agent.core.cap.web.WebUrlPolicy
import ai.xianhuang.agent.core.uistate.PageDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * 浏览器页此刻打开的网页。[desktop]:标签此刻用的是电脑版网页;[loginFor]:这次是「给 Huanger 登录」,为要登录的网站
 * (照 Huanger 办事时的身份打开,见 [BrowserIdentity]),平常浏览为 null。
 */
data class BrowserPage(
    val url: String,
    val title: String,
    val progress: Int,
    val loading: Boolean,
    val canBack: Boolean,
    val canForward: Boolean,
    val desktop: Boolean = false,
    val loginFor: String? = null,
)

/** 网页想打开一个 App,等用户点头:[appName] 为 null 时不止一个 App 能接;[store] 为要装的 App 没装、去应用商店。回答时调 [UserBrowser.answerAppLink]。 */
class AppLinkAsk(val id: Long, val appName: String?, val store: Boolean, internal val intent: Intent)

/**
 * 用户自己用的浏览器(侧栏「浏览器」):一个看得见的 [WebTab],和 Agent 的标签同一个网页配置(Cookie、网页存储)。
 * 在这里登录了,Huanger 办事时也是登录的。用哪一版网页由 [BrowserIdentity] 定:平常默认手机版、按网站可换成电脑版
 * (记在 [modes]),「给 Huanger 登录」时照 Huanger 办事时的那一版;规则只装在这个标签上(WebDevtools.setModePolicy),
 * Agent 的标签不受影响。
 *
 * 不进任何任务的标签池,也不走 [ai.xianhuang.agent.cap.web.WebHandover] 的那一次接管:Agent 的标签、接管照常进行,互不影响。
 * 标签放在进程里:转屏、页面重建、离开浏览器页再回来都是同一个 WebView 接着用,只在用户关掉时才关。界面不止一个实例时,
 * 浏览器页可能同时有几处:视图挂在哪一处、哪一处走了才算离开,见 [PageHosts]。
 * WebView 的环境是 [MutableContextWrapper]:挂到界面上时换成那个 Activity(下拉框、长按菜单要它),摘下时换回 App。
 * 页面打开前过一遍 [WebUrlPolicy.checkNavigable];访问过的页面记进 [recent];页面停下来后看一眼登录状态,记进站点登记表。
 * 用户在页面上问 Huanger 时,看着的这一页借给那个对话的任务当当前网页标签(见 [loans]):页面开关弹窗时借的跟着换,
 * 关掉页面时交给任务接着用、不销毁;用户亲手摸页面([userTouched])时告诉借着它的任务。
 * 只在主线程调用。
 */
class UserBrowser private constructor(private val app: Context) {
    val sites: SiteRegistry = WebSites.registry(app)
    private val dir = File(app.filesDir, "web")
    val recent = RecentPages(dir)
    val favorites = BrowserFavorites(dir)
    val looks = SiteLooks(dir)
    private val modes = UserSiteModes(dir)
    /** 看着的这一页借给任务(见 [PageLoans])。 */
    val loans = PageLoans<WebTab>()
    /** 存网站图标一次只存一张,见 [saveIcon]。 */
    private val iconLock = Mutex()
    /** 已经读过清单里的网站名的主机名(只在进程里)。 */
    private val manifestNameTried = HashSet<String>()
    /** 主机名 → 上次去找页面声明的图标的时间(只在进程里)。 */
    private val iconTried = HashMap<String, Long>()
    /** 下载网站图标:不带 Cookie,跟着设置 › 网络代理 走。 */
    private val iconFetcher by lazy {
        SiteIconFetcher(ai.xianhuang.agent.core.net.NetProxy.shared.client(SiteIconFetcher.client()))
    }
    /** 标签编号:每个都不一样(页面和它弹出的窗口可能先后借给同一个任务)。 */
    private var tabCount = 0

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val wrapper = MutableContextWrapper(app)
    private var tab: WebTab? = null
    /**
     * 页面弹出的窗口一层层盖上来时,底下被盖住的那些页面(最底下的在前,最后一个是打开 [tab] 的那一页);没有弹窗时为空。
     * 弹窗里还能再开弹窗;关掉一层回到打开它的那一页。
     */
    private val under = ArrayList<WebTab>()
    private val hosts = PageHosts<ViewGroup, Context>()
    private var probe: Runnable? = null
    /** 「给 Huanger 登录」要登录的网站;平常浏览为 null。标签的版本规则在后台线程也会读。 */
    @Volatile private var loginHost: String? = null

    private val _page = MutableStateFlow<BrowserPage?>(null)
    /** 为 null 时没有打开的网页(显示起始页)。 */
    val page: StateFlow<BrowserPage?> = _page.asStateFlow()

    private val _dialog = MutableStateFlow<PageDialog?>(null)
    /** 页面弹出、等用户回话的框。 */
    val dialog: StateFlow<PageDialog?> = _dialog.asStateFlow()

    private val _appLink = MutableStateFlow<AppLinkAsk?>(null)
    /** 网页想打开的 App,等用户回答;见 [AppLinks]。 */
    val appLink: StateFlow<AppLinkAsk?> = _appLink.asStateFlow()
    private var appLinkIds = 0L

    private val _notice = MutableStateFlow<String?>(null)
    /** 给用户的一句提示(拦下了什么、页面崩了);显示后调 [noticeShown]。 */
    val notice: StateFlow<String?> = _notice.asStateFlow()

    /**
     * 打开地址栏或搜索框里的一句话(见 [AddressInput])。打不开时返回给用户看的原因,不动当前页面。
     */
    fun submit(input: String): String? {
        val url = AddressInput.resolve(input) ?: return null
        return open(url)
    }

    /** 平常浏览打开网址;打不开时返回原因。跳 App 的链接(地址栏里输的 weixin:// 这类)和页面上点的一样处理。 */
    fun open(url: String): String? {
        WebUrlPolicy.external(url)?.let { appLink(it); return null }
        return load(url, null)
    }

    /** 跳 App 的链接:有 App 接就问用户,没有就开网站给的备用网址,都没有就告诉用户(见 [AppLinks])。 */
    private fun appLink(link: ExternalLink) {
        when (val p = AppLinks.plan(app, link)) {
            is AppLinks.Plan.Ask -> _appLink.value = AppLinkAsk(++appLinkIds, p.appName, p.store, p.intent)
            is AppLinks.Plan.Fallback -> load(p.url, null)
            AppLinks.Plan.None -> _notice.value = tr(R.string.browser_app_link_none)
        }
    }

    /** 回答 [appLink]:[open] 为 true 时交给系统打开。 */
    fun answerAppLink(id: Long, open: Boolean) {
        val ask = _appLink.value?.takeIf { it.id == id } ?: return
        _appLink.value = null
        if (!open) return
        try {
            wrapper.startActivity(Intent(ask.intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.w(TAG, "app link failed", e)
            _notice.value = tr(R.string.browser_app_link_none)
        }
    }

    /** 打开常用网站:还没登录的走「给 Huanger 登录」,照 Huanger 办事时的那一版打开。 */
    fun openFavorite(site: FavoriteSite): String? =
        load("https://${site.host}/", site.host.takeIf { BrowserIdentity.loginFlow(site) })

    /**
     * 当前网站换成电脑版([desktop])或换回手机版,记住,下次也这样;不再算「给 Huanger 登录」。
     * 按新的版本重新打开当前页。
     */
    fun setDesktop(desktop: Boolean) {
        val t = tab ?: return
        val url = currentUrl() ?: return
        val host = WebUrlPolicy.host(url) ?: return
        modes.set(host, desktop)
        loginHost = null
        navigate(t, url)
    }

    /**
     * 「给 Huanger 登录」里点了「登录好了」:看一眼页面。看出还没登录时提示一句;看出已登录、或看不出来(信用户的话)时
     * 把这个网站记成已登录,回到起始页。页面还在加载等看不了时,等 [CONFIRM_WAIT_MS] 后按看不出来算。
     */
    fun confirmLogin() {
        val t = tab ?: return
        val site = loginHost ?: return
        var done = false
        fun finish(state: LoginState) {
            if (done || t !== tab || t.destroyed) return
            done = true
            if (state == LoginState.SignedOut) {
                _notice.value = tr(R.string.browser_not_logged_in)
                return
            }
            sites.markLoggedIn(site)
            currentUrl()?.let(WebUrlPolicy::host)?.takeIf { it != site && BrowserFavorites.siteKey(it) == BrowserFavorites.siteKey(site) }?.let(sites::markLoggedIn)
            WebTab.cookieManager().flush()
            Log.i(TAG, "browser login confirmed for $site ($state)")
            _notice.value = LOGGED_IN_NOTICE
            closePage()
        }
        val timeout = Runnable { finish(LoginState.Unknown) }
        main.postDelayed(timeout, CONFIRM_WAIT_MS)
        LoginProbe.probe(t) { _, state ->
            main.post {
                main.removeCallbacks(timeout)
                finish(state)
            }
        }
    }

    private fun load(url: String, login: String?): String? {
        refusal(url)?.let { return it }
        loginHost = login
        val t = tab ?: newTab().also {
            tab = it
            place()
        }
        _page.value = BrowserPage(url, "", 0, true, false, false, desktop = !t.devtools.isMobile(t), loginFor = login)
        navigate(t, url)
        return null
    }

    private fun navigate(t: WebTab, url: String) {
        scope.launch {
            // 和 Agent 的标签一样:导航前按这个标签的规则把桌面版或手机版的设置与仿真换好(至多等一小会儿)
            t.devtools.beforeLoad(t, url)
            if (!t.destroyed) t.view.loadUrl(url)
        }
    }

    private fun currentUrl(): String? = tab?.view?.url?.takeIf { it.startsWith("http") } ?: _page.value?.url

    fun back() { tab?.view?.takeIf { it.canGoBack() }?.goBack() }
    fun forward() { tab?.view?.takeIf { it.canGoForward() }?.goForward() }
    fun reload() { tab?.view?.reload() }
    fun stop() {
        tab?.view?.stopLoading()
        refresh()
    }

    /**
     * 系统返回键:网页能后退就后退;不能时这一页是页面弹出的窗口,就关掉它回到打开它的那一页。这两种返回 true(返回键用掉了)。
     * 都不是时返回 false,调用方离开浏览器页,网页留着,回来接着看。
     */
    fun systemBack(): Boolean {
        val v = tab?.view ?: return false
        if (v.canGoBack()) {
            v.goBack()
            return true
        }
        return closePopup()
    }

    /**
     * 最后一处浏览器页离开了(不是转屏):网页留着,回来接着看,视图先摘下;留着的页面里在播的视频、音频暂停
     * (离开后界面上没有地方关它,回来后要自己再点播放)。借给任务的那一页交给任务接着用(和用户关掉它一样,
     * 任务要挂到自己的网页显示上才能接着操作),任务收下了就从这里拿走;收不下照旧留在这里。
     */
    private fun leave() {
        loans.current?.tab?.let { lent -> if (loans.closing(lent)) takeAway(lent) }
        loans.withdraw()
        (under + listOfNotNull(tab)).forEach { it.pauseMedia() }
        place()
    }

    /** 标签 [t] 已交给任务:从这里拿走(是看着的弹窗就回到打开它的那一页,只有它一个就回到起始页)。 */
    private fun takeAway(t: WebTab) {
        handedOff(t)
        if (t !== tab) {
            under.remove(t)
            return
        }
        probe?.let(main::removeCallbacks)
        probe = null
        tab = under.removeLastOrNull()
        if (tab == null) {
            loginHost = null
            _page.value = null
        } else {
            refresh()
        }
        _dialog.value = tab?.dialogs?.current
    }

    /** 关掉网页(连同它底下被弹窗盖住的页面)回到起始页。借给任务的那个标签交给任务接着用(任务收下了就不销毁)。 */
    fun closePage() {
        probe?.let(main::removeCallbacks)
        probe = null
        loginHost = null
        val below = under.toList()
        under.clear()
        below.forEach { o -> if (!loans.closing(o)) o.destroy() else handedOff(o) }
        tab?.let { t ->
            tab = null
            if (!loans.closing(t)) t.destroy() else handedOff(t)
        }
        loans.withdraw()
        _page.value = null
        _dialog.value = null
    }

    // 交给任务的标签:不再是这里的(视图已由任务挂到它的网页显示上),环境换回 App(不留着界面)
    private fun handedOff(t: WebTab) {
        wrapper.baseContext = app
        Log.i(TAG, "browser page ${t.id} handed to the task that borrowed it")
    }

    // ---------- 在这一页上问 Huanger ----------

    /** 此刻看着的这一页(给 Huanger 的说明用);没有打开的网页为 null。 */
    fun pageInfo(): ai.xianhuang.agent.core.cap.web.AttachedPage.Page? {
        val url = currentUrl()?.takeIf { it.startsWith("http") } ?: return null
        val title = tab?.view?.title?.takeIf { it != url }.orEmpty().ifEmpty { _page.value?.title.orEmpty() }
        return ai.xianhuang.agent.core.cap.web.AttachedPage.Page(url, title)
    }

    /** 读用户在页面上选中的字,交给 [onText](没选、读不到为 null)。 */
    fun readSelection(onText: (String?) -> Unit) {
        val t = tab ?: return onText(null)
        t.view.evaluateJavascript(SELECTION_SCRIPT) { raw ->
            val text = runCatching { org.json.JSONArray("[$raw]").optString(0) }.getOrNull()
            onText(text?.takeIf { raw != "null" && it.isNotBlank() })
        }
    }

    /** 用户在这一页上问了,页面借给对话 [conversationId] 接下来开跑的任务。 */
    fun lend(conversationId: String) = loans.offer(conversationId)

    /** 对话 [conversationId] 的任务 [runKey] 开跑时来取答应借给它的页面;没答应过、页面没了、已借出时为 null。 */
    fun claim(conversationId: String, runKey: String): PageLoans.Loan<WebTab>? =
        loans.claim(conversationId, runKey, tab?.takeIf { !it.destroyed && !it.crashed })

    /** 用户亲手摸了看着的页面(真实的触摸,不是 Huanger 自己发的输入)。 */
    fun userTouched() {
        tab?.let(loans::touched)
    }

    /** 回答页面弹框。 */
    fun answerDialog(accept: Boolean, text: String?) {
        tab?.dialogs?.answer(accept, text)
        _dialog.value = tab?.dialogs?.current
    }

    fun noticeShown() {
        _notice.value = null
    }

    /** 一处浏览器页(界面的一个实例上)要用的位置;交给 [openHost]、[setContainer]、[hostStarted]、[closeHost]。 */
    fun newHost(activity: Context): PageHosts.Host<ViewGroup, Context> = PageHosts.Host(activity)

    /** 这一处进了浏览器页。 */
    fun openHost(host: PageHosts.Host<ViewGroup, Context>) {
        hosts.open(host)
        place()
    }

    /** 这一处回到了前台:网页视图挂到它这里。 */
    fun hostStarted(host: PageHosts.Host<ViewGroup, Context>) {
        hosts.started(host)
        place()
    }

    /** 这一处给网页留的容器有了([container])或没了(null)。 */
    fun setContainer(host: PageHosts.Host<ViewGroup, Context>, container: ViewGroup?) {
        val old = host.container
        hosts.setContainer(host, container)
        if (old !== container) old?.removeAllViews()
        place()
    }

    /**
     * 这一处离开了浏览器页。是最后一处、又不是转屏([keepPage] 为 false)时算离开([leave]:网页留着,视图摘下);
     * 不是最后一处时网页留给别处(视图换到别处去)。
     */
    fun closeHost(host: PageHosts.Host<ViewGroup, Context>, keepPage: Boolean) {
        host.container?.removeAllViews()
        if (hosts.close(host) && !keepPage) leave() else place()
    }

    /**
     * 把网页视图挂到该挂的那一处([PageHosts.target]),环境换成那一处的界面;没有能挂的地方时摘下,环境换回 App
     * (不留着旧界面)。
     */
    private fun place() {
        val v = tab?.view
        val target = hosts.target()
        val container = target?.container
        if (v == null || container == null) {
            v?.let { (it.parent as? ViewGroup)?.removeView(it) }
            wrapper.baseContext = app
            return
        }
        if (v.parent === container) return
        (v.parent as? ViewGroup)?.removeView(v)
        wrapper.baseContext = target.activity
        container.addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun refusal(url: String): String? {
        WebUrlPolicy.checkNavigable(url) ?: return null
        return if (WebUrlPolicy.external(url) != null) tr(R.string.browser_external_link) else tr(R.string.browser_bad_scheme)
    }

    private fun newTab(): WebTab = WebTab(wrapper, "browser${++tabCount}", OWNER).also { t ->
        t.view.settings.apply {
            builtInZoomControls = true
            displayZoomControls = false
        }
        // 用户亲手看、亲手点:电脑版也不定死缩放,能双指放大
        t.devtools.setHandOperated(t)
        t.devtools.setModePolicy(t) { host ->
            BrowserIdentity.mobile(loginForHuanger = loginHost != null, agentMobile = t.devtools.agentWantsMobile(host), userDesktop = modes.isDesktop(host))
        }
        t.listener = listener
    }

    private fun refresh() {
        val t = tab ?: return
        val v = t.view
        val url = v.url?.takeIf { it.isNotEmpty() && it != "about:blank" } ?: _page.value?.url ?: return
        _page.value = BrowserPage(
            url, v.title.orEmpty().takeIf { it != url }.orEmpty(), t.progress, t.loading, v.canGoBack(), v.canGoForward(),
            desktop = !t.devtools.isMobile(t), loginFor = loginHost,
        )
    }

    private val listener = object : WebTab.Listener {
        override fun onPageChanged(tab: WebTab) {
            if (tab !== this@UserBrowser.tab) return
            refresh()
            val url = tab.view.url
            if (url != null && url.startsWith("http")) tab.view.title?.let { recent.retitle(url, it) }
        }

        override fun onPageFinished(tab: WebTab) {
            if (tab !== this@UserBrowser.tab) return
            refresh()
            val url = tab.view.url ?: return
            if (!url.startsWith("http")) return
            recent.add(url, tab.view.title?.takeIf { it != url })
            WebTab.cookieManager().flush()
            readName(tab, url)
            readIcons(tab, url)
            scheduleProbe(tab, 0)
        }

        override fun onIcon(tab: WebTab, icon: Bitmap) {
            if (tab !== this@UserBrowser.tab) return
            val host = tab.view.url?.takeIf { it.startsWith("http") }?.let(WebUrlPolicy::host) ?: return
            val scaled = SiteIconBitmaps.square(icon, MIN_ICON_PX, MAX_ICON_PX) ?: return
            scope.launch { saveIcon(host, scaled) }
        }

        override fun onDialog(tab: WebTab) {
            if (tab === this@UserBrowser.tab) _dialog.value = tab.dialogs.current
        }

        override fun onExternalLink(tab: WebTab, link: ExternalLink) {
            if (tab !== this@UserBrowser.tab) return
            // 借给 Huanger 的那一页照 Agent 的规矩:不跳(Huanger 从 lastExternalLink 知道)
            if (loans.current?.tab === tab) _notice.value = tr(R.string.browser_blocked_app_link) else appLink(link)
        }

        override fun onDownload(tab: WebTab, url: String, userAgent: String, contentDisposition: String?, mime: String?) {
            _notice.value = tr(R.string.browser_no_download)
        }

        override fun onCrashed(tab: WebTab) {
            if (tab !== this@UserBrowser.tab && tab !in under) return
            // 在回调之外销毁
            main.post {
                closeOne(tab)
                _notice.value = tr(R.string.browser_crashed)
            }
        }

        /**
         * 页面要开新窗口(target=_blank、window.open):只认用户点出来的。新窗口盖在当前页上显示,弹窗里还能再开弹窗。
         * 打开它的那一页留着([under]):「用第三方账号登录」这类弹窗登录完要把结果交回打开它的页面,页面没了就停在白屏。
         * 弹窗关掉自己,或在弹窗里退无可退时,回到打开它的那一页。
         */
        override fun onCreateWindow(tab: WebTab, isUserGesture: Boolean, resultMsg: Message): Boolean {
            if (!isUserGesture || tab !== this@UserBrowser.tab) return false
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            val popup = newTab()
            transport.webView = popup.view
            resultMsg.sendToTarget()
            (tab.view.parent as? ViewGroup)?.removeView(tab.view)
            under.add(tab)
            this@UserBrowser.tab = popup
            place()
            // 借给任务的是看得见的那一个:跟着换成弹出的窗口
            loans.swapped(tab, popup)
            return true
        }

        override fun onCloseWindow(tab: WebTab) {
            // 在回调之外关
            main.post { closeOne(tab) }
        }
    }

    /**
     * 关掉 [t] 这一页(页面自己关窗 window.close()、渲染进程崩溃):是看着的弹窗就回到打开它的那一页;
     * 是被弹窗盖住的某一页,上面的弹窗留着;只有它一个就回到起始页。已经不在这里的不动。
     */
    private fun closeOne(t: WebTab) {
        when {
            t === tab -> if (!closePopup()) closePage()
            under.remove(t) -> t.destroy()
        }
    }

    /** 关掉弹出的窗口,回到打开它的那一页;没有弹窗时返回 false。 */
    private fun closePopup(): Boolean {
        val o = under.removeLastOrNull() ?: return false
        tab?.let { popup ->
            loans.swapped(popup, o)
            popup.destroy()
        }
        tab = o
        place()
        refresh()
        _dialog.value = o.dialogs.current
        return true
    }

    /**
     * 页面脚本多在加载完后才画出账号区:停一会儿再看登录状态;还在加载或地址变了就再等,至多几次。
     * 登记表里有的网站按看到的记上或去掉;没有的只在看出已登录时记上(用户在这里登录了新网站)。
     */
    private fun scheduleProbe(t: WebTab, attempt: Int) {
        probe?.let(main::removeCallbacks)
        val urlThen = t.view.url
        val run = Runnable {
            probe = null
            if (t !== tab || t.destroyed) return@Runnable
            if (t.loading || t.view.url != urlThen) {
                if (attempt < PROBE_RETRIES) scheduleProbe(t, attempt + 1)
                return@Runnable
            }
            LoginProbe.probe(t) { host, state ->
                val known = sites.list().any { it.host == host }
                val login = loginHost
                val wasIn = login != null && BrowserFavorites.loggedIn(sites.list(), login)
                when {
                    known -> sites.loginObserved(host, state)
                    state == LoginState.SignedIn -> sites.markLoggedIn(host)
                    else -> Unit
                }
                // 「给 Huanger 登录」时自己看出登录好了:告诉用户一声(横幅随登录状态收起)
                if (login != null && !wasIn && state == LoginState.SignedIn && BrowserFavorites.siteKey(host) == BrowserFavorites.siteKey(login)) {
                    _notice.value = LOGGED_IN_NOTICE
                }
                Log.i(TAG, "browser login probe $host: $state (known=$known)")
            }
        }
        probe = run
        main.postDelayed(run, PROBE_DELAY_MS)
    }

    /**
     * 把一张已经是正方形、大小合适的图标存到 [looks] 认为该存的主机名上(只在比存着的不差时)。
     * 一张一张存([iconLock]):WebView 给的小图标和下载的清楚图标几乎同时到,并发时两边都以为该存,后写完的小图标会盖掉清楚的。
     */
    private suspend fun saveIcon(host: String, icon: Bitmap) = iconLock.withLock {
        val px = icon.width
        val targets = looks.iconTargets(host, px)
        if (targets.isEmpty()) return@withLock
        val saved = withContext(Dispatchers.IO) {
            targets.filter { h ->
                runCatching {
                    val f = looks.iconFile(h)
                    f.parentFile?.mkdirs()
                    // 先写临时文件再改名:界面在读的那张不会读到半张
                    val tmp = File(f.parentFile, "${f.name}.tmp")
                    tmp.outputStream().use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) } && (tmp.renameTo(f) || run { tmp.delete(); false })
                }.getOrDefault(false)
            }
        }
        saved.forEach { looks.iconSaved(it, px) }
    }

    /**
     * WebView 给的网站图标多半只有 16–32 像素:页面加载完后,网站还没有够清楚的图标时,读页面声明的图标
     * (favicon、apple-touch-icon、清单里的 icons;只读这几个 link 的地址),在后台下载一个够清楚的存下。
     * 同一主机名一段时间里只找一次([ICON_RETRY_MS]),找不到更好的就留着原来的(或首字母)。
     */
    private fun readIcons(t: WebTab, url: String) {
        val host = WebUrlPolicy.host(url) ?: return
        if (AddressInput.searchQuery(url) != null || !looks.wantsBetterIcon(host)) return
        val now = System.currentTimeMillis()
        val key = SiteLooks.keys(host).firstOrNull() ?: return
        if (iconTried[key]?.let { now - it < ICON_RETRY_MS } == true) return
        iconTried[key] = now
        val ua = runCatching { t.view.settings.userAgentString }.getOrNull()
        t.view.evaluateJavascript(SiteIconSources.SCRIPT) { raw ->
            if (t.destroyed) return@evaluateJavascript
            val (declared, manifest) = SiteIconSources.parseLinks(raw) ?: (emptyList<IconCandidate>() to null)
            scope.launch {
                val best = withContext(Dispatchers.IO) { fetchBestIcon(url, declared, manifest, ua) } ?: return@launch
                saveIcon(host, best)
            }
        }
    }

    private fun fetchBestIcon(pageUrl: String, declared: List<IconCandidate>, manifest: String?, ua: String?): Bitmap? {
        val fetcher = iconFetcher
        val fromManifest = manifest?.let { SiteIconSources.resolve(pageUrl, it) }
            ?.let { m -> fetcher.manifest(m, pageUrl, ua)?.let { SiteIconSources.parseManifest(it, m) } }.orEmpty()
        val resolved = declared.mapNotNull { c -> SiteIconSources.resolve(pageUrl, c.url)?.let { c.copy(url = it) } }
        var best: Bitmap? = null
        for (c in SiteIconSources.rank(resolved + fromManifest, pageUrl).take(SiteIconSources.MAX_TRIES)) {
            val bytes = fetcher.icon(c.url, pageUrl, ua) ?: continue
            val bmp = SiteIconBitmaps.decode(bytes, MAX_ICON_PX) ?: continue
            val sq = SiteIconBitmaps.square(bmp, SiteIconSources.MIN_DECLARED_PX, MAX_ICON_PX) ?: continue
            if (best == null || sq.width > best.width) best = sq
            if (sq.width >= SiteIconSources.GOOD_PX) break
        }
        return best
    }

    /**
     * 页面加载完后读网站名记进 [looks]:页面声明的网站名或首页标题马上记;页面有网页应用清单、这个网站还没有清单里的名字时,
     * 在后台读清单的 short_name / name(同一主机名进程里只读一次,只取名字和图标地址,不带 Cookie)。
     */
    private fun readName(t: WebTab, url: String) {
        val host = WebUrlPolicy.host(url) ?: return
        if (AddressInput.searchQuery(url) != null) return
        val ua = runCatching { t.view.settings.userAgentString }.getOrNull()
        t.view.evaluateJavascript(SiteNames.SCRIPT) { raw ->
            if (t.destroyed) return@evaluateJavascript
            val page = SiteNames.parseAll(raw) ?: return@evaluateJavascript
            SiteNames.pick(page.site, page.title, SiteNames.isHomePage(url))?.let { (name, rank) -> looks.named(host, name, rank) }
            val manifest = page.manifest?.let { SiteIconSources.resolve(url, it) } ?: return@evaluateJavascript
            val key = host.lowercase()
            if ((looks.entries.value[key]?.rank ?: 0) >= SiteNames.RANK_MANIFEST || !manifestNameTried.add(key)) return@evaluateJavascript
            scope.launch {
                val name = withContext(Dispatchers.IO) { iconFetcher.manifest(manifest, url, ua)?.let(SiteNames::fromManifest) } ?: return@launch
                looks.named(host, name, SiteNames.RANK_MANIFEST)
            }
        }
    }

    companion object {
        private const val TAG = "HuangerUserBrowser"
        /** 这个标签不属于任何任务。 */
        const val OWNER = "user-browser"
        private const val PROBE_DELAY_MS = 1_500L
        private const val PROBE_RETRIES = 3
        private const val CONFIRM_WAIT_MS = 2_500L
        /** 收下的网站图标至少这么大,存的时候至多这么大(像素;网格里一格图标约 34dp,高密度屏上要 100 像素以上才不糊)。 */
        private const val MIN_ICON_PX = 16
        private const val MAX_ICON_PX = 192
        /** 同一主机名隔这么久才再去找一次页面声明的图标。 */
        private const val ICON_RETRY_MS = 6L * 60 * 60 * 1000
        val LOGGED_IN_NOTICE: String get() = tr(R.string.browser_logged_in)
        /** 页面上选中的字(含输入框里选中的那段)。 */
        private const val SELECTION_SCRIPT = "(function(){var s=window.getSelection();var t=s?String(s):'';" +
            "var a=document.activeElement;if(!t&&a&&typeof a.selectionStart==='number'&&a.type!=='password')" +
            "t=String(a.value||'').substring(a.selectionStart,a.selectionEnd);return t;})()"

        /** 进程里已经有的那一份;还没打开过浏览器页为 null(不为它建一份)。 */
        fun existing(): UserBrowser? = instance

        @Volatile private var instance: UserBrowser? = null

        fun of(context: Context): UserBrowser =
            instance ?: synchronized(this) { instance ?: UserBrowser(context.applicationContext).also { instance = it } }
    }
}
