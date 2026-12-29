package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LicensesTest {
    /** 单元测试的工作目录是 app/;仓库根目录在上一级。 */
    private val notices = File("../licenses/THIRD_PARTY_NOTICES.md").takeIf { it.isFile } ?: File("licenses/THIRD_PARTY_NOTICES.md")

    @Test
    fun everyNoticeEntryShown() {
        val headings = notices.readLines().filter { it.startsWith("## ") }.map { it.removePrefix("## ").trim() }
        assertTrue("notices has headings", headings.size >= 16)
        val shown = Licenses.ENTRIES.map { it.name }
        headings.forEach { assertTrue("missing on licenses screen: $it", it in shown) }
        assertEquals("PRoot", shown.first())
    }

    @Test
    fun sourceAttributionIsPackagedUnchanged() {
        val sourceNotice = File("../NOTICE").readText()
        assertTrue(sourceNotice.isNotBlank())
        assertEquals(sourceNotice, File("src/main/assets/licenses/NOTICE.txt").readText())
    }

    @Test
    fun gplSourceOfferPresent() {
        val byName = Licenses.ENTRIES.associateBy { it.name }
        assertEquals("GPL-2.0-or-later", byName.getValue("PRoot").license)
        assertEquals("LGPL-3.0-or-later", byName.getValue("talloc").license)
        assertEquals("Apache-2.0", byName.getValue("Apache Commons Compress").license)
        listOf("OkHttp", "Okio", "kotlinx.coroutines", "kotlinx.serialization", "Kotlin 标准库", "AndroidX(含 Jetpack Compose)")
            .forEach { assertEquals(it, "Apache-2.0", byName.getValue(it).license) }
        assertTrue(Licenses.GPL_SOURCE_OFFER.contains("gpl-sources.tar.gz"))
        assertTrue(Licenses.GPL_SOURCE_OFFER.contains("PRoot") && Licenses.GPL_SOURCE_OFFER.contains("talloc"))
        assertTrue(byName.getValue("Alpine Linux").note.contains("gpl-sources.tar.gz"))
        assertEquals("0BSD", byName.getValue("XZ for Java").license)
    }

    /** 「获取对应源码」给的是本机版本那一份源码包的地址;商店包去掉渠道后缀,和同版本号的官网包共用一份。 */
    @Test
    fun gplSourcesUrlPointsAtThisVersionsPack() {
        assertEquals(
            "https://dl.example.com/huanger/releases/0.7.3.8/huanger-0.7.3.8-gpl-sources.tar.gz",
            Licenses.gplSourcesUrl("0.7.3.8"),
        )
        assertEquals(Licenses.gplSourcesUrl("0.7.3.7"), Licenses.gplSourcesUrl("0.7.3.7-mi"))
        assertEquals(Licenses.gplSourcesUrl("0.7.3.7"), Licenses.gplSourcesUrl("v0.7.3.7-vivo"))
        assertTrue(Licenses.GPL_SOURCE_OFFER.contains(Licenses.GPL_SOURCES_BASE))
    }

    /** App 给的地址和发版脚本上传的位置是同一个:下载域名 + OSS 键 huanger/releases/<版本>/huanger-<版本>-gpl-sources.tar.gz。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test
    fun gplSourcesUrlMatchesWhereReleaseScriptUploads() {
        val script = (File("../tools/release/publish-gpl-sources.sh").takeIf { it.isFile } ?: File("tools/release/publish-gpl-sources.sh")).readText()
        assertTrue(script.contains("NAME=\"huanger-\$VERSION-gpl-sources.tar.gz\""))
        assertTrue(script.contains("KEY=\"huanger/releases/\$VERSION/\$NAME\""))
        assertTrue(script.contains("DL_HOST=\"\${DL_HOST:-dl.example.com}\""))
        assertTrue(script.contains("--public"))
        assertEquals("https://dl.example.com/huanger/releases", Licenses.GPL_SOURCES_BASE)
        val release = (File("../tools/release/publish-release.sh").takeIf { it.isFile } ?: File("tools/release/publish-release.sh")).readText()
        assertTrue("发版脚本要生成并上传源码包", release.contains("tools/sandbox/make-gpl-sources.sh") && release.contains("tools/release/publish-gpl-sources.sh"))
    }

    /** 「开源许可」页逐个列出自带运行环境里的软件包,每个都有许可证。 */
    @Test
    fun runtimePackagesListed() {
        val manifest = File("src/main/assets/runtime/packages.json")
        val entries = Licenses.runtimePackages(manifest.readText())
        assertTrue(entries.size > 40)
        listOf("busybox", "musl", "python3", "nodejs", "py3-pillow", "py3-pypdf").forEach { n -> assertTrue(n, entries.any { it.name == n }) }
        entries.forEach { assertTrue(it.name, it.license.isNotBlank() && it.note.startsWith("版本 ")) }
    }
}
