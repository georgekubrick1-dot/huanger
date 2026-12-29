package ai.xianhuang.agent.task

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.core.agent.GateReason
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.gate.TargetAppRestoreFailed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * AgentLoop 在每个会改动屏幕的工具之前调用 [pass]。按先后检查:
 * 1. 手机操作助手不可用 → 暂停,等它恢复且用户点「继续」;
 * 2. 任务被挪到主屏(用户在主屏打开了这个 App)→ 暂停,用户点「继续」后才把它挪回虚拟屏;
 *    Huanger 不自己判断用户是否用完,避免在用户眼前把 App 抽走;
 * 3. 屏幕熄灭或锁屏 → 等待解锁,亮屏并解锁后自动继续。
 *    例外:这一步作用在自成显示组、不受锁屏的后台虚拟屏上(offMain 为 true)时不等:只是主屏熄了或锁着时那块屏照常出帧、
 *    收输入(真机实验见 docs/dev/architecture.md「熄屏与锁屏」)。
 *    系统整体睡了(有的 ROM 主屏一熄就整机睡)时也照常做,不唤醒、不解锁(移植 Mika #1413 + 6d8cd3fdc「锁屏时在虚拟屏上办」,
 *    0.7.3.11 之前这种情况是等解锁);作用在主屏上的步骤照旧等解锁。
 *    这条例外受「锁屏后继续」([continueWhenLocked],设置 › 干活时,默认开)控制:关掉后熄屏/锁屏一律等解锁,和 0.7.0.3 一样。
 * 前两条只在这一步用的是手机(phone 为 true)时才查:网页、沙箱上的步骤不需要助手,也不会被挪到主屏。
 * 另外,用户在浏览器页上亲手摸了借给任务的页面([onUserOnPage])→ 不论哪种屏都先停下,用户点「继续」再接着做。
 * 不碰界面的步骤(模型推理、读屏)不经过这里,照常进行。
 */
