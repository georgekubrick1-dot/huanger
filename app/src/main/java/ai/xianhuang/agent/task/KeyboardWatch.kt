package ai.xianhuang.agent.task

/**
 * 接管中点了副屏上的输入框之后,每隔一会儿看一眼,判下一步(见 TaskRun.watchKeyboard):
 * 键盘出来了、读不到输入法状态、点的不是输入框就不管;是输入框、键盘迟迟不出来就把 App 挪到主屏打字。
 *
 * 「是不是输入框」不只在抬手那一下看:慢的机器上(魅族 Flyme 实测)输入框拿到焦点、无障碍树报出来都要晚一些,
 * 抬手后一下子看不到就当成没点到框,兜底就不会触发——在 [EDITOR_WAIT_MS] 内一直看,看到过一次就算。
 */
internal object KeyboardWatch {
    enum class Verdict { Wait, Shown, Unknown, NotAField, Move }

    /** 这么久都没看到输入框(点的位置、输入焦点),就当点的不是输入框。 */
    const val EDITOR_WAIT_MS = 1_500L
    /** 点了输入框这么久键盘还没弹出来,就挪到主屏打字。 */
    const val WAIT_MS = 1_500L
    /** 输入法已经连上那个框、键盘还没出来时最多再等到这么久。 */
    const val BOUND_WAIT_MS = 4_000L

    /**
     * @param waitedMs 从第一次看起过了多久
     * @param editorSeen 到现在为止看到过点的是输入框
     * @param ime 输入法对那块屏的状态(TakeoverIme.state):2 显示着,1 连着没显示,0 没连着,<0 读不到
     */
    fun next(waitedMs: Long, editorSeen: Boolean, ime: Int): Verdict = when {
        ime == 2 -> Verdict.Shown
        ime < 0 -> Verdict.Unknown
        !editorSeen -> if (waitedMs >= EDITOR_WAIT_MS) Verdict.NotAField else Verdict.Wait
        waitedMs >= WAIT_MS && (ime == 0 || waitedMs >= BOUND_WAIT_MS) -> Verdict.Move
        else -> Verdict.Wait
    }

    /** 写进运行记录 keyboard_watch 的 verdict(见 DisplayLifecycle.KEYBOARD_WATCH)。 */
    fun label(v: Verdict): String = when (v) {
        Verdict.Wait -> "wait"; Verdict.Shown -> "shown"; Verdict.Unknown -> "unknown"
        Verdict.NotAField -> "not_a_field"; Verdict.Move -> "move"
    }
}
