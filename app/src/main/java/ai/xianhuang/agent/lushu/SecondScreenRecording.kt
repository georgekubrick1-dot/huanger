package ai.xianhuang.agent.lushu

import ai.xianhuang.agent.cap.phone.display.AgentDisplay
import ai.xianhuang.agent.core.lushu.RecordedInput
import ai.xianhuang.agent.core.lushu.RecordingMachine
import ai.xianhuang.agent.core.lushu.RecordingSession
import ai.xianhuang.agent.core.lushu.RecordingStop
import ai.xianhuang.agent.core.lushu.RecordingTape
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import android.graphics.Rect
import android.view.MotionEvent
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 一次录制路书在副屏上的那一段(设计见 docs/dev/route-recording.md):用户在对话页小窗(拉满)里亲手操作副屏,
 * 任务把触摸转给副屏前先交给这里([touch]),副屏上的无障碍事件也交给这里([event]);按 [RecordingTape] 记成路线步骤。
 * 左上角「录完了」([handBack])、闲晃退到后台或无障碍关掉([lose])时结束,[done] 完成。只在副屏上录,主屏上的一概不记。
 */
class SecondScreenRecording(
    session: RecordingSession,
    /**
     * 此刻的 Huanger 屏:出不了帧重建屏之后是新的那块(见 TaskRun.ensureFrames),所以每次现取,不在开始时攥住一块。
     * 带子上记的屏号([tapeDisplay])固定用开始时那块的:重建后屏号变了,事件也照样记得进。
     */
    private val display: () -> AgentDisplay?,
    ownPackage: String,
    private val screen: ScreenPort,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    /**
     * 前台模式:在主屏(display 0)上录。用户直接在主屏上点,不经过小窗([touch] 收不到),
     * 点按改从主屏上的无障碍点击事件记(TYPE_VIEW_CLICKED,按被点控件的中心)。
     */
    private val mainScreen: Boolean = false,
    /** 此刻 App 被挪到主屏打字(TaskRun.watchKeyboard 兜底):这期间主屏上的点按也从无障碍点击事件记,照常计步。 */
    private val onMainNow: () -> Boolean = { false },
) {
    /** 录制中 App 为打字被挪到过主屏(结果里如实告诉模型,见 RecordingResult.Rejected.cause)。 */
    @Volatile var movedToMain = false
        private set

    fun movedForTyping() { movedToMain = true }

    private val tapeDisplay: Int = display()?.displayId ?: TAPE_DISPLAY_FALLBACK
    val tape = RecordingTape(session, tapeDisplay, ownPackage, ai.xianhuang.agent.core.assembly.knownTools())
    /** 结束的原因:null 是用户点了「交回」。 */
    val done = CompletableDeferred<RecordingStop?>()
    private val _steps = MutableStateFlow(0)
    /** 已录下的界面步数(和生成路书的门槛同一口径,见 [ai.xianhuang.agent.core.lushu.UiSteps])。 */
    val steps: StateFlow<Int> = _steps.asStateFlow()
    @Volatile var lastScreen: ScreenSnapshot? = null
        private set
    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var readJob: Job? = null

    fun launched(pkg: String) = synchronized(tape) { tape.input(RecordedInput.Launch(tapeDisplay, pkg), now()) }

    /**
     * 小窗里的触摸([x]/[y] 是 0..1,注入副屏之前调):抬起时按一次手势记一步。
     * 返回这一下怎么处理的(写进运行记录的 pip_touch,见 [TouchOutcome]),排查小窗录制丢步用。
     */
    fun touch(action: Int, x: Float, y: Float, eventTime: Long): String {
        if (done.isCompleted) return TouchOutcome.DONE
        if (mainScreen) return TouchOutcome.MAIN_SCREEN
        if (action == MotionEvent.ACTION_DOWN) { downAt = eventTime; downX = x; downY = y; return TouchOutcome.DOWN }
        if (action != MotionEvent.ACTION_UP) return TouchOutcome.IGNORED
        // 按下那一下没交过来(为打字挪到主屏时不记)的抬起,不凭上一次的按下位置凑一步
        if (downAt == 0L) return TouchOutcome.UP_WITHOUT_DOWN
        val started = downAt
        downAt = 0L
        val id = tapeDisplay
        val outcome = synchronized(tape) {
            val pkg = tape.current?.packageName
            val g = RecordingTape.gesture(downX, downY, x, y, eventTime - started)
            when (g) {
                RecordingTape.Gesture.Tap -> tape.input(RecordedInput.Tap(id, pkg, (downX * 999).toInt(), (downY * 999).toInt()), now())
                RecordingTape.Gesture.LongPress -> tape.input(RecordedInput.LongPress(id, pkg, (downX * 999).toInt(), (downY * 999).toInt()), now())
                is RecordingTape.Gesture.Swipe -> tape.input(RecordedInput.Swipe(id, pkg, g.direction), now())
            }
            countSteps()
            TouchOutcome.of(g)
        }
        refresh()
        return outcome
    }

    /** [touch] 的处理结果:写进运行记录 pip_touch 的 rec 字段。 */
    object TouchOutcome {
        const val NONE = "none"
        const val DONE = "done"
        const val MAIN_SCREEN = "main_screen"
        const val DOWN = "down"
        const val IGNORED = "ignored"
        /** 抬起时没有对应的按下(按下那一下在挪主屏期间、或根本没到):这一下不记步。 */
        const val UP_WITHOUT_DOWN = "up_without_down"
        /** 正在为打字挪到主屏,小窗这一下不交给录制。 */
        const val SKIPPED_TYPING = "skipped_typing"
        fun of(g: RecordingTape.Gesture): String = when (g) {
            RecordingTape.Gesture.Tap -> "tap"
            RecordingTape.Gesture.LongPress -> "long_press"
            is RecordingTape.Gesture.Swipe -> "swipe"
        }
    }

    /** 副屏上的无障碍事件:输入框的字变了记一步,界面变了重读一屏(补上动作后的锚点)。 */
    fun event(e: AccessibilityEvent) {
        when (e.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> typed(e)
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> refresh()
            AccessibilityEvent.TYPE_VIEW_CLICKED -> if (mainScreen || onMainNow()) clicked(e)
        }
    }

    /** 主屏录制:用户在主屏上点了一个控件,按它的中心记一步点按(状态栏、系统界面上的不记)。 */
    private fun clicked(e: AccessibilityEvent) {
        if (done.isCompleted) return
        val pkg = e.packageName?.toString()
        val rect = Rect().also { r -> runCatching { e.source }.getOrNull()?.getBoundsInScreen(r) }
        val d = display()
        val at = MainScreenTap.at(pkg, rect.left, rect.top, rect.right, rect.bottom, d?.width ?: 0, d?.height ?: 0) ?: return
        synchronized(tape) {
            tape.input(RecordedInput.Tap(tapeDisplay, pkg, at.first, at.second), now())
            countSteps()
        }
        refresh()
    }

    private fun typed(e: AccessibilityEvent) {
        val src = runCatching { e.source }.getOrNull()
        val password = e.isPassword || src?.isPassword == true
        val rect = Rect().also { r -> src?.getBoundsInScreen(r) }
        val d = display()
        val w = (d?.width ?: 1).coerceAtLeast(1)
        val h = (d?.height ?: 1).coerceAtLeast(1)
        fun n(v: Int, size: Int) = (v * 1000L / size).toInt().coerceIn(0, 999)
        val bounds = if (rect.isEmpty) emptyList() else listOf(n(rect.left, w), n(rect.top, h), n(rect.right, w), n(rect.bottom, h))
        val text = e.text?.joinToString("")?.take(MAX_TEXT).orEmpty()
        synchronized(tape) {
            tape.input(RecordedInput.Typed(tapeDisplay, e.packageName?.toString(), text, password, src?.viewIdResourceName, bounds), now())
            countSteps()
        }
    }

    /** 等界面稳一下再读一屏;连着来的合成一次。 */
    fun refresh() {
        if (readJob?.isActive == true) return
        readJob = scope.launch(Dispatchers.IO) {
            delay(SETTLE_MS)
            val snap = runCatching { screen.peek() }.getOrNull() ?: return@launch
            lastScreen = snap
            synchronized(tape) { tape.screen(snap) }
        }
    }

    private fun countSteps() { _steps.value = ai.xianhuang.agent.core.lushu.UiSteps.count(tape.session.steps) }

    fun handBack() { done.complete(null) }

    fun lose(reason: RecordingStop) {
        synchronized(tape) { tape.phase(RecordingMachine.lost(tape.session, reason, now())) }
        done.complete(reason)
    }

    /** 结束:交回的、停下的都收成 Finished;返回会话和内存里输入过的字。 */
    fun finish(): Pair<RecordingSession, List<String>> = synchronized(tape) {
        readJob?.cancel()
        val s = RecordingMachine.finish(tape.session, now()) ?: tape.session
        s to tape.typedValues
    }

    companion object {
        private const val SETTLE_MS = 350L
        private const val MAX_TEXT = 200
        /** 开始时还没有屏(不会发生:开始录制前已经打开了 App);带子只比较相等,随便一个不会和主屏混的数。 */
        private const val TAPE_DISPLAY_FALLBACK = Int.MAX_VALUE
    }
}
