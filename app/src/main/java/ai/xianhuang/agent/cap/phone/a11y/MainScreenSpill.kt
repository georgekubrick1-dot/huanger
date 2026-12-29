package ai.xianhuang.agent.cap.phone.a11y

/**
 * 判 Agent 的一个动作是不是让一个 App 开到了用户的主屏上。App 不是从自己在 Huanger 屏上的页面、而是从后台
 * (服务、通知的跳转、系统的选择器、跨用户的转交)打开另一个 App 时,系统按默认放到主屏;Huanger 的屏上看不出变化,
 * 模型会以为没点上、一遍遍再点。认出来就挪回 Huanger 的屏(见 AndroidScreen)。
 *
 * 主屏是用户的屏:用户可能正同时在上面换 App(最近任务、全面屏手势、通知栏、负一屏、侧边栏、小窗),这些入口常常
 * 不发点击事件。所以只在有因果证据时才算这个动作开的([Cause.Target]:冒出来的页面由晃儿正在操作的 App 或它挪回来的 App
 * 打开);拿不到证据时只有这一步本身就是往外跳的动作(系统动作、分享一类,见 decide 的 outward)、而且主屏上没有别的
 * 窗口切换,才算;其余一律当作用户自己开的([Unattributed]):不挪、不报给模型。
 *
 * 只看动作开始之后一小段时间里主屏最上面换上来的任务(内置助手记下的,见 MainScreenLog)。不算:
 * 不在这段时间里的;桌面、最近任务一类的页面,Huanger 自己,桌面 App([excluded]);从别的屏挪过来的(接管、别的任务的接管);
 * 此刻已不在主屏上的;这段时间里用户在主屏上点过东西、或先回过桌面(说不清是谁打开的,当作用户自己开的);
 * 动作之前就在主屏最上面的那个任务又回到最上面(挪走开出来的那个后露出来的)。
 * 动作之前主屏最上面的任务里换了页面、而且是晃儿这边开的:是用户正在用的那个 App 被打开了,开在了用户眼前,不去动它([InUse])。
 * 冒出来的任务用户已经在点了(点的那个窗口属于它):也是用户在用,不挪。
 * 纯逻辑。
 */
internal object MainScreenSpill {
    const val MAIN = 0
    const val NEW = -1

    /** 主屏冒到最上面的一个任务;[from] 上一次看到它时在哪块屏(之前没见过为 [NEW]),[now] 此刻在哪块屏(不在了为 -1)。 */
    data class Arrival(
        val taskId: Int,
        val packageName: String?,
        val userId: Int,
        val at: Long,
        val from: Int,
        val sameTask: Boolean,
        val standard: Boolean,
        val now: Int,
        val topActivity: String? = null,
    )

    /** 用户在主屏上点了一下:[at] 时刻,[packageName] 是点的那一下所在的包(读不到为 null)。 */
    data class Tap(val at: Long, val packageName: String?)

    sealed interface Verdict { val arrival: Arrival }
    /** 动作开到主屏上的:挪回 Huanger 的屏。 */
    data class PullBack(override val arrival: Arrival) : Verdict
    /** 开到了用户正在主屏上用着的那个 App 里:不动它,告诉模型。 */
    data class InUse(override val arrival: Arrival) : Verdict
    /** 主屏换了,但没有证据是这个动作开的(多半是用户自己在用):不挪、不报给模型,只记进运行日志。 */
    data class Unattributed(override val arrival: Arrival) : Verdict

    /** 冒出来的页面是谁开的:[Target] 晃儿这边的 App;[Other] 别的(用户、桌面、系统界面);[Unknown] 读不到。 */
    enum class Cause { Target, Other, Unknown }

    /** 主屏上的这次事件能证明用户在亲手操作;系统触摸与文字输入事件不要求 App 另发控件点击事件(通知栏、桌面就不发)。 */
    fun isUserTap(eventType: Int): Boolean = when (eventType) {
        android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED,
        android.view.accessibility.AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
        android.view.accessibility.AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
        android.view.accessibility.AccessibilityEvent.TYPE_TOUCH_INTERACTION_START,
        -> true
        else -> false
    }

    /** 动作开始前或晚到外溢检查(lateSpill)期间主屏交互计数变过:归属说不清,保守不拉回(移植 Mika #950)。 */
    fun userActive(userActiveBefore: Boolean, baselineInteractions: Long, currentInteractions: Long): Boolean =
        userActiveBefore || (baselineInteractions >= 0 && currentInteractions != baselineInteractions)

