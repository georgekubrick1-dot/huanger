package ai.xianhuang.agent.core.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 启动封存/解开改为后台做的闸门(0.7.2.8 大封存包解包 ANR)。 */
class AccountStartupTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun runsOnceEvenIfStartedTwice() {
        val n = AtomicInteger()
        val s = AccountStartup({ n.incrementAndGet(); AccountVault.Startup.Nothing })
        s.start { it.run() }
        s.start { it.run() }
        assertEquals(1, n.get())
        assertTrue(s.ready)
    }

    @Test fun waitersSeeResultOnlyAfterWorkFinishes() {
        val gate = CountDownLatch(1)
        val r = AccountVault.Startup.Unsealed("A", 3, 0, 10)
        val s = AccountStartup({ gate.await(); r })
        s.start { Thread(it, "bg").start() }
        assertFalse(s.ready)
        assertNull(s.await(50))
        val seen = Collections.synchronizedList(ArrayList<AccountVault.Startup>())
        val pool = Executors.newFixedThreadPool(8)
        val got = CountDownLatch(8)
        repeat(8) { pool.execute { s.await(5_000)?.let(seen::add); got.countDown() } }
        val callbacks = AtomicInteger()
        repeat(5) { s.whenReady { callbacks.incrementAndGet() } }
        gate.countDown()
        assertTrue(got.await(5, TimeUnit.SECONDS))
        pool.shutdown()
        assertEquals(List(8) { r }, seen.toList())
        assertEquals(5, callbacks.get())
        // 做完之后再挂的当场回调
        s.whenReady { callbacks.incrementAndGet() }
        assertEquals(6, callbacks.get())
    }

    @Test fun throwingWorkStillReleasesWaiters() {
        val s = AccountStartup({ error("disk full") })
        s.start { Thread(it).start() }
        val r = s.await(5_000)
        assertTrue(r is AccountVault.Startup.Failed)
    }

    /** 真的解开一个大封存包:在后台线程做,调用线程不被挡住;做完前文件不全,ready 之后才完整。 */
    @Test fun bigUnsealRunsOffCallerThreadAndIsCompleteWhenReady() {
        val root = tmp.newFolder()
        val entries = listOf("files/conversations")
        val wrap = object : AccountVault.KeyWrap {
            override fun wrap(account: String, dek: ByteArray) = dek.copyOf()
            override fun unwrap(account: String, data: ByteArray) = data.copyOf()
            override fun forget(account: String) = Unit
        }
        fun vault() = AccountVault(root, File(root, "no_backup/accounts"), wrap, entries, emptyList())
        val dek = ByteArray(32) { 7 }
        var v = vault(); v.onStartup { null }; v.onSignedIn("A", dek)
        val dir = File(root, "files/conversations").apply { mkdirs() }
        repeat(40) { i -> File(dir, "c$i.json").writeBytes(ByteArray(256 * 1024) { (it + i).toByte() }) }
        v.onSignedOut("A"); v = vault(); v.onStartup { null }
        v.onSignedIn("A", dek)
        v = vault()
        assertTrue(v.hasStartupWork())
        val caller = Thread.currentThread()
        var workerThread: Thread? = null
        val s = AccountStartup({ workerThread = Thread.currentThread(); v.onStartup { "A" } })
        val t0 = System.nanoTime()
        s.start { Thread(it, "account-data-startup").start() }
        val startMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue("start must not block the caller: ${startMs}ms", startMs < 50)
        val r = s.await(30_000)
        assertTrue(r is AccountVault.Startup.Unsealed)
        assertTrue(workerThread !== caller)
        assertEquals(40, dir.list()!!.size)
        assertFalse(vault().hasStartupWork())
    }
}
