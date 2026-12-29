package ai.xianhuang.agent.cap.phone.shell

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.AppOpsManager
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.net.Uri
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import ai.xianhuang.agent.core.shell.KeyInjection
import ai.xianhuang.agent.core.shell.DevtoolsSocket
import ai.xianhuang.agent.core.uistate.AppCopies
import ai.xianhuang.agent.core.uistate.PressKeys
import java.io.File
import java.io.ByteArrayOutputStream
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess
import ai.xianhuang.agent.shell.IHuangerShell

/**
 * 以 shell 身份(uid 2000)常驻,持有 Agent 的虚拟屏,跑在内置助手进程([HelperMain])里。
 * 进程结束时虚拟屏及其上的 App 一并销毁,所以必须常驻而不是一次性命令。
 *
 * 隐藏接口一律反射调用,反射失败时退回到同等效果的 shell 命令。
 */
class ShellService(
    /** 只接受这个 uid(Huanger)的调用。 */
    private val allowedUid: Int,
    /** 静音记录放的目录;shell 身份能写的位置。 */
    stateDir: File = File("/data/local/tmp"),
) : IHuangerShell.Stub() {
    private val context: Context = ShellContext.create()
    /** AI 电话的通话音频(见 [ShellCallAudio])。 */
    private val callAudio = ShellCallAudio(context)
    /** 这次调用交给 App 的管道;回包写完后关掉助手自己这一份(见 [onTransact])。 */
    private val returnedCallPipes = ThreadLocal<List<android.os.ParcelFileDescriptor>>()
    private val displays = HashMap<Int, VirtualDisplay>()
    /** 「副屏输入方式:UHID(实验)」;默认关,关着时不碰 /dev/uhid(见 [UhidInputRouter])。 */
    private val uhid = UhidInputRouter(
        factory = { id -> UhidDisplayDevices.create(displayManager, ::ownDisplay, id) },
        eligible = ::uhidEligible,
        probeDenied = ::injectDeniedOn,
        log = { Log.i(TAG, it) },
    )
    /** 每块自有屏一个只用于配置的触摸笔:屏的配置和主屏一样是 finger,App 换屏不被重建(见 [ConfigTouch])。 */
    private val configTouch = ConfigTouch(
        factory = { id -> UhidPen(displayManager, UhidPen.Owner { ownDisplay(it) }, id) },
        log = { Log.i(TAG, it) },
    )
    private var orientationWatch: DisplayOrientationWatch? = null
    private val requestedOrientations = ConcurrentHashMap<Int, Int>()
    private val orientationController = DisplayOrientationController(
        freeze = ::freezeDisplayRotation,
        thaw = ::thawDisplayRotation,
        log = { Log.i(TAG, it) },
    )
    /** 被静音的包 → 静音前的 PLAY_AUDIO 模式("default" 表示原先未设置),落在 [stateDir] 里,进程被杀后下次启动接着恢复。 */
    private val muted = AudioMuteLedger(File(stateDir, "huanger_audio_mute_$allowedUid"))
    /** 同上,记的是静音前的 TAKE_AUDIO_FOCUS 模式(见 [AudioMuteLedger.FOCUS_OP]);和 [muted] 共用一把锁。 */
    private val focusMuted = AudioMuteLedger(File(stateDir, "huanger_audio_focus_$allowedUid"))
    /** Huanger 所在的用户:本来那份 App 装在这里;别的用户里的是另一份(分身、工作资料)。 */
    private val myUser = allowedUid / PER_USER_RANGE

    // 不能用 getSystemService:那样拿到的 DisplayManager 绑的是系统上下文,包名与 shell uid 对不上
    @SuppressLint("PrivateApi")
    private val displayManager: DisplayManager =
        DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }.newInstance(context)

    // 剪贴板要以 shell 包名访问(系统只对来自 shell 的剪贴板认「不弹已复制浮层」的标记);读取绕开 ClipboardManager 里 shell 进程走不通的 Settings 查询
    private val clipboard = ShellClipboard(context)
    private val clipLock = Any()
    /** 查占用和启动之间不能插进另一个任务的启动:两个任务同时开同一个 App 时只有一个能成。 */
    private val launchLock = Any()
    /** setClipText 之前用户的剪贴板(null 表示原先确实是空的,读不到的不会换出);[clipSaved] 为 false 表示没有待还原的。 */
    private var savedClip: ClipData? = null
    private var clipSaved = false
    /** Huanger 最后放进去的文字;还原前据此判断剪贴板还是不是 Huanger 的(用户中途复制了别的就不动)。 */
    private var ourText: String? = null

    private val taskManager: Any by lazy {
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
    }

    override fun createDisplay(surface: Surface, width: Int, height: Int, dpi: Int): Int = try {
        newDisplay(surface, width, height, dpi, takesTopFocus = false).first
    } catch (t: Throwable) {
        Log.e(TAG, "createDisplay failed", t)
        -1
    }

    /** 建一块屏,可信标志被拒时去掉再建;返回屏号和建成时是否可信。失败抛出。 */
    private fun newDisplay(surface: Surface, width: Int, height: Int, dpi: Int, takesTopFocus: Boolean): Pair<Int, Boolean> = try {
        createVirtualDisplay(surface, width, height, dpi, trusted = true, takesTopFocus) to true
    } catch (t: Throwable) {
        if (!retryWithoutTrust(t)) throw t
        // shell 没有 ADD_TRUSTED_DISPLAY 时(有的系统不给):去掉只对可信屏可用的几项再建一次。
        // 退回后这块屏没有自己的焦点,自检页读它的标志会报「own focus no」并给出主屏焦点可能受影响的提示(Advice.FocusShared)。
        Log.w(TAG, "createDisplay without trusted display flags, retrying", t)
        createVirtualDisplay(surface, width, height, dpi, trusted = false, takesTopFocus) to false
    }

    private fun createVirtualDisplay(surface: Surface, width: Int, height: Int, dpi: Int, trusted: Boolean, takesTopFocus: Boolean): Int {
        val flags = displayFlags(Build.VERSION.SDK_INT, trusted, takesTopFocus)
        val vd = displayManager.createVirtualDisplay("huanger-agent", width, height, dpi, surface, flags)
        val id = vd.display.displayId
        synchronized(displays) {
            displays[id] = vd
            specs[id] = DisplaySpec(width, height, dpi, flags)
        }
        setFullscreenWindowingMode(id)
        orientationController.onDisplayCreated(id)
        ensureOrientationWatch()
        setImePolicy(id)
        if (DisplayAwake.needed(flags, FLAG_OWN_DISPLAY_GROUP, displayGroup(id))) awake.start(id)
        // 还没往上开 App 之前建好:屏的配置先变成有触摸屏,之后 App 在这块屏和主屏之间换屏时页面不重建
        configTouch.onDisplayCreated(id)
        // 开关打开且普通注入被拒时,在往这块屏上启动 App 之前把 UHID 设备建好(接管屏不带 STEAL_TOP_FOCUS_DISABLED,不会建)
        uhid.onDisplayCreated(id)
        return id
    }

    private class DisplaySpec(val width: Int, val height: Int, val dpi: Int, val flags: Int)
    /** 建屏时的尺寸和标志;接管时照它建接管屏。 */
    private val specs = HashMap<Int, DisplaySpec>()
    /** 正在接管的屏:Huanger 屏号 → 接管屏号(见 [beginTakeover])。 */
    private val takeovers = HashMap<Int, Int>()
    /** 画在调用方另给的 Surface 上的接管屏(beginTakeoverOn):交回时不换 Surface。放屏时摘掉。 */
    private val ownSurfaceSwaps = HashSet<Int>()

    /**
     * 用户在小窗里亲手操作 [displayId] 开始。Huanger 的屏不抢主屏的焦点(STEAL_TOP_FOCUS_DISABLED),而输入法只服务系统最上层焦点屏上的窗口,
     * 带着这个标志的屏点输入框弹不出键盘;标志只能在建屏时定。所以这里另建一块同尺寸、能成为最上层焦点屏的「接管屏」,
     * 画面改由它画到原来那块屏的 Surface 上(小窗看到的还是同一路画面),原屏上的任务按原来的上下顺序挪过去,输入法弹到主屏、字进接管屏。
     * 返回接下来触摸、读屏要用的屏号:接管屏;这台系统的 Huanger 屏本来就能拿焦点(安卓 14 以前、不可信屏)时就是 [displayId] 自己,
     * 只把输入法改到主屏。出错时撤回已做的、返回 -1(调用方照旧在原屏上操作,键盘不弹,但不会出现弹了键盘字却进不去)。
     * 已在接管中再调返回同一块接管屏。
     */
    override fun beginTakeover(displayId: Int): Int = takeover(displayId, null)

    /** 接管屏画到 [surface](调用方单独的 ImageReader),原屏的 Surface 不动;见 IHuangerShell.beginTakeoverOn。 */
    override fun beginTakeoverOn(displayId: Int, surface: Surface?): Int = if (surface == null) -1 else takeover(displayId, surface)

    private fun takeover(displayId: Int, own: Surface?): Int = synchronized(launchLock) {
        if (!ownDisplay(displayId)) return -1
        synchronized(displays) { takeovers[displayId] }?.let { return it }
        val (vd, spec) = synchronized(displays) { displays[displayId] to specs[displayId] }
        if (vd == null || spec == null) return -1
        if (!needsTakeoverDisplay(spec.flags)) {
            imePolicy(displayId, IME_POLICY_FALLBACK)
            synchronized(displays) { takeovers[displayId] = displayId }
            return displayId
        }
        val surface = own ?: vd.surface ?: return -1
        var swap = -1
        try {
            // 最下面的先挪:挪过去的总在最上面,挪完上下顺序和原来一样
            val ids = tasksOn(displayId).map { TASK_INFO.getField("taskId").getInt(it) }
            // dpi 只在每个页面都自己处理密度变化时才多 1 点;否则同 dpi,页面不重建、不回首页(见 ScreenSwitch.takeoverDpiDelta)
            val delta = ai.xianhuang.agent.cap.phone.display.ScreenSwitch.takeoverDpiDelta(tasksOn(displayId).map(::handlesDensity))
            // 旧做法:原屏先放开 Surface,接管屏再接上。另给了 Surface 时原屏不动
            if (own == null) vd.surface = null
            swap = newDisplay(surface, spec.width, spec.height, spec.dpi + delta, takesTopFocus = true).first
            if (own != null) synchronized(displays) { ownSurfaceSwaps += swap }
            imePolicy(swap, IME_POLICY_FALLBACK)
            // 只按任务号整个挪过去,不重新启动
            val moved = ai.xianhuang.agent.cap.phone.display.ScreenSwitch.moveAll(switchPort, displayId, swap)
            if (!moved.complete) error("cannot move tasks ${moved.stuck}")
            synchronized(displays) { takeovers[displayId] = swap }
            // 挪任务会把接管屏顶成最上层焦点屏:先还给主屏,用户真的在小窗里点了才轮到接管屏
            focusMainDisplay()
            Log.i(TAG, "takeover of display $displayId on $swap (dpi +$delta), tasks $ids")
            swap
        } catch (t: Throwable) {
            Log.e(TAG, "beginTakeover failed", t)
            if (swap >= 0) undoSwap(displayId, swap, vd, if (own == null) surface else null)
            else if (own == null) runCatching { vd.surface = surface }
            -1
        }
    }

    /**
     * 亲手操作结束(交回、付款后自动收起、任务结束、放屏都走这里):先把最上层焦点屏还给主屏、输入法回到主屏的 App,
     * 再把任务按上下顺序挪回原屏、放掉接管屏、原屏接回 Surface,最后再确认一次焦点在主屏。可重复调用;没在接管也会把焦点还给主屏。
     */
    override fun endTakeover(displayId: Int): Boolean = synchronized(launchLock) { endTakeoverLocked(displayId) }

    private fun endTakeoverLocked(displayId: Int): Boolean {
        val swap = synchronized(displays) { takeovers.remove(displayId) }
        if (swap == null) {
            if (ownDisplay(displayId)) imePolicy(displayId, IME_POLICY)
            return focusMainDisplay()
        }
        if (swap == displayId) {
            imePolicy(displayId, IME_POLICY)
            return focusMainDisplay()
        }
        val vd = synchronized(displays) { displays[displayId] }
        if (vd != null && synchronized(displays) { swap in ownSurfaceSwaps }) {
            // 接管屏画在调用方另给的 Surface 上:原屏的 Surface 一直没动,只挪任务、放掉接管屏
            undoSwap(displayId, swap, vd, null)
            return focusMainDisplay()
        }
        val surface = synchronized(displays) { displays[swap] }?.surface
        if (vd == null) {
            // 原屏已经放掉(任务结束):接管屏连同上面的任务一起放掉
            focusMainDisplay()
            releaseDisplay(swap)
            return focusMainDisplay()
        }
        // 接管屏的 Surface 读不到时原屏不换 Surface,任务照样按号挪回
        undoSwap(displayId, swap, vd, surface)
        return focusMainDisplay()
    }

    /** 换屏不重开用的端口:任务列表、按号挪、任务在哪块屏(见 ScreenSwitch)。 */
    private val switchPort = object : ai.xianhuang.agent.cap.phone.display.ScreenSwitch.Port {
        override fun tasksOn(displayId: Int): List<Int>? =
            runCatching { this@ShellService.tasksOn(displayId).map { TASK_INFO.getField("taskId").getInt(it) } }.getOrNull()
        override fun moveTask(taskId: Int, displayId: Int): Boolean = this@ShellService.moveTask(taskId, displayId)
        override fun displayOf(taskId: Int): Int = displayOfTask(taskId)
    }

    /**
     * 任务最上面的页面是不是自己处理密度变化(清单里 configChanges 含 density):是的话换到 dpi 不同的屏不会被销毁重建。
     * 读不到为 null(按不处理算)。
     */
    private fun handlesDensity(task: Any): Boolean? = runCatching {
        val top = TASK_INFO.getField("topActivity").get(task) as? ComponentName ?: return@runCatching null
        val info = context.packageManager.getActivityInfo(top, 0)
        info.configChanges and ActivityInfo.CONFIG_DENSITY != 0
    }.getOrNull()

    /** 焦点还主屏 → 接管屏放开 Surface、原屏接上 → 任务按顺序挪回 → 接管屏空了才放掉。每步出错都接着做后面的。 */
    private fun undoSwap(displayId: Int, swap: Int, vd: VirtualDisplay, surface: Surface?) {
        // 键盘还开着就先在接管屏上按一下返回收起它(它这时还是最上层焦点屏,返回键先到输入法):直接挪走任务,
        // 输入法会留在已经不在的窗口上、一直显示,下次接管点输入框也弹不出来(模拟器实测,见 [TakeoverIme])
        hideImeOn(swap)
        // 再还焦点、还输入法策略,最后才挪任务:接管屏还是最上层焦点屏时挪走任务,输入法会跟丢窗口
        imePolicy(swap, IME_POLICY)
        focusMainDisplay()
        // surface 为 null:接管屏用的是调用方另给的 Surface,原屏的 Surface 没动过,不用换回
        if (surface != null) {
            runCatching { synchronized(displays) { displays[swap] }?.surface = null }
            runCatching { vd.surface = surface }.onFailure { Log.w(TAG, "cannot give the surface back to display $displayId", it) }
        }
        // 只按任务号整个挪回,不重新启动;接管屏带 FLAG_DESTROY_CONTENT_ON_REMOVAL,上面还有任务时放掉它会把页面一起关掉
        val moved = ai.xianhuang.agent.cap.phone.display.ScreenSwitch.moveAll(switchPort, swap, displayId)
        val left = switchPort.tasksOn(swap)
        if (ai.xianhuang.agent.cap.phone.display.ScreenSwitch.canRelease(left)) releaseDisplay(swap)
        else {
            // 挪不回的留在接管屏上(画面仍画进同一个 Surface,用户看得到),记着它,原屏放掉时一起放
            Log.w(TAG, "tasks $left stay on takeover display $swap; not releasing it")
            synchronized(displays) { strandedSwaps[displayId] = swap }
        }
        Log.i(TAG, "takeover of display $displayId ended, tasks ${moved.moved} back, stuck ${moved.stuck}")
    }

    /** 交回时没挪回来的接管屏:Huanger 屏号 → 接管屏号。原屏放掉时一起放。 */
    private val strandedSwaps = HashMap<Int, Int>()

    override fun imeStateFor(displayId: Int): Int = runCatching {
        val dump = imeDump()
        if (!dump.contains("mCurClient")) -1 else TakeoverIme.state(dump, displayId)
    }.getOrDefault(-1)

    override fun moveToMainForTyping(displayId: Int, x: Float, y: Float, force: Boolean): Int = synchronized(launchLock) {
        if (!ownDisplay(displayId) && !isTakeoverDisplay(displayId)) return -1
        // 挪之前再看一眼:键盘刚好这会儿出来了(慢的输入法)就不挪
        if (!force && TakeoverIme.state(imeDump(), displayId) == 2) return -1
        val task = runCatching { tasksOn(displayId).firstOrNull()?.let { TASK_INFO.getField("taskId").getInt(it) } }.getOrNull() ?: return -1
        // 输入法可能半连着那个框(键盘没出来、或出来了却连在挪走的窗口上):先收起,免得主屏上留一个打字打不进去的键盘
        hideImeOn(displayId)
        imePolicy(displayId, IME_POLICY)
        if (!moveTask(task, Display.DEFAULT_DISPLAY)) return -1
        // 等它在主屏上成了焦点(挪过来的窗口要重新拿焦点,输入法才认它),再在同一位置点一下,输入框重新请键盘
        val deadline = SystemClock.uptimeMillis() + FOCUS_WAIT_MS * 2
        while (SystemClock.uptimeMillis() < deadline && focusedRootDisplay() != Display.DEFAULT_DISPLAY) Thread.sleep(20)
        Thread.sleep(MAIN_TAP_SETTLE_MS)
        val now = SystemClock.uptimeMillis()
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        fun ev(action: Int, t: Long) = MotionEvent.obtain(now, t, action, 1, arrayOf(props),
            arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f }), 0, 0, 1f, 1f, touchDeviceId, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        ev(MotionEvent.ACTION_DOWN, now).let { e -> try { inject(e, Display.DEFAULT_DISPLAY) } finally { e.recycle() } }
        Thread.sleep(50)
        ev(MotionEvent.ACTION_UP, SystemClock.uptimeMillis()).let { e -> try { inject(e, Display.DEFAULT_DISPLAY) } finally { e.recycle() } }
        // 键盘要连上主屏上的这个框才算数;没连上再点一次
        // 连着的必须是这个 App(主屏上闲晃自己的输入框拿回焦点时也会弹键盘,那不算)
        val uid = runCatching { packageOfTask(task)?.let { context.packageManager.getPackageUid(it, 0) } }.getOrNull() ?: -1
        fun bound(): Boolean {
            val dump = imeDump()
            return TakeoverIme.state(dump, Display.DEFAULT_DISPLAY) == 2 && TakeoverIme.clientUid(dump) == uid
        }
        var ok = false
        for (attempt in 1..2) {
            if (attempt == 2) {
                val t2 = SystemClock.uptimeMillis()
                ev(MotionEvent.ACTION_DOWN, t2).let { e -> try { inject(e, Display.DEFAULT_DISPLAY) } finally { e.recycle() } }
                Thread.sleep(50)
                ev(MotionEvent.ACTION_UP, SystemClock.uptimeMillis()).let { e -> try { inject(e, Display.DEFAULT_DISPLAY) } finally { e.recycle() } }
            }
            val until = SystemClock.uptimeMillis() + IME_HIDE_WAIT_MS * 2
            while (SystemClock.uptimeMillis() < until && !bound()) Thread.sleep(100)
            if (bound()) { ok = true; break }
        }
        Log.i(TAG, "task $task moved from display $displayId to the main screen for typing, keyboard bound=$ok")
        task
    }

    override fun returnFromMain(displayId: Int, taskId: Int): Boolean = synchronized(launchLock) {
        if (!ownDisplay(displayId)) return false
        // 只在它还在主屏最上面时收键盘:返回键不能落到用户别的 App 上
        if (topTaskId(Display.DEFAULT_DISPLAY) == taskId) hideImeOn(Display.DEFAULT_DISPLAY)
        val to = synchronized(displays) { takeovers[displayId] } ?: displayId
        val moved = displayOfTask(taskId) == Display.DEFAULT_DISPLAY && moveTask(taskId, to)
        focusMainDisplay()
        moved
    }

    private fun hideImeOn(displayId: Int) {
        if (!TakeoverIme.shownOn(imeDump(), displayId)) return
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0, 0, VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        inject(down, displayId)
        inject(KeyEvent.changeAction(down, KeyEvent.ACTION_UP), displayId)
        val deadline = SystemClock.uptimeMillis() + IME_HIDE_WAIT_MS
        while (SystemClock.uptimeMillis() < deadline && TakeoverIme.shownOn(imeDump(), displayId)) Thread.sleep(50)
    }

    /** 屏号所属的 Huanger 屏:接管屏算回原屏,别的照旧。 */
    private fun homeOf(displayId: Int): Int = synchronized(displays) {
        takeovers.entries.firstOrNull { it.value == displayId }?.key ?: displayId
    }

    /** 自成一组的虚拟屏一直不睡,见 [DisplayAwake]。 */
    private val awake by lazy {
        val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "huanger-display-awake").apply { isDaemon = true } }
        DisplayAwake(::pokeDisplay) { r ->
            val f = timer.scheduleWithFixedDelay(r, 0, DisplayAwake.PERIOD_MS, TimeUnit.MILLISECONDS)
            return@DisplayAwake { f.cancel(false) }
        }
    }

    /** IPowerManager 和它按屏报用户操作的方法;拿不到为 null(只记一次,屏照常用,只是没人替它续亮)。 */
    @get:SuppressLint("PrivateApi")
    private val userActivity: Pair<Any, Method>? by lazy {
        runCatching {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "power")
            val power = Class.forName("android.os.IPowerManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)!!
            power to (DisplayAwake.userActivityMethod(power.javaClass) ?: error("no per-display userActivity"))
        }.onFailure { Log.w(TAG, "display keep-awake unavailable: ${it.message}") }.getOrNull()
    }

    private fun pokeDisplay(displayId: Int): Boolean {
        val (power, method) = userActivity ?: return false
        return try {
            method.invoke(power, displayId, SystemClock.uptimeMillis(), DisplayAwake.EVENT_TOUCH, 0)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "userActivity failed, display keep-awake off", t)
            false
        }
    }

    /** 这块屏所在的显示组(DisplayInfo.displayGroupId,隐藏字段);读不到为 null。 */
    @SuppressLint("PrivateApi")
    private fun displayGroup(displayId: Int): Int? = runCatching {
        val global = Class.forName("android.hardware.display.DisplayManagerGlobal").getMethod("getInstance").invoke(null)!!
        val info = global.javaClass.getMethod("getDisplayInfo", Int::class.java).invoke(global, displayId)!!
        info.javaClass.getField("displayGroupId").getInt(info)
    }.getOrNull()

    /** 只往这个服务自己建的虚拟屏上启动,调用方传错屏号(比如主屏)也不会打扰用户。 */
    private fun ownDisplay(displayId: Int): Boolean = synchronized(displays) { displayId in displays }

    private var foregroundOwner: android.os.IBinder? = null
    private var foregroundDeath: android.os.IBinder.DeathRecipient? = null

    override fun beginForegroundControl(owner: android.os.IBinder): Boolean = synchronized(launchLock) {
        if (foregroundOwner == owner) return true
        if (foregroundOwner != null || !owner.isBinderAlive) return false
        val death = android.os.IBinder.DeathRecipient { endForegroundControl(owner) }
        try { owner.linkToDeath(death, 0) } catch (_: android.os.RemoteException) { return false }
        foregroundOwner = owner
        foregroundDeath = death
        true
    }

    override fun endForegroundControl(owner: android.os.IBinder) = synchronized(launchLock) {
        if (foregroundOwner == owner) {
            foregroundDeath?.let { runCatching { owner.unlinkToDeath(it, 0) } }
            foregroundOwner = null
            foregroundDeath = null
        }
    }

    /**
     * 回用户的桌面(phone_home_screen,ADR 0081):往主屏注入一次 HOME。只认当前持有前台模式的那个 [owner]——
     * 没开前台模式的任务、别的任务、已经结束的任务调它都不注入。不走 [injectKey]:HOME 不在 [PressKeys] 白名单里,那边照旧拒。
     */
    override fun goHome(owner: android.os.IBinder): Boolean {
        val held = synchronized(launchLock) { foregroundOwner === owner && owner.isBinderAlive }
        if (!held) {
            Log.w(TAG, "refused HOME: caller does not hold the main screen")
            return false
        }
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_HOME, 0, 0, VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
        val ok = injectPair(down, up, Display.DEFAULT_DISPLAY) { inputKeyevent(Display.DEFAULT_DISPLAY, KeyEvent.KEYCODE_HOME) }
        Log.i(TAG, "HOME on main screen ok=$ok state=$keyInjectResult")
        return ok
    }

    private fun controlledDisplay(displayId: Int): Boolean = ownDisplay(displayId) ||
        (displayId == Display.DEFAULT_DISPLAY && synchronized(launchLock) { foregroundOwner?.isBinderAlive == true })


    override fun releaseDisplay(displayId: Int) {
        // 还在接管中就先收掉接管屏:焦点回主屏,接管屏连同上面的任务随原屏一起关掉
        val swap = synchronized(displays) { takeovers.remove(displayId) }
        if (swap != null) {
            focusMainDisplay()
            if (swap != displayId) releaseDisplay(swap)
        }
        synchronized(displays) { strandedSwaps.remove(displayId) }?.let { if (it != displayId) releaseDisplay(it) }
        awake.stop(displayId)
        // 先关 UHID 设备(fd → association),再放屏
        uhid.onDisplayReleased(displayId)
        configTouch.onDisplayReleased(displayId)
        // 锁里只摘下来,关监听(binder)和放屏在锁外做
        val (vd, watch) = synchronized(displays) {
            specs.remove(displayId)
            ownSurfaceSwaps.remove(displayId)
            displays.remove(displayId) to (if (displays.isEmpty()) orientationWatch.also { orientationWatch = null } else null)
        }
        watch?.close()
        if (watch != null) requestedOrientations.clear()
        val currentRotation = runCatching { vd?.display?.rotation ?: Surface.ROTATION_0 }.getOrDefault(Surface.ROTATION_0)
        orientationController.onDisplayReleased(displayId, currentRotation)
        vd?.release()
    }

    /**
     * STEAL_TOP_FOCUS_DISABLED 保住主屏焦点,但有的系统因此不再采纳后台 Activity 的转屏请求。
     * 有 Huanger 的屏时开一个方向监听,只纠正自己这块屏的方向,保留原来的焦点隔离。
     * 监听在锁外建(注册要走 binder);两次建屏同时进来时只留一个,多出来的关掉。
     */
    private fun ensureOrientationWatch() {
        if (Build.VERSION.SDK_INT < 34 || synchronized(displays) { orientationWatch != null }) return
        val watch = runCatching {
            DisplayOrientationWatch(
                taskManager,
                active = { synchronized(displays) { displays.isNotEmpty() } },
                onRequestedOrientation = { taskId, orientation -> requestedOrientations[taskId] = orientation },
                onTaskRemoved = { taskId -> requestedOrientations.remove(taskId) },
                sync = ::syncDisplayOrientations,
            )
        }.onFailure { Log.w(TAG, "display orientation watcher unavailable", it) }.getOrNull() ?: return
        val spare = synchronized(displays) {
            if (orientationWatch == null && displays.isNotEmpty()) { orientationWatch = watch; null } else watch
        }
        spare?.close()
    }

    /**
     * 按各屏最上面任务的应用窗口比例纠正屏方向。锁里只拍一份屏的快照;
     * 查任务、读字段、freezeDisplayRotation 和退回的 `wm` 命令都在锁外,不挡建屏、放屏和启动。
     */
    @SuppressLint("PrivateApi")
    private fun syncDisplayOrientations() {
        val ours = synchronized(displays) { displays.toMap() }
        if (ours.isEmpty()) return
        val top = allTasks().groupBy { TASK_INFO.getField("displayId").getInt(it) }
        for ((id, vd) in ours) runCatching {
            val display = vd.display
            val mode = display.mode
            val task = top[id]?.firstOrNull()
            val state = if (task == null) {
                DisplaySyncState(
                    bufferWidth = mode.physicalWidth,
                    bufferHeight = mode.physicalHeight,
                    currentRotation = display.rotation,
                    hasTopTask = false,
                )
            } else {
                val taskId = TASK_INFO.getField("taskId").getInt(task)
                val topComponent = runCatching { TASK_INFO.getField("topActivity").get(task) as? ComponentName }.getOrNull()
                val baseComponent = runCatching { TASK_INFO.getField("baseActivity").get(task) as? ComponentName }.getOrNull()
                val compat = runCatching { TASK_INFO.getField("appCompatTaskInfo").get(task) }.getOrNull() ?: task
                val cls = compat.javaClass
                // 安卓 15 起另有明确的 letterbox 标志;14 上无此字段(fieldPresent=false),宽高只在部分 letterbox 模式下填充。
                val letterboxField = runCatching { cls.getField("topActivityBoundsLetterboxed") }.getOrNull()
                val letterboxed = if (letterboxField != null) {
                    runCatching { letterboxField.getBoolean(compat) }.getOrDefault(true)
                } else {
                    true
                }
                val width = runCatching { cls.getField("topActivityLetterboxWidth").getInt(compat) }.getOrDefault(0)
                val height = runCatching { cls.getField("topActivityLetterboxHeight").getInt(compat) }.getOrDefault(0)
                DisplaySyncState(
                    bufferWidth = mode.physicalWidth,
                    bufferHeight = mode.physicalHeight,
                    currentRotation = display.rotation,
                    hasTopTask = true,
                    taskId = taskId,
                    packageName = topComponent?.packageName ?: baseComponent?.packageName,
                    topActivity = topComponent?.className,
                    letterboxed = letterboxed,
                    letterboxFieldPresent = letterboxField != null,
                    appWidth = width,
                    appHeight = height,
                    requestedOrientation = requestedOrientations[taskId] ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
                )
            }
            orientationController.sync(id, state, isOwned = { ownDisplay(id) })
        }.onFailure { Log.w(TAG, "orientation sync failed on display $id", it) }
    }

    @SuppressLint("PrivateApi")
    private fun freezeDisplayRotation(displayId: Int, rotation: Int): Boolean {
        val reflected = runCatching {
            val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
            val methods = wm.javaClass.methods.filter { it.name == "freezeDisplayRotation" }
            val m3 = methods.firstOrNull {
                it.parameterTypes.size == 3 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[1] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[2] == String::class.java
            }
            val m2 = methods.firstOrNull {
                it.parameterTypes.size == 2 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[1] == Int::class.javaPrimitiveType
            }
            when {
                m3 != null -> m3.invoke(wm, displayId, rotation, "huanger")
                m2 != null -> m2.invoke(wm, displayId, rotation)
                else -> error("no matching freezeDisplayRotation overload")
            }
        }
        if (reflected.isSuccess) return true
        Log.w(TAG, "freezeDisplayRotation($displayId, $rotation) reflection failed, falling back to wm", reflected.exceptionOrNull())
        val code = exec("wm", "user-rotation", "-d", "$displayId", "lock", "$rotation")
        if (code != 0) Log.w(TAG, "wm user-rotation -d $displayId lock $rotation exited with $code")
        return code == 0
    }

    @SuppressLint("PrivateApi")
    private fun thawDisplayRotation(displayId: Int): Boolean {
        val reflected = runCatching {
            val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
            val methods = wm.javaClass.methods.filter { it.name == "thawDisplayRotation" }
            val m2 = methods.firstOrNull {
                it.parameterTypes.size == 2 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[1] == String::class.java
            }
            val m1 = methods.firstOrNull {
                it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            }
            when {
                m2 != null -> m2.invoke(wm, displayId, "huanger")
                m1 != null -> m1.invoke(wm, displayId)
                else -> error("no matching thawDisplayRotation overload")
            }
        }
        if (reflected.isSuccess) return true
        Log.w(TAG, "thawDisplayRotation($displayId) reflection failed, falling back to wm", reflected.exceptionOrNull())
        val code = exec("wm", "user-rotation", "-d", "$displayId", "free")
        if (code != 0) Log.w(TAG, "wm user-rotation -d $displayId free exited with $code")
        return code == 0
    }

    private fun resetOrientationBeforeLaunch(displayId: Int, targetPackage: String?) {
        if (displayId == Display.DEFAULT_DISPLAY) return
        val vd = synchronized(displays) { displays[displayId] } ?: return
        val currentRotation = runCatching { vd.display.rotation }.getOrDefault(Surface.ROTATION_0)
        orientationController.onBeforeStartApp(displayId, targetPackage, currentRotation)
    }

    /**
     * 先确认用户没在主屏用这个 App:若它在主屏有可见的任务就不启动(返回 [START_IN_USE_ON_MAIN]),
     * 否则系统会把用户正在看的界面挪走或打断。后台任务可以被拉到虚拟屏上。
     * 再解析启动入口(包里有些 Activity 是跳板,直接启动会立刻跳走、只在虚拟屏留下空任务),
     * 以 shell 包名调用 IActivityTaskManager.startActivityAsUser,带 ActivityOptions.setLaunchDisplayId。
     * 占用只看本来那份(Huanger 所在用户里的):用户在主屏用着装在别的用户里的那份时,不挡这一份。
     */
    override fun startApp(displayId: Int, packageName: String): Int = start(displayId, packageName, myUser)

    /**
     * 在 [userId] 那份用户里启动 [packageName](见 [startApp]);占用只看这一份(包名 + 用户)。
     * [userId] 是 Huanger 自己的用户时按原来的方式启动(USER_CURRENT、包管理器给的入口);别的用户先在那份用户里查启动入口,
     * 再以那份用户启动,接口不可用时退回 `am start --user`。
     */
    private fun start(displayId: Int, packageName: String, userId: Int): Int = synchronized(launchLock) {
        if (!controlledDisplay(displayId)) return START_ERROR
        try {
            if (displayId != Display.DEFAULT_DISPLAY && inUseOnMainScreen(packageName, userId)) return START_IN_USE_ON_MAIN
            if (onOtherOwnDisplay(listOf(packageName), displayId, userId)) return START_IN_USE_BY_OTHER
        } catch (t: Throwable) {
            // 看不清主屏状态时宁可不启动,也不冒险打扰用户
            Log.e(TAG, "cannot inspect main-screen tasks", t)
            return START_ERROR
        }
        // 切到其他 App 启动前先解除旧横屏锁并复位自然竖向,避免首帧被挤成横屏窄条
        resetOrientationBeforeLaunch(displayId, packageName)
        // 上次任务留下的那个任务还在主屏后面:整个挪回来,接着那一页做,不另开一个从头来
        if (resumeKept(displayId, packageName, userId)) return START_OK
        val intent = launchIntent(packageName, userId) ?: return START_NOT_FOUND
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
        // 另一份用户里的先走桌面打开图标的那条路:有的系统对程序启动的另一份先弹「用哪一个打开」,桌面这条路不弹
        val component = intent.component
        if (userId != myUser && component != null && startAsLauncher(component, userId, options)) return START_OK
        val ok = try {
            val start = taskManager.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterTypes.size == 12 }
            // (caller, callingPackage, callingFeatureId, intent, resolvedType, resultTo, resultWho,
            //  requestCode, flags, profilerInfo, options, userId)
            val result = start.invoke(
                taskManager, null, ShellContext.SHELL_PACKAGE, null, intent, null, null, null,
                0, 0, null, options, if (userId == myUser) USER_CURRENT else userId,
            ) as Int
            if (result < 0) Log.w(TAG, "startActivityAsUser($packageName, user $userId) -> $result")
            result >= 0
        } catch (t: Throwable) {
            Log.w(TAG, "startActivityAsUser unavailable, falling back to am start", t)
            val component = intent.component?.flattenToShortString() ?: return START_NOT_FOUND
            val user = if (userId == myUser) emptyArray() else arrayOf("--user", "$userId")
            exec("am", "start", *user, "--display", "$displayId", "-n", component) == 0
        }
        if (ok) START_OK else START_ERROR
    }

    /** ILauncherApps(LauncherApps 背后的系统服务);拿不到为 null。 */
    private val launcherApps: Any? by lazy {
        runCatching {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "launcherapps")
            Class.forName("android.content.pm.ILauncherApps\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
        }.onFailure { Log.w(TAG, "launcherapps service unavailable", it) }.getOrNull()
    }

    /**
     * 像桌面那样打开另一份用户 [userId] 里的启动页 [component]:ILauncherApps.startActivityAsUser(LauncherApps.startMainActivity
     * 背后的接口),带同样的 [options](启动到 Huanger 的屏)。系统那边按调用方查能不能碰那份用户:shell 有跨用户的权限,
     * 包名也对得上自己的 uid。接口不在、或被拒(抛错)返回 false,调用方改走 startActivityAsUser。
     */
    private fun startAsLauncher(component: ComponentName, userId: Int, options: Bundle): Boolean = try {
        val la = launcherApps ?: throw IllegalStateException("no launcherapps service")
        val user = UserHandle.getUserHandleForUid(userId * PER_USER_RANGE)
        // 安卓 11 起:(caller, callingPackage, callingFeatureId, component, sourceBounds, opts, user);更早没有 callingFeatureId
        val m = la.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterTypes.size in 6..7 && ComponentName::class.java in it.parameterTypes }
        val args: Array<Any?> = if (m.parameterTypes.size == 7) arrayOf(null, ShellContext.SHELL_PACKAGE, null, component, null, options, user)
        else arrayOf(null, ShellContext.SHELL_PACKAGE, component, null, options, user)
        m.invoke(la, *args)
        true
    } catch (t: Throwable) {
        Log.w(TAG, "launcher-style start of ${component.flattenToShortString()} in user $userId failed", t)
        false
    }

    /**
     * 打开 [packageName] 用的 intent:Huanger 自己的用户里就是包管理器给的入口;别的用户里查那份用户的启动页
     * (隐藏接口 queryIntentActivitiesAsUser,不行改问 `cmd package query-activities --user`)。查不到为 null。
     */
    @SuppressLint("PrivateApi")
    private fun launchIntent(packageName: String, userId: Int): Intent? {
        if (userId == myUser) return context.packageManager.getLaunchIntentForPackage(packageName)
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName)
        val found = try {
            val pm = context.packageManager
            val m = pm.javaClass.getMethod("queryIntentActivitiesAsUser", Intent::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            (m.invoke(pm, query, 0, userId) as List<*>).filterIsInstance<ResolveInfo>().map { it.activityInfo.packageName to it.activityInfo.name }
        } catch (t: Throwable) {
            Log.w(TAG, "queryIntentActivitiesAsUser failed, asking the package service", t)
            val args = ActivityQuery.args(Intent.ACTION_MAIN, category = Intent.CATEGORY_LAUNCHER, packageName = packageName, user = "$userId")
            sh(*args.toTypedArray()).takeIf { it.first == 0 }?.second?.let(ActivityQuery::parse)
        }
        val (pkg, cls) = found?.firstOrNull { it.first == packageName } ?: return null
        return Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(ComponentName(pkg, cls))
    }

    /** 这些包里有在 Huanger 另一块屏(不是 [displayId])上的任务:那是别的任务正在用的 App。[userId] 不为空时只看那份用户里的。 */
    private fun onOtherOwnDisplay(packages: Collection<String>, displayId: Int, userId: Int? = null): Boolean {
        val others = synchronized(displays) { displays.keys.toSet() - displayId - setOfNotNull(takeovers[displayId]) }
        if (others.isEmpty()) return false
        val displayField = TASK_INFO.getField("displayId")
        return allTasks().any { t -> displayField.getInt(t) in others && packages.any { isCopy(t, it, userId) } }
    }

    /** 任务是 [packageName] 在 [userId] 那份用户里的那份(规则见 [sameCopy])。 */
    private fun isCopy(task: Any, packageName: String, userId: Int?): Boolean =
        sameCopy(packagesOf(task), runCatching { TASK_INFO.getField("userId").getInt(task) }.getOrNull(), packageName, userId)

    /**
     * 只有这个 App 的任务全在 Huanger 的屏上时才结束进程再启动(回到初始页面)。
     * 它在别的屏上还有任务(用户的状态)就绝不结束,改为普通启动并返回 [START_OK_COLD_IGNORED];
     * 用户正在主屏用它时不启动。
     */
    override fun restartApp(displayId: Int, packageName: String): Int = restart(displayId, packageName, myUser)

    /** [restartApp] 作用在 [userId] 那份用户里的那份:只看这一份的任务、只结束这份用户里的进程,装在别的用户里的另一份不动。 */
    private fun restart(displayId: Int, packageName: String, userId: Int): Int = synchronized(launchLock) {
        // 不是自己建的屏(含主屏)一律不动,更不能先结束进程
        if (!controlledDisplay(displayId)) return START_ERROR
        val decision = try {
            // 别的任务正在 Huanger 另一块屏上用它:绝不结束它的进程
            if (onOtherOwnDisplay(listOf(packageName), displayId, userId)) return START_IN_USE_BY_OTHER
            // 要从头开:上次任务留在主屏后面的那份是 Huanger 自己留下的,先关掉,不算用户的状态
            dropKept(packageName, userId)
            val displayField = TASK_INFO.getField("displayId")
            val taskDisplays = allTasks().filter { isCopy(it, packageName, userId) }.map { displayField.getInt(it) }
            ColdStart.decide(taskDisplays, displayId, displayId != Display.DEFAULT_DISPLAY && inUseOnMainScreen(packageName, userId))
        } catch (t: Throwable) {
            Log.e(TAG, "cannot inspect tasks", t)
            return START_ERROR
        }
        if (launchIntent(packageName, userId) == null) return START_NOT_FOUND
        when (decision) {
            ColdStart.IN_USE -> START_IN_USE_ON_MAIN
            ColdStart.WARM -> start(displayId, packageName, userId).let { if (it == START_OK) START_OK_COLD_IGNORED else it }
            ColdStart.RESTART -> {
                val user = if (userId == myUser) "current" else "$userId"
                if (exec("am", "force-stop", "--user", user, packageName) != 0) return START_ERROR
                start(displayId, packageName, userId)
            }
        }
    }

    /** 在另一份用户里打开:只认 [appCopyUsers] 判为能用的那几份(私密空间、别人的用户一律不碰),规则见 [AppCopies]。 */
    override fun startAppInUser(displayId: Int, packageName: String, userId: Int, cold: Boolean): Int {
        if (userId == myUser) return if (cold) restartApp(displayId, packageName) else startApp(displayId, packageName)
        if (!controlledDisplay(displayId)) return START_ERROR
        val usable = try {
            users()?.let { AppCopies.usable(myUser, it) }
        } catch (t: Throwable) {
            Log.e(TAG, "cannot read users", t)
            null
        } ?: return START_ERROR
        if (userId !in usable) {
            Log.w(TAG, "refused to start $packageName in user $userId")
            return START_USER_NOT_ALLOWED
        }
        return if (cold) restart(displayId, packageName, userId) else start(displayId, packageName, userId)
    }

    override fun appCopyUsers(): Bundle? = try {
        users()?.let { users ->
            Bundle().apply {
                putIntArray(KEY_COPY_USERS, AppCopies.usable(myUser, users).toIntArray())
                putString(KEY_COPY_SUMMARY, AppCopies.summary(myUser, users))
            }
        }
    } catch (t: Throwable) {
        Log.e(TAG, "appCopyUsers failed", t)
        null
    }

    /**
     * 这台手机的用户,按安卓原版的 UserInfo / UserProperties 读(隐藏接口反射):标记、类型、资料组、是否在运行、安静模式、
     * 是否和当前用户共用媒体、是否对别的 App 隐藏。读不到用户列表为 null;单项读不到的留空(按不满足算,见 [AppCopies])。
     */
    @SuppressLint("PrivateApi")
    private fun users(): List<AppCopies.User>? {
        val um = runCatching { context.getSystemService(UserManager::class.java) }.getOrNull()
            ?: UserManager::class.java.getMethod("get", Context::class.java).invoke(null, context) as UserManager
        val list = (runCatching { um.javaClass.getMethod("getAliveUsers").invoke(um) }.getOrNull()
            ?: runCatching { um.javaClass.getMethod("getUsers").invoke(um) }.getOrNull()) as? List<*> ?: return null
        val info = Class.forName("android.content.pm.UserInfo")
        // 系统自己给标记起的名字(dumpsys user 用的同一个 UserInfo.flagsToString,含系统自定义的标记);反射不行时读 dumpsys user
        val flagsToString = runCatching { info.getMethod("flagsToString", Int::class.javaPrimitiveType) }.getOrNull()
        val dumped by lazy { sh("dumpsys", "user").takeIf { it.first == 0 }?.second?.let(AppCopies::parseDumpsys).orEmpty() }
        return list.filterNotNull().map { u ->
            val id = info.getField("id").getInt(u)
            val flags = info.getField("flags").getInt(u)
            val handle = UserHandle.getUserHandleForUid(id * PER_USER_RANGE)
            val props = runCatching { um.javaClass.getMethod("getUserProperties", UserHandle::class.java).invoke(um, handle) }.getOrNull()
            fun prop(name: String): Any? = props?.let { p -> runCatching { p.javaClass.getMethod(name).invoke(p) }.getOrNull() }
            val names = flagsToString?.let { m -> runCatching { (m.invoke(null, flags) as? String)?.let(::flagNames) }.getOrNull() }
                ?: dumped[id]?.flagNames
            val group = runCatching { info.getField("profileGroupId").getInt(u) }.getOrDefault(AppCopies.NO_PROFILE_GROUP)
            val running = runCatching { um.isUserRunning(handle) }.getOrDefault(false)
            AppCopies.User(
                id = id,
                flags = flags,
                type = runCatching { info.getField("userType").get(u) as? String }.getOrNull(),
                profileGroupId = group,
                running = running,
                unlocked = running && runCatching { um.isUserUnlocked(handle) }.getOrDefault(false),
                quiet = runCatching { um.isQuietModeEnabled(handle) }.getOrDefault(false),
                mediaShared = prop("isMediaSharedWithParent") as? Boolean,
                hidden = (prop("getProfileApiVisibility") as? Int)?.let { it == PROFILE_API_VISIBILITY_HIDDEN },
                flagNames = names,
                // dumpsys 里的 parentId 就是资料组(不是自己、也不是「不在组里」时才写);读到了一并带上
                parentId = group.takeIf { it != id && it != AppCopies.NO_PROFILE_GROUP } ?: if (flagsToString == null) dumped[id]?.parentId else null,
            )
        }
    }

    /** flagsToString 的结果(如 "CLONED_PROFILE|FULL|INITIALIZED",有的版本带花括号)拆成名字。 */
    private fun flagNames(s: String): List<String> = s.trim('{', '}', ' ').split('|', ' ', ',').map(String::trim).filter(String::isNotEmpty)

    /**
     * 打开链接或设置页。外壳这边再按 [ShellLinks] 查一次链接;解析不到返回 [START_UNRESOLVED]。
     * 能打开它的 App 在主屏有任务就不启动:带 NEW_TASK 的链接可能落进那个任务,出现在用户眼前。
     * 只有一个 App 能打开时直接指定到那个页面(它有几个页面能接的,取系统排在最前的),免得系统另选或弹「打开方式」(见 [ShellLinks.pick])。
     */
    override fun startView(displayId: Int, action: String?, uri: String?, packageName: String?): Int = synchronized(launchLock) {
        if (!controlledDisplay(displayId)) return START_ERROR
        ShellLinks.refuse(action, uri, packageName)?.let { return it }
        val intent = Intent(action ?: Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        uri?.let { intent.data = Uri.parse(it) }
        packageName?.let { intent.setPackage(it) }
        // 网页式链接只交给声明了可从链接打开的页面,不碰 App 的内部页面
        if (action == null) intent.addCategory(Intent.CATEGORY_BROWSABLE)
        val candidates = activitiesFor(intent, null) ?: return START_ERROR
        if (candidates.isEmpty()) return START_UNRESOLVED
        try {
            // 和 [startApp] 一样只看主屏上用户看得见的任务:后台挂着的(切走了、没关掉)不算在用,否则美团在后台时联盟链接永远打不开
            val onMain = visibleOnMain().flatMap(::packagesOf).toSet()
            if (displayId != Display.DEFAULT_DISPLAY && ShellLinks.inUse(candidates.map { it.first }.distinct(), onMain)) return START_IN_USE_ON_MAIN
            if (onOtherOwnDisplay(candidates.map { it.first }.distinct(), displayId)) return START_IN_USE_BY_OTHER
        } catch (t: Throwable) {
            Log.e(TAG, "cannot inspect main-screen tasks", t)
            return START_ERROR
        }
        val picked = ShellLinks.pick(candidates)
        picked?.let { (pkg, cls) -> intent.component = ComponentName(pkg, cls) }
        resetOrientationBeforeLaunch(displayId, packageName ?: picked?.first)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
        val ok = try {
            val start = taskManager.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterTypes.size == 12 }
            val result = start.invoke(
                taskManager, null, ShellContext.SHELL_PACKAGE, null, intent, null, null, null,
                0, 0, null, options, USER_CURRENT,
            ) as Int
            if (result < 0) Log.w(TAG, "startActivityAsUser(link) -> $result")
            result >= 0
        } catch (t: Throwable) {
            Log.w(TAG, "startActivityAsUser unavailable, falling back to am start", t)
            val target = intent.component?.let { listOf("-n", it.flattenToShortString()) }
                ?: (listOf("-a", intent.action!!) + listOfNotNull(uri?.let { "-d" }, uri) + listOfNotNull(packageName?.let { "-p" }, packageName) +
                    (if (action == null) listOf("-c", Intent.CATEGORY_BROWSABLE) else emptyList()))
            exec("am", "start", "--display", "$displayId", *target.toTypedArray()) == 0
        }
        if (ok) START_OK else START_ERROR
    }

    /**
     * 把文字分享给 [packageName]:ACTION_SEND text/plain 带 EXTRA_TEXT,只交给这个包。它没有收文字分享的页面返回 [START_UNRESOLVED];
     * 和 [startApp] 一样,用户在主屏用着它时不启动。只有一个收分享的页面时直接指定,有几个时由系统问用哪一个。
     */
    override fun startShare(displayId: Int, packageName: String, text: String): Int = synchronized(launchLock) {
        if (!controlledDisplay(displayId)) return START_ERROR
        val intent = ShareIntent.of(packageName, text)
        val candidates = activitiesFor(intent, ShareIntent.TYPE) ?: return START_ERROR
        if (candidates.isEmpty()) return START_UNRESOLVED
        try {
            if (displayId != Display.DEFAULT_DISPLAY && inUseOnMainScreen(packageName)) return START_IN_USE_ON_MAIN
            if (onOtherOwnDisplay(listOf(packageName), displayId)) return START_IN_USE_BY_OTHER
        } catch (t: Throwable) {
            Log.e(TAG, "cannot inspect main-screen tasks", t)
            return START_ERROR
        }
        candidates.singleOrNull()?.let { (pkg, cls) -> intent.component = ComponentName(pkg, cls) }
        resetOrientationBeforeLaunch(displayId, packageName)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
        val ok = try {
            val start = taskManager.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterTypes.size == 12 }
            val result = start.invoke(
                taskManager, null, ShellContext.SHELL_PACKAGE, null, intent, ShareIntent.TYPE, null, null,
                0, 0, null, options, USER_CURRENT,
            ) as Int
            if (result < 0) Log.w(TAG, "startActivityAsUser(share) -> $result")
            result >= 0
        } catch (t: Throwable) {
            Log.w(TAG, "startActivityAsUser unavailable, falling back to am start", t)
            exec(*ShareIntent.amArgs(displayId, packageName, text, intent.component?.flattenToShortString()).toTypedArray()) == 0
        }
        if (ok) START_OK else START_ERROR
    }

    /**
     * 系统动作(见 [SystemIntents]):只放行那几种 intent。没有页面接返回 [START_UNRESOLVED];和 [startView] 一样,
     * 接手的 App 在主屏有任务就不启动。先以 shell 身份启动;不成(接手的页面要求 shell 没有的权限,如设闹钟)时发出 Huanger 做好的
     * [asHuanger]:以 Huanger 的身份启动(权限按 Huanger 查),屏和后台启动按发出的这一方(shell)查,仍落在这块屏上。
     */
    override fun startSystemAction(displayId: Int, intent: Intent, asHuanger: android.app.PendingIntent?): Int = synchronized(launchLock) {
        if (!controlledDisplay(displayId)) return START_ERROR
        // Huanger 自己的兼容性自检页:以 shell 身份直接开到这块屏
        if (intent.component?.className == SystemIntents.OWN_PAGE_CLASS) return startOwnPage(displayId, intent)
        if (!SystemIntents.allowed(intent.action, intent.dataString)) return START_INVALID_LINK
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val candidates = activitiesFor(intent, intent.type) ?: return START_ERROR
        if (candidates.isEmpty()) return START_UNRESOLVED
        try {
            // 和 [startApp] 一样只看主屏上用户看得见的任务:后台挂着的(切走了、没关掉)不算在用,否则美团在后台时联盟链接永远打不开
            val onMain = visibleOnMain().flatMap(::packagesOf).toSet()
            if (displayId != Display.DEFAULT_DISPLAY && ShellLinks.inUse(candidates.map { it.first }.distinct(), onMain)) return START_IN_USE_ON_MAIN
            if (onOtherOwnDisplay(candidates.map { it.first }.distinct(), displayId)) return START_IN_USE_BY_OTHER
        } catch (t: Throwable) {
            Log.e(TAG, "cannot inspect main-screen tasks", t)
            return START_ERROR
        }
        resetOrientationBeforeLaunch(displayId, candidates.singleOrNull()?.first)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        val asShell = try {
            val start = taskManager.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterTypes.size == 12 }
            val result = start.invoke(
                taskManager, null, ShellContext.SHELL_PACKAGE, null, intent, intent.type, null, null,
                0, 0, null, options.toBundle(), USER_CURRENT,
            ) as Int
            if (result < 0) Log.w(TAG, "startActivityAsUser(${intent.action}) -> $result")
            result >= 0
        } catch (t: Throwable) {
            Log.w(TAG, "startActivityAsUser(${intent.action}) refused as shell", t)
            false
        }
        if (asShell) return START_OK
        if (asHuanger == null) return START_ERROR
        // 安卓 14 起 PendingIntent 的发出方要明说允许它从后台启动页面
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        }
        return try {
            asHuanger.send(context, 0, null, null, null, null, options.toBundle())
            START_OK
        } catch (t: Throwable) {
            Log.w(TAG, "sending ${intent.action} as Huanger failed", t)
            START_ERROR
        }
    }

    /**
     * 以 shell 身份把 Huanger 的兼容性自检页([SystemIntents.OWN_PAGE_CLASS])开到这块屏,和 [startApp] 同一条路
     * (startActivityAsUser 带 setLaunchDisplayId,不行退回 `am start --display`)。那一页只对持有 INTERACT_ACROSS_USERS_FULL 的
     * 调用方开放(shell 有,普通 App 没有);shell 启动不受后台启动页面的限制。包名必须是 Huanger 自己的,别的组件一律不开。
     */
    private fun startOwnPage(displayId: Int, intent: Intent): Int {
        val component = intent.component ?: return START_INVALID_LINK
        val mine = runCatching { context.packageManager.getPackagesForUid(allowedUid)?.toList() }.getOrNull().orEmpty()
        // 只有 Huanger 调得到这个服务;包名再核一次(查不到 Huanger 的包名时只认类名)
        if (component.className != SystemIntents.OWN_PAGE_CLASS || (mine.isNotEmpty() && component.packageName !in mine)) return START_INVALID_LINK
        resetOrientationBeforeLaunch(displayId, component.packageName)
        // 每次都从头开一页:旧的那一页连同它的任务清掉,新的一定在 Huanger 屏的最上面
        val page = Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle()
        val ok = try {
            val start = taskManager.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterTypes.size == 12 }
            val result = start.invoke(
                taskManager, null, ShellContext.SHELL_PACKAGE, null, page, null, null, null,
                0, 0, null, options, USER_CURRENT,
            ) as Int
            if (result < 0) Log.w(TAG, "startActivityAsUser(own page) -> $result")
            result >= 0
        } catch (t: Throwable) {
            Log.w(TAG, "startActivityAsUser unavailable, falling back to am start", t)
            exec("am", "start", "--display", "$displayId", "--activity-clear-task", "-n", component.flattenToShortString()) == 0
        }
        return if (ok) START_OK else START_ERROR
    }

    /**
     * 能接 [intent] 的页面,(包名, 完整类名)。系统接口在这一侧查不了时改问系统服务(见 [ActivityQuery]);都不行时为 null。
     * [type] 是 intent 的数据类型(命令里要单独给)。
     */
    /**
     * 能接这个 intent 的页面。不对外开放(exported=false)的页面去掉:外壳是 shell 身份,系统不让它打开别的 App 的内部页面。
     * 2026-11-16 红米淘宝 10.69.0:taobao://s.taobao.com/search 同时匹配搜索结果页(不对外)和 BrowserActivity(对外),
     * 不去掉时系统挑了优先级高的搜索结果页,报 Permission Denial;只留 BrowserActivity 后它自己转到搜索结果页。
     */
    private fun activitiesFor(intent: Intent, type: String?): List<Pair<String, String>>? = try {
        context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .filter { it.activityInfo.exported }
            .map { it.activityInfo.packageName to it.activityInfo.name }
    } catch (t: Throwable) {
        Log.w(TAG, "queryIntentActivities failed, asking the package service", t)
        val args = ActivityQuery.args(intent.action!!, type, intent.dataString, intent.categories?.firstOrNull(), intent.`package`)
        sh(*args.toTypedArray()).takeIf { it.first == 0 }?.second?.let(ActivityQuery::parse)
            .also { if (it == null) Log.e(TAG, "cannot resolve ${intent.action}") }
    }

    private fun packagesOf(task: Any): List<String> = listOf("baseActivity", "topActivity").mapNotNull {
        (TASK_INFO.getField(it).get(task) as? ComponentName)?.packageName
    }

    /** 主屏上用户看得见的任务;系统不给可见标记时只算最上面那个。 */
    private fun visibleOnMain(): List<Any> {
        val visibleField = runCatching { TASK_INFO.getField("isVisible") }.getOrNull()
        return tasksOn(Display.DEFAULT_DISPLAY).filterIndexed { index, task -> visibleField?.getBoolean(task) ?: (index == 0) }
    }

    /** 该包在主屏有可见任务,或者就是主屏最上面的任务。[userId] 不为空时只看那份用户里的(见 [sameCopy])。 */
    private fun inUseOnMainScreen(packageName: String, userId: Int? = null): Boolean {
        val visibleField = runCatching { TASK_INFO.getField("isVisible") }.getOrNull()
        return tasksOn(Display.DEFAULT_DISPLAY).withIndex().any { (index, task) ->
            isCopy(task, packageName, userId) && (visibleField?.getBoolean(task) ?: (index == 0))
        }
    }

    /**
     * IActivityTaskManager.getTasks:按最近使用排序,shell 持有 REAL_GET_TASKS,能看到所有 App 的任务。
     * API 33+ 有带 displayId 的重载,优先用它;更早的版本取全部再按 TaskInfo.displayId 过滤。
     * 副屏上看得见的任务不止一个时,第一个换成窗口层次上真正在最上面的(见 [TaskOrder])。
     */
    private fun tasksOn(displayId: Int): List<Any> {
        val displayField = TASK_INFO.getField("displayId")
        val tasks = queryTasks(displayId).filter { displayField.getInt(it) == displayId }
        if (displayId == Display.DEFAULT_DISPLAY || tasks.size < 2) return tasks
        val visibleField = runCatching { TASK_INFO.getField("isVisible") }.getOrNull() ?: return tasks
        val byId = tasks.associateBy { TASK_INFO.getField("taskId").getInt(it) }
        val visible = byId.filterValues { visibleField.getBoolean(it) }.keys
        return TaskOrder.topFirst(byId.keys.toList(), visible) { taskLayers(displayId) }.map(byId::getValue)
    }

    /** [displayId] 上的任务从上到下(窗口管理器的层次,画中画小窗不算);读不到为 null。安卓 11 叫 StackInfo,12 起叫 RootTaskInfo。 */
    private fun taskLayers(displayId: Int): List<Int>? = runCatching {
        val method = taskManager.javaClass.methods.first {
            it.name in setOf("getAllRootTaskInfosOnDisplay", "getAllStackInfosOnDisplay") && it.parameterCount == 1
        }
        (method.invoke(taskManager, displayId) as List<*>).filterNotNull().filter { root ->
            runCatching { root.javaClass.getMethod("getWindowingMode").invoke(root) }.getOrNull() != WINDOWING_MODE_PINNED
        }.flatMap { root ->
            val own = runCatching { root.javaClass.getField("taskId").getInt(root) }.getOrNull()
            val children = runCatching { root.javaClass.getField("childTaskIds").get(root) as IntArray }.getOrNull()
                ?: runCatching { root.javaClass.getField("taskIds").get(root) as IntArray }.getOrNull()
            children?.reversed().orEmpty() + listOfNotNull(own)
        }.distinct()
    }.onFailure { Log.w(TAG, "cannot read task layers on display $displayId", it) }.getOrNull()

    /** 所有屏上的任务:带屏号的重载传 INVALID_DISPLAY 即不按屏过滤。 */
    private fun allTasks(): List<Any> = queryTasks(Display.INVALID_DISPLAY)

    private fun queryTasks(displayId: Int): List<Any> {
        val methods = taskManager.javaClass.methods.filter { it.name == "getTasks" }
        val ints = Int::class.javaPrimitiveType!!
        val bools = Boolean::class.javaPrimitiveType!!
        val withDisplay = methods.firstOrNull { it.parameterTypes.contentEquals(arrayOf(ints, bools, bools, ints)) }
        val filtered = methods.firstOrNull { it.parameterTypes.contentEquals(arrayOf(ints, bools, bools)) }
        val tasks = when {
            withDisplay != null -> withDisplay.invoke(taskManager, MAX_TASKS, false, false, displayId)
            filtered != null -> filtered.invoke(taskManager, MAX_TASKS, false, false)
            else -> methods.first { it.parameterTypes.contentEquals(arrayOf(ints)) }.invoke(taskManager, MAX_TASKS)
        } as List<*>
        return tasks.filterNotNull()
    }

    private fun task(taskId: Int): Any? {
        val idField = TASK_INFO.getField("taskId")
        return allTasks().firstOrNull { idField.getInt(it) == taskId }
    }

    override fun displayOfTask(taskId: Int): Int = try {
        task(taskId)?.let { TASK_INFO.getField("displayId").getInt(it) } ?: -1
    } catch (t: Throwable) {
        Log.e(TAG, "displayOfTask failed", t)
        -1
    }

    override fun displayOfPackage(packageName: String): Int = try {
        val ours = synchronized(displays) { displays.keys.toSet() }
        val displayField = TASK_INFO.getField("displayId")
        allTasks().filter { packageName in packagesOf(it) }.map { displayField.getInt(it) }.firstOrNull { it in ours }?.let(::homeOf) ?: -1
    } catch (t: Throwable) {
        Log.e(TAG, "displayOfPackage failed", t)
        -1
    }

    override fun displayOfPackageInUser(packageName: String, userId: Int): Int = try {
        val ours = synchronized(displays) { displays.keys.toSet() }
        val displayField = TASK_INFO.getField("displayId")
        allTasks().filter { isCopy(it, packageName, userId) }.map { displayField.getInt(it) }.firstOrNull { it in ours }?.let(::homeOf) ?: -1
    } catch (t: Throwable) {
        Log.e(TAG, "displayOfPackageInUser failed", t)
        -1
    }

    override fun tasksOnDisplay(displayId: Int): IntArray? = try {
        if (!ownDisplay(displayId) && !isTakeoverDisplay(displayId)) null
        else tasksOn(displayId).map { TASK_INFO.getField("taskId").getInt(it) }.toIntArray()
    } catch (t: Throwable) {
        Log.e(TAG, "tasksOnDisplay failed", t)
        null
    }

    override fun tasksOfPackage(packageName: String): IntArray? = try {
        val idField = TASK_INFO.getField("taskId")
        val displayField = TASK_INFO.getField("displayId")
        allTasks().filter { isCopy(it, packageName, myUser) }.flatMap { listOf(idField.getInt(it), displayField.getInt(it)) }.toIntArray()
    } catch (t: Throwable) {
        Log.e(TAG, "tasksOfPackage failed", t)
        null
    }

    override fun packageOfTask(taskId: Int): String? = try {
        task(taskId)?.let { t ->
            listOf("topActivity", "baseActivity").firstNotNullOfOrNull { (TASK_INFO.getField(it).get(t) as? ComponentName)?.packageName }
        }
    } catch (t: Throwable) {
        Log.e(TAG, "packageOfTask failed", t)
        null
    }

    override fun topTaskId(displayId: Int): Int = try {
        tasksOn(displayId).firstOrNull()?.let { TASK_INFO.getField("taskId").getInt(it) } ?: -1
    } catch (t: Throwable) {
        Log.e(TAG, "topTaskId failed", t)
        -1
    }

    override fun topActivity(displayId: Int): String? = try {
        if (!controlledDisplay(displayId)) null else tasksOn(displayId).firstOrNull()?.let {
            (TASK_INFO.getField("topActivity").get(it) as? ComponentName)?.className
        }
    } catch (t: Throwable) {
        Log.e(TAG, "topActivity failed", t)
        null
    }

    /**
     * IActivityTaskManager.moveRootTaskToDisplay(taskId, displayId),即 `am display move-stack` 背后的调用。
     * 真机(安卓 14)手动验证:任务在虚拟屏与主屏之间双向都能挪。Huanger 启动的任务都是根任务。
     */
    override fun moveTask(taskId: Int, displayId: Int): Boolean = try {
        val modern = taskManager.javaClass.methods.firstOrNull { it.name == "moveRootTaskToDisplay" && it.parameterCount == 2 }
        if (modern != null) modern.invoke(taskManager, taskId, displayId)
        else {
            val task = allTasks().firstOrNull { TASK_INFO.getField("taskId").getInt(it) == taskId } ?: return false
            val stackId = TASK_INFO.getField("stackId").getInt(task)
            taskManager.javaClass.getMethod("moveStackToDisplay", Int::class.java, Int::class.java)
                .invoke(taskManager, stackId, displayId)
        }
        displayOfTask(taskId) == displayId
    } catch (t: Throwable) {
        Log.w(TAG, "move task $taskId to display $displayId failed", t)
        false
    }

    /**
     * 任务结束时留在主屏后面的任务:任务编号 → 键([AppsAfterTask.keyOf])和记下的时刻。下次 Huanger 打开同一份 App 时把它挪回来([resumeKept])。
     * 之后用户自己把它拉到过前台的就是用户的了,不再挪、不再关([KeptTask.userTookOver])。
     * 只在内存里:助手重启后不认得,打开时照常走启动入口(系统多半也会把这个后台任务拉过来)。
     */
    private val kept = HashMap<Int, KeptTask>()

    /**
     * 任务结束:按 [AppsAfterTask] 定下这块屏上每个任务的去留,留下的挪到主屏最后面,再释放这块屏(屏带着
     * FLAG_DESTROY_CONTENT_ON_REMOVAL,没挪走的随屏关掉)。顺序:定去留 → 挪留下的 → 再看一眼出声的 → 等它们退到看不见([SettleBehind])
     * → 还看得见的挪回这块屏 → 释放。静音由 Huanger 在这之后还原,留下的 App 不会在还原时突然出声。
     *
     * 挪到最后面的做法(都是安卓原版的接口):先用 WindowContainerTransaction.setHidden 把任务藏起来,
     * 再 moveRootTaskToDisplay 挪到主屏(系统总是把它放在最上面,藏着就不显示、不拿焦点、不让用户正在用的页面暂停),
     * 接着在同一个事务里 reorder 到最后面并取消隐藏。隐藏或移动本身失败时照旧随屏关掉。
     *
     * 挪和收尾在 [launchLock] 里做;中间等过渡(最多 [SettleBehind.TIMEOUT_MS])不占着锁,别的任务照常能打开 App。
     * 这段时间里被别的任务拿到它屏上的不再管;留下的任务也要等收尾时才记进 [kept],等的时候 [resumeKept] 不会拿它。
     */
    override fun finishDisplay(displayId: Int, keep: Array<String>?, close: Array<String>?): Bundle? {
        val sorting = synchronized(launchLock) {
            if (!ownDisplay(displayId)) return null
            // 还在接管中(交回没走到):任务先挪回这块屏,再按规则定去留
            if (synchronized(displays) { displayId in takeovers }) endTakeoverLocked(displayId)
            sortAndMove(displayId, keep, close)
        }
        val settled = settleBehind(sorting.moved.mapTo(LinkedHashSet()) { it.task.id })
        return synchronized(launchLock) { closeOut(displayId, sorting, settled) }
    }

    /** [finishDisplay] 的第一段:留下的([moved])已挪到主屏;[hidden] 是挪过去以后取消隐藏没做成的。 */
    private class Sorting(
        val moved: MutableList<AppsAfterTask.Fate>,
        val closed: MutableList<String>,
        val notes: MutableSet<String>,
        val hidden: Set<Int>,
    )

    private fun sortAndMove(displayId: Int, keep: Array<String>?, close: Array<String>?): Sorting {
        val closed = ArrayList<String>()
        val notes = LinkedHashSet<String>()
        // 已挪到主屏后面的;中途出错也照记,下次打开接得上
        val moved = ArrayList<AppsAfterTask.Fate>()
        val hidden = HashSet<Int>()
        try {
            val playing = playingUids()
            if (playing == null) notes += AppsAfterTask.NOTE_PLAYBACK_UNKNOWN
            val rows = tasksOn(displayId)
            val idField = TASK_INFO.getField("taskId")
            val byId = rows.associateBy { idField.getInt(it) }
            val fates = AppsAfterTask.decide(rows.map { afterTaskRow(it, playing) },
                AppsAfterTask.normalize(keep, myUser), AppsAfterTask.normalize(close, myUser))
            var supported = true
            for (f in fates) {
                if (!f.keep) { closed += AppsAfterTask.closedEntry(f); continue }
                if (!supported) { closed += AppsAfterTask.closedEntry(f.copy(keep = false, why = AppsAfterTask.Why.MoveUnsupported)); continue }
                when (keepBehind(byId.getValue(f.task.id))) {
                    Behind.OK -> moved += f
                    Behind.HIDDEN -> { moved += f; hidden += f.task.id }
                    Behind.UNSUPPORTED -> {
                        supported = false
                        notes += AppsAfterTask.NOTE_MOVE_UNSUPPORTED
                        closed += AppsAfterTask.closedEntry(f.copy(keep = false, why = AppsAfterTask.Why.MoveUnsupported))
                    }
                }
            }
            // 挪过去之后又出声的(没标过 keep):挪回这块屏,随屏关掉;挪不回就直接关
            val playingNow = if (moved.isEmpty()) null else playingUids()
            val nowLoud = moved.map { f -> AppsAfterTask.recheck(f, task(f.task.id)?.let { playingIn(it, playingNow) }) }.filter { !it.keep }
            for (f in nowLoud) {
                sendBackToClose(f.task.id, displayId)
                moved.removeAll { it.task.id == f.task.id }
                closed += AppsAfterTask.closedEntry(f)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "finishDisplay: cannot inspect tasks, closing the rest with the display", t)
            notes += "error ${t.javaClass.simpleName}"
        }
        return Sorting(moved, closed, notes, hidden)
    }

    /**
     * [finishDisplay] 的最后一段,在锁里:按 [SettleBehind.closeOut] 再定一次。等到超时还看得见的挪回这块屏随屏关掉
     * (和挪过去又出声的同一条路,不留在用户眼前),记成没留下([AppsAfterTask.Why.StillInFront]);已不在主屏的不再记;
     * 记下留下的,释放屏。没能等(读不了任务列表,[settled] 为 null)时照留,结果里写明没核对上。
     */
    private fun closeOut(displayId: Int, sorting: Sorting, settled: SettleBehind.Plan.Done?): Bundle {
        val (moved, closed, notes) = Triple(sorting.moved, sorting.closed, sorting.notes)
        if (settled == null) notes += AppsAfterTask.NOTE_SETTLE_UNKNOWN
        else try {
            // 等的时候不占锁:回到锁里再看一次,别的任务这会儿把它拿走了、或已经落定的,都不动
            val ids = moved.mapTo(LinkedHashSet()) { it.task.id }
            val final = SettleBehind.closeOut(ids, settled.fallback, seenOnMain(ids))
            for (f in moved.filter { it.task.id in final.fallback }) {
                Log.w(TAG, "task ${f.task.id} is still in front on the main screen, closing it with display $displayId")
                sendBackToClose(f.task.id, displayId)
                closed += AppsAfterTask.closedEntry(f.copy(keep = false, why = AppsAfterTask.Why.StillInFront))
            }
            if (final.fallback.isNotEmpty()) notes += AppsAfterTask.NOTE_STILL_IN_FRONT
            if (final.gone.isNotEmpty()) Log.i(TAG, "tasks ${final.gone} left the main screen while settling; not keeping them")
            moved.removeAll { it.task.id !in final.kept }
        } catch (t: Throwable) {
            Log.e(TAG, "finishDisplay: cannot recheck the main screen", t)
            notes += "error ${t.javaClass.simpleName}"
        }
        // 取消隐藏没做成的:留在主屏但最近任务里看不见,下次打开同一份时 resumeKept 挪回来补上取消隐藏
        val hidden = moved.count { it.task.id in sorting.hidden }
        if (hidden > 0) notes += "$hidden ${AppsAfterTask.NOTE_LEFT_HIDDEN}"
        val keptAt = SystemClock.elapsedRealtime()
        synchronized(kept) { moved.forEach { kept[it.task.id] = KeptTask(it.key, keptAt) } }
        releaseDisplay(displayId)
        return Bundle().apply {
            putStringArray(AppsAfterTask.KEY_KEPT, moved.map { it.key }.toTypedArray())
            putStringArray(AppsAfterTask.KEY_CLOSED, closed.toTypedArray())
            putString(AppsAfterTask.KEY_NOTE, notes.joinToString("; ").ifEmpty { null })
        }
    }

    /** 不留的任务挪回 Huanger 的屏 [displayId],随屏关掉;挪不回就直接关。 */
    private fun sendBackToClose(taskId: Int, displayId: Int) {
        if (!moveRoot(taskId, displayId)) removeTask(taskId)
    }

    /** OK:挪到主屏最后面了;HIDDEN:挪过去了,但取消隐藏没做成,还藏着;UNSUPPORTED:这台系统挪不了。 */
    private enum class Behind { OK, HIDDEN, UNSUPPORTED }

    /** 任务的一行给 [AppsAfterTask.decide]:键、是不是普通 App 的页面、是不是 Huanger 自己的、此刻出不出声。 */
    private fun afterTaskRow(t: Any, playing: Map<Int, Set<String>>?): AppsAfterTask.Task {
        val user = runCatching { TASK_INFO.getField("userId").getInt(t) }.getOrDefault(myUser)
        val pkgs = packagesOf(t).distinct()
        val type = runCatching { TASK_INFO.getField("topActivityType").getInt(t) }.getOrNull()
        return AppsAfterTask.Task(
            id = TASK_INFO.getField("taskId").getInt(t),
            keys = pkgs.map { AppsAfterTask.keyOf(it, user, myUser) },
            standard = type == null || type == ACTIVITY_TYPE_UNDEFINED || type == ACTIVITY_TYPE_STANDARD,
            own = pkgs.any { it in ownPackages },
            playing = playingIn(t, playing),
            muted = synchronized(muted) { pkgs.any { muted.contains(AppsAfterTask.keyOf(it, user, myUser)) } },
        )
    }

    private val ownPackages: Set<String> by lazy {
        runCatching { context.packageManager.getPackagesForUid(allowedUid)?.toSet() }.getOrNull().orEmpty()
    }

    /** 这个任务的 App(同一份用户里的)此刻在出声;读不到为 null。 */
    private fun playingIn(task: Any, playing: Map<Int, Set<String>>?): Boolean? {
        playing ?: return null
        val user = runCatching { TASK_INFO.getField("userId").getInt(task) }.getOrNull()
        val pkgs = packagesOf(task)
        return playing.any { (uid, owners) -> (user == null || uid / PER_USER_RANGE == user) && pkgs.any { it in owners } }
    }

    /**
     * 此刻正在播放的 uid → 这个 uid 的包。先问音频服务(AudioManager.getActivePlaybackConfigurations,
     * 带 MODIFY_AUDIO_ROUTING 时才给出 uid);拿到的 uid 被隐去时改读 `dumpsys audio`。只认播放器状态为 started 的
     * (被 Huanger 静音的照样算在播:静音只是没声,还原就响)。都读不到为 null。
     */
    private fun playingUids(): Map<Int, Set<String>>? {
        val uids = runCatching {
            val configs = context.getSystemService(AudioManager::class.java).activePlaybackConfigurations
            val uidOf = AudioPlaybackConfiguration::class.java.getMethod("getClientUid")
            val stateOf = AudioPlaybackConfiguration::class.java.getMethod("getPlayerState")
            val rows = configs.map { (uidOf.invoke(it) as Int) to (stateOf.invoke(it) as Int) }
            if (rows.any { it.first < 0 }) null
            else rows.filter { it.second == AppsAfterTask.PLAYER_STATE_STARTED }.map { it.first }.toSet()
        }.onFailure { Log.w(TAG, "playback configurations unavailable", it) }.getOrNull()
            ?: sh("dumpsys", "audio").takeIf { it.first == 0 }?.second?.let(AppsAfterTask::playingUids)
            ?: return null
        return uids.associateWith { uid ->
            runCatching { context.packageManager.getPackagesForUid(uid)?.toSet() }.getOrNull().orEmpty()
        }
    }

    /**
     * 把 Huanger 屏上的任务 [row] 挪到主屏最后面。移动成功后 reorder/取消隐藏没做成也不删任务:还看得见的交给 [settleBehind] 等过渡、
     * 再排到后面;一直藏着的返回 [Behind.HIDDEN],结果里写明,下次 [resumeKept] 挪回来时取消隐藏。
     */
    private fun keepBehind(row: Any): Behind {
        val id = TASK_INFO.getField("taskId").getInt(row)
        val token = runCatching { TASK_INFO.getField("token").get(row) }.getOrNull() ?: return Behind.UNSUPPORTED
        if (!transact { wct -> wctCall(wct, "setHidden", token, true) }) return Behind.UNSUPPORTED
        if (!moveRoot(id, Display.DEFAULT_DISPLAY)) {
            transact { wct -> wctCall(wct, "setHidden", token, false) }
            return Behind.UNSUPPORTED
        }
        // 隐藏着 reorder 再取消隐藏,否则系统不挪它;两步放在同一个事务里。
        val placed = transact { wct ->
            wctCall(wct, "reorder", token, false)
            wctCall(wct, "setHidden", token, false)
        }
        if (placed) return Behind.OK
        // 别把它留在隐藏状态;取消隐藏后在上面的,交给 settleBehind 再排到后面。
        if (transact { wct -> wctCall(wct, "setHidden", token, false) }) return Behind.OK
        Log.w(TAG, "task $id is still hidden on the main screen; resumeKept will unhide it")
        return Behind.HIDDEN
    }

    /** [ids] 里此刻还在主屏上的任务,和它们看不看得见;读不到 isVisible 时按「是不是主屏最上面的任务」看(那里的任务按最近使用排,只作退路)。 */
    private fun seenOnMain(ids: Set<Int>): List<SettleBehind.Seen> {
        if (ids.isEmpty()) return emptyList()
        val idField = TASK_INFO.getField("taskId")
        val visibleField = runCatching { TASK_INFO.getField("isVisible") }.getOrNull()
        return tasksOn(Display.DEFAULT_DISPLAY).withIndex().mapNotNull { (index, row) ->
            val id = idField.getInt(row)
            if (id !in ids) null else SettleBehind.Seen(id, onMain = true, visible = visibleField?.getBoolean(row) ?: (index == 0))
        }
    }

    /**
     * 等挪到主屏的任务 [moved] 退到用户看不见的地方,规则见 [SettleBehind]。不在 [launchLock] 里调:要等最多 [SettleBehind.TIMEOUT_MS]。
     * 读不了任务列表时返回 null(调用方照留,结果里写明没核对上)。
     */
    private fun settleBehind(moved: Set<Int>): SettleBehind.Plan.Done? = try {
        val start = SystemClock.uptimeMillis()
        var lastReorder: Long? = null
        var watching = moved
        val gone = LinkedHashSet<Int>()
        var done: SettleBehind.Plan.Done? = null
        while (done == null) {
            val now = SystemClock.uptimeMillis()
            when (val plan = SettleBehind.plan(watching, seenOnMain(watching), now - start, lastReorder?.let { now - it })) {
                is SettleBehind.Plan.Done -> done = plan.copy(gone = plan.gone + gone)
                is SettleBehind.Plan.Wait -> {
                    gone += plan.gone
                    watching = watching - plan.gone
                    if (plan.reorder.isNotEmpty()) {
                        lastReorder = now
                        sendToBack(plan.reorder)
                    }
                    Thread.sleep(SettleBehind.POLL_MS)
                }
            }
        }
        if (done.fallback.isNotEmpty()) Log.w(TAG, "moved tasks ${done.fallback} are still visible on the main screen after ${SettleBehind.TIMEOUT_MS}ms")
        done
    } catch (t: Throwable) {
        Log.e(TAG, "cannot watch moved tasks settle on the main screen", t)
        null
    }

    /** 把主屏上的这些任务再排到最后面(过渡还没完的不算失败,下一轮再看)。 */
    private fun sendToBack(ids: Set<Int>) {
        val idField = TASK_INFO.getField("taskId")
        for (row in tasksOn(Display.DEFAULT_DISPLAY)) {
            val id = idField.getInt(row)
            if (id !in ids) continue
            Log.w(TAG, "moved task $id is still visible on the main screen, sending it back")
            val token = runCatching { TASK_INFO.getField("token").get(row) }.getOrNull() ?: continue
            transact { wct -> wctCall(wct, "reorder", token, false) }
        }
    }

    /** IActivityTaskManager.moveRootTaskToDisplay;接口不在时退回 `am display move-stack`(同一个调用)。 */
    private fun moveRoot(taskId: Int, displayId: Int): Boolean = moveTask(taskId, displayId)

    /**
     * 把 Huanger 屏 [displayId] 上的任务 [taskId] 放到这块屏最上面(只调顺序,不挪屏、不重开)。不在这块屏上的不动。
     * 先用 WindowContainerTransaction.reorder(onTop=true)(和 [keepBehind] 同一套接口,安卓 11 起);不行退回
     * IActivityTaskManager.moveTaskToFront。最后以这块屏最上面是不是它为准。
     */
    override fun raiseTask(displayId: Int, taskId: Int): Boolean = synchronized(launchLock) {
        if (!ownDisplay(displayId) || displayOfTask(taskId) != displayId) return false
        if (topTaskId(displayId) == taskId) return true
        val row = tasksOn(displayId).firstOrNull { TASK_INFO.getField("taskId").getInt(it) == taskId } ?: return false
        val token = runCatching { TASK_INFO.getField("token").get(row) }.getOrNull()
        if (token != null) transact { wct -> wctCall(wct, "reorder", token, true) }
        if (topTaskId(displayId) != taskId) runCatching {
            val m = taskManager.javaClass.methods.first { it.name == "moveTaskToFront" && it.parameterTypes.size == 5 }
            m.invoke(taskManager, null, ShellContext.SHELL_PACKAGE, taskId, 0, null)
        }.onFailure { Log.w(TAG, "moveTaskToFront($taskId) failed", it) }
        val raised = topTaskId(displayId) == taskId && displayOfTask(taskId) == displayId
        Log.i(TAG, "raise task $taskId on display $displayId: $raised")
        raised
    }

    /** IActivityTaskManager.removeTask(关掉任务,和最近任务里划掉一样);不行退回 `am stack remove`。 */
    private fun removeTask(taskId: Int): Boolean = try {
        taskManager.javaClass.getMethod("removeTask", Int::class.java).invoke(taskManager, taskId) as Boolean
    } catch (t: Throwable) {
        Log.w(TAG, "removeTask unavailable, falling back to am", t)
        exec("am", "stack", "remove", "$taskId") == 0
    }

    /** 建一个 WindowContainerTransaction,经 IWindowOrganizerController.applyTransaction 交给系统;哪一步不行返回 false。 */
    @SuppressLint("PrivateApi")
    private fun transact(build: (Any) -> Unit): Boolean = try {
        val wct = WCT.getConstructor().newInstance()
        build(wct)
        val controller = taskManager.javaClass.getMethod("getWindowOrganizerController").invoke(taskManager)!!
        controller.javaClass.methods.first { it.name == "applyTransaction" && it.parameterTypes.size == 1 }.invoke(controller, wct)
        true
    } catch (t: Throwable) {
        Log.w(TAG, "window container transaction failed", t)
        false
    }

    @SuppressLint("PrivateApi")
    private fun wctCall(wct: Any, method: String, token: Any, flag: Boolean) {
        WCT.getMethod(method, Class.forName("android.window.WindowContainerToken"), Boolean::class.javaPrimitiveType).invoke(wct, token, flag)
    }

    /** 主屏上(没在用户眼前)的、上次任务留下的这份 App 的任务。用户之后自己用过的不算,也不再记着。 */
    private fun keptOnMain(packageName: String, userId: Int): List<Any> {
        if (synchronized(kept) { kept.isEmpty() }) return emptyList()
        val idField = TASK_INFO.getField("taskId")
        val displayField = TASK_INFO.getField("displayId")
        val visibleField = runCatching { TASK_INFO.getField("isVisible") }.getOrNull()
        val activeField = runCatching { TASK_INFO.getField("lastActiveTime") }.getOrNull()
        val all = allTasks()
        val ids = synchronized(kept) {
            // 已经不在的任务、用户自己拉到过前台的任务不再记着
            val alive = all.associateBy { idField.getInt(it) }
            kept.entries.removeAll { (id, k) ->
                val t = alive[id] ?: return@removeAll true
                k.userTookOver(runCatching { activeField?.getLong(t) }.getOrNull())
                    .also { if (it) Log.i(TAG, "kept task $id was used by the user since; leaving it alone") }
            }
            kept.keys.toSet()
        }
        return all.filter { t ->
            idField.getInt(t) in ids && displayField.getInt(t) == Display.DEFAULT_DISPLAY && isCopy(t, packageName, userId) &&
                visibleField?.getBoolean(t) != true
        }
    }

    /** 把留在主屏后面的那个任务挪回 Huanger 的屏;没有、或挪不了返回 false(调用方照常启动)。 */
    private fun resumeKept(displayId: Int, packageName: String, userId: Int): Boolean {
        val row = runCatching { keptOnMain(packageName, userId).firstOrNull() }.getOrNull() ?: return false
        val id = TASK_INFO.getField("taskId").getInt(row)
        if (!moveRoot(id, displayId)) return false
        // 收尾时没来得及取消隐藏的,挪回来补一次。
        val token = runCatching { TASK_INFO.getField("token").get(row) }.getOrNull()
        if (token != null && !transact { wct -> wctCall(wct, "setHidden", token, false) }) {
            Log.w(TAG, "task $id is still hidden after moving it back to display $displayId")
        }
        synchronized(kept) { kept.remove(id) }
        return true
    }

    /** 冷启动前关掉上次任务留在主屏后面的那份(Huanger 自己留下的,不是用户的状态)。 */
    private fun dropKept(packageName: String, userId: Int) {
        keptOnMain(packageName, userId).forEach { t ->
            val id = TASK_INFO.getField("taskId").getInt(t)
            if (removeTask(id)) synchronized(kept) { kept.remove(id) }
        }
    }

    /** 主屏任务的记录:Agent 动作前开始盯,见 [MainScreenWatch]。第一次用到才建(线程、任务栈监听)。 */
    private val mainWatch by lazy { MainScreenWatch({ taskManager }, ::taskRows) }

    override fun watchMainScreen(windowMs: Int): Int = try {
        mainWatch.watch(windowMs)
    } catch (t: Throwable) {
        Log.e(TAG, "watchMainScreen failed", t)
        -1
    }

    override fun mainArrivals(sinceUptimeMs: Long): Bundle? = try {
        mainWatch.arrivals(sinceUptimeMs)
    } catch (t: Throwable) {
        Log.e(TAG, "mainArrivals failed", t)
        null
    }

    override fun taskSources(taskId: Int): Bundle? = try {
        val (code, out) = sh("dumpsys", "activity", "activities")
        val now = SystemClock.uptimeMillis()
        val pages = if (code == 0) TaskSources.parse(out, taskId) else emptyList()
        if (pages.isEmpty()) null else Bundle().apply {
            putStringArray(TaskSources.KEY_FROM, pages.map { it.launchedFrom }.toTypedArray())
            putLongArray(TaskSources.KEY_AT, pages.map { p -> p.agoMs?.let { now - it } ?: -1L }.toLongArray())
        }
    } catch (t: Throwable) {
        Log.e(TAG, "taskSources failed", t)
        null
    }

    override fun userOfTask(taskId: Int): Int = try {
        task(taskId)?.let { TASK_INFO.getField("userId").getInt(it) } ?: -1
    } catch (t: Throwable) {
        Log.e(TAG, "userOfTask failed", t)
        -1
    }

    /** 所有屏上的任务,换成 [MainScreenLog.Task];页面种类读不到时当作普通 App 的页面。 */
    private fun taskRows(): List<MainScreenLog.Task> {
        val id = TASK_INFO.getField("taskId")
        val display = TASK_INFO.getField("displayId")
        val user = runCatching { TASK_INFO.getField("userId") }.getOrNull()
        val type = runCatching { TASK_INFO.getField("topActivityType") }.getOrNull()
        return allTasks().map { t ->
            val top = TASK_INFO.getField("topActivity").get(t) as? ComponentName
            MainScreenLog.Task(
                taskId = id.getInt(t),
                displayId = display.getInt(t),
                packageName = top?.packageName ?: (TASK_INFO.getField("baseActivity").get(t) as? ComponentName)?.packageName,
                userId = user?.getInt(t) ?: -1,
                topActivity = top?.className,
                standard = type?.getInt(t)?.let { it == ACTIVITY_TYPE_UNDEFINED || it == ACTIVITY_TYPE_STANDARD } ?: true,
            )
        }
    }

    override fun dispatchCheckedInput(request: Bundle, check: ai.xianhuang.agent.shell.IInputDispatchCheck): Bundle {
        if (request.getString("kind") == "probe") return Bundle().apply { putInt("version", 1) }
        val session = InputDispatchSession { check.permitsNextEvent() }
        return InputDispatchSessions.withSession(session) {
            val d = request.getInt("display")
            val value = when (request.getString("kind")) {
                "key" -> if (injectKey(d, request.getInt("key"))) 1 else 2
                "tap" -> if (injectTap(d, request.getInt("x"), request.getInt("y"))) 1 else 2
                "ctrl" -> injectCtrlKey(d, request.getInt("key"))
                "ascii" -> injectAsciiText(d, request.getInt("task"), request.getString("package").orEmpty(), request.getString("text").orEmpty())
                "stroke" -> if (injectStroke(d, request.getIntArray("xs") ?: intArrayOf(), request.getIntArray("ys") ?: intArrayOf(), request.getLongArray("times") ?: longArrayOf())) 1 else 2
                else -> return@withSession Bundle().apply { putString("error", "unsupported_input_kind") }
            }
            Bundle().apply {
                putInt("version", 1)
                putInt("value", if (session.attempted && value != 1) AsciiTextKeys.UNCONFIRMED else value)
                putBoolean("stopped", session.stopped)
                putBoolean("attempted", session.attempted)
            }
        }
    }

    override fun injectKey(displayId: Int, keyCode: Int): Boolean {
        if (!controlledDisplay(displayId)) return false
        // 与 press_key 同一张白名单:即便调用方出错,也不从这里发出音量、电源、Home 之类的整机按键
        if (!PressKeys.isAllowed(keyCode)) {
            Log.w(TAG, "refused key $keyCode")
            return false
        }
        val back = keyCode == KeyEvent.KEYCODE_BACK
        uhid.route(displayId)?.key(keyCode)?.let {
            if (back) Log.i(TAG, KeyChannel.describe(displayId, null, KeyChannel.UHID, it))
            return it
        }
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        val up = KeyEvent.changeAction(down, KeyEvent.ACTION_UP)
        // 逐级实际走到的通道,返回键时记进日志,方便在真机上定位返回键注入失效(移植上游 Mika cd578ebc1)
        var channel = KeyChannel.UNTARGETED
        val shellFallback = { channel = KeyChannel.SHELL; inputKeyevent(displayId, keyCode) }
        // 非定向注入的按键由系统按全局输入焦点投递,不认 event 上的 displayId:焦点在用户主屏时,副屏上的 App 收不到返回键。
        // 解析到副屏顶部任务的 uid 时定向投给它;定向没投出去再退回非定向注入(和旧路径一样),最后才走 shell 命令,
        // 原本就正常的设备上只会更好、不会变差。输入会话中(用户接管时的那条路)保持原样,不改投递方式。
        val uid = if (InputDispatchSessions.current() == null) topTaskUid(displayId) else null
        val ok = if (uid != null) {
            channel = KeyChannel.TARGETED
            injectPairTo(down, up, displayId, uid) { channel = KeyChannel.UNTARGETED; injectPair(down, up, displayId, shellFallback) }
        } else {
            injectPair(down, up, displayId, shellFallback)
        }
        if (back) Log.i(TAG, KeyChannel.describe(displayId, uid, channel, ok) + " state=$keyInjectResult")
        return ok
    }

    /** 最后一级:`input keyevent` 子进程。它同样要 INJECT_EVENTS,被拒时输出里带 SecurityException。 */
    private fun inputKeyevent(displayId: Int, keyCode: Int): Boolean {
        val (code, output) = sh("input", "-d", "$displayId", "keyevent", "$keyCode")
        // 有的版本被拒时退出码仍是 0,先看输出
        if (output.contains("SecurityException") || output.contains("INJECT_EVENTS")) {
            keyInjectResult = KeyInjection.DENIED
            return false
        }
        if (code == 0) keyInjectResult = KeyInjection.OK
        return code == 0
    }

    /** 最近一次按键注入的结果([KeyInjection] 的取值),在 [inject]、[injectTo]、[inputKeyevent] 里记(移植 Mika #1213)。 */
    @Volatile private var keyInjectResult = KeyInjection.UNKNOWN

    /** 还没注入过按键时,查一下助手有没有 INJECT_EVENTS:有的系统关着调试安全开关时 shell 没有它。 */
    override fun keyInjectState(): Int {
        val r = keyInjectResult
        if (r != KeyInjection.UNKNOWN) return r
        val granted = runCatching {
            context.checkPermission(INJECT_EVENTS, Process.myPid(), Process.myUid()) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(true)
        return if (granted) KeyInjection.UNKNOWN else KeyInjection.NOT_GRANTED
    }

    /** 副屏顶部任务的 uid(定向注入的目标);解析不到为 null(退回非定向注入)。 */
    private fun topTaskUid(displayId: Int): Int? = try {
        val task = tasksOn(displayId).firstOrNull()
        val top = task?.let { TASK_INFO.getField("topActivity").get(it) as? ComponentName }
        val userId = task?.let { runCatching { TASK_INFO.getField("userId").getInt(it) }.getOrDefault(myUser) } ?: myUser
        resolveTargetUid(Build.VERSION.SDK_INT, top?.packageName, userId) { pkg, user ->
            val pm = context.packageManager
            pm.javaClass.getMethod("getPackageUidAsUser", String::class.java, Int::class.java, Int::class.java)
                .invoke(pm, pkg, 0, user) as Int
        }
    } catch (t: Throwable) {
        Log.w(TAG, "resolve top task uid on display $displayId failed: ${(t.cause ?: t).javaClass.simpleName}")
        null
    }

    /** 自有虚拟屏上的 Ctrl+A / Ctrl+V,同时发送修饰键按下和抬起;松开修饰键失败不会把已经发出的正文判成未发送。 */
    override fun injectCtrlKey(displayId: Int, keyCode: Int): Int {
        if (!controlledDisplay(displayId)) return AsciiTextKeys.NOT_SENT
        if (keyCode != KeyEvent.KEYCODE_A && keyCode != KeyEvent.KEYCODE_V) {
            Log.w(TAG, "refused ctrl key $keyCode")
            return AsciiTextKeys.NOT_SENT
        }
        uhid.route(displayId)?.let { return it.ctrl(keyCode) }
        val now = SystemClock.uptimeMillis()
        val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        fun event(code: Int, action: Int, modifiers: Int) = KeyEvent(
            now, SystemClock.uptimeMillis(), action, code, 0, modifiers,
            VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD,
        )
        var modifierDown = false
        var keyAttempted = false
        try {
            modifierDown = true
            if (!inject(event(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.ACTION_DOWN, 0), displayId)) return AsciiTextKeys.UNCONFIRMED
            keyAttempted = true
            if (!inject(event(keyCode, KeyEvent.ACTION_DOWN, meta), displayId)) return AsciiTextKeys.UNCONFIRMED
            val up = event(keyCode, KeyEvent.ACTION_UP, meta)
            keyAttempted = false
            return if (inject(up, displayId)) AsciiTextKeys.DISPATCHED else AsciiTextKeys.UNCONFIRMED
        } finally {
            if (keyAttempted) inject(event(keyCode, KeyEvent.ACTION_UP, meta), displayId)
            if (modifierDown) {
                val up = event(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.ACTION_UP, 0)
                if (controlledDisplay(displayId) && !inject(up, displayId)) {
                    Log.w(TAG, "could not release Ctrl on display $displayId")
                }
            }
        }
    }

    @SuppressLint("DiscouragedPrivateApi")
    override fun injectAsciiText(displayId: Int, taskId: Int, packageName: String, text: String): Int {
        if (!controlledDisplay(displayId) || taskId < 0 || !AsciiTextKeys.supports(text)) {
            return AsciiTextKeys.NOT_SENT
        }
        uhid.route(displayId)?.let { devices ->
            // UHID 键盘不能按 uid 定向投递:每个字前都核一次屏上最上面的任务和包名,对不上就停
            fun stillTarget(): Boolean = ownDisplay(displayId) && runCatching {
                val task = tasksOn(displayId).firstOrNull() ?: return@runCatching false
                val top = TASK_INFO.getField("topActivity").get(task) as? ComponentName
                TASK_INFO.getField("taskId").getInt(task) == taskId && top?.packageName == packageName
            }.getOrDefault(false)
            if (!stillTarget()) return AsciiTextKeys.NOT_SENT
            return devices.ascii(text, ::stillTarget)
        }
        val (events, targetUid) = runCatching {
            val task = tasksOn(displayId).firstOrNull() ?: return AsciiTextKeys.NOT_SENT
            val top = TASK_INFO.getField("topActivity").get(task) as? ComponentName
            if (TASK_INFO.getField("taskId").getInt(task) != taskId || top?.packageName != packageName) {
                return AsciiTextKeys.NOT_SENT
            }
            val uid = if (Build.VERSION.SDK_INT >= 33) {
                val user = TASK_INFO.getField("userId").getInt(task)
                val pm = context.packageManager
                (pm.javaClass.getMethod("getPackageUidAsUser", String::class.java, Int::class.java, Int::class.java)
                    .invoke(pm, packageName, 0, user) as Int).takeIf { it >= 0 } ?: return AsciiTextKeys.NOT_SENT
            } else null
            val keys = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray())
                ?.takeIf { it.isNotEmpty() } ?: return AsciiTextKeys.NOT_SENT
            keys to uid
        }.getOrElse { return AsciiTextKeys.NOT_SENT }

        for (event in events) {
            if (!controlledDisplay(displayId) || (targetUid == null && topTaskId(displayId) != taskId)) {
                return AsciiTextKeys.UNCONFIRMED
            }
            event.source = InputDevice.SOURCE_KEYBOARD
            val sent = if (targetUid != null) injectTo(event, displayId, targetUid)
                else inject(event, displayId, waitForFinish = true)
            // A failed dispatch can leave a prefix. Never replay it through another input route.
            if (!sent) {
                if (InputDispatchSessions.current()?.attempted == true && event.action == KeyEvent.ACTION_DOWN) {
                    val up = KeyEvent.changeAction(event, KeyEvent.ACTION_UP)
                    if (targetUid != null) injectTo(up, displayId, targetUid) else inject(up, displayId, waitForFinish = true)
                }
                return AsciiTextKeys.UNCONFIRMED
            }
        }
        return AsciiTextKeys.DISPATCHED
    }

    override fun listUsers(): String? = sh("pm", "list", "users").takeIf { it.first == 0 }?.second

    override fun listPackages(userId: Int): String? =
        sh("pm", "list", "packages", "--user", "$userId").takeIf { it.first == 0 }?.second

    private val appStorage by lazy { ShellAppStorage(context, UserHandle.getUserHandleForUid(allowedUid)) }

    override fun packageStorage(packageName: String): Bundle = appStorage.stats(packageName)

    override fun packageLabel(packageName: String): String? = appStorage.label(packageName)

    override fun isSystemPackage(packageName: String): Boolean = try {
        val flags = context.packageManager.getApplicationInfo(packageName, 0).flags
        flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    override fun injectTap(displayId: Int, x: Int, y: Int): Boolean {
        if (!controlledDisplay(displayId)) return false
        uhid.route(displayId)?.let { return it.stroke(intArrayOf(x, x), intArrayOf(y, y), longArrayOf(0, TAP_MS)) }
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat(), 0)
        val up = MotionEvent.obtain(now, now + TAP_MS, MotionEvent.ACTION_UP, x.toFloat(), y.toFloat(), 0)
        return try {
            down.source = InputDevice.SOURCE_TOUCHSCREEN
            up.source = InputDevice.SOURCE_TOUCHSCREEN
            injectPair(down, up, displayId) { exec("input", "-d", "$displayId", "tap", "$x", "$y") == 0 }
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    /**
     * 一根手指的一笔:按下、按 [times] 逐点移动、在最后一点抬起;每个事件到了它的时刻才注入(事件时间就是那一刻),
     * App 看到的速度就是 Huanger 排好的快慢。只发到 Huanger 自己的屏。按下没注入成功返回 false(调用方改走别的路);
     * 按下之后中途哪个点没注入成功也照样往下走,最后一定补发抬起,不让手指一直按着。
     */
    override fun injectStroke(displayId: Int, xs: IntArray, ys: IntArray, times: LongArray): Boolean {
        if (!controlledDisplay(displayId)) return false
        val n = times.size
        if (n < 2 || n > STROKE_MAX_POINTS || xs.size != n || ys.size != n || times[0] != 0L ||
            times.last() > STROKE_MAX_MS || (1 until n).any { times[it] < times[it - 1] }
        ) return false
        uhid.route(displayId)?.let { return it.stroke(xs, ys, times) }
        val down = SystemClock.uptimeMillis()
        fun event(i: Int, action: Int): MotionEvent {
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { x = xs[i].toFloat(); y = ys[i].toFloat(); pressure = 1f; size = 1f }
            return MotionEvent.obtain(down, down + times[i], action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        }
        fun send(i: Int, action: Int): Boolean {
            val wait = down + times[i] - SystemClock.uptimeMillis()
            if (wait > 0) SystemClock.sleep(wait)
            val e = event(i, action)
            return try { inject(e, displayId) } finally { e.recycle() }
        }
        if (!send(0, MotionEvent.ACTION_DOWN)) {
            if (InputDispatchSessions.current()?.attempted == true) send(0, MotionEvent.ACTION_UP)
            return false
        }
        for (i in 1 until n) {
            if (!send(i, MotionEvent.ACTION_MOVE) && InputDispatchSessions.current()?.stopped == true) {
                send(i, MotionEvent.ACTION_UP)
                return false
            }
        }
        return send(n - 1, MotionEvent.ACTION_UP)
    }

    override fun injectMotion(displayId: Int, action: Int, x: Float, y: Float, downTime: Long, eventTime: Long): Boolean {
        if (!controlledDisplay(displayId)) return false
        // 增量触摸流不和 UHID 笔混用:这块屏走 UHID 时拒绝,调用方改用整笔 injectStroke
        if (uhid.route(displayId) != null) return false
        if (action !in setOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) return false
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f }
        // 用户在接管屏上按下:先让接管屏成为最上层焦点屏,点到的输入框请求键盘时它的窗口已经拿到焦点。
        // 只靠这一下按下让系统自己切焦点时,焦点到窗口前抬手已经到了,键盘请求被丢掉(模拟器实测第一下点不出键盘)
        if (action == MotionEvent.ACTION_DOWN && isTakeoverDisplay(displayId)) focusAndWait(displayId)
        // 设备号用真实触屏的(同 `input tap`):有的系统 App 丢掉设备号为 0 的触摸(荣耀 MagicOS 设置里跳进的手机管家电池页,
        // 0.6.14 S5:小窗里点了没反应,`input -d` 点得动),小窗里亲手点的要和手指点的一样
        val e = MotionEvent.obtain(downTime, eventTime, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, touchDeviceId, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        return try { inject(e, displayId) } finally { e.recycle() }
    }

    /** 真实触屏的设备号(见 [TouchDevice]);第一次用时读,读不到为 0。 */
    private val touchDeviceId: Int by lazy {
        runCatching {
            TouchDevice.pick(InputDevice.getDeviceIds().toList().mapNotNull { id ->
                InputDevice.getDevice(id)?.let { d -> TouchDevice.Candidate(id, d.sources, d.isVirtual) }
            })
        }.getOrDefault(0)
    }

    /**
     * 接管屏还不是焦点所在的屏时:设成焦点屏,等系统认了(焦点任务到了这块屏)再稍等窗口拿到焦点,最多 [FOCUS_WAIT_MS]。
     * 已经是就不等。在触摸线程上,按下之后的移动、抬起排在后面,不会先到。
     */
    private fun focusAndWait(displayId: Int) {
        if (focusedRootDisplay() == displayId) return
        focusDisplay(displayId)
        val deadline = SystemClock.uptimeMillis() + FOCUS_WAIT_MS
        while (SystemClock.uptimeMillis() < deadline && focusedRootDisplay() != displayId) Thread.sleep(20)
        Thread.sleep(WINDOW_FOCUS_SETTLE_MS)
    }

    /** Android 10/11 叫 StackInfo,12 起叫 RootTaskInfo;读不到为 -1。 */
    private fun focusedRootDisplay(): Int = runCatching {
        val method = taskManager.javaClass.methods.firstOrNull { it.name == "getFocusedRootTaskInfo" && it.parameterCount == 0 }
            ?: taskManager.javaClass.getMethod("getFocusedStackInfo")
        val info = method.invoke(taskManager) ?: return -1
        info.javaClass.getField("displayId").getInt(info)
    }.getOrDefault(-1)

    private fun isTakeoverDisplay(displayId: Int): Boolean = synchronized(displays) { takeovers.any { (home, swap) -> swap == displayId && swap != home } }

    /** 让 [displayId] 成为最上层焦点屏;只用在接管屏上(Huanger 平时的屏带 STEAL_TOP_FOCUS_DISABLED,这一调没有作用)。 */
    private fun focusDisplay(displayId: Int): Boolean = runCatching {
        val method = taskManager.javaClass.methods.firstOrNull { it.name == "focusTopTask" && it.parameterCount == 1 }
        if (method != null) method.invoke(taskManager, displayId)
        else {
            val task = topTaskId(displayId)
            if (task < 0) return false
            taskManager.javaClass.getMethod("setFocusedTask", Int::class.java).invoke(taskManager, task)
        }
        val deadline = SystemClock.uptimeMillis() + FOCUS_WAIT_MS
        while (SystemClock.uptimeMillis() < deadline && focusedRootDisplay() != displayId) Thread.sleep(20)
        focusedRootDisplay() == displayId
    }.onFailure { Log.w(TAG, "focus display $displayId failed", it) }.getOrDefault(false)

    /**
     * 让主屏重新成为系统的最上层焦点屏(按键、输入法跟着回到主屏):把主屏最上面能拿焦点的任务设为焦点任务
     * (IActivityTaskManager.focusTopTask)。接管开始、结束时用,见 [beginTakeover]、[endTakeover]。
     */
    override fun focusMainDisplay(): Boolean = focusDisplay(Display.DEFAULT_DISPLAY)

    override fun setImeOnMain(displayId: Int, onMain: Boolean): Boolean {
        if (!ownDisplay(displayId)) return false
        return imePolicy(displayId, if (onMain) IME_POLICY_FALLBACK else IME_POLICY)
    }

    private fun imePolicy(displayId: Int, policy: Int): Boolean = runCatching {
        val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            wm.javaClass.getMethod("setDisplayImePolicy", Int::class.java, Int::class.java).invoke(wm, displayId, policy)
        } else {
            wm.javaClass.getMethod("setShouldShowIme", Int::class.java, Boolean::class.java)
                .invoke(wm, displayId, policy == IME_POLICY)
        }
        true
    }.onFailure { Log.w(TAG, "IME policy($displayId, $policy) failed", it) }.getOrDefault(false)

    private inline fun injectPair(down: InputEvent, up: InputEvent, displayId: Int, fallback: () -> Boolean): Boolean =
        if (InputDispatchSessions.current() != null) {
            val sent = inject(down, displayId)
            // Release is cleanup even if DOWN delivery is uncertain.
            inject(up, displayId)
            sent
        } else sendPair({ inject(down, displayId) }, { inject(up, displayId) }, fallback)

    /**
     * 同 [injectPair],但定向投给 [targetUid] 拥有的焦点窗口,不经过全局输入焦点。按下没投出去时走 [fallback]
     * (非定向注入,再不行 shell 命令);按下已送达就只补抬起,不会多按一次。
     */
    private inline fun injectPairTo(down: InputEvent, up: InputEvent, displayId: Int, targetUid: Int, fallback: () -> Boolean): Boolean =
        sendPair({ injectTo(down, displayId, targetUid) }, { injectTo(up, displayId, targetUid) }, fallback)

    /**
     * `appops set <pkg> PLAY_AUDIO deny`;首次静音时记下原模式(同时落文件),取消静音时恢复。
     * 用 deny 而不是 ignore:ignore 只把声音压掉,App 仍「在播」、仍持有音频焦点,会打断或压低用户正在听的音乐/视频;
     * deny 让它的音频起不来,也就不抢焦点。原来没设置过的恢复成 allow,不写 default(见 [AudioMuteLedger.restoreMode]);
     * 已记过原值的包再静音不重读,旧版本静音时设成的 ignore 不会被当成原值(见 [AudioMuteLedger.MUTED_MODE])。
     * 命令失败返回 false,且不记录原模式(读不到原值就不改)。作用在 Huanger 所在的用户上(本来那份)。
     */
    override fun setAudioMuted(packageName: String, muted: Boolean): Boolean = audioMuted(packageName, null, muted)

    /** 同 [setAudioMuted],作用在 [userId] 那份用户里的那份(分身、工作资料);记录按 [AppAudioKey] 分开记。 */
    override fun setAudioMutedInUser(packageName: String, userId: Int, muted: Boolean): Boolean {
        if (userId == myUser) return audioMuted(packageName, null, muted)
        return audioMuted(packageName, otherUser(userId) ?: return false, muted)
    }

    private fun audioMuted(packageName: String, user: Int?, muted: Boolean): Boolean = synchronized(this.muted) {
        val key = AppAudioKey.of(packageName, user)
        if (muted) {
            val fresh = !this.muted.contains(key)
            if (fresh) {
                val (code, out) = appops("get", packageName, user)
                if (code != 0) return false
                this.muted.put(key, parsePlayAudioMode(out))
            }
            val ok = appops("set", packageName, user, AudioMuteLedger.MUTED_MODE).first == 0
            if (ok) muteFocus(key, packageName, user)
            // 设不上(ColorOS 16 上 shell 没有 MANAGE_APP_OPS_MODES):什么也没改,刚记的原值撤掉,免得每次启动都去恢复
            else if (fresh) this.muted.remove(key)
            ok
        } else {
            val ok = appops("set", packageName, user, AudioMuteLedger.restoreMode(this.muted[key])).first == 0
            if (ok) this.muted.remove(key)
            restoreFocus(key, packageName, user)
            ok
        }
    }

    /**
     * 不让被静音的 App 抢音频焦点(打断用户在主屏听的音乐),见 [AudioMuteLedger.FOCUS_OP]。尽力而为:
     * 读不到原值就不改;设不上不影响静音本身的结果(声音照样没有,只是可能还会打断别人)。调用方持有 [muted] 的锁。
     */
    private fun muteFocus(key: String, packageName: String, user: Int?) {
        val ok = AudioFocusMute.mute(focusMuted, key) { mode -> appops(if (mode == null) "get" else "set", packageName, user, mode, AudioMuteLedger.FOCUS_OP) }
        if (!ok) Log.w(TAG, "audio focus mute failed for $key")
    }

    /** 把 [muteFocus] 改过的还原;没改过的不碰。失败的留在记录里,下次启动 [recoverMuted] 再试。调用方持有 [muted] 的锁。 */
    private fun restoreFocus(key: String, packageName: String, user: Int?) {
        AudioFocusMute.restore(focusMuted, key) { mode -> appops(if (mode == null) "get" else "set", packageName, user, mode, AudioMuteLedger.FOCUS_OP) }
    }

    /** 启动时把上次没来得及恢复的包还原(只动记录里的)。 */
    fun recoverMuted() {
        synchronized(muted) {
            muted.restoreAll(::writeRecorded)
            focusMuted.restoreAll { key, mode -> writeRecorded(key, mode, AudioMuteLedger.FOCUS_OP) }
        }
    }

    /** 按记录的键写回一项;键不合格式的当作已处理,免得一直留着。 */
    private fun writeRecorded(key: String, mode: String): Boolean = writeRecorded(key, mode, AudioMuteLedger.PLAY_OP)

    private fun writeRecorded(key: String, mode: String, op: String): Boolean {
        val (pkg, user) = AppAudioKey.parse(key) ?: return true
        return appops("set", pkg, user, mode, op).first == 0
    }

    /** [user] 为空是 Huanger 所在的用户。[op] 缺省 PLAY_AUDIO。 */
    private fun appops(verb: String, packageName: String, user: Int?, mode: String? = null, op: String = AudioMuteLedger.PLAY_OP): Pair<Int, String> {
        val u = (user ?: myUser).toString()
        return if (mode == null) sh("appops", verb, "--user", u, packageName, op)
        else sh("appops", verb, "--user", u, packageName, op, mode)
    }

    /** 别的用户编号原样给出;就是 Huanger 所在的用户时为 null(按本来那份处理);不合法时也为 null,调用方据此拒绝。 */
    private fun otherUser(userId: Int): Int? = userId.takeIf { it >= 0 && it != myUser }

    override fun getAudioMode(packageName: String): String? = audioMode(packageName, null)

    override fun getAudioModeInUser(packageName: String, userId: Int): String? {
        if (userId == myUser) return audioMode(packageName, null)
        return audioMode(packageName, otherUser(userId) ?: return null)
    }

    private fun audioMode(packageName: String, user: Int?): String? {
        val (code, out) = appops("get", packageName, user)
        return if (code == 0) parsePlayAudioMode(out) else null
    }

    /** "default"(没设置过)按 allow 写,理由同 [AudioMuteLedger.restoreMode]。 */
    override fun setAudioMode(packageName: String, mode: String): Boolean = audioMode(packageName, null, mode)

    override fun setAudioModeInUser(packageName: String, userId: Int, mode: String): Boolean {
        if (userId == myUser) return audioMode(packageName, null, mode)
        return audioMode(packageName, otherUser(userId) ?: return false, mode)
    }

    private fun audioMode(packageName: String, user: Int?, mode: String): Boolean {
        if (!MODE_RE.matches(mode)) return false
        val ok = appops("set", packageName, user, AudioMuteLedger.restoreMode(mode)).first == 0
        if (ok) synchronized(muted) {
            val key = AppAudioKey.of(packageName, user)
            muted.remove(key)
            restoreFocus(key, packageName, user)
        }
        return ok
    }

    /**
     * 该包([userId] 那份用户里的)在主屏上有看得见的任务:用户正在主屏用它。静音按包作用,这时静了它用户手上的也没声了,
     * Huanger 据此不去静它。看不清主屏时按「在用」答,宁可不静也不把用户正在用的静了。
     */
    override fun visibleOnMainScreen(packageName: String, userId: Int): Boolean =
        try {
            inUseOnMainScreen(packageName, userId)
        } catch (t: Throwable) {
            Log.e(TAG, "cannot inspect main-screen tasks", t)
            true
        }

    /**
     * 只有读得到用户原来的剪贴板才动它:读不到就分不清「原来是空的」和「有内容但看不到」,
     * 覆盖了就还原不回去,这时返回 [CLIP_UNREADABLE],剪贴板保持原样。
     */
    override fun setClipText(text: String): Int = synchronized(clipLock) {
        try {
            // 上次还原因读不到而没完成时,先再还原一次;仍读不到就不能覆盖此刻可能属于用户的新内容。
            if (clipSaved && !restoreClip()) return CLIP_UNREADABLE
            if (!clipSaved) {
                if (!canReadClipboard()) return CLIP_UNREADABLE
                val prior = clipboard.primaryClip
                // 读到空不一定是空:系统可能悄悄拦下了读取,这时有无、描述还会说有内容
                when (ShellClip.read(prior != null, clipboard.hasPrimaryClip(), clipboard.primaryClipDescription != null)) {
                    ShellClip.Read.Unreadable -> {
                        Log.i(TAG, "setClipText: clip present but unreadable, not replacing")
                        return CLIP_UNREADABLE
                    }
                    ShellClip.Read.Empty -> Log.i(TAG, "setClipText: user clipboard was empty")
                    ShellClip.Read.Has -> Log.i(TAG, "setClipText: user clipboard saved")
                }
                savedClip = prior
                clipSaved = true
            }
            val clip = ClipData.newPlainText(CLIP_LABEL, text)
            suppressOverlay(clip)
            markSensitive(clip)
            clipboard.setPrimaryClip(clip)
            ourText = text
            // Android can silently decline the write. Never paste a clipboard we didn't set.
            if (nowState(text) == ShellClip.Now.Ours) CLIP_SET else CLIP_FAILED
        } catch (t: Throwable) {
            Log.w(TAG, "setClipText failed", t)
            CLIP_FAILED
        }
    }

    override fun restoreClip(): Boolean = synchronized(clipLock) {
        if (!clipSaved) return true
        val finished = runCatching {
            val prior = savedClip
            val now = nowState(ourText)
            val action = ShellClip.restore(prior == null, now)
            Log.i(TAG, "restoreClip: now=$now action=$action")
            when (action) {
                ShellClip.Restore.PutBack -> clipboard.setPrimaryClip(suppressOverlay(prior!!))
                ShellClip.Restore.Clear -> clipboard.clearPrimaryClip()
                ShellClip.Restore.Leave -> Unit
            }
            // 写入也可能被系统悄悄拒绝:再读一次,仍是 Huanger 的或此刻读不到都保留记录,下次继续尝试。
            // 用户已经复制了别的内容时保留用户的新内容,留底可以清掉。
            val after = nowState(ourText)
            after != ShellClip.Now.Ours && after != ShellClip.Now.Unreadable
        }.onFailure { Log.w(TAG, "restoreClip failed", it) }.getOrDefault(false)
        if (finished) {
            savedClip = null
            clipSaved = false
            ourText = null
        }
        finished
    }

    override fun savedClipText(): String? = synchronized(clipLock) {
        if (!clipSaved) return null
        runCatching { savedClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString() }.getOrNull().orEmpty()
    }

    override fun restoreClipText(original: String, ours: String): Boolean = synchronized(clipLock) {
        runCatching {
            val now = nowState(ours)
            val action = ShellClip.restore(original.isEmpty(), now)
            Log.i(TAG, "restoreClipText: now=$now action=$action")
            when (action) {
                ShellClip.Restore.PutBack -> clipboard.setPrimaryClip(suppressOverlay(ClipData.newPlainText("", original)))
                ShellClip.Restore.Clear -> clipboard.clearPrimaryClip()
                ShellClip.Restore.Leave -> Unit
            }
            val after = nowState(ours)
            after != ShellClip.Now.Ours && after != ShellClip.Now.Unreadable
        }.onFailure { Log.w(TAG, "restoreClipText failed", it) }.getOrDefault(false)
    }

    /** 剪贴板此刻是不是 Huanger 放进去的 [ours];读不到(有内容但取不到)时不当成空的。 */
    private fun nowState(ours: String?): ShellClip.Now {
        val now = clipboard.primaryClip
        return when (ShellClip.read(now != null, clipboard.hasPrimaryClip(), clipboard.primaryClipDescription != null)) {
            ShellClip.Read.Empty -> ShellClip.Now.Empty
            ShellClip.Read.Unreadable -> ShellClip.Now.Unreadable
            ShellClip.Read.Has -> {
                val ourClip = now!!.description.label == CLIP_LABEL && now.itemCount == 1 && ours != null &&
                    now.getItemAt(0).text?.toString() == ours
                if (ourClip) ShellClip.Now.Ours else ShellClip.Now.Other
            }
        }
    }

    /** shell 要有后台读剪贴板的权限、且读剪贴板的权限操作没被关掉,才算读得到。 */
    private fun canReadClipboard(): Boolean = runCatching {
        val granted = context.checkPermission(READ_CLIPBOARD_IN_BACKGROUND, Process.myPid(), Process.myUid()) ==
            PackageManager.PERMISSION_GRANTED
        val ops = context.getSystemService(AppOpsManager::class.java)
        granted && ops.unsafeCheckOpNoThrow(OPSTR_READ_CLIPBOARD, Process.myUid(), ShellContext.SHELL_PACKAGE) ==
            AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    private fun suppressOverlay(clip: ClipData): ClipData {
        val extras = clip.description.extras?.let { PersistableBundle(it) } ?: PersistableBundle()
        extras.putBoolean(EXTRA_SUPPRESS_CLIPBOARD_OVERLAY, true)
        clip.description.extras = extras
        return clip
    }

    /**
     * Huanger 粘贴的内容(可能是地址、手机号等)标成敏感:系统和输入法的剪贴板预览、历史不显示原文。
     * 只标 Huanger 自己放进去的,还原用户的剪贴板时保持原样。
     */
    private fun markSensitive(clip: ClipData): ClipData {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return clip
        val extras = clip.description.extras?.let { PersistableBundle(it) } ?: PersistableBundle()
        extras.putBoolean(EXTRA_IS_SENSITIVE, true)
        clip.description.extras = extras
        return clip
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        // 内置助手的进程不跟着 Huanger 结束,Binder 也可能被别人拿到:只有 Huanger 能调用接口方法
        if (code in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION &&
            Binder.getCallingUid() != allowedUid
        ) {
            throw SecurityException("caller ${Binder.getCallingUid()} is not allowed")
        }
        try {
            return super.onTransact(code, data, reply, flags)
        } finally {
            returnedCallPipes.get()?.let { pipes ->
                returnedCallPipes.remove()
                pipes.forEach { runCatching { it.close() } }
            }
        }
    }

    /** 通话音频要用助手自己的身份(shell)开录音和播放,不带调用方身份。 */
    private inline fun <T> asCallAudioShell(block: () -> T): T {
        val identity = Binder.clearCallingIdentity()
        return try { block() } finally { Binder.restoreCallingIdentity(identity) }
    }

    override fun probeCallAudio(mode: Int): Bundle = asCallAudioShell { callAudio.probe(mode) }

    @Suppress("DEPRECATION")
    override fun openCallAudio(mode: Int, owner: IBinder): Bundle = asCallAudioShell {
        callAudio.open(mode, owner).also { result ->
            if (result.getBoolean("ready")) {
                val down = result.getParcelable<android.os.ParcelFileDescriptor>("downlink")
                val up = result.getParcelable<android.os.ParcelFileDescriptor>("uplink")
                returnedCallPipes.set(listOfNotNull(down, up))
            }
        }
    }

    override fun stopCallAudio(owner: IBinder) = asCallAudioShell { callAudio.stop(owner) }

    override fun flushCallAudio(owner: IBinder): Boolean = asCallAudioShell { callAudio.flush(owner) }

    override fun callAudioStats(owner: IBinder): Bundle = asCallAudioShell { callAudio.stats(owner) }

    override fun identity(): IntArray = intArrayOf(Process.myUid(), Process.myPid())

    override fun runSystemCommand(displayId: Int, command: String): Bundle {
        if (!controlledDisplay(displayId)) return commandResult(-1, "No task display is active.")
        return exec(command, displayId)
    }

    override fun runCommand(command: String): Bundle = exec(command, null)

    /** 助手进程看 Huanger 交来的心愿(见 [setRestoreWish]);Huanger 死后据此决定要不要把它拉起来。 */
    @Volatile var onRestoreWish: ((Int) -> Unit)? = null

    override fun setRestoreWish(flags: Int) {
        onRestoreWish?.invoke(flags)
    }

    private val deviceUnlock by lazy { DeviceUnlockInput(context,
        inject = { inject(it, Display.DEFAULT_DISPLAY, waitForFinish = true) },
        injectTo = { event, uid -> injectTo(event, Display.DEFAULT_DISPLAY, uid) },
        command = { exec(*it.toTypedArray()) == 0 }) }

    override fun wakeDevice(): Boolean = deviceUnlock.wake()
    override fun dismissDeviceKeyguard(): Boolean = deviceUnlock.dismiss()
    override fun enterDeviceCredential(kind: Int, credential: ByteArray): Boolean = deviceUnlock.enter(kind, credential)

    private fun commandResult(code: Int, output: String) = Bundle().apply { putInt("exitCode", code); putString("output", output) }

    /** 以 shell 身份跑 `sh -c`,合并输出,限时限长;[displayId] 不为空时放进 HUANGER_DISPLAY_ID。 */
    private fun exec(command: String, displayId: Int?): Bundle {
        fun result(code: Int, output: String) = commandResult(code, output)
        if (command.isBlank() || command.length > 4_000) return result(-1, "Invalid command length.")
        val process = try {
            ProcessBuilder("/system/bin/sh", "-c", command).redirectErrorStream(true)
                .apply { if (displayId != null) environment()["HUANGER_DISPLAY_ID"] = displayId.toString() }.start()
        } catch (t: Throwable) {
            return result(-1, t.message ?: "Command could not start.")
        }
        val (code, output) = collectCommandOutput(process, COMMAND_OUTPUT_MAX, CMD_TIMEOUT_S, READER_JOIN_MS)
        return result(code, output)
    }

    override fun openDevtoolsSocket(name: String): ParcelFileDescriptor? {
        val pid = DevtoolsSocket.pidOf(name) ?: return null
        // 只连 Huanger 自己进程的调试套接字:别的 App 的网页不经这里
        val uid = runCatching { DevtoolsSocket.procUid(File("/proc/$pid/status").readText()) }.getOrNull()
        if (uid != allowedUid) {
            Log.w(TAG, "devtools socket refused: pid $pid is not Huanger's (uid $uid)")
            return null
        }
        val socket = LocalSocket()
        return try {
            socket.connect(LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT))
            ParcelFileDescriptor.dup(socket.fileDescriptor)
        } catch (e: Exception) {
            Log.w(TAG, "devtools socket $name: ${e.message}")
            null
        } finally {
            // 交出去的是复制的 fd,这一份关掉
            runCatching { socket.close() }
        }
    }

    override fun releaseAll() {
        synchronized(launchLock) { foregroundOwner?.let(::endForegroundControl) }
        asCallAudioShell { callAudio.stopAll() }
        restoreClip()
        synchronized(muted) { muted.packages() }.forEach { key ->
            AppAudioKey.parse(key)?.let { (pkg, user) -> audioMuted(pkg, user, false) } ?: synchronized(muted) { muted.remove(key) }
        }
        synchronized(muted) { focusMuted.restoreAll { key, mode -> writeRecorded(key, mode, AudioMuteLedger.FOCUS_OP) } }
        awake.stopAll()
        uhid.closeAll()
        configTouch.closeAll()
        val swapping = synchronized(displays) { ownSurfaceSwaps.clear(); takeovers.isNotEmpty().also { takeovers.clear() } }
        if (swapping) focusMainDisplay()
        val (all, watch) = synchronized(displays) {
            specs.clear()
            displays.entries.map { it.key to it.value }.also { displays.clear() } to orientationWatch.also { orientationWatch = null }
        }
        watch?.close()
        requestedOrientations.clear()
        all.forEach { (id, vd) ->
            val currentRotation = runCatching { vd.display.rotation }.getOrDefault(Surface.ROTATION_0)
            orientationController.onDisplayReleased(id, currentRotation)
            vd.release()
        }
        orientationController.clearAll()
    }

    override fun destroy() {
        releaseAll()
        exitProcess(0)
    }

    /**
     * 只设置刚建好的 Huanger 屏,不改主屏。有的系统会把新建的外接/虚拟屏默认设成 freeform,
     * App 因此缩成小窗,无障碍坐标还会受窗口缩放影响。建屏后、启动任何页面前明确使用全屏模式,
     * 后续的 App 启动、页面跳转和从主屏挪回来的任务都沿用这块屏的策略。
     */
    @SuppressLint("PrivateApi")
    private fun setFullscreenWindowingMode(displayId: Int) {
        runCatching {
            val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
            // WindowConfiguration.WINDOWING_MODE_FULLSCREEN = 1 (隐藏常量)
            wm.javaClass.getMethod("setWindowingMode", Int::class.java, Int::class.java).invoke(wm, displayId, 1)
        }.onFailure {
            Log.w(TAG, "setWindowingMode failed, falling back to wm", it)
            if (exec("wm", "set-display-windowing-mode", "-d", "$displayId", "1") != 0) {
                Log.w(TAG, "could not set fullscreen windowing mode on display $displayId")
            }
        }
    }

    /** 输入法只在副屏显示,不弹到用户的主屏。 */
    private fun setImePolicy(displayId: Int) {
        imePolicy(displayId, IME_POLICY)
    }

    @SuppressLint("PrivateApi")
    private fun inject(event: InputEvent, displayId: Int, waitForFinish: Boolean = false): Boolean = try {
        event.javaClass.getMethod("setDisplayId", Int::class.java).invoke(event, displayId)
        val manager = inputManager()
        val method = manager.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java)
        val release = (event is KeyEvent && event.action == KeyEvent.ACTION_UP) ||
            (event is MotionEvent && event.actionMasked in setOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL))
        val token = if (event is KeyEvent) event.keyCode else -1
        val opening = event is KeyEvent && event.action == KeyEvent.ACTION_DOWN ||
            event is MotionEvent && event.actionMasked == MotionEvent.ACTION_DOWN
        if (InputDispatchSessions.current()?.beforeSend(release, token, opening) == false) false
        else (method.invoke(manager, event, injectMode(event is KeyEvent, waitForFinish)) as Boolean)
            .also { if (it && event is KeyEvent) keyInjectResult = KeyInjection.OK }
    } catch (t: Throwable) {
        Log.w(TAG, "injectInputEvent failed", t)
        if ((t.cause ?: t) is SecurityException) uhid.noteInjectDenied()
        // 按键被系统以缺权限拒绝:记下给晃儿报原因。别的失败(焦点不对、事件无效)不改记录
        if (event is KeyEvent && deniedByPermission(t)) keyInjectResult = KeyInjection.DENIED
        false
    }

    override fun setUhidInput(on: Boolean): Int {
        if (!on) {
            uhid.setEnabled(false)
            return UHID_OFF
        }
        val reason = UhidDisplayDevices.availability(Build.VERSION.SDK_INT, Process.myUid())
        if (reason != null) {
            uhid.setEnabled(false)
            Log.i(TAG, "UHID input unavailable: $reason")
            return when (reason) {
                UhidDisplayDevices.REASON_SDK -> UHID_UNAVAILABLE_SDK
                UhidDisplayDevices.REASON_IDENTITY -> UHID_UNAVAILABLE_IDENTITY
                UhidDisplayDevices.REASON_MISSING -> UHID_UNAVAILABLE_MISSING
                else -> UHID_UNAVAILABLE_DENIED
            }
        }
        uhid.setEnabled(true)
        return UHID_ON
    }

    override fun uhidInputState(): Bundle = Bundle().apply {
        putBoolean("enabled", uhid.enabled)
        putBoolean("injectDenied", uhid.injectDenied)
        putIntArray("displays", uhid.activeDisplays().toIntArray())
        putIntArray("configTouch", configTouch.displays().toIntArray())
    }

    /**
     * 只给晃儿自己建的可信、独立焦点、不抢主屏焦点的副屏。建屏时的 VIRTUAL_DISPLAY_FLAG_* 和读回的 Display.FLAG_* 位号不同,
     * 两边都核:建屏标志里要有这三项,系统读回的标志里也要有。
     */
    @SuppressLint("PrivateApi")
    private fun uhidEligible(displayId: Int): Boolean {
        if (displayId <= Display.DEFAULT_DISPLAY) return false
        val spec = synchronized(displays) { if (displayId in displays) specs[displayId] else null } ?: return false
        val wanted = FLAG_TRUSTED or FLAG_OWN_FOCUS or FLAG_STEAL_TOP_FOCUS_DISABLED
        if (spec.flags and wanted != wanted) return false
        return runCatching {
            val display = displayManager.getDisplay(displayId) ?: return false
            fun bit(name: String, fallback: Int) = runCatching { Display::class.java.getField(name).getInt(null) }.getOrDefault(fallback)
            UhidInputRouter.readBackEligible(
                displayId, display.flags,
                bit("FLAG_TRUSTED", 1 shl 7), bit("FLAG_OWN_FOCUS", 1 shl 11), bit("FLAG_STEAL_TOP_FOCUS_DISABLED", 1 shl 14),
            )
        }.getOrDefault(false)
    }

    /** 往刚建好、还没有窗口的屏上发一对 KEYCODE_UNKNOWN,只看系统是不是以 SecurityException 拒绝注入(小米拦 INJECT_EVENTS)。 */
    @SuppressLint("PrivateApi")
    private fun injectDeniedOn(displayId: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_UNKNOWN, 0, 0, VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        return try {
            val manager = inputManager()
            val method = manager.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java)
            for (event in listOf(down, KeyEvent.changeAction(down, KeyEvent.ACTION_UP))) {
                event.javaClass.getMethod("setDisplayId", Int::class.java).invoke(event, displayId)
                method.invoke(manager, event, INJECT_MODE_ASYNC)
            }
            false
        } catch (t: Throwable) {
            (t.cause ?: t) is SecurityException
        }
    }

    /**
     * 只投给 [targetUid] 拥有的焦点窗口,等处理完再返回;焦点不在它那里时系统拒绝,事件不会落到别的窗口。
     * 用安卓 13 起的隐藏重载 `injectInputEvent(event, mode, targetUid)`,没有这个重载时不注入。
     * 失败只记异常类型:被拒的原因里不含按键,但这条路径输入的是锁屏凭据,不留多余信息。
     */
    @SuppressLint("PrivateApi")
    private fun injectTo(event: InputEvent, displayId: Int, targetUid: Int): Boolean = try {
        event.javaClass.getMethod("setDisplayId", Int::class.java).invoke(event, displayId)
        val manager = inputManager()
        val method = manager.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java, Int::class.java)
        val release = event is KeyEvent && event.action == KeyEvent.ACTION_UP
        val token = if (event is KeyEvent) event.keyCode else -1
        val opening = event is KeyEvent && event.action == KeyEvent.ACTION_DOWN
        if (InputDispatchSessions.current()?.beforeSend(release, token, opening) == false) false
        else (method.invoke(manager, event, INJECT_MODE_WAIT_FOR_FINISH, targetUid) as Boolean)
            .also { if (it && event is KeyEvent) keyInjectResult = KeyInjection.OK }
    } catch (t: Throwable) {
        Log.w(TAG, "targeted injectInputEvent failed: ${(t.cause ?: t).javaClass.simpleName}")
        if (event is KeyEvent && deniedByPermission(t)) keyInjectResult = KeyInjection.DENIED
        false
    }

    /** API 34 起注入入口在 InputManagerGlobal,更早在 InputManager。 */
    @SuppressLint("PrivateApi")
    private fun inputManager(): Any = runCatching {
        Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null)
    }.getOrNull() ?: Class.forName("android.hardware.input.InputManager").getMethod("getInstance").invoke(null)!!

    private fun exec(vararg cmd: String): Int = sh(*cmd).first

    /**
     * 跑一条 shell 命令,返回 (退出码, 输出);超时返回 -1。
     * 输出在单独线程里读,卡住的命令不会把 binder 线程永远堵住。
     */
    /**
     * `dumpsys input_method` 里系统那一段(mCurClient、mInputShown 都在这)。整份要连输入法自己的 dump 一起出,
     * Gboard 那段近 1MB、一次 0.3 秒以上;兜底轮询时读到它那段就停。
     */
    private fun imeDump(): String {
        val p = runCatching { ProcessBuilder("dumpsys", "input_method").redirectErrorStream(true).start() }.getOrNull() ?: return ""
        val out = StringBuilder()
        val reader = Thread {
            runCatching {
                p.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (line.startsWith("Input method service state")) break
                        out.append(line).append('\n')
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        reader.join(CMD_TIMEOUT_S * 1000L)
        p.destroy()
        return out.toString()
    }

    private fun sh(vararg cmd: String): Pair<Int, String> {
        val p = try {
            ProcessBuilder(*cmd).redirectErrorStream(true).start()
        } catch (t: Throwable) {
            Log.w(TAG, "exec ${cmd.joinToString(" ")} failed", t)
            return -1 to ""
        }
        val output = AtomicReference("")
        val reader = Thread { output.set(runCatching { p.inputStream.bufferedReader().readText() }.getOrDefault("")) }
            .apply { isDaemon = true; start() }
        if (!p.waitFor(CMD_TIMEOUT_S, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            Log.w(TAG, "exec ${cmd.joinToString(" ")} timed out")
            return -1 to ""
        }
        reader.join(READER_JOIN_MS)
        return p.exitValue() to output.get()
    }

    companion object {
        private const val TAG = "HuangerShell"
        internal const val INJECT_EVENTS = "android.permission.INJECT_EVENTS"

        /** 注入被系统以缺权限拒绝:反射调用时 SecurityException 包在 InvocationTargetException 里,顺着 cause 找。 */
        internal fun deniedByPermission(t: Throwable): Boolean = generateSequence(t) { it.cause }.any { it is SecurityException }
        private const val MAX_TASKS = 100
        /** WindowConfiguration.WINDOWING_MODE_PINNED(隐藏常量):画中画。 */
        private const val WINDOWING_MODE_PINNED = 2
        private const val TAP_MS = 50L
        // injectStroke 一笔的上限:点数、从按下到抬起的毫秒数
        private const val STROKE_MAX_POINTS = 1_024
        private const val STROKE_MAX_MS = 10_000L
        private const val CMD_TIMEOUT_S = 10L
        private const val COMMAND_OUTPUT_MAX = 64 * 1024
        private const val READER_JOIN_MS = 1_000L
        private val MODE_RE = Regex("[a-z_]+")
        private const val PER_USER_RANGE = 100_000

        const val START_OK = 0
        const val START_IN_USE_ON_MAIN = 1
        const val START_NOT_FOUND = 2
        const val START_ERROR = 3
        /** 冷启动被改成了普通启动:App 在 Huanger 的屏以外还有任务。 */
        const val START_OK_COLD_IGNORED = 4
        /** startView:没有 App 能打开这个链接。 */
        const val START_UNRESOLVED = 5
        /** startView:链接不允许打开(见 [ShellLinks])。 */
        const val START_INVALID_LINK = 6
        /** 这个 App 正在 Huanger 的另一块屏上给别的任务用。 */
        const val START_IN_USE_BY_OTHER = 7
        /** startAppInUser:那份用户不在能用之列(见 [AppCopies])。 */
        const val START_USER_NOT_ALLOWED = 8

        // appCopyUsers 的 Bundle
        const val KEY_COPY_USERS = "users"
        const val KEY_COPY_SUMMARY = "summary"
        // UserProperties.PROFILE_API_VISIBILITY_HIDDEN
        private const val PROFILE_API_VISIBILITY_HIDDEN = 1

        // setClipText 的结果
        const val CLIP_SET = 0
        const val CLIP_UNREADABLE = 1
        const val CLIP_FAILED = 2
        private const val CLIP_LABEL = "Huanger"
        // AppOpsManager 里这个名字是隐藏的
        private const val OPSTR_READ_CLIPBOARD = "android:read_clipboard"
        private const val READ_CLIPBOARD_IN_BACKGROUND = "android.permission.READ_CLIPBOARD_IN_BACKGROUND"

        private val TASK_INFO: Class<*> by lazy { Class.forName("android.app.TaskInfo") }
        private val WCT: Class<*> by lazy { Class.forName("android.window.WindowContainerTransaction") }
        private const val INJECT_MODE_ASYNC = 0 // InputManager.INJECT_INPUT_EVENT_MODE_ASYNC
        private const val INJECT_MODE_WAIT_FOR_RESULT = 1 // InputManager.INJECT_INPUT_EVENT_MODE_WAIT_FOR_RESULT
        private const val INJECT_MODE_WAIT_FOR_FINISH = 2 // InputManager.INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH
        private const val VIRTUAL_KEYBOARD = -1 // KeyCharacterMap.VIRTUAL_KEYBOARD
        // setUhidInput 的返回值;0 留给没有这个方法的旧助手(未处理的事务读回 0)
        const val UHID_ON = 1
        const val UHID_OFF = 2
        const val UHID_UNAVAILABLE_SDK = 3
        const val UHID_UNAVAILABLE_IDENTITY = 4
        const val UHID_UNAVAILABLE_MISSING = 5
        const val UHID_UNAVAILABLE_DENIED = 6
        private const val USER_CURRENT = -2 // UserHandle.USER_CURRENT
        // WindowConfiguration.ACTIVITY_TYPE_*:桌面、最近任务、助理等是别的种类
        private const val ACTIVITY_TYPE_UNDEFINED = 0
        private const val ACTIVITY_TYPE_STANDARD = 1

        // DisplayManager.VIRTUAL_DISPLAY_FLAG_*(部分为隐藏常量)
        private const val FLAG_PUBLIC = 1 shl 0
        private const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
        private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        private const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val FLAG_TRUSTED = 1 shl 10
        private const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
        private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
        private const val FLAG_TOUCH_FEEDBACK_DISABLED = 1 shl 13
        private const val FLAG_OWN_FOCUS = 1 shl 14
        private const val FLAG_STEAL_TOP_FOCUS_DISABLED = 1 shl 16

        /**
         * 建虚拟屏用的标志。[trusted] 为 false 时去掉依赖可信屏的那几项:有的系统里 shell 没有
         * ADD_TRUSTED_DISPLAY,带上 TRUSTED 会被系统以 SecurityException 拒绝;OWN_DISPLAY_GROUP、ALWAYS_UNLOCKED
         * 和 OWN_FOCUS/STEAL_TOP_FOCUS_DISABLED 同样只对可信屏可用。其余几项与可信与否无关,照旧。
         */
        /**
         * 接管时要不要另建接管屏:带 STEAL_TOP_FOCUS_DISABLED 的屏成不了最上层焦点屏,点输入框弹不出输入法;
         * 不带的(安卓 14 以前、不可信屏)本来就能拿焦点,只改输入法策略。
         */
        internal fun needsTakeoverDisplay(flags: Int): Boolean = flags and FLAG_STEAL_TOP_FOCUS_DISABLED != 0

        internal fun displayFlags(sdk: Int, trusted: Boolean, takesTopFocus: Boolean = false): Int {
            var flags = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or
                FLAG_ROTATES_WITH_CONTENT or FLAG_DESTROY_CONTENT_ON_REMOVAL
            if (sdk >= Build.VERSION_CODES.TIRAMISU) {
                flags = flags or FLAG_TOUCH_FEEDBACK_DISABLED
                if (trusted) flags = flags or FLAG_TRUSTED or FLAG_OWN_DISPLAY_GROUP or FLAG_ALWAYS_UNLOCKED
            }
            // 只有 OWN_FOCUS 时,虚拟屏上启动 App 或 App 自己开新页面都会让它成为「最上层焦点屏」,
            // 主屏的焦点窗口随之清空;STEAL_TOP_FOCUS_DISABLED(需同时有 OWN_FOCUS、TRUSTED)让它不抢主屏的焦点
            // [takesTopFocus](用户接管时的接管屏,见 beginTakeover)不带 STEAL_TOP_FOCUS_DISABLED:输入法只服务系统最上层焦点屏上的窗口,
            // 带着它这块屏永远成不了最上层焦点屏,点输入框时系统的 showSoftInput 超时、键盘弹不出来(安卓 14 起)
            if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && trusted) {
                flags = flags or FLAG_OWN_FOCUS
                if (!takesTopFocus) flags = flags or FLAG_STEAL_TOP_FOCUS_DISABLED
            }
            return flags
        }

        /**
         * 注入方式。按键等到系统定下投给谁(WAIT_FOR_RESULT):屏上没有能接按键的窗口时注入报失败,调用方才会退回 shell 命令
         * 或报动作失败,不再「发了就算成」;只等派发、不等 App 处理完,最多等到系统自己的注入超时。
         * 触摸照旧不等(ASYNC):一笔划要按时间逐点送,等派发会打乱快慢。[waitForFinish] 的(主屏解锁输入)等 App 处理完。
         */
        internal fun injectMode(key: Boolean, waitForFinish: Boolean): Int = when {
            waitForFinish -> INJECT_MODE_WAIT_FOR_FINISH
            key -> INJECT_MODE_WAIT_FOR_RESULT
            else -> INJECT_MODE_ASYNC
        }

        /**
         * 一对按下/抬起:只有按下就没注入成功时才走 [fallback](shell 命令);按下已送达后再退回会造成一次多余的完整点击/按键,
         * 这时只补发抬起(失败重试一次)。
         */
        internal inline fun sendPair(down: () -> Boolean, up: () -> Boolean, fallback: () -> Boolean): Boolean {
            if (!down()) return fallback()
            return up() || up()
        }

        /** 只有缺权限(SecurityException,如 shell 没有 ADD_TRUSTED_DISPLAY)才值得去掉可信标志再试;别的失败照旧报错。 */
        internal fun retryWithoutTrust(t: Throwable): Boolean = t is SecurityException

        // WindowManager.DISPLAY_IME_POLICY_LOCAL = 0, _FALLBACK_DISPLAY = 1, _HIDE = 2。
        // 真机(安卓 14)实测 LOCAL:在虚拟屏聚焦输入框后输入法窗口出现在虚拟屏上,主屏焦点不变,无需 HIDE。
        private const val IME_POLICY = 0
        /** 用户接管时:输入法弹在主屏(DISPLAY_IME_POLICY_FALLBACK_DISPLAY),打的字仍进虚拟屏上的输入框。 */
        private const val IME_POLICY_FALLBACK = 1
        /** 交回时等键盘收起最多这么久;收不起也照样交回。 */
        private const val IME_HIDE_WAIT_MS = 1_000L
        /** 用户在接管屏上按下时等它成为焦点屏最多这么久;再等 [WINDOW_FOCUS_SETTLE_MS] 让窗口拿到焦点。 */
        private const val FOCUS_WAIT_MS = 500L
        private const val WINDOW_FOCUS_SETTLE_MS = 120L
        /** 兜底挪到主屏后,等窗口画好再补点输入框。 */
        private const val MAIN_TAP_SETTLE_MS = 400L

        // SystemUI 的约定:来自 shell 的剪贴板带上它就不显示「已复制」浮层(否则会弹在用户的主屏上)
        private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE" // ClipDescription.EXTRA_IS_SENSITIVE(API 33)
        private const val EXTRA_SUPPRESS_CLIPBOARD_OVERLAY = "com.android.systemui.SUPPRESS_CLIPBOARD_OVERLAY"

        /**
         * 一个任务(页面所在的包 [taskPackages]、所属用户 [taskUser],读不到为 null)是不是 [packageName] 在 [userId] 那份用户里的那份。
         * [userId] 为空时不分哪一份;任务的用户读不到时算是(宁可当成占用,不冒险打扰用户)。
         */
        internal fun sameCopy(taskPackages: Collection<String>, taskUser: Int?, packageName: String, userId: Int?): Boolean =
            packageName in taskPackages && (userId == null || taskUser == null || taskUser == userId)

        /**
         * 有没有可定向注入的目标 uid。安卓 13 起才有定向注入重载(`injectInputEvent(event, mode, targetUid)`),
         * 更早只能走非定向注入;包名缺失或 uid 解析为负(未装)也视为不可定向。
         */
        internal fun resolveTargetUid(sdkInt: Int, packageName: String?, userId: Int, uidLookup: (String, Int) -> Int): Int? =
            if (sdkInt < 33 || packageName == null) null else uidLookup(packageName, userId).takeIf { it >= 0 }

        /** 解析 `appops get <pkg> PLAY_AUDIO`:"PLAY_AUDIO: deny; time=..." → "deny";未设置 → "default"。 */
        internal fun parsePlayAudioMode(output: String): String = AudioMuteLedger.parseSetMode(output) ?: "default"
    }
}
