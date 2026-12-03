package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.tool.ToolIndex
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 沙箱命令(run_command)是不是只读的辅助调用:只读系统设置值、看手机上有什么,不改沙箱、手机和外面的任何东西。
 * 路线不记它(本来就不能回放),但也不因为它整条作废(见 [RouteRecorder])。
 *
 * 只认白名单,认不出的一律按「会改东西」处理:
 * - 命令按没被引号括住的 `;` `|` `&` 换行切成几段,每一段的程序都要在白名单里;出现 `$(`、反引号、`<`、`<<`,
 *   或除了 `2>&1`、`>/dev/null`、`2>/dev/null` 以外的重定向,整条不算。
 * - 沙箱里:只放过纯文字过滤(`grep`、`head`、`wc`……,`sort -o`、带文件参数的 `uniq` 不算)和
 *   `huanger phone <操作>`,操作只能是读屏、查元素、列 App、取文字这几类只读工具;`system_command` 要看里面那条命令。
 * - 手机 shell 里(`huanger phone system_command '{"command":"…"}'`):`settings get|list`、`getprop`、`dumpsys`
 *   (不带 set、reset、force… 一类参数)、`content query`、`pm list`、`cmd package list|query-*|resolve-activity`、
 *   `wm size|density`,加上同样的文字过滤。
 */
object ReadOnlyCommand {
    /** `huanger phone <操作>` 里算只读的工具动作。 */
    private val PHONE_READS = setOf(Verb.Query, Verb.Observe, Verb.ListElements, Verb.ListApps, Verb.PhoneExtract)

    /** 只读文字、不写文件的过滤程序(两边都可以用)。 */
    private val FILTERS = setOf("echo", "printf", "cat", "head", "tail", "grep", "egrep", "fgrep", "wc", "cut", "tr", "sort", "uniq", "ls", "true", "jq")

    private val DUMPSYS_WRITES = Regex("^(?:set|reset|unplug|enable|disable|add|remove|clear|kill|put|delete|reboot|force.*|--?set.*)$", RegexOption.IGNORE_CASE)
    private val CMD_PACKAGE_READS = setOf("list", "resolve-activity", "query-activities", "query-services", "query-receivers", "dump")

    /** 运行记录里一次 run_command 的参数(已脱敏的 JSON)是不是只读的辅助调用;解析不了为 false。 */
    fun argsReadOnly(argsJson: String?, tools: ToolIndex): Boolean {
        val o = argsJson?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return false
        val command = (o["command"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return false
        return sandbox(command, tools)
    }

    /** 沙箱里的一条命令是不是只读的。 */
    fun sandbox(command: String, tools: ToolIndex): Boolean = segments(command)?.let { segs ->
        segs.isNotEmpty() && segs.all { w -> filter(w) || huangerRead(w, tools) }
    } == true

    /** 手机 shell 里的一条命令(system_command 的 command)是不是只读的。 */
    fun android(command: String): Boolean = segments(command)?.let { segs ->
        segs.isNotEmpty() && segs.all { w -> filter(w) || androidRead(w) }
    } == true

    private fun filter(w: List<String>): Boolean {
        val args = w.drop(1)
        return when (w[0]) {
            !in FILTERS -> false
            // sort -o 写文件;uniq 的第二个文件参数是输出文件
            "sort" -> args.none { it.startsWith("-o") || it.startsWith("--output") }
            "uniq" -> args.all { it.startsWith("-") }
            else -> true
        }
    }

    private fun huangerRead(w: List<String>, tools: ToolIndex): Boolean {
        if (w.size !in 3..4 || w[0] != "huanger" || w[1] != "phone") return false
        val op = w[2].removePrefix("phone_")
        val name = when (op) { "dump" -> "phone_list_elements"; "launch", "type", "clear", "key" -> return false; else -> "phone_$op" }
        val verb = tools.verb(name) ?: return false
        if (verb in PHONE_READS) return true
        if (verb != Verb.PhoneCommand) return false
        val args = w.getOrNull(3)?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return false
        val inner = (args["command"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return false
        return args.keys == setOf("command") && android(inner)
    }

    private fun androidRead(w: List<String>): Boolean {
        val a = w.drop(1)
        return when (w[0]) {
            "settings" -> a.firstOrNull() in setOf("get", "list")
            "getprop" -> true
            "dumpsys" -> a.size <= 3 && a.none { DUMPSYS_WRITES.matches(it) }
            "content" -> a.firstOrNull() == "query"
            "pm" -> a.firstOrNull() == "list"
            "cmd" -> a.firstOrNull() == "package" && a.getOrNull(1) in CMD_PACKAGE_READS
            "wm" -> a.size == 1 && a[0] in setOf("size", "density")
            else -> false
        }
    }

    /**
     * 按没被引号括住的 `;` `|` `&` 换行切段,每段是去掉引号后的词;有子命令、输入重定向或不认的输出重定向为 null。
     * 只认 POSIX sh 的单引号、双引号和反斜杠;拿不准的写法一律 null。
     */
    internal fun segments(command: String): List<List<String>>? {
        if ("$(" in command || '`' in command || '<' in command) return null
        val segs = mutableListOf<List<String>>()
        var words = mutableListOf<String>()
        val word = StringBuilder()
        var quoted = false // 当前词里有过引号(空字符串 '' 也算一个词)
        fun endWord() { if (word.isNotEmpty() || quoted) words += word.toString(); word.clear(); quoted = false }
        fun endSeg() { endWord(); if (words.isNotEmpty()) segs += words; words = mutableListOf() }
        var i = 0
        val s = command
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\'' -> {
                    val end = s.indexOf('\'', i + 1).takeIf { it >= 0 } ?: return null
                    word.append(s, i + 1, end); quoted = true; i = end
                }
                c == '"' -> {
                    var j = i + 1
                    while (true) {
                        if (j >= s.length) return null
                        val d = s[j]
                        if (d == '"') break
                        if (d == '\\' && j + 1 < s.length && s[j + 1] in "\"\\$\n") { word.append(s[j + 1]); j += 2; continue }
                        word.append(d); j++
                    }
                    quoted = true; i = j
                }
                c == '\\' -> { if (i + 1 >= s.length) return null; if (s[i + 1] != '\n') word.append(s[i + 1]); i++ }
                c == ';' || c == '|' || c == '&' || c == '\n' -> endSeg()
                c == '>' -> {
                    // 只放过 2>&1、>/dev/null、2>/dev/null(前面紧挨着的 1、2 是文件描述符)
                    if (word.toString() in setOf("1", "2") && !quoted) word.clear() else if (word.isNotEmpty()) return null
                    var j = i + 1
                    if (j < s.length && s[j] == '&') {
                        if (j + 1 < s.length && s[j + 1] in "12") { i = j + 1 } else return null
                    } else {
                        while (j < s.length && s[j] == ' ') j++
                        if (!s.startsWith("/dev/null", j)) return null
                        val after = j + "/dev/null".length
                        if (after < s.length && !s[after].isWhitespace() && s[after] !in ";|&") return null
                        i = after - 1
                    }
                }
                c.isWhitespace() -> endWord()
                else -> word.append(c)
            }
            i++
        }
        endSeg()
        return segs
    }
}
