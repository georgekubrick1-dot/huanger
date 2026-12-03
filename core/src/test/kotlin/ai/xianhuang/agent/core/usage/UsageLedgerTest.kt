package ai.xianhuang.agent.core.usage

import ai.xianhuang.agent.core.model.Usage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class UsageLedgerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val hour = UsageLedger.HOUR_MS
    private var clock = 1_000 * hour + 123
    private val file get() = File(tmp.root, "usage/usage.json")
    // 写出不靠后台定时:测试里直接调 flush
    private fun ledger() = UsageLedger(file, now = { clock }, flushDelayMs = 60_000)

    private val main = UsageSource("p1", "服务商甲", "m1", UsagePurpose.Main)
    private val light = UsageSource("p1", "服务商甲", "m1", UsagePurpose.Light)
    private val other = UsageSource("p2", "服务商乙", "m9", UsagePurpose.Vision)

    private fun UsageLedger.row(h: Long, s: UsageSource): UsageCounts? =
        snapshot().rows.firstOrNull { it.hour == h && it.key == UsageKey(s.providerId, s.model, s.purpose) }?.counts

    // 每日上限用:这家服务商本地今天所有模型、用途的输入加输出;昨天的、别家的不算
    @Test fun providerTokensTodayFollowsTheLocalCalendarDay() {
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        // 本地 2026-11-09 09:30(UTC 01:30)
        clock = java.time.ZonedDateTime.of(2026, 11, 9, 9, 30, 0, 0, zone).toInstant().toEpochMilli()
        val l = UsageLedger(file, now = { clock }, flushDelayMs = 60_000, zone = { zone })
        l.record(main, Usage(100, 10, 40))
        l.record(light, Usage(5, 5))
        l.record(other, Usage(1_000, 1_000))
        l.record(main, null)
        val before = clock
        // 本地前一天 23:30(UTC 15:30):不算今天
        clock = java.time.ZonedDateTime.of(2026, 11, 8, 23, 30, 0, 0, zone).toInstant().toEpochMilli()
        l.record(main, Usage(7_000, 7_000))
        clock = before
        assertEquals(120L, l.providerTokensToday("p1"))
        assertEquals(2_000L, l.providerTokensToday("p2"))
        assertEquals(0L, l.providerTokensToday("nobody"))
        // 过了本地零点:今天从零算
        clock = java.time.ZonedDateTime.of(2026, 11, 10, 0, 10, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(0L, l.providerTokensToday("p1"))
    }

    @Test fun sameHourAndKeyAddsUp() {
        val l = ledger()
        l.record(main, Usage(100, 10, 40))
        l.record(main, Usage(50, 5))
        l.record(main, null)
        assertEquals(UsageCounts(150, 15, 40, calls = 3, callsWithoutUsage = 1), l.row(1000, main))
    }

    @Test fun differentPurposeHourOrProviderAreSeparateCells() {
        val l = ledger()
        l.record(main, Usage(1, 1))
        l.record(light, Usage(2, 2))
        l.record(other, Usage(3, 3))
        clock += hour
        l.record(main, Usage(4, 4))
        assertEquals(4, l.snapshot().rows.size)
        assertEquals(UsageCounts(2, 2, 0, 1, 0), l.row(1000, light))
        assertEquals(UsageCounts(4, 4, 0, 1, 0), l.row(1001, main))
        assertEquals(mapOf("p1" to "服务商甲", "p2" to "服务商乙"), l.snapshot().providerNames)
    }

    @Test fun versionMovesOnEveryRecord() {
        val l = ledger()
        val v = l.version.value
        l.record(main, null)
        l.record(main, null)
        assertEquals(v + 2, l.version.value)
    }

    @Test fun persistsAcrossInstances() {
        val l = ledger()
        l.record(main, Usage(100, 10, 40))
        l.record(other, null)
        clock += hour
        l.record(light, Usage(7, 3))
        l.flush()
        val back = ledger()
        assertEquals(l.snapshot().rows.toSet(), back.snapshot().rows.toSet())
        assertEquals(l.snapshot().providerNames, back.snapshot().providerNames)
        assertTrue("临时文件不留下", !File(file.parentFile, file.name + ".tmp").exists())
    }

    @Test fun flushWritesInBackgroundAfterTheDelay() {
        val l = UsageLedger(file, now = { clock }, flushDelayMs = 10)
        l.record(main, Usage(1, 2))
        val deadline = System.currentTimeMillis() + 5_000
        while (!file.isFile && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(UsageCounts(1, 2, 0, 1, 0), UsageLedger(file, now = { clock }).row(1000, main))
    }

    @Test fun prunesOlderThanKeepDays() {
        val l = UsageLedger(file, now = { clock }, flushDelayMs = 60_000, keepDays = 2)
        l.record(main, Usage(1, 1))
        clock += 49 * hour
        l.record(main, Usage(2, 2))
        l.flush()
        assertEquals("写出时丢掉两天以前的", listOf(1049L), l.snapshot().rows.map { it.hour })
        clock += 49 * hour
        val back = UsageLedger(file, now = { clock }, keepDays = 2)
        assertTrue("读入时也丢", back.snapshot().rows.isEmpty())
    }

    @Test fun corruptFileStartsEmpty() {
        file.parentFile.mkdirs()
        file.writeText("{not json")
        val l = ledger()
        assertTrue(l.snapshot().rows.isEmpty())
        l.record(main, Usage(1, 1))
        l.flush()
        assertEquals(1, ledger().snapshot().rows.size)
    }

    @Test fun concurrentRecordsAreAllCounted() {
        val l = ledger()
        val threads = 8
        val each = 2_000
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        repeat(threads) { t ->
            pool.execute {
                start.await()
                repeat(each) { i ->
                    l.record(if (t % 2 == 0) main else light, if (i % 4 == 0) null else Usage(10, 1, 2))
                    if (i % 500 == 0) l.flush()
                }
                done.countDown()
            }
        }
        start.countDown()
        assertTrue(done.await(30, TimeUnit.SECONDS))
        pool.shutdown()
        val rows = l.snapshot().rows
        assertEquals(threads * each.toLong(), rows.sumOf { it.counts.calls })
        assertEquals(threads * each / 4L, rows.sumOf { it.counts.callsWithoutUsage })
        assertEquals(threads * each * 3 / 4 * 10L, rows.sumOf { it.counts.input })
        l.flush()
        assertEquals(rows.toSet(), ledger().snapshot().rows.toSet())
    }

    @Test fun proactiveUsageIsLeftOutOfProviderBudgetAndSummedAcrossProvidersOnTheLocalDay() {
        val zone = ZoneId.of("Asia/Shanghai")
        // 本地 2026-11-10 23:30
        clock = Instant.parse("2026-11-10T15:30:00Z").toEpochMilli()
        val l = UsageLedger(file, now = { clock }, zone = { zone }, flushDelayMs = 60_000)
        l.record(main, Usage(100, 20))
        l.record(main.copy(purpose = UsagePurpose.Proactive), Usage(40, 2))
        l.record(other.copy(purpose = UsagePurpose.Proactive), Usage(7, 1))
        assertEquals("主动能力不占服务商的每日预算", 120L, l.providerTokensToday("p1"))
        assertEquals(0L, l.providerTokensToday("p2"))
        assertEquals("各服务商合计", 50L, l.proactiveTokensToday())
        assertEquals("统计里照样算进去", 170L, l.snapshot().rows.sumOf { it.counts.input + it.counts.output })

        // 本地零点后重新计数
        clock = Instant.parse("2026-11-10T16:00:00Z").toEpochMilli()
        assertEquals(0L, l.proactiveTokensToday())
        l.record(main.copy(purpose = UsagePurpose.Proactive), Usage(5, 5))
        assertEquals(10L, l.proactiveTokensToday())
        assertEquals(0L, l.providerTokensToday("p1"))

        l.flush()
        val reopened = UsageLedger(file, now = { clock }, zone = { zone })
        assertEquals("用途写进文件、读回来还是主动能力", 10L, reopened.proactiveTokensToday())
        assertEquals(0L, reopened.providerTokensToday("p1"))
    }

    @Test fun proactivePurposeKeyRoundTripsAndUnknownKeysStayOther() {
        assertEquals(UsagePurpose.Proactive, UsagePurpose.of(UsagePurpose.Proactive.key))
        assertEquals("proactive", UsagePurpose.Proactive.key)
        assertEquals(UsagePurpose.Other, UsagePurpose.of("from-a-later-version"))
    }
}
