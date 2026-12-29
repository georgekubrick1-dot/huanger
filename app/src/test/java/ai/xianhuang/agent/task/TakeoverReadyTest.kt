package ai.xianhuang.agent.task

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.5 R2(红米安卓 15):信源小窗打开后第一下点按没反应。第一下触摸时才换到接管屏,换屏的那一刻页面正在重建,
 * 紧跟着注入的按下、抬起被系统丢掉。这里把住「换屏后等页面稳住再送」的判定,和 SidePeek 里的接线。
 */
class TakeoverReadyTest {
    /** 假时钟:sleep 多久就过去多久;[windows] 按当时的时刻给出接管屏上的窗口。 */
    private class Fake(val windows: (Long) -> Set<Int>?) {
        var t = 0L
        var closed = false
        fun run(): TakeoverReady.Outcome =
            TakeoverReady.await(windows = { windows(t) }, aborted = { closed }, now = { t }, sleep = { t += it })
    }

    @Test fun pageAlreadyThereWaitsOnlyTheSettle() {
        val f = Fake { setOf(7) }
        assertEquals(TakeoverReady.Outcome.Ready, f.run())
        assertEquals(TakeoverReady.SETTLE_MS, f.t)
    }

    @Test fun waitsWhileTheTakeoverDisplayHasNoWindowYet() {
        // 真机那一次:换屏返回后约 320 毫秒新窗口才接上
        val f = Fake { if (it < 320) emptySet() else setOf(7) }
        assertEquals(TakeoverReady.Outcome.Ready, f.run())
        assertTrue("窗口出现后还要稳住一段才送,实际 ${f.t}", f.t >= 320 + TakeoverReady.SETTLE_MS)
        assertTrue("不该一直等到上限,实际 ${f.t}", f.t < TakeoverReady.READY_MS)
    }

    @Test fun aRebuiltPageRestartsTheSettle() {
        // 旧窗口先在,随后页面重建:旧的没了,过一会儿换成新的
        val f = Fake {
            when {
                it < 150 -> setOf(1)
                it < 400 -> emptySet()
                else -> setOf(2)
            }
        }
        assertEquals(TakeoverReady.Outcome.Ready, f.run())
        assertTrue("按新窗口出现的时刻重新算,实际 ${f.t}", f.t >= 400 + TakeoverReady.SETTLE_MS)
    }

    @Test fun aWindowSwappedForAnotherRestartsTheSettle() {
        val f = Fake { if (it < 250) setOf(1) else setOf(2) }
        assertEquals(TakeoverReady.Outcome.Ready, f.run())
        assertTrue("换了窗口要重新稳住,实际 ${f.t}", f.t >= 250 + TakeoverReady.SETTLE_MS)
    }

    @Test fun givesUpAtTheCapAndLetsTheTouchGo() {
        val f = Fake { emptySet() }
        assertEquals(TakeoverReady.Outcome.TimedOut, f.run())
        assertEquals(TakeoverReady.READY_MS, f.t)
    }

    @Test fun windowsThatKeepChangingStillEndAtTheCap() {
        val f = Fake { setOf((it / 100).toInt()) }
        assertEquals(TakeoverReady.Outcome.TimedOut, f.run())
        assertEquals(TakeoverReady.READY_MS, f.t)
    }

    @Test fun unreadableWindowsWaitAShortFixedTime() {
        val f = Fake { null }
        assertEquals(TakeoverReady.Outcome.Blind, f.run())
        assertEquals(TakeoverReady.BLIND_MS, f.t)
    }

    @Test fun stopsAtOnceWhenThePeekIsClosed() {
        val closedBefore = Fake { emptySet() }.apply { closed = true }
        assertEquals(TakeoverReady.Outcome.Aborted, closedBefore.run())
        assertEquals(0L, closedBefore.t)

        lateinit var f: Fake
        f = Fake { if (it >= 200) f.closed = true; emptySet() }
        assertEquals(TakeoverReady.Outcome.Aborted, f.run())
        assertTrue("关掉后不再等,实际 ${f.t}", f.t <= 200 + TakeoverReady.POLL_MS)
    }

    @Test fun theCapStaysWellUnderWhatTheSystemTreatsAsAStaleTouch() {
        // 触摸带着手指按下时的时刻送出;系统把过旧的输入事件丢掉(10 秒),等待上限要远小于它
        assertTrue(TakeoverReady.READY_MS + TakeoverReady.SETTLE_MS <= 3_000L)
    }

    @Test fun sidePeekWaitsOnTheTakeoverDisplayBeforeForwardingTouches() {
        val p = "src/main/java/ai/xianhuang/agent/task/SidePeek.kt"
        val src = (File(p).takeIf { it.exists() } ?: File("app/$p")).readText()
        val touch = src.substringAfter("fun touch(").substringBefore("\n    }\n")
        val takeover = touch.indexOf("worker.execute { if (!s.closed) runCatching { takeOver(s) } }")
        val inject = touch.indexOf("s.shell.injectMotion(d.contentDisplayId")
        assertTrue("第一下先排换屏和等待", takeover >= 0)
        assertTrue("触摸排在同一条线上、换屏之后", inject > takeover && touch.substring(inject - 80, inject).contains("worker.execute"))
        val body = src.substringAfter("private fun takeOver(s: Session) {").substringBefore("\n    }\n")
        assertTrue("换屏后等页面稳住", body.indexOf("TakeoverReady.await(") > body.indexOf("d.beginTakeover()"))
        assertTrue("等的是接管屏,关掉时停", body.contains("readyWindowsOn(id)") && body.contains("aborted = { s.closed }"))
        assertTrue("没换屏不等", body.contains("if (id == d.displayId) return"))
    }
}
