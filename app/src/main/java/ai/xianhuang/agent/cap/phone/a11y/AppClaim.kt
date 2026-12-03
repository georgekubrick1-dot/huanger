package ai.xianhuang.agent.cap.phone.a11y

/**
 * 并行任务时,Huanger 屏上此刻最上面的 App 归不归本任务用(同一 App 占用登记的最后一道关,见 docs/dev/parallel-tasks.md)。
 *
 * 打开 App 的几个入口(phone_launch_app、phone_open_link、分享、系统动作)启动前就占;但点按、返回、系统命令也会把别的 App
 * 带到这块屏上(从 App 里跳进系统设置、设置首页搜进某一页、`am start`)。这些不经入口的,在下一次改屏动作前补占:
 * 占得到就照做;另一个任务正用着(它的屏上有这个 App,或登记里是它且它还在用)就不做,报「正被另一个任务占用」。
 *
 * 不占的:没有 App、Huanger 自己、桌面、系统的选择器和权限框一类的纯弹窗([exempt],同 [AppSwitch] 的 partOfTask)。
 * 系统设置不在其中:它是一个完整的 App,两个任务同时改设置会互相覆盖。
 */
internal object AppClaim {
    sealed interface Verdict {
        /** 不用占(没有 App 或是弹窗一类)。 */
        data object Exempt : Verdict
        /** 本任务占着(或刚占下),照做。 */
        data object Mine : Verdict
        /** 另一个任务正用着 [packageName]:不做。 */
        data class Busy(val packageName: String) : Verdict
    }

    /**
     * [top] 是此刻最上面的包;[onOtherDisplay] 问它是否正开在 Huanger 的另一块屏上;[reserve] 替本任务占(另一任务占着且还在用时为 false)。
     * 先看别的屏(系统会把整个任务挪过来,等于抢走),再占登记;两个都只在需要时问。
     */
    fun decide(top: String?, exempt: (String) -> Boolean, onOtherDisplay: (String) -> Boolean, reserve: (String) -> Boolean): Verdict {
        if (top == null || exempt(top)) return Verdict.Exempt
        if (onOtherDisplay(top) || !reserve(top)) return Verdict.Busy(top)
        return Verdict.Mine
    }

    /** 系统命令在启动页面(am start、cmd activity start、monkey -p):并行时不经占用登记,一律不执行。 */
    private val LAUNCH = Regex("""(?:^|[;&|(\s])(?:am\s+(?:start|start-activity)\b|cmd\s+activity\s+start(?:-activity)?\b|monkey\s+(?:.*\s)?-p\s)""")

    fun launchesActivity(command: String): Boolean = LAUNCH.containsMatchIn(command)
}
