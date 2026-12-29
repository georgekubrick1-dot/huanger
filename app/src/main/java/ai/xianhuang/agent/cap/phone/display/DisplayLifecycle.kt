package ai.xianhuang.agent.cap.phone.display

/**
 * 副屏生命周期在运行记录里的写法(events.jsonl 的 `state` 事件,name 是下面的常量,detail 是 `key=value` 用空格隔开)。
 * 「上传给开发者」的副本带着整份运行记录,所以这些也在里面。只有屏号、任务号、包名和计数,不写屏上内容。
 * 为什么要记:录制「取消 → 从断点继续」后小窗空白、接管交回后只出黑帧(反馈 XH2-005),没有这些事件就只能猜。
 */
object DisplayLifecycle {
    /** 建好一块 Huanger 的屏:`display=12 size=1080x2400 dpi=420 reason=first_use|rebuild`。 */
    const val CREATED = "display_created"
    /** 放掉一块屏:`display=12 reason=task_end|rebuild|black_frames`。 */
    const val RELEASED = "display_released"
    /**
     * 小窗画面(本任务 ImageReader 的 Surface)此刻由哪块屏在画:`display=12 content=15 reason=takeover|handback`。
     * 不接管时 content 等于 display;接管期间是接管屏。读屏、触摸、录制都按 content。
     */
    const val SURFACE_BOUND = "surface_bound"
    /** 一个 App 的任务换了屏:`package=com.x task=301 from=0 to=12 reason=resume_kept|rebuild|open`。 */
    const val TASK_MOVED = "task_moved"
    /** 连着 [BlackRun.THRESHOLD] 帧以上全黑,或黑帧之后安静了 [BlackRun.QUIET_MS],或一段黑开头之后过了 [BlackRun.HOLD_MS] 还黑:`display=12 content=15 frames=6 why=frames|quiet|held package=com.x task=301 live=false`。 */
    const val FRAME_BLACK = "frame_black"
    /** 开始录制 / 接管 / 交回后核对出帧的结论:`display=12 content=12 result=ready|black|no_frame phase=… waitedMs=…`。 */
    const val FRAME_CHECK = "frame_check"
    /**
     * 接管时小窗里的一下按下 / 抬起 / 取消(不记移动),在投递之后写:
     * `action=down|up|cancel display=12 content=15 x=0.512 y=0.331 hand=true typingOnMain=-1 back=false rec=… injected=true|false`。
     * `rec` 是录制那边怎么处理的(见 SecondScreenRecording.TouchOutcome),不在录制为 none。
     * 0.7.0.1 荣耀小窗转发 / 误挪回主屏(g3-D4)在轨迹里查不到,补上这些才能对上是哪一下丢了。
     */
    const val PIP_TOUCH = "pip_touch"
    /**
     * 「点了输入框键盘不出就挪到主屏打字」的看门狗(TaskRun.watchKeyboard)每次的结论:
     * `display=15 verdict=shown|unknown|not_a_field|navigated|gave_up|moved|refused waitedMs=… ime=… task=…`。
     * 挪到主屏、挪回副屏另记 [TASK_MOVED](reason=typing / typing_return / pip_touch_return)。
     */
    const val KEYBOARD_WATCH = "keyboard_watch"

    /** 拼 detail:值为 null 的键不写;值里的空白换成下划线,一行好切。 */
    fun detail(vararg kv: Pair<String, Any?>): String =
        kv.filter { it.second != null }.joinToString(" ") { (k, v) -> "$k=${v.toString().replace(Regex("\\s+"), "_")}" }

    /** 读回 detail(给测试和排查脚本用)。 */
    fun parse(detail: String): Map<String, String> =
        detail.split(' ').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
}

/**
 * 连续黑帧计数:同一段黑只报一次([next] 或 [quiet] 返回 true),来一帧不黑就重新数。
 * 黑帧在换页时也会短暂出现一两帧,所以要连着好几帧才算。
 * 但新帧只在画面变化时才来:静止的 FLAG_SECURE 页面(OPPO Reno10 上的淘宝登录页)只来一两帧黑的就不再来,
 * 永远数不到 [threshold];所以最后一帧是黑的、之后安静了 [QUIET_MS] 没有新帧,也算这一段黑(由显示方定时调 [quiet])。
 */
class BlackRun(private val threshold: Int = THRESHOLD) {
    var run = 0
        private set
    /** 第几段黑:每段黑开头加一;[held] 据此认出「还是开头那一段」。 */
    var segment = 0L
        private set
    private var reported = false

    fun next(black: Boolean): Boolean {
        if (!black) { run = 0; reported = false; return false }
        if (run == 0) segment++
        run++
        if (reported || run < threshold) return false
        reported = true
        return true
    }

    /** 最后一帧黑、之后 [QUIET_MS] 没来新帧时调:这一段黑还没报过就报一次。最后一帧不黑(或还没帧)为 false。 */
    fun quiet(): Boolean {
        if (run == 0 || reported) return false
        reported = true
        return true
    }

    /**
     * 第 [seg] 段黑开头之后过了 [HOLD_MS] 还是黑的、还没报过:按时间也报一次。不管这期间来了几帧(黑帧断断续续、
     * 数不到门槛也等不到安静),小窗最多黑这么久就去认是谁禁止截屏或放占位(0.6.14 RC2 Reno10:淘宝 SECURE 登录页约 20 秒才报)。
     */
    fun held(seg: Long): Boolean {
        if (seg != segment || run == 0 || reported) return false
        reported = true
        return true
    }

    companion object {
        const val THRESHOLD = 5
        /** 一段黑从开头算起最多多久就报(不管数没数到门槛)。 */
        const val HOLD_MS = 1_200L
        /** 黑帧之后安静多久没新帧就算静止的黑页面。 */
        const val QUIET_MS = 800L
    }
}

