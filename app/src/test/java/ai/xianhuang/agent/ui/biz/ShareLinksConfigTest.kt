package ai.xianhuang.agent.ui.biz

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分享链接的前缀要四处一致:[ShareLinks]、Manifest 的 App Links intent-filter、主站落地页、nginx 样例。
 * 主站 `/s/` 是景区预约 H5,任何一处写回 `/s/` 都会把分享链接送进景区预约页,这里拦住。
 */
class ShareLinksConfigTest {
    private fun repoFile(path: String): File =
        listOf(File(path), File("../$path")).firstOrNull { it.isFile } ?: error("找不到 $path(工作目录 ${File(".").absolutePath})")

    @Test fun prefixIsOpenNotS() {
        assertEquals("/open/", ShareLinks.PATH_PREFIX)
    }

    @Test fun manifestAppLinksMatchShareLinks() {
        val xml = repoFile("app/src/main/AndroidManifest.xml").readText()
        val filter = Regex("""<intent-filter android:autoVerify="true">(.*?)</intent-filter>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml).map { it.groupValues[1] }.single { "android:host=\"${ShareLinks.HOST}\"" in it }
        assertTrue(filter, "android.intent.action.VIEW" in filter)
        assertTrue(filter, "android.intent.category.BROWSABLE" in filter)
        assertTrue(filter, "android:scheme=\"https\"" in filter)
        assertTrue(filter, "android:pathPrefix=\"${ShareLinks.PATH_PREFIX}\"" in filter)
        assertFalse("App Links 不能认 /s/(景区预约)", "android:pathPrefix=\"/s/\"" in xml)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun landingPageAndNginxUseSamePrefixAndKinds() {
        val html = repoFile("tools/share-landing/index.html").readText()
        assertTrue("""match(/^\/open\/([a-z]+)\/([^\/]+)$/)""" in html)
        for (kind in listOf("shop", "scenic", "route")) assertTrue(kind, Regex("""\b$kind: '""").containsMatchIn(html))
        val nginx = repoFile("tools/share-landing/nginx.conf.example").readText()
        assertTrue("location ^~ /open/ {" in nginx)
        assertTrue("location = /.well-known/assetlinks.json {" in nginx)
        assertFalse("location ^~ /s/" in nginx)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun assetLinksOnlyReleasePackage() {
        val json = repoFile("tools/share-landing/assetlinks.json").readText()
        assertTrue("\"package_name\": \"xianhuang.mobile\"" in json)
        assertFalse("dev 包不登记", "xianhuang.mobile.dev" in json)
        // 正式签名(备案登记的 xianhuang-release),与 app/build.gradle.kts 的 NEW_PACKAGE_SIGNER 一致
        val fp = Regex("\"([0-9A-F:]{95})\"").find(json)!!.groupValues[1].replace(":", "").lowercase()
        assertEquals("a13cac264c51eb2dc0a163d795536461a2c2e8e5c5bf2c42ba29a5b73031a00d", fp)
    }
}
