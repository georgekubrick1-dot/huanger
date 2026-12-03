package ai.xianhuang.agent.about

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateCheckerTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val texts = ai.xianhuang.agent.i18n.ChineseTexts()

    private val server = MockWebServer()
    private var github: MockResponse = MockResponse().setResponseCode(500)
    private val hits = mutableListOf<String>()
    private val queries = mutableListOf<String>()
    private var clock = 1_000_000_000L

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                hits += request.path.orEmpty().substringBefore("?caps=")
                queries += request.requestUrl?.queryParameter("caps").orEmpty()
                return github
            }
        }
        server.start()
    }

    @After
    fun stop() = server.shutdown()

    private fun checker(current: String = "0.1.0") = UpdateChecker(
        tmp.root.resolve("update.json"), current,
        releaseApi = server.url("/api").toString(),
        now = { clock },
    )

    private fun release(tag: String) =
        MockResponse().setBody("""{"tag_name":"$tag","name":"Huanger $tag","body":"- 新东西","html_url":"https://xianhuang.fun/huanger/releases/tag/$tag","assets":[]}""")

    @Test
    fun newerReleaseFromGitHubShowsUpdate() = runTest {
        github = release("v0.2.0")
        val c = checker()
        c.check(manual = true)
        val s = c.state.value
        assertEquals(CheckStatus.Done, s.status)
        assertEquals("0.2.0", s.update?.version)
        assertTrue(s.hasUpdate)
        assertEquals(1, s.manualRounds)
        assertEquals(listOf("/api"), hits)
        // 声明认得 arm64 小包与 XHDLT1 补丁,后端才会给(旧 App 没带,只拿通用包)
        assertEquals(listOf("abi,xhdelta1"), queries)
        val req = server.takeRequest()
        assertTrue(req.getHeader("User-Agent")!!.startsWith("Huanger/"))
    }

    /** 旧包名的过渡版:新包名的版本号和自己一样也要提示迁移(装的是另一个 App)。 */
    @Test
    fun migrationOffersTheNewPackageEvenAtTheSameVersion() = runTest {
        github = release("v0.1.0")
        val c = UpdateChecker(tmp.root.resolve("m.json"), "0.1.0", releaseApi = server.url("/api").toString(), now = { clock }, migration = true)
        c.check(manual = true)
        assertEquals("0.1.0", c.state.value.update?.version)
        // 同版本只是换包名:标成迁移,文案不写「0.1.0 可更新」
        assertTrue(c.state.value.migrate)
        // 线上真有更高版本时照常按新版本说
        github = release("v0.1.1")
        clock += 10 * 60_000
        c.check(manual = true)
        assertEquals("0.1.1", c.state.value.update?.version)
        assertFalse(c.state.value.migrate)
    }

    /** 新包名自己:同版本不算更新,也不是迁移。 */
    @Test
    fun newPackageSameVersionIsNotMigrate() = runTest {
        github = release("v0.6.8")
        val c = UpdateChecker(tmp.root.resolve("n.json"), "0.6.8", releaseApi = server.url("/api").toString(), now = { clock })
        c.check(manual = true)
        assertNull(c.state.value.update)
        assertFalse(c.state.value.migrate)
    }

    /** 过渡版:新包名的闲晃已经装上同一版本,就不再提示有新版;线上更新了才提示。 */
    @Test
    fun migrationStopsOfferingOnceTheNewPackageIsInstalled() = runTest {
        github = release("v0.5.2")
        var installed: String? = "0.5.2"
        val c = UpdateChecker(tmp.root.resolve("m2.json"), "0.5.2", releaseApi = server.url("/api").toString(), now = { clock },
            migration = true, migratedVersion = { installed })
        c.check(manual = true)
        assertNull(c.state.value.update)
        installed = "0.5.1"
        clock += 10 * 60_000
        c.check(manual = true)
        assertEquals("0.5.2", c.state.value.update?.version)
    }

    @Test
    fun sameVersionIsUpToDate() = runTest {
        github = release("v0.1.0")
        val c = checker()
        c.check(manual = true)
        assertEquals(CheckStatus.Done, c.state.value.status)
        assertNull(c.state.value.update)
        assertEquals("0.1.0", c.state.value.latest?.version)
    }

    /** GitHub 限流(403)就是这次没查到:只问 GitHub 一次,不去别处找。 */
    @Test
    fun gitHubRateLimitIsAFailure() = runTest {
        github = MockResponse().setResponseCode(403).setBody("""{"message":"API rate limit exceeded"}""")
        val c = checker()
        c.check(manual = true)
        assertEquals(listOf("/api"), hits)
        assertEquals(CheckStatus.Failed, c.state.value.status)
        assertNull(c.state.value.update)
    }

    @Test
    fun manualFailureIsReported() = runTest {
        val c = checker()
        c.check(manual = true)
        assertEquals(CheckStatus.Failed, c.state.value.status)
        assertEquals(1, c.state.value.manualRounds)
        assertNull(c.state.value.update)
    }

    /** 自动检查失败不改界面上的状态;每次打开都查,只挡住两分钟内连着来的。 */
    @Test
    fun autoCheckIsSilentAndRunsOnEveryOpenButNotInBursts() = runTest {
        val c = checker()
        assertTrue(c.autoCheck())
        assertEquals(CheckStatus.Idle, c.state.value.status)
        assertEquals(0, c.state.value.manualRounds)
        val before = hits.size
        clock += UpdateSchedule.MIN_GAP_MS - 1
        assertFalse(c.autoCheck())
        assertEquals(before, hits.size)
        clock += 1
        github = release("v0.2.0")
        assertTrue(c.autoCheck())
        assertEquals("0.2.0", c.state.value.update?.version)
        assertEquals(CheckStatus.Idle, c.state.value.status)
    }

    /** 查到的版本存盘:重开 App 不联网也有红点;装上新版后红点消失;上次自动检查的时间也记着。 */
    @Test
    fun foundUpdateSurvivesRestart() = runTest {
        github = release("v0.2.0")
        checker().autoCheck()
        github = MockResponse().setResponseCode(500)

        val again = checker()
        again.load()
        assertEquals("0.2.0", again.state.value.update?.version)
        assertFalse("just checked", again.autoCheck())

        val upgraded = checker(current = "0.2.0")
        upgraded.load()
        assertNull(upgraded.state.value.update)
        assertNotNull(upgraded.state.value.latest)
    }

    /** 同时进来的两次自动检查(查还没完)只真的查一次;隔十分钟再打开照样查。 */
    @Test
    fun concurrentAutoChecksHitGitHubOnce() = runTest {
        github = release("v0.2.0")
        val c = checker()
        val ran = listOf(async { c.autoCheck() }, async { c.autoCheck() }).awaitAll()
        assertEquals(1, ran.count { it })
        assertEquals(1, hits.size)
        clock += 10 * 60 * 1000L
        assertTrue(c.autoCheck())
        assertEquals(2, hits.size)
    }

    @Test
    fun scheduleRules() {
        assertTrue(UpdateSchedule.due(null, 5))
        assertFalse(UpdateSchedule.due(1_000, 1_000 + UpdateSchedule.MIN_GAP_MS - 1))
        assertTrue(UpdateSchedule.due(1_000, 1_000 + UpdateSchedule.MIN_GAP_MS))
        assertTrue("clock moved back", UpdateSchedule.due(10_000, 5_000))
    }

    @Test
    fun capsAreAppendedToAnExistingQuery() {
        assertEquals("https://a/app/latest?caps=abi,xhdelta1", UpdateChecker.withCaps("https://a/app/latest"))
        assertEquals("https://a/app/latest?pkg=x&caps=abi,xhdelta1", UpdateChecker.withCaps("https://a/app/latest?pkg=x"))
    }

    /**
     * 0.7.2.2 公共机 vv:服务端回 304(没有比本机新的版本),关于页却写「连不上闲晃服务器」。
     * 304 是查到了、没有新版:状态 Done、右边写「已是最新」;真的连不上(500、断开)才是 Failed。
     */
    @Test
    fun notModifiedIsUpToDateNotOffline() = runTest {
        github = MockResponse().setResponseCode(304)
        val c = checker()
        c.check(manual = true)
        assertEquals(CheckStatus.Done, c.state.value.status)
        assertNull(c.state.value.update)
        assertNull(c.state.value.latest)
        assertEquals(ai.xianhuang.agent.ui.AboutCopy.UP_TO_DATE, ai.xianhuang.agent.ui.AboutCopy.checkValue(c.state.value).text)
        // 之前查到过新版:304 之后红点去掉,存着的版本(更新记录)留着
        github = release("v0.2.0")
        clock += 10 * 60_000
        c.check(manual = true)
        assertEquals("0.2.0", c.state.value.update?.version)
        github = MockResponse().setResponseCode(304)
        clock += 10 * 60_000
        c.check(manual = true)
        assertEquals(CheckStatus.Done, c.state.value.status)
        assertNull(c.state.value.update)
        assertEquals("0.2.0", c.state.value.latest?.version)
        // 真连不上照旧是 Failed
        github = MockResponse().setResponseCode(500)
        clock += 10 * 60_000
        c.check(manual = true)
        assertEquals(CheckStatus.Failed, c.state.value.status)
        assertEquals(ai.xianhuang.agent.ui.AboutCopy.OFFLINE, ai.xianhuang.agent.ui.AboutCopy.checkValue(c.state.value).text)
    }

    /** 0.7.2.2 荣耀真机:测试服没有已发布版本,/app/latest 回 200 `{}`,关于页也不能写「连不上」。 */
    @Test
    fun emptyManifestIsUpToDateNotOffline() = runTest {
        github = MockResponse().setBody("{}")
        val c = checker()
        c.check(manual = true)
        assertEquals(CheckStatus.Done, c.state.value.status)
        assertNull(c.state.value.update)
        assertEquals(ai.xianhuang.agent.ui.AboutCopy.UP_TO_DATE, ai.xianhuang.agent.ui.AboutCopy.checkValue(c.state.value).text)
    }
}
