package ai.xianhuang.agent.capsule

import ai.xianhuang.agent.cap.phone.a11y.HoldGesture
import ai.xianhuang.agent.i18n.ChineseTexts
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** 胶囊长按说话:松开时发送还是取消(上滑进取消区)、长按和拖动怎么分、发出后胶囊上闪的那句。 */
@OptIn(ExperimentalCoroutinesApi::class)
class CapsuleVoiceTest {
    @get:Rule val texts = ChineseTexts()

    // 和输入栏一样:往上滑过 80 进取消区
    private val lift = 80f

    @Test fun releaseWhereItWasPressedSends() {
        assertEquals(CapsuleVoice.Drop.Send, CapsuleVoice.drop(pressY = 1000f, y = 1000f, liftPx = lift))
    }

    @Test fun smallSlideUpStillSends() {
        assertEquals(CapsuleVoice.Drop.Send, CapsuleVoice.drop(1000f, 930f, lift))
        // 正好到阈值还不算,过了才算
        assertEquals(CapsuleVoice.Drop.Send, CapsuleVoice.drop(1000f, 920f, lift))
    }

    @Test fun slideUpPastTheLiftCancels() {
        assertEquals(CapsuleVoice.Drop.Cancel, CapsuleVoice.drop(1000f, 919f, lift))
        assertEquals(CapsuleVoice.Drop.Cancel, CapsuleVoice.drop(1000f, 200f, lift))
    }

    @Test fun slideDownOrSidewaysSends() {
        assertEquals(CapsuleVoice.Drop.Send, CapsuleVoice.drop(1000f, 1300f, lift))
    }

    @Test fun cancelLiftIsTheUsualDistanceWithRoomAbove() {
        assertEquals(80f, CapsuleVoice.cancelLift(pressY = 1200f, liftPx = 80f, minPx = 32f), 0.001f)
    }

    @Test fun cancelLiftShrinksNearTheTopButNotBelowTheMinimum() {
        // 胶囊在屏幕顶上:手指上面只有 100,按六成算 60
        assertEquals(60f, CapsuleVoice.cancelLift(pressY = 100f, liftPx = 80f, minPx = 32f), 0.001f)
        // 再靠上也不少于 32,手指一抖不会取消
        assertEquals(32f, CapsuleVoice.cancelLift(pressY = 20f, liftPx = 80f, minPx = 32f), 0.001f)
    }

    @Test fun smallMoveThenTimeoutIsHold() {
        val g = HoldGesture(slopPx = 8f)
        assertEquals(HoldGesture.Kind.Tap, g.down())
        assertEquals(HoldGesture.Kind.Tap, g.move(5f))
        assertEquals(HoldGesture.Kind.Hold, g.timeout())
        // 长按以后再怎么移都还是长按,不变成拖
        assertEquals(HoldGesture.Kind.Hold, g.move(200f))
    }

    @Test fun movedPastSlopFirstIsDragAndNeverHold() {
        val g = HoldGesture(slopPx = 8f)
        g.down()
        assertEquals(HoldGesture.Kind.Drag, g.move(20f))
        assertEquals(HoldGesture.Kind.Drag, g.timeout())
        assertEquals(HoldGesture.Kind.Drag, g.move(2f))
    }

    @Test fun newDownStartsOver() {
        val g = HoldGesture(slopPx = 8f)
        g.down()
        g.move(20f)
        assertEquals(HoldGesture.Kind.Tap, g.down())
        assertEquals(HoldGesture.Kind.Hold, g.timeout())
    }

    @Test fun sentNoteSaysWhatHappenedWithTheFirstWords() {
        assertEquals("已插话：要下午三点以后的，二等座…", CapsuleVoice.sent(CardInputKind.Steer, "要下午三点以后的，二等座靠窗"))
        assertEquals("已回答：明天上午", CapsuleVoice.sent(CardInputKind.Answer, "明天上午"))
        assertEquals("已发出：查一下天气", CapsuleVoice.sent(CardInputKind.Continue, "查一下天气"))
        assertEquals("已发出：查一下天气", CapsuleVoice.sent(CardInputKind.Start, "查一下天气"))
    }

    // U-4 原句:任务已结束或 submit 返回 null(没发出去)时胶囊照样闪「已回答」;现在没发出不给提示,字放回输入框
    @Test fun noSentNoteWhenNothingWasSent() {
        assertEquals(null, CapsuleVoice.sentNote(CardInputKind.Answer, "明天上午", null))
        assertEquals(null, CapsuleVoice.sentNote(CardInputKind.Steer, "要靠窗", null))
        // 反例:真发出去了照旧闪「已回答」
        assertEquals("已回答：明天上午", CapsuleVoice.sentNote(CardInputKind.Answer, "明天上午", "c1"))
    }

    // 松开后引擎一直不给结果:到时限一定要收尾,面板不能永远停在「转文字…」(#567)
    @Test fun waitFiresWhenTheSessionNeverAnswers() = runTest {
        var fired = 0
        val wait = VoiceWait(backgroundScope) { fired++ }
        wait.arm(8_000)
        advanceTimeBy(7_999)
        runCurrent()
        assertEquals(0, fired)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, fired)
    }

    @Test fun waitCancelledByTheResultDoesNotFire() = runTest {
        var fired = 0
        val wait = VoiceWait(backgroundScope) { fired++ }
        wait.arm(8_000)
        advanceTimeBy(1_000)
        // 会话按时交出结果:面板已经收起,兜底不再开火
        wait.cancel()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(0, fired)
    }

    @Test fun armAgainRestartsTheWait() = runTest {
        var fired = 0
        val wait = VoiceWait(backgroundScope) { fired++ }
        wait.arm(8_000)
        advanceTimeBy(5_000)
        // 重新按住:上一段的兜底作废,从这次松开重新算
        wait.arm(8_000)
        advanceTimeBy(7_999)
        runCurrent()
        assertEquals(0, fired)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, fired)
    }
}