class TaskGate(
    private val locked: StateFlow<Boolean>,
    private val shellAvailable: StateFlow<Boolean>,
    /** 实验功能「锁屏后继续」;每轮重读,用户在设置里改了下一步就生效。 */
    private val continueWhenLocked: () -> Boolean = { true },
    private val moveBack: suspend () -> Boolean,
) {
    private val movedAway = MutableStateFlow(false)
    private val userOnPage = MutableStateFlow(false)
    private val resumes = MutableStateFlow(0)
    /** 发现被挪走那一刻的点击计数:之后点的「继续」都算数,哪怕 Agent 还没走到 gate。 */
    @Volatile private var resumesAtMove = 0

    fun onTaskMovedAway() {
        if (!movedAway.value) resumesAtMove = resumes.value
        movedAway.value = true
    }

    /** 已发现被挪走、还没挪回:任务服务据此立即显示暂停,不必等到下一个改动屏幕的工具。 */
    val movedAwayPending: Boolean get() = movedAway.value

    /**
     * 被挪走了、用户还没点「继续」:暂停卡只在这时显示。点过之后手上那一步做完、到关卡就挪回接着做,
     * 卡不再挂着(0.7.3.7 J §6-8:卡一直挂到那一步做完,用户以为没点上又点一次;到关卡时卡又出来一次)。
     */
    val movedAwayAwaitingResume: Boolean get() = movedAway.value && resumes.value == resumesAtMove

    /**
     * 用户在浏览器页上亲手摸了借给任务的页面(他在操作,Huanger 不能同时动):下一个会改动屏幕的工具之前停下,
     * 等用户点「继续」;任务服务据此立即显示暂停。
     */
    fun onUserOnPage() { userOnPage.value = true }

    /** 用户在借出的页面上操作、还没点「继续」。 */
    val userOnPagePending: Boolean get() = userOnPage.value

    /** 用户点了「继续」。只对点击之后才开始的、或正在进行的暂停有效;用户在页面上操作的那种暂停当场解除。 */
    fun resume() {
        resumes.update { it + 1 }
        userOnPage.value = false
    }

    /**
     * [offMain]:这一步作用在不受主屏熄屏/锁屏影响的表面(可信后台虚拟屏);每轮重读,用户接管、挪屏后会变。
     */
    suspend fun pass(phone: () -> Boolean = { true }, setWaiting: (TaskState?) -> Unit) = pass(phone, { false }, setWaiting)

    suspend fun pass(phone: () -> Boolean, offMain: () -> Boolean, setWaiting: (TaskState?) -> Unit) {
        while (true) {
            val onPhone = phone()
            val unaffected = continueWhenLocked() && offMain()
            when {
                userOnPage.value -> {
                    setWaiting(TaskState.Held(paused(USER_ON_PAGE)))
                    userOnPage.first { !it }
                }
                onPhone && !shellAvailable.value -> {
                    pauseUntilResume(SHELL_DOWN, setWaiting)
                }
                onPhone && movedAway.value -> awaitMovedBack(setWaiting)
                blocksStep(locked.value, unaffected) -> {
                    setWaiting(TaskState.Held(LOCKED))
                    locked.first { !blocksStep(it, unaffected) }
                }
                else -> {
                    setWaiting(null)
                    return
                }
            }
        }
    }

    /**
     * 读屏一类的步骤([phone] 为真时)只在被挪走时停:App 在用户主屏上,晃儿的屏是黑的,读了也是白读,还会让模型去诊断「黑屏」
     * (0.7.3.7 J §6-1:挪走到停下 0.7–14.9 秒,这期间模型照读黑屏)。锁屏、助手掉线不挡读屏,和以前一样。
     */
    suspend fun passMovedAway(phone: () -> Boolean, dark: () -> Boolean = { false }, setWaiting: (TaskState?) -> Unit) {
        if (!phone()) return
        // 后台屏跟着主屏一起灭了(S23):读到的只有黑屏,模型会把它当成无障碍掉线并收尾,等解锁再读
        // (0.7.3.13 r3:任务一发出就息屏的只读题 2 次都没碰到会停的动作,41–47 秒后自己收尾)
        if (locked.value && dark()) {
            setWaiting(TaskState.Held(LOCKED))
            locked.first { !it }
            setWaiting(null)
        }
        if (!movedAway.value) return
        awaitMovedBack(setWaiting)
        setWaiting(null)
    }

    /** 被挪走:等用户点「继续」(发现挪走之后点的都算),再挪回;挪不回保持暂停。 */
    private suspend fun awaitMovedBack(setWaiting: (TaskState?) -> Unit) {
        pauseUntilResume(MOVED_AWAY, setWaiting, seen = resumesAtMove)
        try {
            while (shellAvailable.value && !moveBack()) pauseUntilResume(MOVE_BACK_FAILED, setWaiting)
        } catch (e: TargetAppRestoreFailed) {
            // 恢复不了(不是挪不动):不再停在「挪不回去」让用户反复点继续,原因交给模型(Mika #840)
            movedAway.value = false
            setWaiting(null)
            throw e
        }
        if (shellAvailable.value) movedAway.value = false
    }

    /** 要用户在手机上亲手处理一步,处理好了点「继续」(界面上算「要你处理」)。 */
    suspend fun pauseForUser(why: String, setWaiting: (TaskState?) -> Unit) {
        val seen = resumes.value
        setWaiting(TaskState.Held(GateReason("paused", why, resumable = true, needsYou = true)))
        resumes.first { it != seen }
    }

    /** [seen]:从这个点击计数之后的「继续」才算;默认取当前值(先记下再显示暂停,显示后立刻点的也算)。 */
    private suspend fun pauseUntilResume(why: String, setWaiting: (TaskState?) -> Unit, seen: Int = resumes.value) {
        // 到关卡之前用户已经点过「继续」:不再显示一次暂停
        if (resumes.value != seen) return
        setWaiting(TaskState.Held(paused(why)))
        resumes.first { it != seen }
    }

    companion object {
        /**
         * 熄屏/锁屏挡不挡这一步:主屏熄灭或锁着([locked])才可能挡;作用在可信后台虚拟屏上([offMain],「锁屏后继续」开着才算)时放行,
         * 系统整体睡没睡都一样。
         */
        internal fun blocksStep(locked: Boolean, offMain: Boolean): Boolean = locked && !offMain

        /** 锁屏或熄屏:解锁后自动继续(运行记录里记成 waiting_unlock)。 */
        val LOCKED = GateReason("waiting_unlock")

        /** 暂停,用户点「继续」后才接着做(运行记录里记成 paused,带上原因)。 */
        fun paused(why: String) = GateReason("paused", why, resumable = true)

        /** 等用户在手机上动一下手(比如在系统的选择框里选一个),动完自动继续(运行记录里记成 waiting_user)。 */
        fun userStep(why: String) = GateReason("waiting_user", why, needsYou = true)

        /** 系统在用户屏上问打开 [app] 的哪一个时请用户选的那句;名字读不到时不说名字。 */
        fun pickCopy(app: String?) = app?.let { tr(R.string.gate_pick_app, it) } ?: tr(R.string.gate_pick_system)

        /** 选出来的 [app] 要用户亲手处理时的那句。 */
        fun finishCopy(app: String?) = app?.let { tr(R.string.gate_finish_app, it) } ?: tr(R.string.gate_finish_unknown)

        val MOVED_AWAY: String get() = tr(R.string.gate_moved_away)
        /** 接管中这个 App 在副屏上弹不出键盘,已挪到主屏让用户打字(交回时挪回副屏)。 */
        val MOVED_FOR_TYPING: String get() = tr(R.string.gate_moved_for_typing)
        val MOVE_BACK_FAILED: String get() = tr(R.string.gate_move_back_failed)
        val SHELL_DOWN: String get() = tr(R.string.gate_shell_down)
        /** 用户在浏览器页上亲手操作借给任务的页面时暂停的原因(界面据此认出这种暂停)。 */
        val USER_ON_PAGE: String get() = tr(R.string.gate_user_on_page)
    }
}
