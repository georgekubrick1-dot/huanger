package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.general.AlarmDay
import java.time.LocalDate

/**
 * 闹钟定不到用户说的那一天时,不许绕过 `alarm_wrong_day`(0.7.2.1 荣耀回归问题 8:「明天 9 点」→「改成闹钟吧」,
 * 模型进 com.hihonor.deskclock 手动建了个每周一 09:00 的重复闹钟,还回「已经改成闹钟了」)。纯函数。
 *
 * - [launchBlocked]:用户说的是以后某天(明天、后天……)、本轮系统闹钟又没设成,就不让打开时钟 App 去新建、编辑闹钟。
 *   用户自己要「打开时钟」看、删闹钟时不拦(原话里没有以后的日子)。
 * - [claimsAlarm]:回答说「改成闹钟了 / 闹钟设好了」,本轮却没有一次 phone_set_alarm 真设成。
 */
internal object ClockAlarmGuard {
    const val ERROR = "clock_alarm_needs_date"

    private val CLAIM = Regex("(?:改成|换成|设成|设好|定好|设置好|已设|已定|建好)(?:了)?[^。！!？?\\n]{0,6}闹钟|闹钟[^。！!？?\\n]{0,8}(?:设好|定好|设置好|建好|已设|已定|会响|准时响)")

    /** 删、关、看已有闹钟(0.7.2.10 回归 7602 A6:「把明天7点23分那个闹钟删掉」被当成新建拦下)。 */
    // L-9:改已有闹钟(改到 / 改为 / 调到 / 挪到)也算管理已有闹钟;「改成闹钟」仍按新建(CREATE)
    private val MANAGE = Regex("删|关掉|关闭|关了|取消|看看|看下|看一下|查|改到|改为|调到|挪到|推迟到|提前到")
    private val CREATE = Regex("设|定个|定一个|建|改成|换成|加个|加一个|新增|提醒我|叫我")

    /** 最近一句是删除、查看已有闹钟,且不是要新建、改成闹钟。 */
    fun managesExisting(utterances: List<String>): Boolean {
        val last = utterances.lastOrNull() ?: return false
        return MANAGE.containsMatchIn(last) && !CREATE.containsMatchIn(last)
    }

    fun launchBlocked(pkg: String?, utterances: List<String>, today: LocalDate, alarmSet: Boolean): Boolean =
        !alarmSet && ClockScreenSteps.isClock(pkg) && AlarmDay.said(utterances, today) != null && !managesExisting(utterances)

    fun claimsAlarm(answer: String, alarmSet: Boolean): Boolean = !alarmSet && CLAIM.containsMatchIn(answer)
}
