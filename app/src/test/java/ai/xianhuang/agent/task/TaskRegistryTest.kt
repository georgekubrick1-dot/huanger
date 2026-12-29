package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

class TaskRegistryTest {
    private data class Run(val conversationId: String, val goal: String) {
        val key = "$conversationId/$goal"
    }

    private var limit = ParallelLimit(2, null)
    private val registry = TaskRegistry({ limit }, { it.conversationId }, { it.key }) { c, g -> Run(c, g) }

    /** 运行创建/排队时记下的对话代次随账本存下,转阶段时也不丢,进程重启后仍能按它核对写回。 */
    @Test fun storedRunKeepsTheConversationEpochCapturedAtEnqueue() {
        limit = ParallelLimit(1, null)
        val a = (registry.tryStart("a", "一", epoch = 3) as StartResult.Started).run
        val b = (registry.tryStart("b", "二", epoch = 4) as StartResult.Queued).run
        assertEquals(3L, registry.store.get(RunId(a.key))?.epoch)
        assertEquals(4L, registry.store.get(RunId(b.key))?.epoch)
        registry.markRunning(a)
        assertEquals(3L, registry.store.get(RunId(a.key))?.epoch)
        registry.markResult(a, "结果", "result:${a.key}", successful = true)
        assertEquals(3L, registry.store.get(RunId(a.key))?.epoch)
        assertEquals(4L, registry.onEnded(a).single().let { registry.store.get(RunId(it.key))?.epoch })
    }

    @Test fun secondConversationStartsWhenLimitTwo() {
        val a = registry.tryStart("a", "设置版本号")
        val b = registry.tryStart("b", "新建闹钟")
        assertTrue(a is StartResult.Started)
        assertTrue(b is StartResult.Started)
        assertEquals(listOf("a", "b"), registry.running().map { it.conversationId })
        assertEquals(Run("b", "新建闹钟"), registry.byConversation("b"))
    }

    @Test fun sameConversationQueues() {
        registry.tryStart("a", "一")
        // 同一对话里已有任务:照 M1 规则交给对话自己排队,登记处不收
        assertSame(StartResult.AlreadyRunningInConversation, registry.tryStart("a", "二"))
        assertEquals(1, registry.runs().size)
    }

    @Test fun scheduledRunsQueueBehindSameConversationEvenWithFreeParallelSlot() {
        val first = (registry.tryStart("a", "现在的任务") as StartResult.Started).run
        val scheduled = registry.tryStart("a", "到点的任务", queueInConversation = true) as StartResult.Queued
        assertEquals(listOf(first), registry.running())
        assertEquals(listOf(scheduled.run), registry.queued())
        assertEquals(listOf(scheduled.run), registry.onEnded(first))
    }

    @Test fun overLimitQueues() {
        limit = ParallelLimit(1, null)
        registry.tryStart("a", "一")
        val b = registry.tryStart("b", "二")
        val c = registry.tryStart("c", "三")
        assertEquals(1, (b as StartResult.Queued).position)
        assertEquals(2, (c as StartResult.Queued).position)
        assertEquals(listOf("a"), registry.running().map { it.conversationId })
        assertEquals(listOf("b", "c"), registry.queued().map { it.conversationId })
        assertTrue(registry.isQueued(b.run))
        // 排着队的对话也不能再收第二个
        assertSame(StartResult.AlreadyRunningInConversation, registry.tryStart("c", "四"))
    }

    @Test fun endedRunStartsQueued() {
        limit = ParallelLimit(1, null)
        val a = (registry.tryStart("a", "一") as StartResult.Started).run
        val b = (registry.tryStart("b", "二") as StartResult.Queued).run
        registry.tryStart("c", "三")
        assertEquals(listOf(b), registry.onEnded(a))
        assertEquals(listOf("b"), registry.running().map { it.conversationId })
        assertEquals(listOf("c"), registry.queued().map { it.conversationId })
        assertNull(registry.byConversation("a"))
        // 排队中的被取消:不放出新的,队伍往前挪
        val c = registry.byConversation("c")!!
        assertEquals(emptyList<Run>(), registry.onEnded(c))
        assertEquals(emptyList<Run>(), registry.queued())
    }

