package ai.xianhuang.agent.cap.phone.display

/**
 * 换屏不重开:App 在 Huanger 的屏、接管屏、主屏之间换屏时,只按任务号把原来的任务整个挪过去
 * (IActivityTaskManager.moveRootTaskToDisplay,即 `am display move-stack`),不重新启动、不结束进程、不按包名重新拉起。
 * 屏上还有没挪走的任务时不放屏:屏带 FLAG_DESTROY_CONTENT_ON_REMOVAL,放屏会把上面的任务一起关掉,用户的页面就没了。
 *
 * 单屏的接管/交回、拉到主屏/拉回副屏、出不了帧换屏,和多屏(比价的 ComparisonHands)都用这一套;
 * 端口只要三件事(任务列表、挪任务、任务在哪块屏),外壳([ai.xianhuang.agent.cap.phone.shell.ShellService])和 App 一侧
 * (经 IHuangerShell)各自实现。
 */
object ScreenSwitch {
    interface Port {
        /** 这块屏上的任务号,最上面的在前;读不到为 null。 */
        fun tasksOn(displayId: Int): List<Int>?
        /** 把任务整个挪到 [displayId];挪成返回 true。 */
        fun moveTask(taskId: Int, displayId: Int): Boolean
        /** 任务此刻所在的屏;任务不在了为 -1。 */
        fun displayOf(taskId: Int): Int
    }

    /** 一次整屏换屏的结果:[moved] 挪成的,[stuck] 还留在原屏上的(按原来的上下顺序)。 */
    data class Moved(val moved: List<Int>, val stuck: List<Int>) {
        val complete: Boolean get() = stuck.isEmpty()
    }

    /** 挪不动时再试几次(系统正在过渡时偶尔拒绝一次)。 */
    const val RETRIES = 1

    /**
     * 一个任务换屏:按任务号挪,已经在 [to] 上就算成(系统拒绝「挪到它所在的屏」)。任务已经不在了([Port.displayOf] 为 -1)算失败,
     * 调用方不会因此去重新打开它。
     */
    fun move(port: Port, taskId: Int, to: Int, retries: Int = RETRIES): Boolean {
        if (taskId < 0) return false
        repeat(retries + 1) {
            val at = runCatching { port.displayOf(taskId) }.getOrDefault(-1)
            if (at == to) return true
            if (at < 0) return false
            if (runCatching { port.moveTask(taskId, to) }.getOrDefault(false)) return true
        }
        return runCatching { port.displayOf(taskId) }.getOrDefault(-1) == to
    }

    /**
     * 把 [from] 上的任务按原来的上下顺序整个挪到 [to]:最下面的先挪(挪过去的总在最上面,挪完顺序和原来一样)。
     * 挪完再读一次 [from]:还在上面的算 [Moved.stuck](读不到时按全部没挪走算,调用方就不会放屏)。
     */
    fun moveAll(port: Port, from: Int, to: Int, retries: Int = RETRIES): Moved {
        val ids = runCatching { port.tasksOn(from) }.getOrNull() ?: return Moved(emptyList(), emptyList())
        for (id in ids.asReversed()) move(port, id, to, retries)
        val left = runCatching { port.tasksOn(from) }.getOrNull()?.toSet() ?: ids.toSet()
        return Moved(ids.filter { it !in left }, ids.filter { it in left })
    }

    /** 能不能放掉这块屏:上面确实没有任务了。读不到任务列表(null)时不放,宁可多留一块屏也不关掉用户的页面。 */
    fun canRelease(tasks: List<Int>?): Boolean = tasks != null && tasks.isEmpty()

    /**
     * 接管屏比原屏多几点 dpi。多 1 点时挪过去的页面收到一次密度变化:输入法认得出新屏(见 ShellService 的说明),
     * 但没自己处理密度变化的页面会被系统销毁重建,做到一半的表单、滚动位置、有的 App 整个回到首页(0.6.16 用户反馈)。
     * 所以只有屏上每个任务最上面的页面都声明了自己处理密度变化([handlesDensity] 全为 true)时才多 1 点;
     * 读不到、或有一个不处理,就同 dpi 换屏(页面原样保留;第二次接管键盘连不上时走挪到主屏打字的兜底)。
     */
    fun takeoverDpiDelta(handlesDensity: List<Boolean?>): Int =
        if (handlesDensity.isNotEmpty() && handlesDensity.all { it == true }) 1 else 0

    /** 出不了帧时怎么补救:[Keep] 什么都不动,[Rebuild] 换一块新屏并把任务挪过去。没有「重开 App」这一项。 */
    enum class Recovery { Keep, Rebuild }

    /**
     * 交回、开始录制前画面核对的结论怎么处理。[rebuild] 是原来的判断([FrameReady.shouldRebuild]);
     * 认出是 App 自己禁止截屏([secureApp])时换屏也没用(新屏一样是黑的),不换。任何情况下都不重新打开 App。
     */
    fun recovery(rebuild: Boolean, secureApp: Boolean): Recovery = if (rebuild && !secureApp) Recovery.Rebuild else Recovery.Keep

    /** 换新屏时任务挪不全:新屏不用,留在旧屏(旧屏不放),免得没挪走的任务随旧屏一起关掉。 */
    fun keepNewDisplay(moved: Moved): Boolean = moved.complete
}