/**
 * 开始录制、接管之前和交回之后「能不能出帧」的判断。画面只在变的时候才来新帧,静止的页面只有一帧,
 * 所以不能只数帧:连着 [need] 帧不黑算好;最后一帧不黑而且已经安静了 [quietMs] 也算好;
 * 等到时限最后一帧还是黑的算黑;一帧都没有算没出帧。
 */
object FrameReady {
    enum class Verdict { READY, BLACK, NO_FRAME, WAIT }

    /**
     * [goodRun] 是到现在连着不黑的帧数;[lastBlack] 是最后一帧黑不黑(还没有帧为 null);
     * [sinceLastFrameMs] 离最后一帧多久;[waitedMs] 已经等了多久。
     * 好的可以早下结论;黑的要等满时限才算(挪屏、换页的过渡里也会连着黑几帧,不能一黑就换屏)。
     */
    fun decide(
        goodRun: Int, lastBlack: Boolean?, sinceLastFrameMs: Long, waitedMs: Long,
        need: Int = NEED, quietMs: Long = QUIET_MS, timeoutMs: Long = TIMEOUT_MS,
    ): Verdict = when {
        goodRun >= need -> Verdict.READY
        lastBlack == false && sinceLastFrameMs >= quietMs -> Verdict.READY
        waitedMs < timeoutMs -> Verdict.WAIT
        lastBlack == null -> Verdict.NO_FRAME
        lastBlack -> Verdict.BLACK
        else -> Verdict.READY
    }

    /**
     * 要不要换屏:全黑一定换;一帧都没有只在该有画面变化时换([frameExpected]:刚打开 App、刚把任务挪回这块屏,
     * 都会重画;模拟器上交回后黑屏表现为一帧都不来)。只是静止不动的页面可能真的不来新帧,那时不换。
     */
    fun shouldRebuild(v: Verdict, frameExpected: Boolean): Boolean =
        v == Verdict.BLACK || (v == Verdict.NO_FRAME && frameExpected)

    const val NEED = 3
    const val QUIET_MS = 600L
    const val TIMEOUT_MS = 2_500L
    const val POLL_MS = 100L
}

/** 打开 App 前后对任务所在的屏:认出「把别处的任务挪过来了」。 */
object TaskMoves {
    /** IHuangerShell.tasksOfPackage 的 [任务号, 屏号, …] → 任务号 → 屏号;null、单数长度的尾巴丢掉。 */
    fun parse(flat: IntArray?): Map<Int, Int> {
        flat ?: return emptyMap()
        return (0 until flat.size / 2).associate { flat[it * 2] to flat[it * 2 + 1] }
    }

    /** 打开后 [to] 屏最上面是 [top]:它打开前就在、而且在别的屏上,返回原来的屏号;否则 null(新开的、本来就在这块屏的)。 */
    fun movedFrom(before: Map<Int, Int>, top: Int, to: Int): Int? = before[top]?.takeIf { top >= 0 && it != to }
}

/**
 * beginTakeoverOn 的返回怎么用。旧助手(覆盖升级后还活着的老进程)没有这个事务号:Binder 对未知事务返回 0,
 * 新助手失败返回 -1,调用抛异常也按 0 记。这些都退回 beginTakeover 换 Surface 的老做法。
 */
enum class TakeoverRoute {
    /** 建了接管屏,画在单独的 ImageReader 上。 */
    OWN_READER,
    /** 不需要接管屏(安卓 14 以前、不可信屏等),就在原屏上操作;单独的 reader 不用。 */
    SAME_DISPLAY,
    /** 新方法用不了:退回老做法。 */
    FALLBACK;

    companion object {
        fun of(id: Int, displayId: Int, released: Boolean): TakeoverRoute = when {
            id == displayId -> SAME_DISPLAY
            id <= 0 || released -> FALLBACK
            else -> OWN_READER
        }
    }
}

/**
 * 小窗(预览)上的黑帧:黑帧要连着 [BlackRun.THRESHOLD] 帧(或黑帧后安静 [BlackRun.QUIET_MS])才算「这一段黑」,
 * 再由任务问一次窗口、认出是哪个 App 禁止截屏或放「暂时取不到画面」的占位([settle])。还没下结论之前,
 * 小窗留着上一张不黑的画面,不先闪几帧纯黑(0.6.14 RC1 OPPO K12s 15_s1_pip.png)。还没有过不黑的画面时给 null(和还没出帧一样)。
 * 只管预览:读屏、截图、出帧核对用的仍是真实的最新一帧,不拿旧画面冒充当前。
 */
class PreviewHold<T : Any> {
    private var good: T? = null
    private var latest: T? = null
    private var latestBlack = false
    private var settled = false

    /** 来了一帧([black] 是这一帧全黑):返回该放到小窗上的那张。 */
    @Synchronized fun frame(f: T?, black: Boolean): T? {
        latest = f
        latestBlack = f != null && black
        if (f == null) { good = null; settled = false; return null }
        if (!black) { good = f; settled = false; return f }
        return if (settled) f else good
    }

    /** 这一段黑已经认过(是哪个 App 禁的,或认不出、放占位):之后照实放黑帧(小窗按结论盖字或换占位)。返回此刻该放的那张。 */
    @Synchronized fun settle(): T? {
        // 认完之前已经来了不黑的帧:这一段黑已经过去,不留结论(下一段黑从头再认)
        if (!latestBlack) return latest
        settled = true
        return latest
    }

    /** 换了画画的屏(接管、交回):上一段黑的结论不再算。 */
    @Synchronized fun reset() { settled = false }
}
