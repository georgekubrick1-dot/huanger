package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 桌面上删掉的东西按位置核对过之后,那几笔删除算已确认,不再进「这一步没能确认」(复验3 vivo_c4b、honor_c4b、13r_c4b_2、vivo_del2)。 */
class EffectLedgerGoneOnScreenTest {
    private val seen = EffectEvidence(EffectEvidence.SCREEN_AFTER, "桌面上原来的位置已经没有第 3 页第 1 排第 3 列的「时钟」")

    @Test fun bothStepsOfOneRemovalAreConfirmedTogether() {
        val l = EffectLedger()
        // 长按菜单的「移除」和紧跟的确认框:同一件事的两笔,都没有可读回的文字期望
        l.record(8, "c8", "phone_tap", EffectKind.Delete, "第 3 页第 1 排第 3 列的「时钟」", EffectExpect.None, EffectStatus.Dispatched, null, 5)
        l.record(11, "c11", "phone_tap", EffectKind.Delete, "第 3 页第 1 排第 3 列的「时钟」", EffectExpect.None, EffectStatus.Dispatched, null, 7)
        assertEquals(2, l.noExpect().size)
        assertEquals(2, l.goneOnScreen(listOf("c8", "c11"), seen))
        assertTrue(l.noExpect().isEmpty() && l.unsettled().isEmpty())
        assertEquals(2, l.confirmed().size)
        assertEquals(0, l.openCount())
        assertEquals(EffectEvidence.SCREEN_AFTER, l.confirmed().first().evidence?.by)
    }

    @Test fun onlyTheNamedOpenDeletesAreTouched() {
        val l = EffectLedger()
        l.record(4, "other", "phone_tap", EffectKind.Delete, "「天气」", EffectExpect.None, EffectStatus.Dispatched, null, 1)
        l.record(5, "send", "phone_tap", EffectKind.Send, "「你好」", EffectExpect.Present("你好"), EffectStatus.Dispatched, null, 2)
        val failed = l.record(6, "failed", "phone_tap", EffectKind.Delete, "「时钟」", EffectExpect.None, EffectStatus.Failed, null, 3)
        assertEquals(0, l.goneOnScreen(listOf("send", "failed", "missing"), seen))
        assertEquals(EffectStatus.Failed, failed.status)
        assertEquals(1, l.noExpect().size)
        assertEquals(1, l.unsettled().size)
    }
}
