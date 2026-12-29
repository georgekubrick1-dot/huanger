package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.eta.EtaShown
import ai.xianhuang.agent.core.eta.EtaView
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.i18n.ResFileTexts
import ai.xianhuang.agent.i18n.UiText
import ai.xianhuang.agent.task.TaskService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Locale

/** 状态栏上「约几步、约多久」的说法(0.7.3.20):前面是已经走到的,「约」后面是估的总数。 */
class EtaCopyTest {
    @get:Rule val texts = ChineseTexts()

    private val eta = EtaView(EtaShown(8, 60_000))

    @Test fun headGoesFromLongToShort() {
        assertEquals(listOf("第 3 步/约 8 步 · 25 秒/约 1 分钟", "3/约 8 步 · 25 秒/约 1 分钟", "3/约 8 步 · 约 1 分钟", "3/约 8 步"), EtaCopy.head(3, 25_400, eta))
        // 还没开始第一步:只写总数
        assertEquals("约 8 步 · 3 秒/约 1 分钟", EtaCopy.head(0, 3_000, eta).first())
        // 还没估出来:不空着
        assertEquals(listOf("5 秒 · 估算中"), EtaCopy.head(0, 5_000, EtaView(null)))
        // 界面不知道什么时候开始的:只写步数
        assertEquals("第 3 步/约 8 步", EtaCopy.head(3, null, eta).first())
    }

    /** 停下来等用户:要等多久说不准,只写用掉的。 */
    @Test fun waitingShowsNoTotalTime() {
        assertEquals("第 3 步/约 8 步 · 2 分 5 秒", EtaCopy.head(3, 125_000, eta.copy(waiting = true)).first())
        assertEquals("2:05", EtaCopy.clock(125_000, eta.copy(waiting = true)))
    }

    /** 步数、用时先到界面,估算晚一拍:也不写成「第 9 步/约 8 步」「1 分 5 秒/约 1 分钟」。 */
    @Test fun neverPastTheEstimate() {
        assertEquals("第 9 步/约 10 步 · 1 分 5 秒/约 1 分 30 秒", EtaCopy.head(9, 65_000, eta).first())
        assertEquals("第 8 步，估计共 9 步", EtaCopy.spoken(8, eta))
        assertEquals("1:05/约 1:30", EtaCopy.clock(65_000, eta))
    }

    @Test fun withoutAnEstimateNothingChanges() {
        assertEquals("第 3 步", EtaCopy.spoken(3, null))
        assertEquals("第 3 步", EtaCopy.spoken(3, EtaView(null)))
        assertEquals("0:25", EtaCopy.clock(25_000, null))
        assertEquals("第 3 步：打开设置", EtaCopy.note(3, "打开设置", null))
    }

    @Test fun notificationCarriesTheTotal() {
        val state = TaskState.Running(3, "打开设置找到蓝牙", "phone_tap")
        assertEquals("第 3 步/约 8 步：打开设置找到蓝牙", TaskService.describe(state, eta = eta).second)
        assertEquals("第 3 步/约 8 步", TaskService.describe(TaskState.Running(3, ""), eta = eta).second)
        assertEquals("第 3 步：打开设置找到蓝牙", TaskService.describe(state).second)
    }

    @Test fun roundTimesReadNaturally() {
        assertEquals(listOf("50 秒", "1 分钟", "1 分 30 秒", "12 分钟", "1 小时", "1 小时 30 分", "3 小时"),
            listOf(50L, 60, 90, 720, 3_600, 5_400, 10_800).map { EtaCopy.about(it * 1000) })
    }

    /** 十种语言都写得出来:数字都在,已经走到的写在估的总数前面,「约」的记号在总数那边。 */
    @Test fun everyLanguage() {
        val expected = mapOf(
            "values" to "Step 3 of ~8 · 25 s of ~1 min", "values-zh" to "第 3 步/约 8 步 · 25 秒/约 1 分钟",
            "values-b+zh+Hant" to "第 3 步/約 8 步 · 25 秒/約 1 分鐘", "values-ja" to "ステップ 3/約 8 · 25 秒/約 1 分",
            "values-ko" to "3단계/약 8단계 · 25초/약 1분", "values-es" to "Paso 3 de ~8 · 25 s de ~1 min",
            "values-pt" to "Passo 3 de ~8 · 25 s de ~1 min", "values-ru" to "Шаг 3 из ~8 · 25 с из ~1 мин",
            "values-in" to "Langkah 3 dari ~8 · 25 dtk dari ~1 mnt", "values-ar" to "الخطوة 3 من نحو 8 · 25 ث من نحو 1 د",
        )
        for ((folder, long) in expected) {
            UiText.source = ResFileTexts(folder, Locale.ENGLISH)
            val heads = EtaCopy.head(3, 25_000, eta)
            assertEquals(folder, long, heads.first())
            assertTrue("$folder: $heads", heads.size == 4 && heads.zipWithNext().all { (a, b) -> a.length >= b.length })
            for (s in heads + EtaCopy.spoken(3, eta) + EtaCopy.note(3, "x", eta)) assertTrue("$folder: $s", s.indexOf('3') in 0 until s.indexOf('8'))
            assertTrue(folder, EtaCopy.head(0, 5_000, EtaView(null)).single().length > 5)
        }
    }
}
