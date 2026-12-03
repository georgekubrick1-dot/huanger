package ai.xianhuang.agent.about

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 应用商店精简包的版本清单(`/app/latest?channel=store`,服务端 feat/app-latest-store-channel)。 */
class StoreReleasesTest {
    private val pkg = "xianhuang.mobile"

    @Test fun storeTarget() {
        val r = Releases.fromStore("""{"tag_name":"v0.7.0.6","name":"0.7.0.6","body":"修了些问题","published_at":null,"html_url":"https://xianhuang.fun",
            "assets":[],"update_target":"store","open_url":"market://details?id=xianhuang.mobile","fallback_url":"https://app.mi.com/details?id=xianhuang.mobile"}""", pkg)!!
        assertEquals("0.7.0.6", r.version)
        assertEquals(UpdateTarget.Store, r.target)
        assertNull(r.apkUrl)
        assertNull(r.date)
        assertEquals(listOf("market://details?id=xianhuang.mobile", "https://app.mi.com/details?id=xianhuang.mobile", HuangerLinks.WEBSITE), StoreUpdate.targets(r))
    }

    @Test fun webTarget() {
        val r = Releases.fromStore("""{"tag_name":"0.7.0.7","update_target":"web","open_url":"https://dl.example.com/huanger/xianhuang.apk","fallback_url":"https://xianhuang.fun"}""", pkg)!!
        assertEquals(UpdateTarget.Web, r.target)
        // 只交给浏览器打开,不当 APK 直链在 App 里下载
        assertNull(r.apkUrl)
        assertEquals(listOf("https://dl.example.com/huanger/xianhuang.apk", "https://xianhuang.fun"), StoreUpdate.targets(r))
    }

    @Test fun missingTargetMeansStore() {
        val r = Releases.fromStore("""{"tag_name":"v0.7.0.6"}""", pkg)!!
        assertEquals(UpdateTarget.Store, r.target)
        assertEquals("market://details?id=xianhuang.mobile", r.openUrl)
        assertEquals("https://app.mi.com/details?id=xianhuang.mobile", r.fallbackUrl)
    }

    @Test fun emptyObjectMeansUpToDate() {
        assertNull(Releases.fromStore("{}", pkg))
    }

    @Test fun storedStoreReleaseRoundTrips() {
        val r = Releases.fromStore("""{"tag_name":"v0.7.0.6","update_target":"web","open_url":"https://a.example/x","fallback_url":"https://b.example"}""", pkg)!!
        assertEquals(r, Releases.fromJson(Releases.toJson(r)))
    }

    @Test fun checkerTreatsEmptyObjectAsUpToDateAndClearsOldUpdate() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"tag_name":"v0.7.0.6","update_target":"store"}"""))
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setBody("""{"tag_name":"v0.7.0.4","update_target":"store"}"""))
        server.start()
        val dir = Files.createTempDirectory("store-update").toFile()
        try {
            val checker = UpdateChecker(File(dir, "u.json"), "0.7.0.4-mi", releaseApi = server.url("/app/latest?channel=store").toString(), storePackage = pkg)
            checker.check(manual = true)
            assertTrue(checker.state.value.hasUpdate)
            assertEquals("0.7.0.6", checker.state.value.update!!.version)
            checker.check(manual = true)
            assertFalse(checker.state.value.hasUpdate)
            assertEquals(CheckStatus.Done, checker.state.value.status)
            // 同号(服务端写 0.7.0.4,本机 0.7.0.4-mi)不算新版
            checker.check(manual = true)
            assertFalse(checker.state.value.hasUpdate)
            assertEquals("channel=store", server.takeRequest().requestUrl!!.query)
        } finally {
            server.shutdown(); dir.deleteRecursively()
        }
    }
}