    /**
     * [since] 动作开始的时刻,[windowMs] 之后冒出来的不算这个动作的;[topBefore] 动作开始时主屏最上面的任务;
     * [userTaps] 用户在主屏上点东西的时刻和包;[mainSwitches] 主屏上窗口切换、焦点变化的时刻和包(副屏上的动作不会在主屏上产生这些);
     * [cause] 冒出来的页面是谁开的(见 [launchCause]);[outward] 这一步本身就是往外跳的动作(打开链接、分享、系统动作),
     * 读不到来源时据此兜底。同一个任务只出一条(取最后一次),按先后排。
     */
    fun decide(
        arrivals: List<Arrival>,
        since: Long,
        windowMs: Long,
        topBefore: Int,
        excluded: Set<String>,
        userTaps: List<Tap>,
        /** 桌面 App:用户先回到桌面再打开的,也算用户自己开的(通知栏、桌面不一定发控件点击事件)。 */
        homePackages: Set<String> = emptySet(),
        mainSwitches: List<Tap> = emptyList(),
        outward: Boolean = false,
        /**
         * 这一步是晃儿在自己屏上打开这个包(phone_launch_app):这个包在主屏后台留着的旧任务被它自己拉到前台
         * (美团启动时风控页带 NEW_TASK 起在旧任务里,0.7.1.2 13R),读不到新页面的来源时也算这一步引起的。
         */
        launching: String? = null,
        /**
         * 动作开始前(两次动作之间)用户刚在主屏上动过手:那段只有计数、没有具体时刻(Mika #798)。
         * 来源读不出([Cause.Unknown])时据此不认是这一步开的;来源明确是晃儿这边开的([Cause.Target])照常挪回。
         */
        userActiveBefore: Boolean = false,
        cause: (Arrival) -> Cause,
    ): List<Verdict> {
        val out = LinkedHashMap<Int, Verdict>()
        val ordered = arrivals.sortedBy { it.at }
        // 回桌面,或经最近任务等非标准系统导航面(不一定在 homePackages 里):都是用户在主屏上换 App;从别的屏挪来的不算
        val navReturns = ordered
            .filter { (it.packageName in homePackages || !it.standard) && (it.from == NEW || it.from == MAIN) }
            .map { it.at }
        for (a in ordered) {
            val v = verdict(a, since, windowMs, topBefore, excluded, userTaps, navReturns, mainSwitches, cause, outward, launching, userActiveBefore) ?: continue
            out.remove(a.taskId)
            out[a.taskId] = v
        }
        return out.values.toList()
    }

    enum class Handling {
        /** 挪回 Huanger 的屏(只挪任务,打开它的仍是原来那个 App)。 */
        Move,
        /** 系统在问用户打开哪一个:不挪,留给用户在自己屏上选,任务等着。 */
        LeaveForUser,
    }

    /**
     * 开到主屏上的这个怎么办:系统包的窗口,而且是系统的选择器、或窗口里的选项对得上装了两份的 App([optionsMatch]),
     * 就是在问打开哪一个,留给用户;其余挪回。Huanger 从不替别的 App 重新打开它。
     */
    fun handling(systemPackage: Boolean, systemPicker: Boolean, optionsMatch: Boolean): Handling =
        if (systemPackage && (systemPicker || optionsMatch)) Handling.LeaveForUser else Handling.Move

    /**
     * 用户在主屏的选择框里选完(选择框在 [gone] 时已经不在)后开出来的那个:选择框之后冒到主屏上的(不算选择框自己 [chooserTask]
     * 和它出来前主屏最上面的 [topBefore]);用户刚点过选项,不按「用户点过」排除。看选择框关没关是隔一会儿看一次的,
     * 关掉之前 [slackMs] 内冒出来的也算。用户在选择框里选的就是开出来的那个,不再查来源。没有为 null。
     */
    fun picked(
        arrivals: List<Arrival>, chooserTask: Int, gone: Long, slackMs: Long, waitMs: Long, topBefore: Int, excluded: Set<String>,
        homePackages: Set<String> = emptySet(),
    ): Arrival? =
        decide(arrivals.filter { it.taskId != chooserTask }, gone - slackMs, waitMs + slackMs, topBefore, excluded, emptyList(), homePackages) { Cause.Target }
            .filterIsInstance<PullBack>().lastOrNull()?.arrival

    /**
     * 选出来的 App 要用户亲手处理:窗口里有密码框,或树里读不出东西而主屏截图报防截屏窗口(付款、输密码一类页面常这样)。
     * 只是树读不出(有的 App 树本来就很少)不算。
     */
    fun needsUser(passwordField: Boolean, readable: Boolean, secureWindow: Boolean): Boolean = passwordField || (!readable && secureWindow)

    /**
     * 这个包是不是系统的账号登录服务:在认证器[authenticators]里,自己又没有桌面图标([hasLauncher] 为 false)。
     * 这种包冒到主屏上的只会是加账号、登录、验证一类页面,要用户亲手做,整屏、没有密码框也不能挪到 Huanger 的屏上。
     * 有桌面图标的认证器包(同步联系人的聊天 App、邮箱 App)只是顺带登记了账号,它的页面照常按别的判据走。纯逻辑。
     */
    fun authenticatorUi(pkg: String, authenticators: Set<String>, hasLauncher: Boolean): Boolean =
        pkg in authenticators && !hasLauncher

