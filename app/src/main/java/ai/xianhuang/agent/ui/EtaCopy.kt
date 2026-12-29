package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.eta.EtaShown
import ai.xianhuang.agent.core.eta.EtaView
import ai.xianhuang.agent.i18n.tr

/**
 * 步数和用时估算的说法(0.7.3.20)。前面是已经走到的,「约」(英文 ~)后面是估的总数:「第 3 步/约 8 步 · 25 秒/约 1 分钟」。
 * 停下来等用户时不写总时长;还没估出来写「估算中」。
 */
object EtaCopy {
    /**
     * 吊顶在跑时那一行,从长到短几种写法;画的时候取头一种放得下的(见 [FittingLine])。[step] 是走到第几步(0 = 还没开始第一步)。
     * 有估算时总是四种(可能有相同的):画的那边按第几种记着,一轮里只往短的换。
     */
    fun head(step: Int, elapsedMs: Long?, eta: EtaView): List<String> {
        val used = elapsedMs?.let { RunMetricsCopy.duration(it / 1000 * 1000) }
        val shown = eta.shown ?: return listOf(listOfNotNull(used, tr(R.string.chat_eta_pending)).joinToString(" · "))
        val total = total(step, shown)
        val whole = if (used == null || eta.waiting) null else about(EtaShown.keepAhead(shown.ms, elapsedMs))
        val time = if (whole == null) used else tr(R.string.chat_eta_time, used, whole)
        val long = if (step > 0) tr(R.string.chat_eta_steps, step, total) else tr(R.string.chat_eta_total, total)
        val short = if (step > 0) tr(R.string.chat_eta_steps_short, step, total) else long
        return listOf(listOfNotNull(long, time).joinToString(" · "), listOfNotNull(short, time).joinToString(" · "),
            // 已用时和估的只放得下一个:留估的,用户要看的是还要多久
            listOfNotNull(short, if (whole == null) used else tr(R.string.chat_eta_time_total, whole)).joinToString(" · "), short)
    }

    /** 读屏那一句里的步数:「第 3 步，估计共 8 步」。不带时间(每秒变,见 [ElapsedClock])。 */
    fun spoken(step: Int, eta: EtaView?): String =
        eta?.shown?.let { tr(R.string.chat_eta_spoken, step, total(step, it)) } ?: tr(R.string.chat_work_step, step)

    /** 胶囊卡片上的用时「0:25」后面接估的总时长:「0:25/约 1:00」。没有估算、停下等用户时原样。 */
    fun clock(elapsedMs: Long, eta: EtaView?): String {
        val used = ChatCopy.clock(elapsedMs)
        val ms = eta?.takeIf { !it.waiting }?.shown?.ms ?: return used
        return tr(R.string.chat_eta_time, used, ChatCopy.clock(EtaShown.keepAhead(ms, elapsedMs)))
    }

    /** 进度通知那一句:「第 3 步/约 8 步：打开设置」。 */
    fun note(step: Int, note: String, eta: EtaView?): String =
        eta?.shown?.let { tr(R.string.task_step_note_eta, step, total(step, it), note) } ?: tr(R.string.task_step_note, step, note)

    /** 估的总步数;步数和估算是分两路到界面的,先到的那一刻也不写成「第 9 步/约 8 步」。 */
    private fun total(step: Int, shown: EtaShown): Int = maxOf(shown.steps, step + 1)

    /** 估的时长都在整档上:「50 秒」「1 分钟」「1 分 30 秒」「2 小时」。 */
    fun about(ms: Long): String {
        val s = ms / 1000
        return when {
            s < 60 || (s < 3600 && s % 60 != 0L) -> RunMetricsCopy.duration(ms)
            s < 3600 -> tr(R.string.duration_minutes, s / 60)
            s % 3600 < 60 -> tr(R.string.duration_hours, s / 3600)
            else -> RunMetricsCopy.duration(ms)
        }
    }
}
