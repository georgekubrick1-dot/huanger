package ai.xianhuang.agent.core.agent

/**
 * 在系统时钟 App 的界面里一格一格地操作(拨时间轮盘、点日期选择器)要有上限(0.7.2.1:魅族 Flyme 时钟不认 SKIP_UI,
 * 落到 SetAlarmActivity,模型拨轮盘 51 步、7 分 50 秒;冒烟时 deskclock 的日期选择器卡在第 13 步约 9 分钟)。
 *
 * 动作所在的 App 是时钟([isClock]),本任务在时钟里累计到 [LIMIT] 步,就提醒一次:停下别再拨,
 * 已在时钟里填好的就让用户自己点保存,否则保留日程、如实告诉用户;到 [HARD_LIMIT] 步还在时钟里就交还用户(结束这一轮)。
 * 只数在时钟里的步数,离开时钟不清零(兜圈来回切也算)。引擎层的兜圈识别另由 loopGuard 负责,这里不碰。
 */
internal class ClockScreenSteps(
    /** 这次是删除/关闭既有闹钟:要长按、多选、点删除,步数天然多,上限放宽一倍(0.7.2.8 8b93 删闹钟撞 16 步上限被强制结束)。 */
    val deleting: Boolean = false,
) {
    private val limit = if (deleting) LIMIT * 2 else LIMIT
    private val hardLimit = if (deleting) HARD_LIMIT * 2 else HARD_LIMIT
    private var steps = 0
    private var nudged = false

    enum class Verdict { None, Nudge, HandBack }

    fun after(pkg: String?): Verdict {
        if (!isClock(pkg)) return Verdict.None
        steps++
        return when {
            steps >= hardLimit -> Verdict.HandBack
            steps >= limit && !nudged -> { nudged = true; Verdict.Nudge }
            else -> Verdict.None
        }
    }

    /** 本次提醒和交还时说的步数。 */
    val nudgeAt get() = limit
    val handBackAt get() = hardLimit

    companion object {
        /** 用户这句话是在删、关、清既有闹钟。 */
        fun deletes(words: String): Boolean = DELETE.containsMatchIn(words)
        private val DELETE = Regex("闹钟.{0,12}(?:删|关掉|关闭|清掉|去掉)|(?:删|关掉|关闭|清掉|去掉).{0,12}闹钟|(?i)(?:delete|remove|turn off).{0,20}alarm")

        const val LIMIT = 8
        const val HARD_LIMIT = 16

        /** 各家时钟的包名(AOSP / 谷歌 / 小米 / OPPO·一加 / vivo / 华为·荣耀 / 三星 / 魅族)。 */
        private val CLOCKS = setOf(
            "com.android.deskclock", "com.google.android.deskclock", "com.android.alarmclock",
            "com.coloros.alarmclock", "com.oneplus.deskclock", "com.oplus.alarmclock", "com.vivo.alarmclock",
            "com.huawei.deskclock", "com.hihonor.deskclock", "com.sec.android.app.clockpackage", "com.meizu.flyme.alarmclock",
        )

        fun isClock(pkg: String?): Boolean = pkg != null && (pkg in CLOCKS || pkg.endsWith(".deskclock") || pkg.endsWith(".alarmclock"))
    }
}
