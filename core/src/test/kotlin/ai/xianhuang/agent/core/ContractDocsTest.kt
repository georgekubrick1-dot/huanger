package ai.xianhuang.agent.core

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 行为合同(docs/dev/contracts/)的格式与引用检查:
 * - 每份合同都有模板里的各节(`## 行为` … `## 改动前必读`);
 * - 「对应测试」里至少引用一个测试,写法是反引号包着的 `测试文件路径#用例名`;
 * - 引用的测试文件真的存在,文件里真的有这个用例(`fun 用例名(` 或 ``fun `用例名`(``)。
 * 测试改名、删掉时这里失败,提醒同步改合同。合同正文里的类名、路径另由 [DocsConsistencyTest] 查。
 */
class ContractDocsTest {
    private val root = File("..").canonicalFile
    private val dir = File(root, "docs/dev/contracts")
    private val sections = listOf("## 行为", "## 复现步骤", "## 边界条件", "## 对应测试", "## 相关提交与 issue", "## 改动前必读")
    private val testRef = Regex("""`((?:core|app)/src/[^`#\s]+\.kt)#([^`]+)`""")

    private fun contracts(): List<File> =
        dir.listFiles().orEmpty().filter { it.isFile && it.extension == "md" && it.name != "README.md" && !it.name.startsWith("_") }.sortedBy { it.name }

    @Test fun contractsAreFound() {
        assertTrue("没找到 docs/dev/contracts/", dir.isDirectory)
        assertTrue("合同太少,目录是不是挪了", contracts().size >= 8)
        assertTrue("缺模板 _template.md", File(dir, "_template.md").isFile)
    }

    @Test fun everyContractHasAllSections() {
        val bad = contracts().flatMap { f ->
            val lines = f.readLines().map { it.trim() }
            sections.filter { it !in lines }.map { "${f.name}: 缺「$it」" }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun everyContractCitesRealTests() {
        val bad = mutableListOf<String>()
        for (f in contracts()) {
            val text = f.readText()
            val testsPart = text.substringAfter("## 对应测试").substringBefore("\n## ")
            val refs = testRef.findAll(testsPart).toList()
            if (refs.isEmpty()) bad += "${f.name}: 「对应测试」里没有引用测试(写成 `路径#用例名`)"
            for (m in testRef.findAll(text)) {
                val (path, case) = m.destructured
                val src = File(root, path)
                if (!src.isFile) { bad += "${f.name}: 测试文件 $path 不存在"; continue }
                val body = src.readText()
                if ("fun $case(" !in body && "fun `$case`(" !in body) bad += "${f.name}: $path 里没有用例 $case"
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }
}
