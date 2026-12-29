package ai.xianhuang.agent.lushu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 路书改名 lushu、做法改名 playway 的本机一次迁移(LushuMigration)。原句即旧文件名/旧字样,反例是出行路线和新名字不被碰。 */
class LushuMigrationTest {
    @get:Rule val tmp = TemporaryFolder()

    private val data get() = File(tmp.root, "data")
    private val cache get() = File(tmp.root, "cache")
    private fun put(rel: String, text: String) = File(data, rel).apply { parentFile.mkdirs(); writeText(text) }
    private fun read(rel: String) = File(data, rel).readText()

    private fun seedOld() {
        put("shared_prefs/routebook-consent.xml", "<map><string name=\"version:a1\">route-v3</string><string name=\"version:a2\">route-v1</string><string name=\"version:a3\">off</string></map>")
        put("shared_prefs/routebook-prefs.xml", "<map><boolean name=\"auto\" value=\"true\" /></map>")
        put("shared_prefs/routebook-ask.xml", "<map><boolean name=\"optedOut\" value=\"false\" /></map>")
        put("shared_prefs/routebook-level-v2.xml", "<map><int name=\"pioneer:a1\" value=\"3\" /></map>")
        put("shared_prefs/feature_flags.xml", "<map><string name=\"speed_flags\">routeAuto,routeHint,skeleton</string><string name=\"speed_flags_manual\">routeAuto</string><string name=\"server_speed_rules\">{&quot;rules&quot;:[{&quot;routeHint&quot;:true,&quot;biz_route_search&quot;:1}]}</string></map>")
        put("shared_prefs/membership.xml", "<map><set name=\"celebratedLevels\"><string>r2:ROUTE_PIONEER:3</string><string>ROUTE_FIXER:2</string></set></map>")
        put("files/routebook/shared.json", "[1]")
        put("files/routebook/screens/s1.json", "{}")
        put("files/routes/r1.json", "{\"id\":\"r1\"}")
        File(cache, "rn-cache/h1/routebook-mine.json").apply { parentFile.mkdirs(); writeText("{}") }
        File(cache, "rn-cache/h1/biz-routes.json").writeText("{}")
    }

    @Test fun movesOldPrefsDirsAndRewritesVersions() {
        seedOld()
        val r = LushuMigration.run(data, cache)
        assertTrue(r.changed)
        for ((old, new) in LushuMigration.PREFS.filter { it.first != "routebook-level" }) {
            assertFalse(old, File(data, "shared_prefs/$old.xml").exists())
            assertTrue(new, File(data, "shared_prefs/$new.xml").isFile)
        }
        val consent = read("shared_prefs/lushu-consent.xml")
        assertTrue(consent.contains(">lushu-v3<") && consent.contains(">lushu-v1<") && consent.contains(">off<"))
        assertFalse(consent.contains("route-v"))
        val ff = read("shared_prefs/feature_flags.xml")
        assertTrue(ff.contains("playwayAuto,playwayHint,skeleton") && ff.contains(">playwayAuto<") && ff.contains("&quot;playwayHint&quot;"))
        // 反例:出行路线工具名不改
        assertTrue(ff.contains("biz_route_search"))
        val m = read("shared_prefs/membership.xml")
        assertTrue(m.contains("r2:LUSHU_PIONEER:3") && m.contains("ROUTE_FIXER:2"))
        assertEquals("[1]", read("files/lushu/shared.json"))
        assertEquals("{}", read("files/lushu/screens/s1.json"))
        assertEquals("{\"id\":\"r1\"}", read("files/playways/r1.json"))
        assertFalse(File(data, "files/routebook").exists() || File(data, "files/routes").exists())
        assertFalse(File(cache, "rn-cache/h1/routebook-mine.json").exists())
        assertTrue("出行缓存不删", File(cache, "rn-cache/h1/biz-routes.json").exists())
    }

    @Test fun idempotentAndNothingToDo() {
        assertFalse("没有旧数据什么都不做", LushuMigration.run(data, cache).changed)
        seedOld()
        LushuMigration.run(data, cache)
        val before = File(data, "shared_prefs/lushu-consent.xml").readText()
        assertFalse("再跑一次不再改", LushuMigration.run(data, cache).changed)
        assertEquals(before, read("shared_prefs/lushu-consent.xml"))
    }

    @Test fun newWinsWhenBothExist() {
        put("shared_prefs/routebook-prefs.xml", "OLD")
        put("shared_prefs/lushu-prefs.xml", "NEW")
        put("files/routebook/shared.json", "OLD")
        put("files/routebook/labels.json", "OLD-ONLY")
        put("files/lushu/shared.json", "NEW")
        LushuMigration.run(data, cache)
        assertEquals("NEW", read("shared_prefs/lushu-prefs.xml"))
        assertFalse(File(data, "shared_prefs/routebook-prefs.xml").exists())
        assertEquals("NEW", read("files/lushu/shared.json"))
        assertEquals("OLD-ONLY", read("files/lushu/labels.json"))
        assertFalse(File(data, "files/routebook").exists())
    }

    @Test fun renameFailureFallsBackToCopy() {
        seedOld()
        LushuMigration.run(data, cache) { _, _ -> false }
        assertTrue(read("shared_prefs/lushu-consent.xml").contains(">lushu-v3<"))
        assertEquals("[1]", read("files/lushu/shared.json"))
        assertEquals("{\"id\":\"r1\"}", read("files/playways/r1.json"))
        assertFalse(File(data, "files/routebook").exists() || File(data, "shared_prefs/routebook-ask.xml").exists())
        assertFalse(File(data, "shared_prefs/feature_flags.xml.lushu-tmp").exists())
    }

    /** 反例:已经是新字样的、和改名无关的 prefs 不碰。 */
    @Test fun leavesUnrelatedAlone() {
        put("shared_prefs/feature_flags.xml", "<map><string name=\"speed_flags\">playwayHint,skeleton</string><string name=\"x\">routeHints</string></map>")
        put("shared_prefs/realtime.xml", "route-v3")
        assertFalse(LushuMigration.run(data, cache).changed)
        assertEquals("route-v3", read("shared_prefs/realtime.xml"))
    }
}
