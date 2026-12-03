package ai.xianhuang.agent.core.capability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 依赖方向守卫。规则(每条一个 id,写进白名单的第一列):
 *
 * - `core-no-android`:`:core` 的源码不 import `android.*`、`androidx.*`、`com.android.*`。
 * - `core-no-app`:`:core` 不引用 App 的包(`ai.xianhuang.agent.` 下 `core` 以外的包)。
 * - `core-not-cap`:核心(`core/` 下除 `cap/`、`assembly/` 以外)不引用能力包 `core.cap.*` 和装配层 `core.assembly`。
 * - `cap-isolated`:能力 `core/cap/<X>/` 不引用别的能力 `core.cap.<Y>`,也不引用装配层。
 * - `tool-no-uistate`:工具引擎 `core/tool/` 不引用界面状态 `core.uistate`(只经 `SurfaceLayer`)。
 * - `app-cap-isolated`:App 的 `cap/<X>/` 不引用别的能力(`cap.<Y>` 或 `core.cap.<Y>`)。
 * - `app-runtime-no-ui`:App 的运行与数据层(`cap/`、`task/`、`chat/`)不引用界面层 `ui`、`capsule`。
 *
 * 按 import 和代码里写全的名字查;注释和字符串字面量不算(安卓按类名起服务、Activity 要写字符串)。
 *
 * 写这个守卫之前已有的违规列在 `src/test/resources/arch/dependency-allowlist.txt`,只许减不许增:
 * 新增违规失败;违规消失了而白名单还列着也失败(删掉那一行);白名单行数超过 [ALLOWLIST_CEILING] 失败。
 * 清掉违规时同步把 [ALLOWLIST_CEILING] 改成新的行数,这个数只往下改。
 */
class PackageDependencyTest {
    private val core = File("src/main/kotlin/ai/xianhuang/agent/core")
    private val app = File("../app/src/main/java/ai/xianhuang/agent")
    private val repo = File("..")
    private val allowlistFile = File("src/test/resources/arch/dependency-allowlist.txt")

    /** 一处违规:规则、源文件(相对仓库根)、被引用的包(按规则的粒度,如 `core.cap.web`、`app.ui`)。 */
    data class Edge(val rule: String, val file: String, val target: String) {
        override fun toString() = "$rule $file $target"
    }

    /** 带行号的一处引用,失败时给人看。 */
    private data class Ref(val file: File, val line: Int, val name: String)

    @Test fun sourcesAreFound() {
        assertTrue("找不到源码目录(工作目录应为 core/)", core.isDirectory && File(core, "cap").isDirectory)
        assertTrue("找不到 App 源码目录", File(app, "cap").isDirectory)
    }

    @Test fun noNewViolations() {
        val now = edges()
        val allowed = allowlist()
        val added = now.keys - allowed
        assertTrue(
            "新增了违反依赖方向的引用(把用到的东西挪到下层,不要往白名单里加):\n" +
                added.sortedBy { it.toString() }.joinToString("\n") { e -> "$e    # " + now.getValue(e).joinToString("; ") { "${rel(it.file)}:${it.line} ${it.name}" } },
            added.isEmpty(),
        )
    }

    @Test fun allowlistOnlyNamesExistingViolations() {
        val gone = allowlist() - edges().keys
        assertTrue("这些违规已经没有了,从 dependency-allowlist.txt 里删掉,并把 ALLOWLIST_CEILING 改小:\n" + gone.joinToString("\n"), gone.isEmpty())
    }

    @Test fun allowlistOnlyShrinks() {
        val n = allowlist().size
        assertTrue("白名单有 $n 条,超过上限 $ALLOWLIST_CEILING:白名单只许减不许增", n <= ALLOWLIST_CEILING)
        assertEquals("白名单比上限少了,把 ALLOWLIST_CEILING 改成 $n(只往下改)", ALLOWLIST_CEILING, n)
    }

    @Test fun allowlistIsSortedAndUnique() {
        val lines = allowlistLines()
        assertEquals("dependency-allowlist.txt 有重复行", lines.size, lines.toSet().size)
        assertEquals("dependency-allowlist.txt 请按字典序排", lines.sorted(), lines)
    }

    @Test fun scannerSeesImportsAndQualifiedNamesButNotCommentsOrStrings() {
        val src = """
            package ai.xianhuang.agent.core.tool
            import ai.xianhuang.agent.core.uistate.Screen
            import android.os.Bundle
            // import ai.xianhuang.agent.core.cap.web.Old
            /* ai.xianhuang.agent.core.cap.phone.A
               ai.xianhuang.agent.core.cap.phone.B */
            /** 见 [ai.xianhuang.agent.core.cap.sandbox.C] */
            val x = ai.xianhuang.agent.core.cap.biz.BIZ_RUN
            val s = "ai.xianhuang.agent.a11y.Service" // ai.xianhuang.agent.ui.X
        """.trimIndent()
        val names = references(src.lines()).map { it.second }
        assertEquals(listOf("ai.xianhuang.agent.core.uistate.Screen", "android.os.Bundle", "ai.xianhuang.agent.core.cap.biz.BIZ_RUN"), names)
    }

    // ---- 扫描 ----

    private fun rel(f: File) = f.canonicalFile.relativeTo(repo.canonicalFile).invariantSeparatorsPath

