package ai.xianhuang.agent.cap.phone.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.util.Log
import android.graphics.Path
import android.app.Notification
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import ai.xianhuang.agent.core.uistate.ScreenEvent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import ai.xianhuang.agent.core.uistate.GestureDispatch as GestureOutcome
import kotlin.coroutines.resume

/** Huanger 的无障碍服务:操作和事件转给当前已连接实例,任务持有旧实例时也能在重连后恢复。 */
open class ScreenAccessibility : AccessibilityService() {

    private class DisplayEvent(val displayId: Int, val event: AccessibilityEvent)


    override fun onServiceConnected() {
        super.onServiceConnected()
        // 不少 App 把显示结果的文字控件标成「对无障碍不重要」,不读它们就看不到结果;配置文件里已声明,
        // 这里再按运行时补一次,防止系统沿用旧的服务配置
        serviceInfo?.let { info ->
            if (info.flags and AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS == 0) {
                info.flags = info.flags or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                serviceInfo = info
            }
        }
        _instance.value = this
        // 配对时读码、引导页打勾都看它;连上和断开各记一句,排查「明明开着却当没开」
        Log.i(TAG, "accessibility service connected")
        // 刚从闲晃的引导页去打开的:连上就把闲晃拉回来接着引导,不让用户停在系统设置里自己找回来
        if (GrantReturn.consume(this)) GrantReturn.bringBack(this)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Log.i(TAG, "accessibility service unbound")
        clearInstance()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearInstance()
        super.onDestroy()
    }

    private fun clearInstance() {
        _instance.compareAndSet(this, null)
        overlayHost?.closeAll()
        overlayHost = null
    }

    private var overlayHost: OverlayHost? = null

