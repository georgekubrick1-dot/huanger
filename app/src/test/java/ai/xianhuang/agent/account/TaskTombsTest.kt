package ai.xianhuang.agent.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 0.7.2.1 真机(OPPO PLD110):评测开跑前「全部清除」撞上云端同步,进程卡死 90 秒被杀。
 * 线程栈:清除线程拿着记忆的锁、等同步对象的锁去写墓碑;同步线程拿着同步对象的锁、等记忆的锁。
 * 墓碑改用自己的锁以后,写墓碑不再等同步。
 */
class TaskTombsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun tombs() = TaskTombs(File(tmp.root, "state/task-memory-tombs.json"))

    @Test fun addsKeepEarlierOnesAndSurviveReopen() {
        val t = tombs()
        t.add(listOf("a", "b"), 100)
        t.add(listOf("c"), 200)
        t.add(emptyList(), 300)
        assertEquals(mapOf("a" to 100L, "b" to 100L, "c" to 200L), tombs().read())
    }

    @Test fun missingOrBrokenFileReadsAsEmpty() {
        assertEquals(emptyMap<String, Long>(), tombs().read())
        File(tmp.root, "state").mkdirs()
        File(tmp.root, "state/task-memory-tombs.json").writeText("{坏的")
        assertEquals(emptyMap<String, Long>(), tombs().read())
        tombs().add(listOf("a"), 1)
        assertEquals(mapOf("a" to 1L), tombs().read())
    }

    /** 真机上的两条线:同步拿着自己的锁去等记忆的锁,清除拿着记忆的锁来写墓碑。写墓碑不能等同步的锁。 */
    @Test fun writingATombDoesNotWaitForTheSyncLock() {
        val t = tombs()
        val syncLock = Any()      // CloudSync 对象的锁,syncAll 整个同步期间都拿着
        val memoryLock = Any()    // MemoryRuntime 的锁,wipeAll 整个清除期间都拿着
        val syncHolds = CountDownLatch(1)
        val wipeHolds = CountDownLatch(1)
        val wipeDone = CountDownLatch(1)
        val syncDone = CountDownLatch(1)
        val sync = thread(isDaemon = true) {
            synchronized(syncLock) {
                syncHolds.countDown()
                wipeHolds.await(5, TimeUnit.SECONDS)
                synchronized(memoryLock) { t.read() }   // restoreSkills → memory().skills()
            }
            syncDone.countDown()
        }
        val wipe = thread(isDaemon = true) {
            syncHolds.await(5, TimeUnit.SECONDS)
            synchronized(memoryLock) {
                wipeHolds.countDown()
                Thread.sleep(100)                       // 让同步线程先去等记忆的锁
                t.add(listOf("x"), 1)                   // clearAll → 删除回调 → 写墓碑
            }
            wipeDone.countDown()
        }
        assertTrue("清除卡住了", wipeDone.await(5, TimeUnit.SECONDS))
        assertTrue("同步卡住了", syncDone.await(5, TimeUnit.SECONDS))
        // 闩放下到线程真正退出之间还有一小段,先等它们收尾再看,不然偶尔会看到还活着
        sync.join(5_000); wipe.join(5_000)
        assertFalse(sync.isAlive || wipe.isAlive)
        assertEquals(mapOf("x" to 1L), t.read())
    }

    /** 同步合并(读、算、写)期间用户删的一条,不会被这次合并的写盖掉。 */
    @Test fun mergeDoesNotLoseATombAddedMeanwhile() {
        val t = tombs()
        t.add(listOf("old"), 1)
        val inMerge = CountDownLatch(1)
        val adder = thread(isDaemon = true) {
            inMerge.await(5, TimeUnit.SECONDS)
            t.add(listOf("new"), 2)
        }
        val seen = t.update { local ->
            inMerge.countDown()
            Thread.sleep(150)
            (local + ("remote" to 3L)) to local.keys
        }
        adder.join(5_000)
        assertEquals(setOf("old"), seen)
        assertEquals(mapOf("old" to 1L, "remote" to 3L, "new" to 2L), t.read())
    }
}
