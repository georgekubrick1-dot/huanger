package ai.xianhuang.agent.task

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 停止要停得下来:运行卡在不响应取消的阻塞调用里时,外层取消后至多等 grace 就放手(run5 b5nowt 第 115 步停不下)。 */
class AbandonableWorkTest {
    @Test fun blockedWorkIsAbandonedAfterGrace() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val stuck = CountDownLatch(1)
        var abandoned = false
        val outer = async(Dispatchers.Default) {
            awaitAbandoning(scope, 300, { abandoned = true }) { stuck.await(30, TimeUnit.SECONDS); "never" }
        }
        delay(100)
        val t0 = System.currentTimeMillis()
        outer.cancel()
        val r = runCatching { outer.await() }
        val waited = System.currentTimeMillis() - t0
        assertTrue(r.exceptionOrNull() is CancellationException)
        assertTrue("waited $waited", waited < 5_000)
        assertTrue(abandoned)
        stuck.countDown(); scope.cancel()
    }

    @Test fun cooperativeWorkFinishesAndIsNotAbandoned() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var abandoned = false
        var cleaned = false
        val outer = async {
            awaitAbandoning(scope, 2_000, { abandoned = true }) {
                try { delay(60_000); "x" } finally { cleaned = true }
            }
        }
        delay(100)
        outer.cancel()
        runCatching { outer.await() }
        assertTrue(cleaned)
        assertEquals(false, abandoned)
        assertEquals("ok", awaitAbandoning(scope, 100) { "ok" })
        scope.cancel()
    }
}
