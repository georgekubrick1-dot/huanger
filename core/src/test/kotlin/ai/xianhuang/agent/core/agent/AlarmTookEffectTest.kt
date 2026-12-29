package ai.xianhuang.agent.core.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** L-10:alarmSetThisRun 以前只看派发成功,闹钟 App 其实没保存时「改成闹钟了」也照样放行。 */
class AlarmTookEffectTest {
    private fun c(s: String) = Json.parseToJsonElement(s).jsonObject

    // 原句:派发成功但系统报的下一个闹钟里没有它(check=not_seen)
    @Test fun dispatchedButNotSeenIsNotSet() {
        assertFalse(alarmTookEffect(false, c("""{"ok":true,"check":"not_seen"}""")))
    }

    // 反例:核实到了、被更早的挡住、读不到系统闹钟(无反证)仍算设成;出错、开了新建页不算
    @Test fun verifiedOrUnknownCounts() {
        assertTrue(alarmTookEffect(false, c("""{"ok":true,"check":"verified"}""")))
        assertTrue(alarmTookEffect(false, c("""{"ok":true,"check":"earlier_alarm_first"}""")))
        assertTrue(alarmTookEffect(false, c("""{"ok":true,"check":"unknown"}""")))
        assertFalse(alarmTookEffect(true, c("""{"ok":false}""")))
        assertFalse(alarmTookEffect(false, c("""{"ok":true,"screenOpened":true,"check":"not_seen"}""")))
    }
}
