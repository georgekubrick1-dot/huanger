package ai.xianhuang.agent.task

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import ai.xianhuang.agent.cap.phone.PhoneServices
import ai.xianhuang.agent.cap.phone.a11y.ScreenAccessibility
import ai.xianhuang.agent.cap.phone.display.AgentDisplay
import ai.xianhuang.agent.cap.phone.shell.ShellService
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.shell.IHuangerShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors

/**
 * 点回答里的信源卡(见 core 的 SourceCards):在副屏(一块闲晃自己的虚拟屏)上打开那个 App,小窗拉满给用户自己看、自己点。
 * 不开任务、不调模型、不花 token;晃儿不在这块屏上做任何事,屏上的一切都是用户在小窗里亲手点的(和任务里「接管」同一套转发)。
 *
 * - 建屏、启动 App、转发触摸都用任务那一套:进程里共用的助手连接([PhoneServices.sharedShell])、[AgentDisplay]、
 *   [IHuangerShell.startApp](上次任务留在主屏后面的那一页会整个挪回来,接着那一页看)、[IHuangerShell.injectMotion]。
 * - 一次只开一块;换一张卡、换对话、关掉小窗、有任务开始时都先收掉:收尾走任务结束同一条路([IHuangerShell.finishDisplay]),
 *   App 留在主屏后面(不到用户眼前,状态不丢),再放屏、放连接。
 * - 助手没开、没连上、建不出屏、App 启动不了:[open] 返回失败,界面退回在主屏打开。
 */