    // 两个任务同时要开同一个 App:先占到的那个才能开,另一个拿到「别的任务在用」
    @Test fun sameAppReservedByFirstRun() {
        val a = (registry.tryStart("a", "一") as StartResult.Started).run
        val b = (registry.tryStart("b", "二") as StartResult.Started).run
        assertTrue(registry.reserve("settings", a.key) { true })
        assertTrue(registry.reserve("settings", a.key) { true })
        assertFalse(registry.reserve("settings", b.key) { true })
        // 占着的任务已不在用它(App 自己关了):放给后来的
        assertTrue(registry.reserve("settings", b.key) { false })
        assertFalse(registry.reserve("settings", a.key) { true })
        // 任务结束,占的包一起放掉
        registry.onEnded(b)
        assertTrue(registry.reserve("settings", a.key) { true })
    }

    @Test fun centerUsesItsResourceSchedulerForMainScreenAndClipboard() {
        assertSame(registry.resources.takeoverQueue, registry.takeoverQueue)
        assertSame(registry.resources.clipboard, registry.clipLock)
    }

    @Test fun cancelIfQueuedOnlyTakesQueuedRuns() {
        limit = ParallelLimit(1, null)
        val a = (registry.tryStart("a", "一") as StartResult.Started).run
        val b = (registry.tryStart("b", "二") as StartResult.Queued).run
        assertFalse(registry.cancelIfQueued(a))
        assertTrue(registry.cancelIfQueued(b))
        assertFalse(registry.cancelIfQueued(b))
        assertEquals(emptyList<Run>(), registry.onEnded(a))
        assertEquals(RunPhase.Ended, registry.store.get(RunId(b.key))?.phase)
    }

    @Test fun centerStoresTransitionsBeforeAndAfterDelivery() {
        limit = ParallelLimit(1, null)
        val a = (registry.tryStart("a", "一") as StartResult.Started).run
        val b = (registry.tryStart("b", "二") as StartResult.Queued).run
        assertEquals(RunPhase.Preparing, registry.store.get(RunId(a.key))?.phase)
        assertEquals(RunPhase.Queued, registry.store.get(RunId(b.key))?.phase)
        registry.markRunning(a)
        assertEquals(true, registry.store.get(RunId(a.key))?.roundInProgress)
        registry.markResult(a, "好了")
        assertEquals("好了", registry.store.get(RunId(a.key))?.reply)
        registry.markDelivered(a)
        assertEquals(RunPhase.Ended, registry.store.get(RunId(a.key))?.phase)
        registry.onEnded(a)
        assertEquals(RunPhase.Preparing, registry.store.get(RunId(b.key))?.phase)
    }

    @Test fun messagesAtFinishingBoundaryAreKeptInOrder() {
        val run = (registry.tryStart("thread", "原来的") as StartResult.Started).run
        assertFalse(registry.deferOrStart("thread", "first"))
        assertFalse(registry.deferOrStart("thread", "second"))
        // 对话还有任务:不交出
        assertEquals(emptyList<Pair<String, String>>(), registry.takeReady())
        registry.onEnded(run)
        assertEquals(listOf("thread" to "first", "thread" to "second"), registry.takeReady())
        assertEquals(emptyList<Pair<String, String>>(), registry.takeReady())
    }

    // 收尾和留话同时发生:要么当场开始,要么留下后在收尾时交出,不会两头都落空
    @Test fun deferRacingWithEndNeverStrandsTheMessage() {
        repeat(200) { i ->
            val run = (registry.tryStart("t$i", "原来的") as StartResult.Started).run
            var startedNow = false
            val t = Thread { startedNow = registry.deferOrStart("t$i", "插话") }
            t.start()
            registry.onEnded(run)
            t.join()
            val handedOut = registry.takeReady().any { it.first == "t$i" }
            assertTrue("message $i lost or duplicated", startedNow != handedOut)
        }
    }

    // 留下的话只等自己的对话空出来,不等别的对话的任务
    @Test fun deferredMessageStartsWhenItsConversationIsFree() {
        val a = (registry.tryStart("a", "一") as StartResult.Started).run
        registry.tryStart("b", "别的对话")
        assertFalse(registry.deferOrStart("a", "下一件"))
        registry.onEnded(a)
        assertEquals(listOf("a" to "下一件"), registry.takeReady())
        assertTrue(registry.deferOrStart("c", "空着的对话"))
    }