    /** 系统记的最后一次启动(`dumpsys activity starter` 的 mLastStarter):启动的包、由哪个包启动。 */
    data class LastStart(val packageName: String, val launchedFrom: String?)

    /** 从 `dumpsys activity starter` 的输出里读最后一次启动;读不出为 null。纯逻辑。 */
    fun lastStart(dump: String): LastStart? {
        val block = dump.substringAfter("mLastStarter:", "").substringAfter("mStartActivity:", "")
        if (block.isEmpty()) return null
        val pkg = Regex("""\bpackageName=(\S+)""").find(block)?.groupValues?.get(1) ?: return null
        val from = Regex("""\blaunchedFromPackage=(\S+)""").find(block)?.groupValues?.get(1)?.takeIf { it != "null" }
        return LastStart(pkg, from)
    }

    /**
     * 要往回拉的 App 是不是用户自己从桌面、通知栏、最近任务一类系统入口([launchSurfaces])打开的:系统记的最后一次启动
     * 正是它、由入口启动。是就不拉。这是正面证据,不靠入口有没有发点击事件(有的桌面点图标不发,移植 Mika #1071)。纯逻辑。
     */
    fun userLaunched(pkg: String, last: LastStart?, launchSurfaces: Set<String>): Boolean =
        last != null && last.packageName == pkg && last.launchedFrom in launchSurfaces

    private fun verdict(
        a: Arrival, since: Long, windowMs: Long, topBefore: Int, excluded: Set<String>, userTaps: List<Tap>, homeReturns: List<Long>,
        mainSwitches: List<Tap>, cause: (Arrival) -> Cause, outward: Boolean, launching: String? = null,
        userActiveBefore: Boolean = false,
    ): Verdict? {
        if (a.at < since || a.at > since + windowMs) return null
        val pkg = a.packageName ?: return null
        if (!a.standard || pkg in excluded) return null
        if (a.from != NEW && a.from != MAIN) return null
        if (a.now != MAIN) return null
        // 用户先回主屏桌面或经最近任务等非标准系统导航面打开 App:这条导航链不依赖控件是否另发点击事件
        if (homeReturns.any { it in since..a.at }) return null
        if (userTaps.any { it.at in since..a.at }) return null
        // 挪走开出来的那个之后,原来最上面的又露出来
        if (a.taskId == topBefore && !a.sameTask) return null
        // 主屏在它冒出来之前先换过别的窗口(通知栏、最近任务、手势切换、负一屏、侧边栏、小窗):用户在主屏上操作
        val switched = mainSwitches.any { it.at in since..a.at && it.packageName != null && it.packageName != pkg }
        val caused = when (cause(a)) {
            Cause.Target -> true
            // 读不到来源、或只是已有的任务被切到前台:只有这一步本身就是往外跳的动作,而且主屏上没有用户换界面的迹象,才算
            // 正在打开的就是这个包:它在主屏的旧任务被拉到前台(App 自己从后台带 NEW_TASK 开页面),同样算
            // 动作开始前用户刚在主屏上动过手([userActiveBefore]),归属说不清,也不算(免得抢走用户刚打开的 App,Mika #798)
            Cause.Unknown -> (outward || (launching != null && pkg == launching)) && !switched && !userActiveBefore
            Cause.Other -> false
        }
        if (!caused) return Unattributed(a)
        // 用户已经在点它了(出现之后点在这一个 App 的窗口上):留给用户,不挪
        if (userTaps.any { it.at >= a.at && it.packageName == pkg }) return InUse(a)
        if (a.taskId == topBefore) return InUse(a)
        return PullBack(a)
    }

    /** 任务里的一个页面:[launchedFrom] 开它的包,[launchedAt] 它建起来的时刻(uptimeMillis);读不到为 null。 */
    data class Source(val launchedFrom: String?, val launchedAt: Long?)

    /**
     * 冒出来的任务是谁开的。[sources] 是内置助手读到的这个任务的页面(最上面的在前,见 TaskSources;读不到为 null)。
     * 只看动作开始([since])之后建起来的页面(一个页面的时刻都读不出时全看):App 常先开一个跳板页、跳板页再开正文,
     * 任一页由 [agentPackages](晃儿正在操作的 App、从主屏挪回来的 App、晃儿自己)打开就是 [Cause.Target]。
     * 新页面都是别的包开的(桌面、通知栏里那个 App 自己的通知、侧边栏):[Cause.Other]。
     * 没有新建的页面(最近任务、手势切换把已有的任务切到前台,或 App 复用了已有的页面)、新页面读不出来源:[Cause.Unknown]。
     */
    fun launchCause(sources: List<Source>?, since: Long, agentPackages: Set<String>): Cause {
        if (sources.isNullOrEmpty()) return Cause.Unknown
        val fresh = if (sources.all { it.launchedAt == null }) sources else sources.filter { it.launchedAt != null && it.launchedAt >= since }
        if (fresh.any { it.launchedFrom != null && it.launchedFrom in agentPackages }) return Cause.Target
        return if (fresh.isEmpty() || fresh.all { it.launchedFrom == null }) Cause.Unknown else Cause.Other
    }