class SidePeek(
    context: Context,
    private val phone: PhoneServices,
    /** 有任务在跑:任务要用屏、用这个 App,副屏预览先让开。 */
    private val busy: StateFlow<Boolean>,
    scope: CoroutineScope,
) {
    private val app = context.applicationContext

    /** 正在副屏上给用户看的那一个:哪段对话里点的、哪个 App、画面。 */
    class Shown(val conversationId: String, val pkg: String, val frames: StateFlow<Bitmap?>)

    enum class Result {
        Opened,
        /** 用户正在主屏用这个 App:不抢,界面直接在主屏打开它(它本来就在那)。 */
        InUseOnMain,
        /** 助手没开或连不上、建不出屏、App 启动不了、有任务在跑。 */
        Unavailable,
    }

    private class Session(val conversationId: String, val pkg: String, val shell: IHuangerShell, val display: AgentDisplay) {
        @Volatile var takenOver = false
        @Volatile var closed = false
    }

    private val _shown = MutableStateFlow<Shown?>(null)
    val shown: StateFlow<Shown?> = _shown.asStateFlow()

    /** 建屏、收屏、触摸都排在这一条线上,先后不乱(收屏总在已经排着的触摸之后)。 */
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "huanger-side-peek") }
    private val opening = Mutex()
    @Volatile private var session: Session? = null

    init {
        scope.launch { busy.collect { if (it) close() } }
    }

    /** 在副屏上打开 [pkg],给 [conversationId] 这段对话的小窗看。在协程里调;建屏、启动在 IO 线程上做。 */
    suspend fun open(conversationId: String, pkg: String): Result = opening.withLock {
        close()
        if (busy.value || !helperReady()) return Result.Unavailable
        val conn = phone.sharedShell.acquire()
        var kept = false
        try {
            val shell = withTimeoutOrNull(SHELL_WAIT_MS) { conn.shell.filterNotNull().first() } ?: return Result.Unavailable
            val display = withContext(Dispatchers.IO) { createDisplay(shell) } ?: return Result.Unavailable
            val started = withContext(Dispatchers.IO) { runCatching { shell.startApp(display.displayId, pkg) }.getOrDefault(ShellService.START_ERROR) }
            if (started != ShellService.START_OK && started != ShellService.START_OK_COLD_IGNORED) {
                Log.i(TAG, "startApp on side display returned $started")
                withContext(Dispatchers.IO) { display.releaseFor("side_peek_failed") }
                return if (started == ShellService.START_IN_USE_ON_MAIN) Result.InUseOnMain else Result.Unavailable
            }
            // 有任务刚好在这期间开始:让给它
            if (busy.value) {
                withContext(Dispatchers.IO) { finish(shell, display, pkg) }
                return Result.Unavailable
            }
            // 用户就是来看、来点的:一开始就出高清、跟手的画面
            display.highResPreview = true
            display.live = true
            synchronized(this@SidePeek) { session = Session(conversationId, pkg, shell, display) }
            _shown.value = Shown(conversationId, pkg, display.previewFrames)
            kept = true
            Result.Opened
        } finally {
            if (!kept) phone.sharedShell.release()
        }
    }

    /**
     * 小窗里的一下触摸:[x]/[y] 是画面里 0..1 的相对位置。第一下先换到能拿输入焦点的接管屏,点输入框弹得出输入法;
     * 这一下和后面的触摸都排在换屏之后,等页面在接管屏上稳住了才送出([takeOver])。
     */
    fun touch(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long) {
        val s = session ?: return
        val d = s.display
        if (!s.takenOver) {
            s.takenOver = true
            worker.execute { if (!s.closed) runCatching { takeOver(s) } }
        }
        val px = x * d.width
        val py = y * d.height
        worker.execute { if (!s.closed) runCatching { s.shell.injectMotion(d.contentDisplayId, action, px, py, downTime, eventTime) } }
    }

    /**
     * 第一下触摸之前,在 [worker] 上:换到接管屏,再等页面在那块屏上稳住([TakeoverReady])。换屏的那一刻页面可能正在重建,
     * 不等就送,这一下的按下和抬起会被系统丢掉(小窗里第一下点不动)。任务里的接管([TaskRun.handControl])也是先等再送。
     * 没换屏(这台机不需要接管屏,或没换成)时页面没动,不等。
     */
    private fun takeOver(s: Session) {
        val d = s.display
        val id = d.beginTakeover()
        if (id == d.displayId) return
        val t0 = SystemClock.uptimeMillis()
        val outcome = TakeoverReady.await(windows = { readyWindowsOn(id) }, aborted = { s.closed })
        Log.i(TAG, "takeover display $id ${outcome.name.lowercase()} after ${SystemClock.uptimeMillis() - t0} ms")
    }

    /** [displayId] 上画好的窗口(无障碍的窗口号);无障碍服务没连上、读不出时给 null。 */
    private fun readyWindowsOn(displayId: Int): Set<Int>? {
        val a11y = ScreenAccessibility.instance.value ?: return null
        return runCatching { a11y.windowsOn(displayId).filter { it.root != null }.mapTo(HashSet()) { it.id } }.getOrNull()
    }

    /**
     * 收掉副屏:App 留在主屏后面,放屏、放连接。没开着时什么也不做(也不调 [after])。
     * [after] 在收完之后于主线程上调(「拉到主屏」:等 App 离开副屏再在主屏打开它,免得开到正要放掉的屏上)。
     */
    fun close(after: (() -> Unit)? = null) {
        val s = synchronized(this) { session?.also { session = null } } ?: return
        s.closed = true
        _shown.value = null
        worker.execute {
            try {
                finish(s.shell, s.display, s.pkg)
            } finally {
                phone.sharedShell.release()
                after?.let { main.post(it) }
            }
        }
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private fun helperReady(): Boolean {
        val c = phone.shellControl
        return c.status.value == BuiltinShellStatus.Running || c.paired
    }

    private fun createDisplay(shell: IHuangerShell): AgentDisplay? {
        val m = DisplayMetrics()
        app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(m)
        return runCatching {
            AgentDisplay(shell, m.widthPixels, m.heightPixels, m.densityDpi, app.getSystemService(DisplayManager::class.java), createReason = "side_peek")
        }.onFailure { Log.w(TAG, "cannot create side display", it) }.getOrNull()
    }

    /** 任务结束同一条路:这个 App 留下(挪到主屏后面),再放屏;助手没做成时屏照样放掉。 */
    private fun finish(shell: IHuangerShell, display: AgentDisplay, pkg: String) {
        runCatching { shell.finishDisplay(display.displayId, arrayOf(pkg), emptyArray()) }
            .onFailure { Log.w(TAG, "finishDisplay failed; the app closes with the display", it) }
        display.releaseFor("side_peek_closed")
    }

    /** 给出进程里那一份。 */
    interface Owner {
        val sidePeek: SidePeek
    }

    companion object {
        private const val TAG = "SidePeek"
        private const val SHELL_WAIT_MS = 5_000L

        fun of(context: Context): SidePeek? = (context.applicationContext as? Owner)?.sidePeek

        /** 本机的桌面(可能有好几个):不算信源。 */
        fun launchers(context: Context): Set<String> = runCatching {
            context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
                .mapTo(HashSet()) { it.activityInfo.packageName }
        }.getOrDefault(emptySet())
    }
}
