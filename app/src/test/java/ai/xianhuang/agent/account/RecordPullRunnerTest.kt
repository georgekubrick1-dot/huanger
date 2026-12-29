package ai.xianhuang.agent.account

import org.junit.Assert.*
import org.junit.Test

/** 0.7.2.0 g1-D4:同号第二台机拉取撞 429 时不当数据坏,不记失败、不退避,按 Retry-After hold,到期接着拉成功。 */
class RecordPullRunnerTest {
    private var t = 1_000_000L
    private val failures = HashMap<String, PullFailure>()
    private var holdUntil = 0L
    private val runner = RecordPullRunner({ t }, { failures[it] }, { k, f -> failures[k] = f },
        { ms -> holdUntil = maxOf(holdUntil, t + ms) }, { holdUntil })

    /** 假云端:一个对话 [n] 块,每块 GET 一次计一次;第 [limitAt] 次起回 429。 */
    private class FakeBlobs(val n: Int, var limitAt: Int = Int.MAX_VALUE, val retryAfterMs: Long? = 30_000L) {
        var gets = 0
        val fetchedHashes = ArrayList<String>()
        fun get(h: String): ByteArray {
            if (gets >= limitAt) throw RecordCloud.RateLimited(retryAfterMs)
            gets++; fetchedHashes += h
            return h.toByteArray()
        }
        /** 照 downloadV2/V3:同一块在 [cache] 里有就不再 GET。 */
        fun download(cache: MutableMap<String, ByteArray>): List<ByteArray> = (0 until n).map { i -> cache.getOrPut("b$i") { get("b$i") } }
    }

    @Test fun rateLimitedIsNotAFailureAndHolds() {
        val api = FakeBlobs(n = 10, limitAt = 4)
        val step = runner.pullOne("acct:s1", "3:1") { api.download(it) }
        assertEquals(RecordPullRunner.Step.RateLimited(30_000L), step)
        assertNull("429 不记 failures", failures["acct:s1"])
        assertEquals(t + 30_000L, holdUntil)
        assertTrue(runner.held())
    }

    @Test fun afterHoldPullsSucceedAndReuseDownloadedBlobs() {
        val api = FakeBlobs(n = 10, limitAt = 4)
        runner.pullOne("acct:s1", "3:1") { api.download(it) }
        assertEquals(setOf("b0", "b1", "b2", "b3"), runner.carried("acct:s1"))
        // hold 到期,限流窗口过去
        t += 31_000; api.limitAt = Int.MAX_VALUE
        assertFalse(runner.held())
        var got: List<ByteArray>? = null
        val step = runner.pullOne("acct:s1", "3:1") { got = api.download(it) }
        assertEquals(RecordPullRunner.Step.Pulled, step)
        assertEquals(10, got!!.size)
        // 前 4 块不重下:一共只 GET 了 10 次
        assertEquals(10, api.gets)
        assertEquals((0 until 10).map { "b$it" }, api.fetchedHashes)
        assertNull(failures["acct:s1"])
    }

    /** 0.7.3.10:对话上限 200 MiB 后块缓存有总量上限,放不下的不留(照样能用,只是不缓存)。 */
    @Test fun blobCacheIsBoundedAndStillServesEveryBlob() {
        val cache = BlobCache(10)
        var gets = 0
        fun get(h: String, n: Int) = cache.getOrPut(h) { gets++; ByteArray(n) }
        assertEquals(4, get("a", 4).size); assertEquals(4, get("b", 4).size)
        // 第三块放不下:拿得到,但没进缓存
        assertEquals(4, get("c", 4).size)
        assertEquals(setOf("a", "b"), cache.keys)
        assertEquals(4, get("a", 4).size); assertEquals(3, gets)
        assertEquals(4, get("c", 4).size); assertEquals(4, gets)
        // 腾出地方后又能放
        cache.remove("a")
        get("c", 4)
        assertEquals(setOf("b", "c"), cache.keys)
        assertEquals(64L * 1024 * 1024, RecordPullRunner.CARRY_MAX_BYTES)
    }

    @Test fun pullOneHandsOutABoundedCache() {
        val small = RecordPullRunner({ t }, { failures[it] }, { k, f -> failures[k] = f }, { }, { 0L }, carryMaxBytes = 5)
        var kept = -1
        small.pullOne("acct:s1", "3:1") { cache -> repeat(4) { i -> cache.getOrPut("b$i") { ByteArray(2) } }; kept = cache.size }
        assertEquals(2, kept)
    }

    @Test fun ordinaryFailureStillBacksOff() {
        val step = runner.pullOne("acct:s1", "3:1") { throw IllegalStateException("文件大小与清单不符") }
        assertTrue(step is RecordPullRunner.Step.Failed)
        assertEquals(1, failures["acct:s1"]!!.failures)
        assertEquals(RecordPullRunner.Step.BackingOff, runner.pullOne("acct:s1", "3:1") { fail("退避期内不该拉") })
        // 版本变了立即重试
        assertEquals(RecordPullRunner.Step.Pulled, runner.pullOne("acct:s1", "3:2") { })
        assertEquals(0L, holdUntil)
    }

    @Test fun rateLimitedKeepsEarlierFailureCountUntouched() {
        runner.pullOne("acct:s1", "3:1") { throw java.io.IOException("network") }
        t += RecordSyncSchedule.backoffMs(1) + 1
        val step = runner.pullOne("acct:s1", "3:1") { throw RecordCloud.RateLimited(5_000L) }
        assertTrue(step is RecordPullRunner.Step.RateLimited)
        assertEquals("429 不把失败次数往上加", 1, failures["acct:s1"]!!.failures)
    }

    @Test fun carriedBlobsOnlyForSameConversationAndVersion() {
        runner.pullOne("acct:s1", "3:1") { it["b0"] = byteArrayOf(1); throw RecordCloud.RateLimited(1_000L) }
        var seen: Set<String>? = null
        runner.pullOne("acct:s1", "3:2") { seen = it.keys.toSet() }
        assertEquals("版本变了不用旧块", emptySet<String>(), seen)
        runner.pullOne("acct:s2", "3:1") { it["x"] = byteArrayOf(1); throw RecordCloud.RateLimited(1_000L) }
        runner.pullOne("acct:s3", "3:1") { seen = it.keys.toSet() }
        assertEquals("别的对话不用这块", emptySet<String>(), seen)
    }

    @Test fun missingRetryAfterWaitsAWindowAndIsClamped() {
        assertEquals(RecordPullRunner.DEFAULT_WAIT_MS, runner.limited(RecordCloud.RateLimited(null)))
        assertEquals(RecordPullRunner.MIN_WAIT_MS, runner.limited(RecordCloud.RateLimited(0L)))
        assertEquals(RecordPullRunner.MAX_WAIT_MS, runner.limited(RecordCloud.RateLimited(3_600_000L)))
    }

    @Test fun cancellationPropagates() {
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            runner.pullOne("acct:s1", "3:1") { throw kotlinx.coroutines.CancellationException("stop") }
        }
        assertNull(failures["acct:s1"])
    }
}