    /**
     * 打开 App / 链接([launching] 非空)时挪回了主屏上的任务 [pulled] 之后,要不要把这次打开落地的目标任务 [target] 重新放回
     * Huanger 屏的最上面。挪回的任务总是落在最上面;它若是这个包在主屏后台留着的旧任务(被 App 自己的跳板页拉到前台,
     * 0.7.2.0 S23 美团 Yoda:旧任务 #589 压住了刚开的 #616,栈顶是设置·应用信息和卸载挽留页),晃儿就会困在旧页面里。
     * 要放回:这一步是打开;目标任务已落地([target] ≥ 0)、仍在 Huanger 的屏上([targetDisplay] == [agentDisplay])、
     * 此刻不在最上面([agentTop]);挪回的里有不是目标任务、又是旧任务(之前就有,不是这次新建的)或和目标同一个包的。
     * 目标任务已经不在了、挪回的就是目标任务、挪回的是这次新开的别的 App(登录、跳转)时不动。纯逻辑。
     */
    fun raiseTargetAfterPullBack(
        launching: String?, target: Int, targetPackage: String?, pulled: List<Arrival>, targetDisplay: Int, agentDisplay: Int, agentTop: Int,
    ): Boolean {
        if (launching == null || target < 0 || agentDisplay < 0 || targetDisplay != agentDisplay || agentTop == target) return false
        return pulled.any { a -> a.taskId != target && (a.from != NEW || (a.packageName != null && a.packageName == targetPackage)) }
    }

    /**
     * 晃儿屏上的目标任务 [taskId] 跑到了用户主屏,是不是 App 自己跳过去的(0.7.3.7 N2:OPPO 健康点睡眠卡打开运营网页时,
     * ColorOS 把整个任务从副屏拿到 0 号屏)。几条都要有:
     * - 主屏记下了它从别的屏挪过来([arrivals] 里这个任务,不是新建、不是本来就在主屏),时刻在晃儿自己这次动作开始([since])之后 [windowMs] 内;
     * - 从动作开始到现在用户在主屏上没点过、没打过字([userTaps]),也没先回桌面或经最近任务([homePackages]、非标准页面);
     * - 任务里在动作之后新开了页面,而且是晃儿这边的 App 开的([cause] 为 [Cause.Target]):是 App 开新页面时被系统放到了主屏。
     *   用户从最近任务、拖拽把它拉过去不会新开页面([Cause.Unknown]);
     * - 系统记的最后一次启动不是用户从桌面、通知栏打开它([userLaunched])。
     * 说不清一律 false,由调用方按「被挪走」暂停:宁可多停一次,也不抢用户正在用的屏。纯逻辑。
     */
    fun appJumped(
        taskId: Int,
        arrivals: List<Arrival>,
        since: Long,
        windowMs: Long,
        userTaps: List<Tap>,
        homePackages: Set<String>,
        cause: (Arrival) -> Cause,
        userLaunched: (String) -> Boolean,
    ): Boolean {
        val a = arrivals.filter { it.taskId == taskId && !it.sameTask }.maxByOrNull { it.at } ?: return false
        val pkg = a.packageName ?: return false
        if (a.from == NEW || a.from == MAIN || a.now != MAIN) return false
        if (a.at < since || a.at > since + windowMs) return false
        if (userTaps.any { it.at >= since }) return false
        if (arrivals.any { (it.packageName in homePackages || !it.standard) && it.at in since..a.at }) return false
        if (cause(a) != Cause.Target) return false
        return !userLaunched(pkg)
    }

    /** 主屏上这次无障碍事件是窗口切换或焦点变化(用户在主屏换了界面的旁证,见 [decide] 的 mainSwitches)。 */
    fun isWindowSwitch(eventType: Int, windowChanges: Int): Boolean = when (eventType) {
        android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> true
        android.view.accessibility.AccessibilityEvent.TYPE_WINDOWS_CHANGED ->
            windowChanges and (android.view.accessibility.AccessibilityEvent.WINDOWS_CHANGE_ACTIVE or
                android.view.accessibility.AccessibilityEvent.WINDOWS_CHANGE_FOCUSED) != 0
        else -> false
    }
}
