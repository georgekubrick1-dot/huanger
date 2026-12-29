package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.rules.Tier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 交出前引擎自己读一次([EffectGate.readBeforeHandOver])。0.7.3.3 对话 4e377dfc:店内搜「湿厕纸」按回车记成一笔发送,
 * 退回后模型只截了图(截图不产生文字读取),回答说搜索结果还在,结尾却追加「这一步没能确认」,运行过程那一步写「生效」。
 */
class EffectHandOverReadTest {
    private var now = 0L
    private val ledger = EffectLedger({ now })
    private var obsId = 0

    private fun read(text: String) = Observation(ObsKind.Read, text, place = Place.app("me.ele"), id = ++obsId, atMs = now)

    private fun search() = ledger.record(88, "c88", "phone_type_text", EffectKind.Send, "「湿厕纸」",
        EffectExpect.Present("湿厕纸"), EffectStatus.Dispatched, null, obsId, atMs = now)

    @Test fun engineReadSettlesWhatTheScreenshotShowed() = runBlocking {
        val gate = EffectGate(ledger) { Tier.On }
        val e = search()
        ledger.noteRead(read("湿厕纸\n德佑三重植萃湿厕纸80片/包"))   // 动作结果附带的那一屏:没过稳定期
        now += 17_000
        assertTrue(gate.beforeAnswer(obsId) is EffectGate.Before.Bounce)
        now += 12_000                                                  // 模型只截了图:账本里没有新的文字读取
        assertEquals(EffectGate.Before.Pass, gate.beforeAnswer(obsId))
        var reads = 0
        val open = gate.readBeforeHandOver { reads++; ledger.noteRead(read("德佑三重植萃湿厕纸80片/包\n¥15.22\n已经到底啦")) }
        assertEquals(1, reads)
        assertEquals(listOf("第88步 发送 「湿厕纸」"), open!!.map { it.label })
        assertEquals(obsId, e.finalObsId)
        val a = gate.afterAnswer("美宜佳店内「湿厕纸」的搜索结果还在。", child = false)
        assertTrue(a.unconfirmed.isEmpty())
        assertEquals("美宜佳店内「湿厕纸」的搜索结果还在。", a.answer)
        assertEquals(EffectStatus.DoneVerified, e.status)
    }

    @Test fun engineReadThatDoesNotMatchStillLeavesItUnconfirmed() = runBlocking {
        val gate = EffectGate(ledger) { Tier.On }
        val e = search()
        now += 3_000
        assertTrue(gate.beforeAnswer(obsId) is EffectGate.Before.Bounce)
        now += 3_000
        gate.readBeforeHandOver { ledger.noteRead(read("没有找到相关商品")) }
        val a = gate.afterAnswer("搜到了。", child = false)
        assertEquals(listOf("第88步 发送 「湿厕纸」"), a.unconfirmed)
        assertTrue(a.answer, a.answer.endsWith("(这一步没能确认:发送 「湿厕纸」。)"))
        assertEquals(EffectStatus.Unconfirmed, e.status)
    }

    @Test fun noReadWhenNothingIsOpenOrNotOn() = runBlocking {
        var reads = 0
        // 账本空
        assertNull(EffectGate(ledger) { Tier.On }.readBeforeHandOver { reads++ })
        // shadow:不改变行为,不多读
        search()
        now += 3_000
        val shadow = EffectGate(ledger) { Tier.Shadow }
        shadow.beforeAnswer(obsId)
        assertNull(shadow.readBeforeHandOver { reads++ })
        // on、已在交回答前读到:不用再读
        val gate = EffectGate(ledger) { Tier.On }
        gate.beforeAnswer(obsId)
        now += 3_000
        ledger.noteRead(read("德佑三重植萃湿厕纸80片/包"))
        assertNull(gate.readBeforeHandOver { reads++ })
        assertEquals(0, reads)
    }

    @Test fun noReadBeforeCloseout() = runBlocking {
        search()
        var reads = 0
        assertNull(EffectGate(ledger) { Tier.On }.readBeforeHandOver { reads++ })
        assertEquals(0, reads)
    }
}
