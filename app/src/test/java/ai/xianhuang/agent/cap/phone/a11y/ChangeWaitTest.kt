package ai.xianhuang.agent.cap.phone.a11y

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangeWaitTest {
    private val before = IntArray(288) { 200 }
    private val after = IntArray(288) { 20 }
    /** 每 50 ms 画面都不一样的中间态(还在画、在播放)。 */
    private fun moving(t: Long) = IntArray(288) { ((t / 50 * 37 + it * 11) % 256).toInt() }

    /** 假时钟:sleep 推进时间;frameAt/lastEventAt 按时间给出画面与最近一次事件时刻。 */
    private class Fake(
        val frameAt: (Long) -> IntArray?,
        val lastEventAt: (Long) -> Long = { -10_000 },
        var treeChangedAt: Long = Long.MAX_VALUE,
    ) {
        var now = 0L
        var staleCleared = 0
        suspend fun run(before: IntArray?, fallback: (suspend () -> Boolean)? = null) = ChangeWait.awaitStableChange(
            now = { now },
            sleep = { now += it },
            frame = { frameAt(now) },
            quietForMs = { now - lastEventAt(now) },
            treeChanged = { now >= treeChangedAt },
            beforeFrame = before,
            fallback = fallback,
            staleTree = { staleCleared++ },
        )
    }

    @Test fun slowPageChangeIsReportedAfterFramesSettle() = runTest {
        // 页面 1.2 s 后才开始画,1.6 s 才画完;事件一直很安静,控件树没变(自绘界面)
        val f = Fake(frameAt = { t -> when { t < 1_200 -> before; t < 1_600 -> moving(t); else -> after } })
        assertTrue(f.run(before))
        assertTrue("waited for the frame to settle, at ${f.now}", f.now >= 1_600)
        assertTrue(f.now <= ChangeWait.CAP_MS)
    }

    /** vivo-ume-5:列表滑到了 19:00,读回来的还是 07:55 那几行。画面变了、树没变时先让调用方清掉旧树,且只清一次。 */
    @Test fun aScrolledPictureOverAnUnchangedTreeDropsTheCachedTreeOnce() = runTest {
        val scrolled = Fake(frameAt = { t -> if (t < 100) before else after })
        assertTrue(scrolled.run(before))
        assertEquals(1, scrolled.staleCleared)
        // 事件一直不停、到时限才下结论的也一样
        val busy = Fake(frameAt = { t -> if (t < 100) before else after }, lastEventAt = { it })
        assertTrue(busy.run(before))
        assertEquals(1, busy.staleCleared)
    }

    @Test fun aTreeThatChangedOrAStillPictureKeepsTheCache() = runTest {
        val tree = Fake(frameAt = { t -> if (t < 100) before else after }, treeChangedAt = 50)
        assertTrue(tree.run(before))
        assertEquals(0, tree.staleCleared)
        val still = Fake(frameAt = { before })
        assertFalse(still.run(before))
        assertEquals(0, still.staleCleared)
    }

    @Test fun fastPathReturnsAsSoonAsChangeIsStable() = runTest {
        val f = Fake(frameAt = { t -> if (t < 100) before else after })
        assertTrue(f.run(before))
        assertTrue("returned early, at ${f.now}", f.now <= 2 * ChangeWait.POLL_MS)
    }

    @Test fun normalPageChangeReturnsSoonAfterEventsQuiet() = runTest {
        // 普通翻页:事件持续到 100 ms,控件树和画面都变了、画面停稳:安静短门槛就返回
        val f = Fake(frameAt = { t -> if (t < 100) before else after }, lastEventAt = { t -> minOf(t, 100) }, treeChangedAt = 50)
        assertTrue(f.run(before))
        assertTrue("returned at ${f.now}", f.now in 100 + ChangeWait.SETTLED_QUIET_MS..100 + ChangeWait.SETTLED_QUIET_MS + ChangeWait.POLL_MS)
    }

    @Test fun treeChangeWhileFrameStillMovingWaitsFullQuiet() = runTest {
        // 树变了,画面还在过渡(到 800 ms 才停):不按短门槛,等画面停或安静满长门槛
        val f = Fake(frameAt = { t -> if (t < 800) moving(t) else after }, lastEventAt = { t -> minOf(t, 100) }, treeChangedAt = 50)
        assertTrue(f.run(before))
        assertTrue("returned at ${f.now}", f.now >= 100 + ChangeWait.QUIET_MS)
    }

    @Test fun neverStillPageWithTreeChangeReturnsFast() = runTest {
        // 视频、直播:画面一直在动,但事件安静了、控件树变了,不用等画面停
        val f = Fake(frameAt = ::moving, treeChangedAt = 0)
        assertTrue(f.run(before))
        assertTrue("returned at ${f.now}", f.now <= ChangeWait.POLL_MS)
    }

    @Test fun nothingChangesReturnsFalseAtCap() = runTest {
        val f = Fake(frameAt = { before })
        assertFalse(f.run(before))
        assertTrue(f.now >= ChangeWait.CAP_MS)
        assertTrue(f.now < ChangeWait.CAP_MS + ChangeWait.POLL_MS)
    }

    @Test fun waitsForEventQuietBeforeJudging() = runTest {
        // 控件树一开始就变了,但事件持续到 1 s
        val f = Fake(frameAt = { after }, lastEventAt = { t -> minOf(t, 1_000) }, treeChangedAt = 0)
        assertTrue(f.run(before))
        assertTrue("judged at ${f.now}", f.now >= 1_000 + ChangeWait.SETTLED_QUIET_MS)
    }

    @Test fun treeChangeWithoutFrameCounts() = runTest {
        // 没有画面(预览帧不可用):只看控件树
        val f = Fake(frameAt = { null }, treeChangedAt = 900)
        assertTrue(f.run(null))
        assertTrue(f.now in 900..ChangeWait.CAP_MS)
    }

    @Test fun stillAnimatingAtCapButChangedCountsAsChanged() = runTest {
        val f = Fake(frameAt = ::moving)
        assertTrue(f.run(before))
        assertTrue(f.now >= ChangeWait.CAP_MS)
    }

    @Test fun eventsNeverQuietDecidesAtCapWithCurrentState() = runTest {
        // 事件一直不停(例如进度条):到上限按当时的状态下结论
        val changed = Fake(frameAt = { after }, lastEventAt = { it }, treeChangedAt = 0)
        assertTrue(changed.run(before))
        assertTrue(changed.now >= ChangeWait.CAP_MS)
        assertFalse(Fake(frameAt = { before }, lastEventAt = { it }).run(before))
    }

    // ---- 备用动作(返回键注入没被 App 收到时点屏上的返回控件) ----

    @Test fun fallbackRunsOnceWhenFirstChannelHadNoEffectAndItsChangeCounts() = runTest {
        val f = Fake(frameAt = { before })
        var calls = 0
        val changed = f.run(before) {
            calls++
            f.treeChangedAt = f.now + 100 // 点返回控件后页面变了
            true
        }
        assertTrue(changed)
        assertEquals(1, calls)
    }

    @Test fun fallbackIsNotUsedWhenFirstChannelWorked() = runTest {
        // 返回键注入生效(控件树在 200 ms 变了):不再点返回控件,免得退两页
        val f = Fake(frameAt = { t -> if (t < 200) before else after }, lastEventAt = { t -> minOf(t, 200) }, treeChangedAt = 200)
        var calls = 0
        assertTrue(f.run(before) { calls++; true })
        assertEquals(0, calls)
    }

    @Test fun fallbackSkippedWhileStillAnimating() = runTest {
        // 画面还在动(有反应只是没稳):已经有变化,不补点
        val f = Fake(frameAt = ::moving)
        var calls = 0
        assertTrue(f.run(before) { calls++; true })
        assertEquals(0, calls)
    }

    @Test fun fallbackThatCannotFindAControlLeavesTheVerdictUnchanged() = runTest {
        // 认不到返回控件(返回 false):照旧等到上限判没变,只试一次
        val f = Fake(frameAt = { before })
        var calls = 0
        assertFalse(f.run(before) { calls++; false })
        assertEquals(1, calls)
        assertTrue(f.now >= ChangeWait.CAP_MS)
        assertTrue(f.now < ChangeWait.CAP_MS + ChangeWait.POLL_MS)
    }

    @Test fun fallbackSentButStillNothingChangedExtendsWindowOnce() = runTest {
        val f = Fake(frameAt = { before })
        var calls = 0
        assertFalse(f.run(before) { calls++; true })
        assertEquals(1, calls)
        // 从补点那一刻起再等一个上限
        assertTrue("at ${f.now}", f.now >= ChangeWait.PROBE_MS + ChangeWait.CAP_MS)
    }
}
