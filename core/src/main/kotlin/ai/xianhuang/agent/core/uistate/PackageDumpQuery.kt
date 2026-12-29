package ai.xianhuang.agent.core.uistate

/**
 * 只取 `dumpsys package <pkg>` 里判断运行时权限要用的那几行:顶格的段标题(Packages:、Queries: 等,用来判断包段在哪结束)、
 * 包段开头、用户行、`runtime permissions:`、sharedUser、要查的权限的 granted 行。
 *
 * 0.6.14 RC0 荣耀 X60 GT:百度地图的 dumpsys package 有 21 万字节,系统命令的输出上限是 64KB,
 * 包段在第 2986 行(早已超过上限),整份读回来的回查一律读不出,把已生效的 `pm grant` 报成了 unreadable。
 * 在 shell 里先过滤,读回来的只有几十行。
 *
 * 用 `grep -E` 的 `|`,不用基本正则的 `\|`:后者是 GNU 扩展,toybox grep 不一定认(那次模型自己写的
 * `grep "A\|B"` 全是空输出)。
 */
object PackageDumpQuery {
    private val NAME = Regex("[A-Za-z][A-Za-z0-9_.]*")

    /** 过滤用的扩展正则;[permissions] 写全名(android.permission.X)。 */
    fun pattern(permissions: Collection<String>): String {
        require(permissions.isNotEmpty() && permissions.all { NAME.matches(it) }) { "invalid permission names" }
        val perms = permissions.distinct().joinToString("|") { it.replace(".", "\\.") }
        return "^([^ ]| *(Package \\[|User [0-9]+:|runtime permissions:|sharedUser|($perms): granted=))"
    }

    /** 顶格的行是 dumpsys 的段标题;包段到下一个包或下一个顶格段为止(荣耀的 Queries: 段里还有一行 `User 0:`)。 */
    fun endsPackageSection(line: String): Boolean =
        Regex("^\\s*Package \\[").containsMatchIn(line) || (line.isNotEmpty() && !line[0].isWhitespace())

    /** 在 shell 里跑的那条命令;包名须已校验过。 */
    fun command(packageName: String, permissions: Collection<String>): String =
        "dumpsys package $packageName | grep -E '${pattern(permissions)}'"
}
