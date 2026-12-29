package ai.xianhuang.agent.core.biz

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全站等级写法统一成「LN」(0.6.18)。除了函数本身,这里还扫一遍 App 的源码、字符串资源(全部语言)和 RN 源码:
 * 用户看得到的文案里不许再出现「Lv.3」「LV3」「LV.3」「Lv3」或「Lv.%d」「LV${…}」这类拼法,新增的拼接要改调
 * [LevelLabel.of](RN 是 `levelLabel()`)。注释、测试、本文件不扫。
 */
class LevelLabelTest {
    @Test fun writesLN() {
        assertEquals("L0", LevelLabel.of(0))
        assertEquals("L3", LevelLabel.of(3))
        assertEquals("L7", LevelLabel.of(7))
        assertEquals("L0", LevelLabel.of(-2))
    }

    @Test fun normalizesLegacySpellings() {
        listOf("LV3", "Lv.3", "LV.3", "Lv3", "Lv 3", "lv3".uppercase()).forEach { assertEquals(it, "L3", LevelLabel.normalize(it)) }
        assertEquals("干饭雷达升到 L3、总等级升到 L1", LevelLabel.normalize("干饭雷达升到 LV3、总等级升到 LV1"))
        assertEquals("顶级·2", LevelLabel.normalize("顶级·2"))
        // 不误伤别的词
        assertEquals("Level 3", LevelLabel.normalize("Level 3"))
    }

    private val root = File("..").canonicalFile
    private val skip = setOf("build", ".gradle", ".git", "node_modules", "test", "androidTest", "__tests__", "vendor", ".cxx")

    /** Lv / LV / lv 后面(可带点或一个空格)接数字、格式占位符或模板插值。 */
    private val legacy = Regex("""\b[Ll][Vv]\.?\s?(\d|%|\$\{|\$[a-z]|\{)""")

    /** 去掉注释后再查:`//…`、`/* … */`、`<!-- … -->`。 */
    private fun stripComments(text: String): String = text
        .replace(Regex("""/\*[\s\S]*?\*/"""), "")
        .replace(Regex("""<!--[\s\S]*?-->"""), "")
        .lines().joinToString("\n") { line -> line.replace(Regex("""(^|\s)//.*$"""), "") }

    private fun files(dir: String, ext: Set<String>): List<File> =
        File(root, dir).takeIf { it.isDirectory }?.walkTopDown()?.onEnter { it.name !in skip }
            ?.filter { it.isFile && it.extension in ext }?.toList().orEmpty()

    @Test fun noLegacyLevelSpellingInUserFacingSources() {
        val sources = files("app/src/main/java", setOf("kt", "java")) +
            files("core/src/main/kotlin", setOf("kt")) +
            files("app/src/main/res", setOf("xml")) +
            files("rn/src", setOf("ts", "tsx"))
        assertTrue("没扫到源码:${root}", sources.size > 100)
        val hits = sources.flatMap { f ->
            stripComments(f.readText()).lines().mapIndexedNotNull { i, line ->
                if (legacy.containsMatchIn(line)) "${f.relativeTo(root)}:${i + 1}: ${line.trim()}" else null
            }
        }
        assertTrue("等级一律写「LN」,改调 LevelLabel.of / levelLabel():\n" + hits.joinToString("\n"), hits.isEmpty())
    }
}