    /** 队首排了 3 分钟、占名额的任务收尾已超过 2 分钟:看门狗认出它,强制放行后队首开跑。 */
    @Test fun queueWatchdogReleasesHolderStuckInCleanup() {
        var clock = 0L
        val endingAt = mutableMapOf<Run, Long>()
        val center = TaskRegistry({ ParallelLimit(1, null) }, { it.conversationId }, { it.key }, now = { clock }) { c, g -> Run(c, g) }
        val holder = (center.tryStart("a", "等你回答时被取消") as StartResult.Started).run
        val waiting = (center.tryStart("b", "新任务") as StartResult.Queued).run
        assertEquals(0L, center.queuedAt(waiting))
        // 占名额的还在正常干活:不管排多久都不放
        clock = 10 * 60_000L
        assertTrue(center.stuckHolders(3 * 60_000L, 2 * 60_000L) { endingAt[it] }.isEmpty())
        // 开始收尾,但还没超过宽限
        endingAt[holder] = clock
        clock += 60_000L
        assertTrue(center.stuckHolders(3 * 60_000L, 2 * 60_000L) { endingAt[it] }.isEmpty())
        // 收尾卡住超过宽限:认出来,强制放行
        clock += 2 * 60_000L
        assertEquals(listOf(holder), center.stuckHolders(3 * 60_000L, 2 * 60_000L) { endingAt[it] })
        assertEquals(listOf(waiting), center.onEnded(holder))
        assertNull(center.queuedAt(waiting))
        assertEquals(listOf(waiting), center.running())
        // 迟到的正常结束不会再放出别的任务、也不会把已在跑的移走
        assertTrue(center.onEnded(holder).isEmpty())
        assertEquals(listOf(waiting), center.running())
    }

    /** 队首刚排上:哪怕占名额的在收尾,也先不动。 */
    @Test fun queueWatchdogWaitsForQueueHead() {
        var clock = 0L
        val center = TaskRegistry({ ParallelLimit(1, null) }, { it.conversationId }, { it.key }, now = { clock }) { c, g -> Run(c, g) }
        val holder = (center.tryStart("a", "一") as StartResult.Started).run
        center.tryStart("b", "二")
        clock = 60_000L
        assertTrue(center.stuckHolders(3 * 60_000L, 0L) { if (it === holder) 0L else null }.isEmpty())
    }

    // ---------- 0.7.1.2:第一次要用屏时才占并行名额 ----------

    private fun screenCenter(clock: () -> Long = { 0L }) =
        TaskRegistry({ ParallelLimit(1, null) }, { it.conversationId }, { it.key }, now = clock, activeCap = { 6 }) { c, g -> Run(c, g) }