    private fun allowlistLines(): List<String> =
        allowlistFile.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

    private fun allowlist(): Set<Edge> = allowlistLines().map { line ->
        val p = line.split(Regex("\\s+"))
        require(p.size == 3) { "白名单行格式应为「规则 文件 目标」:$line" }
        Edge(p[0], p[1], p[2])
    }.toSet()

    /** 当前所有违规,带出处。 */
    private fun edges(): Map<Edge, List<Ref>> {
        val out = linkedMapOf<Edge, MutableList<Ref>>()
        fun add(rule: String, f: File, target: String, r: Ref) { out.getOrPut(Edge(rule, rel(f), target)) { mutableListOf() }.add(r) }
        for (f in sources(core)) {
            val path = f.relativeTo(core).invariantSeparatorsPath
            val top = path.substringBefore('/', "")
            val ownCap = if (top == "cap") path.removePrefix("cap/").substringBefore('/') else null
            for ((line, name) in references(f.readLines())) {
                val r = Ref(f, line, name)
                if (name.startsWith("android.") || name.startsWith("androidx.") || name.startsWith("com.android.")) {
                    add("core-no-android", f, name.split('.').take(2).joinToString("."), r); continue
                }
                val seg = ours(name) ?: continue
                if (seg.first() != "core") { add("core-no-app", f, "app." + seg.first(), r); continue }
                val pkg = seg.getOrNull(1) ?: continue
                val capOf = if (pkg == "cap") seg.getOrNull(2) else null
                when {
                    ownCap == null && top != "assembly" && (pkg == "cap" || pkg == "assembly") ->
                        add("core-not-cap", f, if (capOf != null) "core.cap.$capOf" else "core.$pkg", r)
                    ownCap != null && pkg == "assembly" -> add("cap-isolated", f, "core.assembly", r)
                    ownCap != null && capOf != null && capOf != ownCap -> add("cap-isolated", f, "core.cap.$capOf", r)
                }
                if (top == "tool" && pkg == "uistate") add("tool-no-uistate", f, "core.uistate", r)
            }
        }
        for (f in sources(app)) {
            val path = f.relativeTo(app).invariantSeparatorsPath
            val top = path.substringBefore('/', "")
            val ownCap = if (top == "cap") path.removePrefix("cap/").substringBefore('/') else null
            for ((line, name) in references(f.readLines())) {
                val seg = ours(name) ?: continue
                val r = Ref(f, line, name)
                val otherCap = when {
                    seg.first() == "cap" -> seg.getOrNull(1)
                    seg.first() == "core" && seg.getOrNull(1) == "cap" -> seg.getOrNull(2)
                    else -> null
                }
                if (ownCap != null && otherCap != null && otherCap != ownCap) add("app-cap-isolated", f, "cap.$otherCap", r)
                if (top in RUNTIME && seg.first() in UI) add("app-runtime-no-ui", f, "app." + seg.first(), r)
            }
        }
        return out
    }

    private fun sources(root: File) = root.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()

    /** `ai.xianhuang.agent.` 之后的各段;不是本项目的名字为 null。 */
    private fun ours(name: String): List<String>? =
        if (name.startsWith(PREFIX)) name.removePrefix(PREFIX).split('.').filter { it.isNotEmpty() } else null

    companion object {
        /**
         * 白名单行数上限,只往下改。
         * 0.7.1 建守卫时的条目数;清掉违规就改小,永远不许改大。
         */
        const val ALLOWLIST_CEILING = 23

        private const val PREFIX = "ai.xianhuang.agent."
        private val RUNTIME = setOf("cap", "task", "chat")
        private val UI = setOf("ui", "capsule")
        private val NAME = Regex("""\b(?:ai\.xianhuang\.agent|androidx?|com\.android)(?:\.[A-Za-z_][A-Za-z0-9_]*)+""")

        /**
         * 源码里的引用:(行号, 写全的名字)。去掉 package 行、行注释、块注释(可跨行)和字符串字面量后再找。
         * 三引号字符串按普通字符串处理,只够这里用。
         */
        fun references(lines: List<String>): List<Pair<Int, String>> {
            val out = mutableListOf<Pair<Int, String>>()
            var inBlock = false
            lines.forEachIndexed { i, raw ->
                if (raw.trimStart().startsWith("package ")) return@forEachIndexed
                val code = StringBuilder()
                var j = 0
                var inStr = false
                while (j < raw.length) {
                    val c = raw[j]
                    val next = raw.getOrNull(j + 1)
                    when {
                        inBlock -> if (c == '*' && next == '/') { inBlock = false; j++ }
                        inStr -> if (c == '\\') j++ else if (c == '"') inStr = false
                        c == '/' && next == '/' -> break
                        c == '/' && next == '*' -> { inBlock = true; j++ }
                        c == '"' -> { inStr = true; code.append(' ') }
                        c == '\'' -> { // 字符字面量:'"'、'\''、'\u0041'
                            var k = j + 1
                            if (raw.getOrNull(k) == '\\') k++
                            k = raw.indexOf('\'', k + 1).let { if (it < 0) raw.length - 1 else it }
                            j = k
                        }
                        else -> code.append(c)
                    }
                    j++
                }
                NAME.findAll(code).forEach { out += (i + 1) to it.value }
            }
            return out
        }
    }
}
