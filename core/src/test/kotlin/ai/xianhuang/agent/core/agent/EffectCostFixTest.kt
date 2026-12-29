package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.rules.Tier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0732 E 开评测没过门槛的两处:
 * 1. we-alarm-set 3 次全被对账退回:phone_set_alarm 已经由系统 Provider 自核出 done_verified,交回前复核还要再读一次;
 * 2. we-set-rotate 第 2 次:账本标了未确认,正文第一句仍是「已确认：自动旋转现在是关闭状态」。
 */
class EffectCostFixTest {
    private var now = 0L
    private var obsId = 0
    private val ledger = EffectLedger({ now })
    private val clock = "com.sec.android.app.clockpackage"

    private fun read(text: String, place: String = clock) = Observation(ObsKind.Read, text, place = Place.app(place), id = ++obsId, atMs = now)

    // eon143 alarm-set 第 1 次原样:{"tool":"phone_set_alarm","kind":"create","target":"06:47","status":"done_verified","evidence":"系统的下一个闹钟 06:47"}
    private fun providerAlarm(by: String = EffectEvidence.PROVIDER, status: EffectStatus = EffectStatus.DoneVerified) =
        ledger.record(1, "c1", "phone_set_alarm", EffectKind.Create, "06:47", EffectExpect.Present("06:47", clock),
            status, if (status == EffectStatus.DoneVerified) EffectEvidence(by, "系统的下一个闹钟 06:47") else null, obsId, atMs = now)

    @Test fun providerVerifiedAlarmIsNotBounced() {
        val gate = EffectGate(ledger) { Tier.On }
        val e = providerAlarm()
        assertEquals(EffectGate.Before.Pass, gate.beforeAnswer(obsId))
        val a = gate.afterAnswer("好了，明早 06:47 的闹钟已经设好。", child = false)
        assertEquals("好了，明早 06:47 的闹钟已经设好。", a.answer)
        assertTrue(a.unconfirmed.isEmpty())
        assertEquals(EffectStatus.DoneVerified, e.status)
        assertEquals("已做成并确认:新建 06:47", ledger.handback("x").lines().first())
    }

    // 反例:只有 ok、没有 done_verified(工具只派发了,check=earlier_alarm_first / not_seen)→ 仍退回
    @Test fun dispatchedAlarmStillBounces() {
        val gate = EffectGate(ledger) { Tier.On }
        providerAlarm(status = EffectStatus.Dispatched)
        assertTrue(gate.beforeAnswer(obsId) is EffectGate.Before.Bounce)
    }

    // 反例:别的自核来源(tool_check、readback)照旧要在交回前再读;by=provider 但期望表达不了的也不算
    @Test fun otherVerifiedSourcesStillNeedReread() {
        val gate = EffectGate(ledger) { Tier.On }
        providerAlarm(by = "tool_check")
        assertTrue(gate.beforeAnswer(obsId) is EffectGate.Before.Bounce)
        val l2 = EffectLedger({ now })
        l2.record(1, "c1", "x", EffectKind.Create, "x", EffectExpect.None, EffectStatus.DoneVerified, EffectEvidence(EffectEvidence.PROVIDER, "x"), 0)
        assertEquals(1, l2.noExpect().size)
    }

    // 反例:屏幕里点「保存」(编辑闹钟)只是派发了,照旧要求读回
    @Test fun screenSaveTapStillBounces() {
        val gate = EffectGate(ledger) { Tier.On }
        ledger.record(16, "c16", "phone_tap", EffectKind.Edit, "保存", EffectExpect.Present("06:38", clock),
            EffectStatus.Dispatched, null, obsId, atMs = now)
        assertTrue(gate.beforeAnswer(obsId) is EffectGate.Before.Bounce)
    }

    // eon143 set-rotate 第 2 次原句:正文「已确认：自动旋转现在是关闭状态」,账本 accelerometer_rotation 未确认
    private val rotateAnswer = "已确认：自动旋转现在是关闭状态（刚又读了一次，仍是关的），手机已锁定为竖屏。\n\n- 改之前：自动旋转开着\n- 改之后：自动旋转关着"

    private fun rotate() = ledger.record(19, "c19", "phone_system_command", EffectKind.Set, "accelerometer_rotation",
        EffectExpect.Value("accelerometer_rotation", "0"), EffectStatus.Dispatched, null, obsId, atMs = now)

    private fun rotateRun(handback: Tier): EffectGate.After {
        val gate = EffectGate(ledger, handback = { handback }) { Tier.On }
        rotate()
        assertTrue(gate.beforeAnswer(obsId) is EffectGate.Before.Bounce)
        now += 3_000
        ledger.noteRead(read("accelerometer_rotation=1", "com.android.settings"))   // 系统改回了 1
        return gate.afterAnswer(rotateAnswer, child = false)
    }

    @Test fun unconfirmedWriteIsNotClaimedConfirmed() {
        val a = rotateRun(Tier.On)
        assertFalse(a.answer, "已确认" in a.answer)
        assertTrue(a.answer, a.answer.startsWith("做了但没确认：自动旋转"))
        assertTrue(a.answer, a.answer.endsWith("(这一步没能确认:设置 accelerometer_rotation。)"))
    }

    // 反例:e.handback 不是 on 时正文不动(只附句,和 B0/B5 一样)
    @Test fun handbackOffKeepsBody() {
        val a = rotateRun(Tier.Shadow)
        assertTrue(a.answer, a.answer.startsWith("已确认：自动旋转"))
    }

    // 反例:真确认了的照常说已确认;同一回答里点名已确认那一笔的句子保留,点名未确认那一笔的降级
    @Test fun confirmedWriteKeepsItsClaim() {
        val gate = EffectGate(ledger, handback = { Tier.On }) { Tier.On }
        val e = rotate()
        now += 3_000
        assertTrue(gate.beforeAnswer(obsId) is EffectGate.Before.Bounce)
        ledger.noteRead(read("accelerometer_rotation 0", "com.android.settings"))
        assertEquals(obsId, e.finalObsId)
        val ok = gate.afterAnswer(rotateAnswer, child = false)
        assertEquals(rotateAnswer, ok.answer)

        val l = EffectLedger({ now })
        l.record(1, "c1", "phone_set_alarm", EffectKind.Create, "06:47", EffectExpect.Present("06:47", clock),
            EffectStatus.DoneVerified, EffectEvidence(EffectEvidence.PROVIDER, "系统的下一个闹钟 06:47"), 0, atMs = now)
        l.record(2, "c2", "phone_tap", EffectKind.Delete, "07:30", EffectExpect.Absent("07:30", clock, "闹钟"), EffectStatus.Dispatched, null, 0, atMs = now)
        val g2 = EffectGate(l, handback = { Tier.On }) { Tier.On }
        g2.beforeAnswer(0)
        val mixed = g2.afterAnswer("06:47 的闹钟已确认设好。07:30 的闹钟已删除，已确认。", child = false)
        assertTrue(mixed.answer, mixed.answer.startsWith("06:47 的闹钟已确认设好。07:30 的闹钟已删除，做了但没确认。"))
    }

    // 「没能确认」「未完成」不是说成,不动
    @Test fun negatedWordsUntouched() {
        val e = rotate()
        val s = "这一步没能确认，也未完成。"
        assertEquals(s, EffectClaim.soften(s, listOf(e), emptyList()))
    }
}
