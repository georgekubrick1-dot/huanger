package ai.xianhuang.agent.task

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/**
 * 多屏并行(phone_parallel_compare / phone_parallel_run)时每块屏各自的「接管」:和单屏小窗里的接管一样,
 * 用户在那块屏的小窗里拉满后点「接管」或一碰画面,就由用户亲手操作那块屏,那块屏上的子任务在下一个会动屏幕的工具前停下;
 * 点「交回」后子任务先重新读屏再接着做。别的屏照常跑,互不影响。
 *
 * 同一时刻只能接管一块屏(只有一双手,输入法焦点也只有一个):接管另一块时先把正在接管的那块交回。
 * [begin]/[end] 只切换「谁在操作」(画面跟手、交回后子任务先重新读屏,见 [TaskRun.screenControl]),不碰 Activity 和 display。
 */
class ComparisonHands(
    displayIds: List<Int>,
    private val begin: (displayId: Int) -> Unit,
    private val end: (displayId: Int) -> Unit,
) {
    private val flows: Map<Int, MutableStateFlow<Boolean>> = displayIds.associateWith { MutableStateFlow(false) }

    /** 这块屏此刻是不是用户在操作;不是这次并行的屏为 null。 */
    fun of(displayId: Int): StateFlow<Boolean>? = flows[displayId]?.asStateFlow()

    /** 用户正在操作的那块屏;没有为 null。 */
    val active: Int? get() = synchronized(this) { flows.entries.firstOrNull { it.value.value }?.key }

    /** 接管 / 交回 [displayId]。返回状态有没有变(重复点、不认识的屏返回 false)。 */
    fun control(displayId: Int, on: Boolean): Boolean {
        val handBack = mutableListOf<Int>()
        val changed = synchronized(this) {
            val f = flows[displayId] ?: return false
            if (f.value == on) return false
            if (on) flows.forEach { (id, other) -> if (id != displayId && other.value) { other.value = false; handBack += id } }
            f.value = on
            true
        }
        handBack.forEach(end)
        if (on) begin(displayId) else end(displayId)
        return changed
    }

    /**
     * 暂停卡 / 胶囊上的「继续」:有一块屏在接管就把它交回(同那块屏小窗左上角的「交回」),返回 true;
     * 没有屏在接管、或正在录制路书(那要点「录完了」)时不动,返回 false,由调用方照旧放开任务关卡。
     */
    fun resumeHandsBack(recording: Boolean): Boolean {
        val id = active ?: return false
        if (!ai.xianhuang.agent.ui.TakeoverPause.resumeHandsBack(false, recording, screenHandControl = true)) return false
        return control(id, false)
    }

    /** 并行结束:还在接管的那块交回。 */
    fun endAll() { active?.let { control(it, false) } }

    /**
     * 这块屏的 App 此刻在手机主屏上(B4:那块屏黑屏、App 自己禁止截屏,用户点了「拉到主屏」);从拉过去到挪回原屏挪完为止都是 true。
     * 这期间这块屏的子任务一直停着([awaitFree]),交回(同 [control] off)后由调用方把 App 挪回原屏,挪完调 [returned] 才放子任务走。
     */
    private val mains: Map<Int, MutableStateFlow<Boolean>> = displayIds.associateWith { MutableStateFlow(false) }

    fun onMain(displayId: Int): StateFlow<Boolean>? = mains[displayId]?.asStateFlow()

    /** App 被拉到主屏(或正在挪回)的那块屏;没有为 null。同一时刻最多一块。 */
    val grabbed: Int? get() = synchronized(this) { mains.entries.firstOrNull { it.value.value }?.key }

    /**
     * 这块屏的子任务此刻正在做一步会动屏幕的动作(过了 [enter]、还没回到下一次 [enter] / [idle]);
     * 拉到主屏前等它做完([grab]),不在动作做一半时把 App 挪走。
     */
    private val acting: Map<Int, MutableStateFlow<Boolean>> = displayIds.associateWith { MutableStateFlow(false) }

    /**
     * 把 [displayId] 那块屏的 App 拉到主屏(多屏时每块屏都能拉,不管黑不黑屏):就是这块屏的「接管」([control] on,
     * 子任务不再开始新的一步、别的屏照常),等这块屏正在做的那一步做完(最多 [settleMs]),再由 [move] 真去挪任务。
     * 一次只拉一块:已经有一块在主屏上(或还没挪回完)时不拉,返回 false。挪不动就当没拉,交回这块屏。
     */
    suspend fun grab(displayId: Int, settleMs: Long = SETTLE_MS, move: suspend () -> Boolean): Boolean {
        val m = mains[displayId] ?: return false
        synchronized(this) {
            if (mains.values.any { it.value }) return false
            m.value = true
        }
        control(displayId, true)
        // 正在做的那一步做完再挪(子任务已停在下一步之前,不会再开始新的);卡住太久就不等了
        kotlinx.coroutines.withTimeoutOrNull(settleMs) { acting.getValue(displayId).first { !it } }
        if (runCatching { move() }.getOrDefault(false)) return true
        m.value = false
        control(displayId, false)
        return false
    }

    /**
     * 子任务每个会动屏幕的工具之前调(代替 [awaitFree]):先等这块屏空出来(同 [awaitFree]),
     * 再记下「这一步开始做了」——判断空闲和记下开始在同一把锁里,和 [grab] 不会错开。返回有没有等过。
     */
    suspend fun enter(displayId: Int, onWait: () -> Unit = {}): Boolean {
        val a = acting[displayId] ?: return false
        a.value = false
        var waited = false
        while (true) {
            synchronized(this) {
                if (!flows.getValue(displayId).value && !mains.getValue(displayId).value) { a.value = true; return waited }
            }
            if (!waited) onWait()
            waited = true
            combine(flows.getValue(displayId), mains.getValue(displayId)) { hand, main -> hand || main }.first { !it }
        }
    }

    /** 这块屏的子任务做完了一步(要去问模型了、或子任务结束了):拉到主屏的不用再等它。 */
    fun idle(displayId: Int) { acting[displayId]?.value = false }

    /** 拉到主屏的 App 已挪回(或挪不回、已尽力兜底)原屏:这块屏的子任务可以接着做了。 */
    fun returned(displayId: Int) { mains[displayId]?.value = false }

    /**
     * 子任务每个会动屏幕的工具之前调:这块屏用户在操作、或 App 还在主屏上(没挪回完)时等到都结束。
     * 返回有没有等过(等过的话子任务要先重新读屏)。
     */
    suspend fun awaitFree(displayId: Int, onWait: () -> Unit = {}): Boolean {
        val f = flows[displayId] ?: return false
        val m = mains.getValue(displayId)
        if (!f.value && !m.value) return false
        onWait()
        combine(f, m) { hand, main -> hand || main }.first { !it }
        return true
    }

    companion object {
        /** 拉到主屏前最多等正在做的那一步多久(一步点按 / 输入通常一两秒内做完)。 */
        const val SETTLE_MS = 15_000L
    }
}
