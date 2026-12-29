package ai.xianhuang.agent.task

/**
 * 接管中点了副屏上的输入框之后,每隔一会儿看一眼,判下一步(见 TaskRun.watchKeyboard):
 * 键盘出来了、读不到输入法状态、点的不是输入框就不管;是输入框、键盘迟迟不出来就把 App 挪到主屏打字。
 * 按在 App 自己的按键、按钮上不算点输入框,哪怕屏上有个框拿着输入焦点(计算器的算式栏,见 [tappedField])。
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

    /**
     * 抬手那一下是不是冲着输入框去的(「看到过输入框」,即 [next] 的 editorSeen;一直看,看到一次就算):
     * 点的位置上有可编辑的节点([onEditor]);或者屏上有拿着输入焦点的可编辑框([editorFocused]:输入法认不上窗口时、
     * 自绘界面里,点的位置上不一定读得出可编辑的节点),而这一下不是按在 App 自己的别的控件上。
     *
     * [pressedOtherControl]:点的位置落在一个可点、不可编辑、也不包着那个输入框的控件上,见 [otherControl]。
     * 0.7.3.5 红米 R8:小米计算器的算式栏是带光标的输入栏(按第一个数字键它就拿到输入焦点),它自己从不呼出输入法。
     * 接管中按数字键「1」被当成点了输入框,输入法连着却 4 秒没出键盘,整个计算器被挪到主屏,还在主屏同一位置补点了两下「1」。
     * 按的是按键不是输入框:不看门、不挪。
     */
    fun tappedField(onEditor: Boolean, editorFocused: Boolean, pressedOtherControl: Boolean): Boolean =
        onEditor || (editorFocused && !pressedOtherControl)

    /**
     * 点的位置上那些可点、不可编辑的节点([clickablesAtTap],各是屏上的 [左, 上, 右, 下])里,有没有不包着拿焦点的输入框
     * ([focusedEditor],没有为 null)的:有就是按在了别的控件上(数字键、按钮、列表项)。
     * 包着输入框的(搜索栏的外框、整页可点的容器)不算别的控件:点它多半就是要往那个框里打字。
     */
    fun otherControl(clickablesAtTap: List<IntArray>, focusedEditor: IntArray?): Boolean =
        clickablesAtTap.any { c -> focusedEditor == null || !(c[0] <= focusedEditor[0] && c[1] <= focusedEditor[1] && c[2] >= focusedEditor[2] && c[3] >= focusedEditor[3]) }

    /** 写进运行记录 keyboard_watch 的 verdict(见 DisplayLifecycle.KEYBOARD_WATCH)。 */
    fun label(v: Verdict): String = when (v) {
        Verdict.Wait -> "wait"; Verdict.Shown -> "shown"; Verdict.Unknown -> "unknown"
        Verdict.NotAField -> "not_a_field"; Verdict.Move -> "move"
    }
}