    /** 在用户屏幕上画浮层用的宿主(只在主线程用);服务断开时它加的窗口一起拆掉。 */
    fun overlays(): OverlayHost = overlayHost ?: OverlayHost(this).also { overlayHost = it }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (instance.value !== this) return
        // 只数主屏上的用户交互,不留内容;两次动作之间计数变了 = 用户在主屏上动过手(Mika #798)
        if (event.eventType in MAIN_INTERACTIONS && displayOf(event) == Display.DEFAULT_DISPLAY) mainInteractions.incrementAndGet()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) windowChanges.tryEmit(Unit)
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED || event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            windowGeneration.incrementAndGet()
        }
        // 个人数据(应用访问授权在里面)还在后台解开:先不读,事件丢掉无妨
        if (!ai.xianhuang.agent.account.AccountData.ready) return
        val access = (application as ai.xianhuang.agent.HuangerApp).appAccess.current()
        if (access.denial(event.packageName?.toString()) != null) return
        if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED && notifications.subscriptionCount.value > 0) {
            val notification = event.parcelableData as? Notification
            val title = notification?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            val body = notification?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            val text = listOfNotNull(title, body).joinToString(" ").ifBlank { event.text.joinToString(" ") }
            notifications.tryEmit(ScreenEvent("notification", event.packageName?.toString(), text.take(2_000)))
        }
        // 没人订阅就不复制、不查屏号,事件很密
        if (events.subscriptionCount.value == 0) return
        val displayId = displayOf(event)
        if (displayId == Display.INVALID_DISPLAY) return
        // API 33 以下系统会在回调返回后回收事件对象,订阅方异步读取前先复制一份
        @Suppress("DEPRECATION")
        val copy = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) AccessibilityEvent(event) else AccessibilityEvent.obtain(event)
        events.tryEmit(DisplayEvent(displayId, copy))
    }

    override fun onInterrupt() = Unit

    /** 指定屏上的窗口;该屏没有窗口(或不存在)时为空列表。 */
    fun windowsOn(displayId: Int): List<AccessibilityWindowInfo> {
        val service = instance.value ?: return emptyList()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            service.windowsOnAllDisplays.get(displayId).orEmpty()
        } else if (displayId == Display.DEFAULT_DISPLAY) service.windows.orEmpty() else emptyList()
    }

    /**
     * 服务连着,却在哪块屏上都读不到窗口(连主屏的状态栏都没有):这条连接是坏的,读屏、点按都做不了。
     * 0.7.2.1 Redmi Note 13R 评测里出现过(系统那边没有这条连接的窗口令牌,见 [BlindConnection])。没连着返回 false(那是「断了」,另有处理)。
     */
    fun seesNoWindows(): Boolean {
        val service = instance.value ?: return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val all = service.windowsOnAllDisplays
                BlindConnection.blind(connected = true, windowsPerDisplay = (0 until all.size()).map { all.valueAt(it).size })
            } else BlindConnection.blind(connected = true, windowsPerDisplay = listOf(service.windows.orEmpty().size))
        } catch (_: Exception) { false }
    }

    /**
     * 假连接自愈第一步:就地刷新这条连接的服务配置。先去掉「取交互窗口」再加回(连同不重要控件、控件 id),
     * 系统会为这条连接停掉再重新开始跟踪窗口;不重启服务,不碰系统设置,不要任何授权。
     * 没连着或系统拒绝返回 false。0.7.2.4 Redmi Note 13R 假连接(窗口列表在每块屏上都空)用。
     */
    suspend fun refreshServiceInfo(): Boolean {
        val service = instance.value ?: return false
        return try {
            val info = service.serviceInfo ?: return false
            val wanted = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            info.flags = wanted and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS.inv()
            service.serviceInfo = info
            kotlinx.coroutines.delay(REFRESH_GAP_MS)
            info.flags = wanted
            service.serviceInfo = info
            Log.i(TAG, "service info refreshed for blind connection")
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "service info refresh failed: ${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * 无障碍的「返回」全局动作:返回键注入和点屏上返回控件都没让 Huanger 屏变化时的最后一级兜底(移植上游 Mika cd578ebc1)。
     * 全局动作投到系统当前的焦点屏,不能指定屏:只有焦点确实在 [displayId] 上(活动窗口只在这块屏上,见
     * [GlobalBackGate])才发,否则不发——绝不能让它在用户主屏上按一次返回。只记结果。
     */
    fun performGlobalBack(displayId: Int): Boolean {
        val service = instance.value ?: return false
        val active = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val all = service.windowsOnAllDisplays
            (0 until all.size()).filter { i -> all.valueAt(i).orEmpty().any { it.isActive } }.map { all.keyAt(it) }.toSet()
        } else emptySet()
        if (!GlobalBackGate.allowed(displayId, active)) {
            Log.i(TAG, "global back skipped: display=$displayId active=$active")
            return false
        }
        val ok = service.performGlobalAction(GLOBAL_ACTION_BACK)
        Log.i(TAG, "global back display=$displayId ok=$ok")
        return ok
    }

    /** Boolean compatibility is only for callers that do not resend on failure. */
    suspend fun gesture(displayId: Int, path: Path, durationMs: Long): Boolean =
        gestureOutcome(displayId, path, durationMs) == GestureOutcome.Completed

    suspend fun gestureOutcome(displayId: Int, path: Path, durationMs: Long): GestureOutcome =
        dispatchOutcome(displayId, listOf(GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(1))))

    suspend fun gesture(displayId: Int, paths: List<Path>, durationMs: Long): Boolean =
        dispatch(displayId, paths.map { GestureDescription.StrokeDescription(it, 0, durationMs.coerceAtLeast(1)) })

    /** 在同一点上连点 [count] 下(一次手势里先后几笔):每下按住 [holdMs],两下之间隔 [gapMs]。 */
    suspend fun taps(displayId: Int, x: Float, y: Float, count: Int, holdMs: Long, gapMs: Long): Boolean {
        val at = Path().apply { moveTo(x, y) }
        return dispatch(displayId, (0 until count).map { i -> GestureDescription.StrokeDescription(at, i * (holdMs + gapMs), holdMs.coerceAtLeast(1)) })
    }

    private suspend fun dispatch(displayId: Int, strokes: List<GestureDescription.StrokeDescription>): Boolean =
        dispatchOutcome(displayId, strokes) == GestureOutcome.Completed

    private suspend fun dispatchOutcome(displayId: Int, strokes: List<GestureDescription.StrokeDescription>): GestureOutcome {
        val service = awaitConnected() ?: return GestureOutcome.NotDispatched
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && displayId != Display.DEFAULT_DISPLAY) return GestureOutcome.NotDispatched
        val gesture = GestureDescription.Builder()
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setDisplayId(displayId)
                strokes.forEach(::addStroke)
            }
            .build()
        suspend fun send(): GestureOutcome {
            AndroidDispatchBoundary.check()
            return suspendCancellableCoroutine { cont ->
            val callback = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription) {
                    if (cont.isActive) cont.resume(GestureOutcome.Completed)
                }

                override fun onCancelled(gestureDescription: GestureDescription) {
                    if (cont.isActive) cont.resume(GestureOutcome.Cancelled)
                }
            }
            if (!cont.isActive) return@suspendCancellableCoroutine
            try {
                if (!checkedDispatch { service.dispatchGesture(gesture, callback, null) } && cont.isActive) cont.resume(GestureOutcome.NotDispatched)
            } catch (e: ai.xianhuang.agent.core.action.DispatchStopped) {
                throw e
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                if (cont.isActive) cont.resume(GestureOutcome.Unknown)
            }
            }
        }
        // 注入是在用户屏幕上操作别的 App,不是操作闲晃自己的浮层(胶囊、卡片):期间浮层不接触摸,手势落到下面的 App
        return service.overlayHost?.passInjectedGesturesThrough { send() } ?: send()
    }

    /** 截一张用户屏幕(主屏)的结果:画面,或屏上有防截屏窗口,或截不到(错误码)。 */
    sealed interface MainShot {
        class Ok(val bitmap: Bitmap) : MainShot
        data object Secure : MainShot
        data class Failed(val code: Int) : MainShot
    }

    /**
     * 截一张主屏(用户看着的那块屏,包括 Huanger 自己的浮层:要不要藏起来由调用方定)。系统限制两次截图至少隔一会儿,
     * 太快时等一秒再截一次。画面是软件位图(可以读像素、编码)。
     */
    suspend fun takeMainScreenshot(): MainShot {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return LegacyScreenCapture.capture(this)
        val first = screenshotOnce()
        if (first !is MainShot.Failed || first.code != ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) return first
        kotlinx.coroutines.delay(SCREENSHOT_INTERVAL_MS)
        return screenshotOnce()
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private suspend fun screenshotOnce(): MainShot = suspendCancellableCoroutine { cont ->
        val service = instance.value
        if (service == null) {
            cont.resume(MainShot.Failed(ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS))
            return@suspendCancellableCoroutine
        }
        service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val shot = runCatching {
                    result.hardwareBuffer.use { buffer ->
                        val hw = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: return@runCatching null
                        hw.copy(Bitmap.Config.ARGB_8888, false).also { hw.recycle() }
                    }
                }.getOrNull()
                if (cont.isActive) cont.resume(shot?.let(MainShot::Ok) ?: MainShot.Failed(ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR))
            }

            override fun onFailure(errorCode: Int) {
                // 屏上有防截屏窗口:安卓 14 起有专门的错误码;更早的系统截出来是黑的,由调用方看画面判断
                val secure = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && errorCode == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
                if (cont.isActive) cont.resume(if (secure) MainShot.Secure else MainShot.Failed(errorCode))
            }
        })
    }

    /**
     * 发生在指定屏上的无障碍事件。通道跨实例保留,只有当前连接的服务发布事件。
     */
    fun eventsFor(displayId: Int): Flow<AccessibilityEvent> =
        events.filter { it.displayId == displayId }.map { it.event }

    /** 同 [eventsFor],屏号每个事件现读:用户接管期间 App 换到了接管屏(见 AgentDisplay.contentDisplayId),订阅不用重来。 */
    fun eventsOn(displayId: () -> Int): Flow<AccessibilityEvent> =
        events.filter { it.displayId == displayId() }.map { it.event }

    /** Huanger 屏 [d] 上的事件,接管期间是接管屏上的。 */
    fun events(d: ai.xianhuang.agent.cap.phone.display.AgentDisplay): Flow<AccessibilityEvent> = eventsOn { d.contentDisplayId }

    fun notificationEvents(): Flow<ScreenEvent> = notifications

    /** 窗口变了的信号(见 [windowChanges]);通道跨服务实例保留。 */
    fun windowChanges(): Flow<Unit> = windowChanges

    /**
     * 事件所在的屏。API 33 起事件自带屏号;更早的系统按事件的窗口号去各屏窗口里找,
     * 找不到(如没有窗口号的通知类事件)就丢弃。
     */
    private fun displayOf(event: AccessibilityEvent): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return event.displayId
        val windowId = event.windowId
        if (windowId == -1) return Display.INVALID_DISPLAY
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return if (windows.any { it.id == windowId }) Display.DEFAULT_DISPLAY else Display.INVALID_DISPLAY
        }
        val all = windowsOnAllDisplays
        for (i in 0 until all.size()) {
            if (all.valueAt(i).any { it.id == windowId }) return all.keyAt(i)
        }
        return Display.INVALID_DISPLAY
    }

    companion object {
        private const val EVENT_BUFFER = 64
        /** 两次截图之间系统要求的间隔(安卓原版是一秒)。 */
        private const val SCREENSHOT_INTERVAL_MS = 1_000L

        // 保持热流:调用方用 UNDISPATCHED 先订阅再操作,不要因服务切换引入异步订阅窗口。
        // 事件只作观察用,订阅方处理不过来时丢最旧的,不阻塞系统回调
        private val events = MutableSharedFlow<DisplayEvent>(
            extraBufferCapacity = EVENT_BUFFER,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        /** 窗口变了(加上、拿掉、挪动,包括输入法弹出收起):只是个信号,订阅方自己去读窗口。 */
        private val windowChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        private val windowGeneration = java.util.concurrent.atomic.AtomicLong()

        /** 窗口每加上、拿掉、换页一次就加一(任何屏上的都算);只用来判断「窗口自上次以来变没变」,值本身没有含义。 */
        fun windowGeneration(): Long = windowGeneration.get()

        /** 主屏上用户动过手的次数(点击、长按、滚动、改字、触摸开始);不留事件内容,只数次数。 */
        private val mainInteractions = java.util.concurrent.atomic.AtomicLong()
        private val MAIN_INTERACTIONS = setOf(
            AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED, AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START,
        )

        /** 主屏交互的当前计数;只用来判断「自上次以来用户动没动过主屏」,值本身没有含义。 */
        fun mainInteractionCount(): Long = mainInteractions.get()
        private val notifications = MutableSharedFlow<ScreenEvent>(
            extraBufferCapacity = EVENT_BUFFER,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

        private const val TAG = "HuangerA11y"
        /** 刷新服务配置时去掉和加回「取交互窗口」之间的停顿。 */
        private const val REFRESH_GAP_MS = 300L

        /** 几个任务同时发现假连接时只让一个去修,别的等它修完再看。 */
        val blindHealLock = kotlinx.coroutines.sync.Mutex()

        @Volatile private var selfRestartUntil = 0L

        /**
         * 闲晃自己要经系统设置把服务去掉再加回(假连接自愈、自动修复):[windowMs] 内的解绑不是用户关掉了无障碍,不停任务。
         * 见 [ai.xianhuang.agent.a11y.HuangerAccessibilityService.onUnbind]。
         */
        fun expectSelfRestart(windowMs: Long) { selfRestartUntil = android.os.SystemClock.elapsedRealtime() + windowMs }

        /** 此刻的解绑是不是闲晃自己重启服务引起的。 */
        fun selfRestarting(): Boolean = android.os.SystemClock.elapsedRealtime() < selfRestartUntil
        private val _instance = MutableStateFlow<ScreenAccessibility?>(null)
        /** 已连接的服务实例;服务未开启或已断开时为 null。 */
        val instance: StateFlow<ScreenAccessibility?> = _instance.asStateFlow()

        /**
         * 服务短暂断开后系统会自己重连(别的无障碍客户端注册、系统重绑都会这样):最多等这么久。
         * 多数机型一两秒;小米(HyperOS)上每次 `uiautomator dump` 都让服务断开约 10 秒才连回,按它留余量。
         */
        const val RECONNECT_GRACE_MS = 15_000L

        /**
         * 当前连着的服务;刚断开时等它重连,最多 [timeoutMs]。真没开(或一直没连回来)返回 null。
         * 读屏、手势前用它,一次短暂断开不会让任务把「读到空屏 / 点不动」当成无障碍没开。
         */
        suspend fun awaitConnected(timeoutMs: Long = RECONNECT_GRACE_MS): ScreenAccessibility? =
            instance.value ?: withTimeoutOrNull(timeoutMs) { instance.filterNotNull().first() }
    }
}
