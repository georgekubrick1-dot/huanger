package ai.xianhuang.agent.cap.phone.display

import ai.xianhuang.agent.cap.phone.display.FrameReady.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayLifecycleTest {
    @Test fun detailSkipsNullsAndKeepsOneLine() {
        val d = DisplayLifecycle.detail("display" to 12, "package" to null, "reason" to "task end", "content" to 15)
        assertEquals("display=12 reason=task_end content=15", d)
        assertEquals(mapOf("display" to "12", "reason" to "task_end", "content" to "15"), DisplayLifecycle.parse(d))
    }

    @Test fun eventNamesMatchTheFeedbackReport() {
        // 反馈 XH2-005 和复测文档里点名要看的事件名,改名要同时改文档
        assertEquals(
            listOf("display_created", "display_released", "surface_bound", "task_moved", "frame_black", "frame_check"),
            listOf(DisplayLifecycle.CREATED, DisplayLifecycle.RELEASED, DisplayLifecycle.SURFACE_BOUND,
                DisplayLifecycle.TASK_MOVED, DisplayLifecycle.FRAME_BLACK, DisplayLifecycle.FRAME_CHECK),
        )
    }

    @Test fun oldHelperWithoutBeginTakeoverOnFallsBack() {
        // 覆盖升级后老助手还活着:未知事务号 Binder 回 0;新助手失败回 -1。都退回换 Surface 的老做法
        assertEquals(TakeoverRoute.FALLBACK, TakeoverRoute.of(id = 0, displayId = 12, released = false))
        assertEquals(TakeoverRoute.FALLBACK, TakeoverRoute.of(id = -1, displayId = 12, released = false))
    }

    @Test fun displayWithoutTakeoverScreenStaysOnItsOwnReader() {
        // 小米/魅族/模拟器等不需要接管屏的:返回原屏号,不用单独的 reader
        assertEquals(TakeoverRoute.SAME_DISPLAY, TakeoverRoute.of(id = 12, displayId = 12, released = false))
    }

    @Test fun newTakeoverScreenUsesItsOwnReader() {
        assertEquals(TakeoverRoute.OWN_READER, TakeoverRoute.of(id = 13, displayId = 12, released = false))
        // 屏已经放掉:不再接这一路
        assertEquals(TakeoverRoute.FALLBACK, TakeoverRoute.of(id = 13, displayId = 12, released = true))
    }

    @Test fun blackRunReportsOncePerStretch() {
        val r = BlackRun(threshold = 3)
        assertEquals(listOf(false, false, true, false, false), (1..5).map { r.next(true) })
        assertFalse(r.next(false))
        assertEquals(0, r.run)
        assertEquals(listOf(false, false, true), (1..3).map { r.next(true) })
    }

    @Test fun readyAfterEnoughGoodFrames() {
        assertEquals(Verdict.READY, FrameReady.decide(goodRun = 3, lastBlack = false, sinceLastFrameMs = 0, waitedMs = 50))
    }

    @Test fun stillPageWithOneGoodFrameIsReadyOnceQuiet() {
        // 静止的页面只来一帧:不黑、安静够久就算好
        assertEquals(Verdict.WAIT, FrameReady.decide(1, false, sinceLastFrameMs = 100, waitedMs = 100))
        assertEquals(Verdict.READY, FrameReady.decide(1, false, sinceLastFrameMs = FrameReady.QUIET_MS, waitedMs = 700))
    }

    @Test fun blackWaitsForTheTimeoutBeforeGivingUp() {
        // 挪屏过渡里连着黑几帧不算:要等满时限
        assertEquals(Verdict.WAIT, FrameReady.decide(0, true, sinceLastFrameMs = 2_000, waitedMs = 2_000))
        assertEquals(Verdict.BLACK, FrameReady.decide(0, true, sinceLastFrameMs = 0, waitedMs = FrameReady.TIMEOUT_MS))
        // 黑了一阵又出画面:好
        assertEquals(Verdict.READY, FrameReady.decide(3, false, sinceLastFrameMs = 0, waitedMs = 1_000))
    }

    @Test fun noFrameAtAllIsNoFrame() {
        assertEquals(Verdict.WAIT, FrameReady.decide(0, null, 0, 1_000))
        assertEquals(Verdict.NO_FRAME, FrameReady.decide(0, null, 0, FrameReady.TIMEOUT_MS))
    }

    @Test fun rebuildOnBlackAlwaysButOnNoFrameOnlyWhenARedrawIsExpected() {
        assertTrue(FrameReady.shouldRebuild(Verdict.BLACK, frameExpected = false))
        assertTrue(FrameReady.shouldRebuild(Verdict.NO_FRAME, frameExpected = true))
        // 静止的页面可能真的不来新帧:不为它换屏
        assertFalse(FrameReady.shouldRebuild(Verdict.NO_FRAME, frameExpected = false))
        assertFalse(FrameReady.shouldRebuild(Verdict.READY, frameExpected = true))
    }

    @Test fun taskMovesSeeAKeptTaskComingBack() {
        // 上个 run 留在主屏后面的高德(任务 301 在屏 0),这次打开后在新屏 12 最上面
        val before = TaskMoves.parse(intArrayOf(301, 0, 305, 9))
        assertEquals(mapOf(301 to 0, 305 to 9), before)
        assertEquals(0, TaskMoves.movedFrom(before, top = 301, to = 12))
        // 新开的任务、本来就在这块屏上的不算挪
        assertNull(TaskMoves.movedFrom(before, top = 400, to = 12))
        assertNull(TaskMoves.movedFrom(mapOf(301 to 12), top = 301, to = 12))
        assertNull(TaskMoves.movedFrom(before, top = -1, to = 12))
        assertEquals(emptyMap<Int, Int>(), TaskMoves.parse(null))
        assertEquals(mapOf(1 to 2), TaskMoves.parse(intArrayOf(1, 2, 3)))
    }

    /**
     * 0.6.14 RC1 OPPO K12s(15_s1_pip.png):frame_black 要攒够 5 帧,这几帧纯黑照样送进了小窗。
     * 认完之前小窗留着上一张不黑的;认完(盖字或占位)才照实放;不黑的帧一来就放,下一段黑从头再认。
     */
    @Test fun previewKeepsTheLastGoodFrameUntilTheBlackRunIsSettled() {
        val hold = PreviewHold<String>()
        assertNull("还没有不黑的画面:不放黑帧", hold.frame("black0", black = true))
        assertEquals("good1", hold.frame("good1", black = false))
        repeat(BlackRun.THRESHOLD) { assertEquals("攒黑帧期间留着好帧", "good1", hold.frame("black$it", black = true)) }
        assertEquals("认完了:照实放此刻的", "black4", hold.settle())
        assertEquals("black5", hold.frame("black5", black = true))
        assertEquals("good2", hold.frame("good2", black = false))
        assertEquals("下一段黑从头再认", "good2", hold.frame("black6", black = true))
        // 认完之前黑段已经过去(来了不黑的):不留结论
        assertEquals("good3", hold.frame("good3", black = false))
        assertEquals("good3", hold.settle())
        assertEquals("good3", hold.frame("black7", black = true))
        // 换屏后上一段黑的结论不算
        hold.settle(); hold.reset()
        assertEquals("good3", hold.frame("black8", black = true))
        // 屏没了:不留旧画面
        assertNull(hold.frame(null, black = false))
        assertNull(hold.frame("black9", black = true))
    }

    /** 0.6.14 RC2 Reno10:淘宝 SECURE 登录页第一条 frame_black 约 20 秒才出来;一段黑开头之后按时间也报一次。 */
    @Test fun blackRunReportsByTimeEvenWithoutEnoughFramesOrQuiet() {
        val r = BlackRun()
        r.next(true)
        val seg = r.segment
        r.next(true)
        assertTrue("开头之后时间到了还黑:报", r.held(seg))
        assertFalse("同一段只报一次", r.held(seg))
        assertFalse(r.next(true))
        r.next(false)
        assertFalse("黑过去了:不报", r.held(seg))
        r.next(true)
        assertFalse("新的一段:旧段的定时不算", r.held(seg))
        assertTrue(r.held(r.segment))
    }
}