    /** 名额 1:手机任务占着屏时,只读日程的任务照样当场开跑、做完,不排队,也不碰屏名额。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun offScreenRunStartsWhilePhoneRunHoldsTheOnlyScreen() = runTest(UnconfinedTestDispatcher()) {
        val center = screenCenter()
        val phone = (center.tryStart("a", "打开美团看看") as StartResult.Started).run
        center.awaitScreen(phone)
        assertEquals(listOf(phone), center.screenHolders())
        val agenda = center.tryStart("b", "我明天都有什么安排？")
        assertTrue(agenda is StartResult.Started)
        assertEquals(emptyList<Run>(), center.queued())
        // 做完收尾:没有名额可还,手机任务照旧占着
        assertEquals(emptyList<Run>(), center.onEnded((agenda as StartResult.Started).run))
        assertEquals(listOf(phone), center.screenHolders())
        assertEquals(listOf(phone), center.running())
    }

    /** 再来一个手机任务:开跑不等,第一次要用屏时排队;前一个收尾交还,它自动接着做。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun secondPhoneRunWaitsAtFirstScreenUseAndContinuesWhenFreed() = runTest(UnconfinedTestDispatcher()) {
        val center = screenCenter()
        val first = (center.tryStart("a", "打开美团看看") as StartResult.Started).run
        center.awaitScreen(first)
        val second = (center.tryStart("c", "打开淘宝看看") as StartResult.Started).run
        var position = 0
        var got = false
        val job = launch { center.awaitScreen(second) { position = it }; got = true }
        assertEquals(1, position)
        assertFalse(got)
        assertEquals(listOf(second), center.screenWaiting())
        assertEquals(listOf(first), center.screenHolders())
        center.onEnded(first)
        assertTrue(got)
        assertTrue(job.isCompleted)
        assertEquals(listOf(second), center.screenHolders())
        assertEquals(emptyList<Run>(), center.screenWaiting())
        // 已经占着的再要屏:当场返回,不重复占
        center.awaitScreen(second)
        assertEquals(listOf(second), center.screenHolders())
    }

    /** 重复收尾(正常收尾和看门狗都来交)只交还一次;等屏时被停掉的离开队伍,不占也不漏名额。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun screenSlotIsNeverReturnedTwiceNorLeaked() = runTest(UnconfinedTestDispatcher()) {
        val center = screenCenter()
        val a = (center.tryStart("a", "一") as StartResult.Started).run
        center.awaitScreen(a)
        val b = (center.tryStart("b", "二") as StartResult.Started).run
        val c = (center.tryStart("c", "三") as StartResult.Started).run
        val bJob = launch { center.awaitScreen(b) }
        var cGot = false
        launch { center.awaitScreen(c); cGot = true }
        assertEquals(listOf(b, c), center.screenWaiting())
        // b 在等屏时被停掉:离开队伍
        bJob.cancel()
        assertEquals(listOf(c), center.screenWaiting())
        center.onEnded(b)
        assertEquals(listOf(a), center.screenHolders())
        center.onEnded(a)
        assertTrue(cGot)
        assertEquals(listOf(c), center.screenHolders())
        // a 迟到的第二次收尾:不会再放出名额,占着的仍只有 c 一个
        center.onEnded(a)
        val d = (center.tryStart("d", "四") as StartResult.Started).run
        var dGot = false
        launch { center.awaitScreen(d); dGot = true }
        assertFalse(dGot)
        assertEquals(listOf(c), center.screenHolders())
        center.onEnded(c)
        assertTrue(dGot)
        center.onEnded(d)
        assertEquals(emptyList<Run>(), center.screenHolders())
        assertEquals(emptyList<Run>(), center.screenWaiting())
        assertEquals(emptyList<Run>(), center.running())
    }

    /** 不占屏的任务也有安全上限:同时最多 6 个在跑,第 7 个在开头排队,有一个收尾就放出来。 */
    @Test fun activeCapLimitsRunsThatNeedNoScreen() {
        val center = screenCenter()
        val started = (1..6).map { (center.tryStart("c$it", "问 $it") as StartResult.Started).run }
        val seventh = center.tryStart("c7", "问 7")
        assertEquals(1, (seventh as StartResult.Queued).position)
        assertEquals(6, center.running().size)
        assertEquals(listOf(seventh.run), center.onEnded(started[0]))
        assertEquals(6, center.running().size)
        assertEquals(emptyList<Run>(), center.screenHolders())
    }

    /** 没给安全上限时照旧:开跑名额就是并行上限。 */
    @Test fun withoutActiveCapRunsAreLimitedByScreens() {
        limit = ParallelLimit(1, null)
        registry.tryStart("a", "一")
        assertTrue(registry.tryStart("b", "二") is StartResult.Queued)
    }

    /** 看门狗也看等屏的队:等屏的排够久、占着屏的卡在收尾,认出它;不占屏的任务收尾再久也不挡等屏的。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun watchdogSeesScreenWaitersBlockedByStuckHolder() = runTest(UnconfinedTestDispatcher()) {
        var clock = 0L
        val center = screenCenter { clock }
        val holder = (center.tryStart("a", "手机") as StartResult.Started).run
        center.awaitScreen(holder)
        val chat = (center.tryStart("b", "问答") as StartResult.Started).run
        val waiter = (center.tryStart("c", "手机二") as StartResult.Started).run
        launch(start = CoroutineStart.UNDISPATCHED) { center.awaitScreen(waiter) }
        assertTrue(center.anyWaiting())
        val ending = mutableMapOf(chat to 0L)
        clock = 10 * 60_000L
        assertTrue(center.stuckHolders(3 * 60_000L, 2 * 60_000L) { ending[it] }.isEmpty())
        ending[holder] = clock - 3 * 60_000L
        assertEquals(listOf(holder), center.stuckHolders(3 * 60_000L, 2 * 60_000L) { ending[it] })
        center.onEnded(holder)
        assertEquals(listOf(waiter), center.screenHolders())
        assertFalse(center.anyWaiting())
    }
}
