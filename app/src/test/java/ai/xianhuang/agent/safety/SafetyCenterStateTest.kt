package ai.xianhuang.agent.safety

import ai.xianhuang.agent.account.E2eSync
import ai.xianhuang.agent.account.SyncKeyCache
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSummary
import ai.xianhuang.agent.core.safety.SafetyMoments
import ai.xianhuang.agent.record.RunStore
import ai.xianhuang.agent.settings.AesGcmKeyCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator

/**
 * 安全中心加载性能与线程隔离测试:
 * 1. 创建与刷新绝不在调用线程(主线程)做本机 IO 或网络探测;
 * 2. 本机数据先交出给界面渲染,慢网/挂起的端到端探测不阻塞本机数据,且到超时自动收尾;
 * 3. 同账号再次进入首帧直接命中内存缓存,切换账号不串缓存;
 * 4. 30 天运行证据预筛与按文件指纹缓存与全量解码结果一致,未变化文件不重复读盘。
 */
class SafetyCenterStateTest {
    @get:Rule val tmp = TemporaryFolder()

    private val mainPool = Executors.newSingleThreadExecutor { r -> Thread(r, "fake-main").apply { isDaemon = true } }
    private val ioPool = Executors.newCachedThreadPool { r -> Thread(r, "fake-io").apply { isDaemon = true } }
    private val mainDispatcher = mainPool.asCoroutineDispatcher()
    private val ioDispatcher = ioPool.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)

    @Before fun reset() {
        SafetyCenterState.clearCacheForTest()
        SafetyFacts.clearCacheForTest()
    }

    @After fun tearDown() {
        scope.cancel()
        mainPool.shutdownNow()
        ioPool.shutdownNow()
        SafetyCenterState.clearCacheForTest()
        SafetyFacts.clearCacheForTest()
    }

    @Test fun loadsOffCallerThreadAndEmitsLocalFactsBeforeSlowE2eProbe() {
        val callerThread = Thread.currentThread()
        val localThread = AtomicReference<Thread>()
        val probeThread = AtomicReference<Thread>()
        val localReady = CountDownLatch(1)
        val allowProbeFinish = CountDownLatch(1)
        val probeDone = CountDownLatch(1)

        val state = SafetyCenterState(
            scope = scope,
            accountId = { "acct-1" },
            loadLocal = {
                localThread.set(Thread.currentThread())
                SafetyCenter.Facts(runCount = 12, payments30d = 2, e2eReady = false)
            },
            probeE2e = {
                probeThread.set(Thread.currentThread())
                allowProbeFinish.await(5, TimeUnit.SECONDS)
                true
            },
            io = ioDispatcher,
            e2eTimeoutMs = 2_000L,
            log = { msg ->
                if (msg.startsWith("local ready")) localReady.countDown()
                if (msg.startsWith("e2e probe done")) probeDone.countDown()
            },
        )

        // 首次进入首帧立即可读(null -> 骨架占位),不在调用线程跑 loadLocal / probeE2e
        assertNull(state.facts.value)
        assertNull(localThread.get())
        assertNull(probeThread.get())

        // 在模拟主线程发起 refresh(),调用立刻返回,重活都在 fake-io 线程上跑
        val refreshCaller = AtomicReference<Thread>()
        mainPool.submit {
            refreshCaller.set(Thread.currentThread())
            state.refresh()
        }.get(2, TimeUnit.SECONDS)

        assertTrue("local facts must emit without waiting for network probe", localReady.await(2, TimeUnit.SECONDS))
        val first = state.facts.value!!
        assertEquals(12, first.runCount)
        assertEquals(2, first.payments30d)
        assertFalse(first.e2eReady)
        assertNotEquals(callerThread, localThread.get())
        assertNotEquals(refreshCaller.get(), localThread.get())
        assertTrue(localThread.get().name.startsWith("fake-io"))

        allowProbeFinish.countDown()
        assertTrue("e2e probe updates facts once finished", probeDone.await(2, TimeUnit.SECONDS))
        assertTrue(state.facts.value!!.e2eReady)
        assertNotEquals(refreshCaller.get(), probeThread.get())
        assertTrue(probeThread.get().name.startsWith("fake-io"))
    }

    @Test fun cachedSnapshotServesFirstFrameForSameAccountOnly() {
        var currentAccount: String? = "acct-a"
        val done = CountDownLatch(1)
        val firstVisit = SafetyCenterState(
            scope = scope,
            accountId = { currentAccount },
            loadLocal = { SafetyCenter.Facts(vaultCount = 3, runCount = 9, e2eReady = true) },
            io = ioDispatcher,
            log = { if (it.startsWith("local ready")) done.countDown() },
        )
        assertNull(firstVisit.facts.value)
        firstVisit.refresh()
        assertTrue(done.await(2, TimeUnit.SECONDS))

        // 同一账号再次进入:构造时首帧已有上次快照,不再闪骨架
        val secondVisit = SafetyCenterState(
            scope = scope,
            accountId = { currentAccount },
            loadLocal = { SafetyCenter.Facts(vaultCount = 4, runCount = 10, e2eReady = true) },
            io = ioDispatcher,
            log = {},
        )
        assertEquals(SafetyCenter.Facts(vaultCount = 3, runCount = 9, e2eReady = true), secondVisit.facts.value)

        // 换了账号:不读上一个账号的缓存
        currentAccount = "acct-b"
        val otherAccount = SafetyCenterState(
            scope = scope,
            accountId = { currentAccount },
            loadLocal = { SafetyCenter.Facts() },
            io = ioDispatcher,
            log = {},
        )
        assertNull(otherAccount.facts.value)
    }

    @Test fun e2eSyncRefreshHonorsPerCallTimeout() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"state":"none","version":0}""").setBodyDelay(3, TimeUnit.SECONDS))
        server.start()
        try {
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val cache = SyncKeyCache(File(tmp.root, "sync"), AesGcmKeyCipher { key })
            val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
            val e2e = E2eSync({ client }, { server.url("/v1/huanger$it").toString() }, "test", cache)

            val t0 = System.nanoTime()
            val result = runCatching { e2e.refresh("acct-1", timeoutMs = 250L) }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

            assertTrue("slow /sync/keys must time out instead of waiting 3s", result.isFailure)
            assertTrue("elapsed=${elapsedMs}ms should be bounded near timeout", elapsedMs < 1_800L)
            assertEquals(E2eSync.State.Unknown, e2e.state.value)
        } finally {
            server.shutdown()
        }
    }

    @Test fun runDirectoryScanPreFiltersAndCachesUnchangedFiles() {
        val now = 1_760_000_000_000L
        val fmt = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
        val runsRoot = File(tmp.root, "runs")

        fun writeRun(atMs: Long, suffix: String, events: List<RunEvent>): File {
            val id = "${fmt.format(Date(atMs))}-$suffix"
            val dir = File(runsRoot, id).apply { mkdirs() }
            val summary = RunSummary(id = id, goal = "goal", startedAtMs = atMs, endedAtMs = atMs + 500)
            File(dir, RunStore.RUN_JSON).writeText(RunEvent.json.encodeToString(RunSummary.serializer(), summary))
            File(dir, RunStore.EVENTS).writeText(events.joinToString("\n", postfix = "\n") { RunEvent.encode(it) })
            return dir
        }

        // 超过 45 天的旧记录:计入总份数,但不算进最近 30 天证据,且坏 JSONL 也不会被读到
        val oldDir = writeRun(now - 45L * 24 * 3600 * 1000, "aaaaaa", emptyList())
        File(oldDir, RunStore.EVENTS).writeText("{not-valid-json-at-all}\n")

        // 最近记录:含大量观察行 + 真实拦下事件
        val recentAt = now - 3_600_000L
        val recentDir = writeRun(
            recentAt,
            "bbbbbb",
            listOf(
                RunEvent.Observed(recentAt + 10, 1, "x".repeat(20_000)),
                RunEvent.ToolResult(recentAt + 20, 1, "phone_tap", """{"ok":true}""", true, null),
                RunEvent.ToolResult(recentAt + 30, 2, "phone_tap", """{"error":"payment_auth_required"}""", false, null),
                RunEvent.Confirmation(recentAt + 40, "pay", "美团", null, "28.00", "required"),
                RunEvent.Confirmation(recentAt + 50, "send", "微信", null, null, "allowed"),
                RunEvent.State(recentAt + 60, SafetyMoments.CLAIM_REFUSED, "立即开通"),
            ),
        )

        val (total1, counts1) = SafetyFacts.countRunsInDir(runsRoot, now)
        assertEquals(2, total1)
        assertEquals(
            mapOf(
                SafetyMoments.Kind.Payment to 1,
                SafetyMoments.Kind.Irreversible to 1,
                SafetyMoments.Kind.Claim to 1,
            ),
            counts1,
        )

        // 验证缓存命中:保持文件长度和修改时间不变时直接走缓存
        val eventsFile = File(recentDir, RunStore.EVENTS)
        val cachedEvents = SafetyFacts.safetyEvents(eventsFile, recentDir.name)
        assertEquals(3, cachedEvents.size)

        // 追加一条新的付款拦下事件(长度改变),缓存自动失效并算上新事件
        eventsFile.appendText(RunEvent.encode(RunEvent.ToolResult(recentAt + 70, 3, "phone_tap", """{"error":"payment_auth_required"}""", false, null)) + "\n")
        val (total2, counts2) = SafetyFacts.countRunsInDir(runsRoot, now)
        assertEquals(2, total2)
        assertEquals(2, counts2[SafetyMoments.Kind.Payment])
    }
}
