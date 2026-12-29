package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.uistate.PackageDumpQuery
import ai.xianhuang.agent.core.uistate.SystemCommandResult

/**
 * 系统命令在授予或撤销运行时权限(`pm grant/revoke`、`cmd package grant/revoke`、`appops set`)时,命令跑完再查一次实际状态:
 * 退出码 0 不等于权限变了。0.6.14 OPPO S7(run 20261113-001134-a0stej):模型用命令给百度地图授定位,exit 0,
 * dumpsys package 里仍是 granted=false,模型没核对就当成了功。这里核对不上就报失败和原因([PhoneCommand])。
 *
 * 只认写得清楚的那几种:包名、权限名(或 appops 的操作名、模式)都写明的;`--user N` 照写的用户查,没写时按 pm/appops 的默认用户 0。
 * 别的命令(包括这几种写法以外的改权限方式)不核对,照旧只报退出码。
 */
internal object PermissionCommand {
    sealed interface Change {
        val packageName: String
        val userId: Int
        /** pm grant / pm revoke:[granted] 是命令要的结果。 */
        data class Runtime(override val packageName: String, val permission: String, val granted: Boolean, override val userId: Int) : Change
        /** appops set:[mode] 是命令要的模式(allow、ignore、deny、default、foreground)。 */
        data class AppOp(override val packageName: String, val op: String, val mode: String, override val userId: Int) : Change
    }

    /** 一处核对:[expected] 命令要的,[actual] 查到的(查不到为 null)。 */
    data class Check(val change: Change, val expected: String, val actual: String?) {
        val ok: Boolean get() = actual == expected
    }

    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    private val PERMISSION = Regex("[A-Za-z][A-Za-z0-9_.]*")
    private val MODES = setOf("allow", "ignore", "deny", "default", "foreground")

    /** 命令里每一段授予/撤销权限的子命令;没有为空。 */
    fun parse(command: String): List<Change> = command.split(Regex("&&|\\|\\||;|\\n|\\|")).mapNotNull { segment ->
        val words = segment.trim().split(Regex("\\s+")).map { it.trim('"', '\'') }.filter { it.isNotEmpty() }
        val rest = when {
            words.size >= 2 && words[0] == "pm" -> words.drop(1)
            words.size >= 3 && words[0] == "cmd" && words[1] == "package" -> words.drop(2)
            words.size >= 2 && words[0] == "appops" -> return@mapNotNull appOp(words.drop(1))
            words.size >= 3 && words[0] == "cmd" && words[1] == "appops" -> return@mapNotNull appOp(words.drop(2))
            else -> return@mapNotNull null
        }
        val verb = rest.firstOrNull()?.takeIf { it == "grant" || it == "revoke" } ?: return@mapNotNull null
        val (user, args) = options(rest.drop(1)) ?: return@mapNotNull null
        val pkg = args.getOrNull(0)?.takeIf { PACKAGE.matches(it) } ?: return@mapNotNull null
        val perm = args.getOrNull(1)?.takeIf { PERMISSION.matches(it) } ?: return@mapNotNull null
        if (args.size != 2) return@mapNotNull null
        Change.Runtime(pkg, perm, verb == "grant", user)
    }

    private fun appOp(words: List<String>): Change? {
        if (words.firstOrNull() != "set") return null
        val (user, args) = options(words.drop(1)) ?: return null
        if (args.size != 3) return null
        val pkg = args[0].takeIf { PACKAGE.matches(it) } ?: return null
        val op = args[1].takeIf { PERMISSION.matches(it) } ?: return null
        val mode = args[2].lowercase().takeIf { it in MODES } ?: return null
        return Change.AppOp(pkg, op, mode, user)
    }

    /** 拿掉 `--user N`(其余的选项认不出就不核对);返回用户和剩下的参数。 */
    private fun options(words: List<String>): Pair<Int, List<String>>? {
        var user = 0
        val args = mutableListOf<String>()
        var i = 0
        while (i < words.size) {
            val w = words[i]
            when {
                w == "--user" -> { user = words.getOrNull(i + 1)?.toIntOrNull()?.takeIf { it >= 0 } ?: return null; i++ }
                w.startsWith("-") -> return null
                else -> args += w
            }
            i++
        }
        return user to args
    }

    /**
     * 核对每一处:用 [run] 再跑一条只读的查询命令(过滤过的 dumpsys package / appops get)。
     * dumpsys package 不整份读:荣耀上一个包就有 21 万字节,超过系统命令的输出上限,包段读不到(见 [PackageDumpQuery])。
     */
    suspend fun verify(changes: List<Change>, run: suspend (String) -> SystemCommandResult?): List<Check> = changes.map { c ->
        when (c) {
            is Change.Runtime -> Check(c, "granted=${c.granted}",
                runtimeGranted(read(run, PackageDumpQuery.command(c.packageName, listOf(fullName(c.permission)))),
                    c.packageName, c.permission, c.userId)?.let { "granted=$it" })
            is Change.AppOp -> Check(c, c.mode, appOpMode(read(run, "appops get --user ${c.userId} ${c.packageName} ${c.op}"), c.op))
        }
    }

    private suspend fun read(run: suspend (String) -> SystemCommandResult?, command: String): String? = try {
        run(command)?.takeIf { it.exitCode == 0 }?.output
    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }

    /**
     * dumpsys package 里这个包、这个用户下运行时权限 [permission] 的 granted;读不出为 null。
     * [permission] 只写短名(ACCESS_FINE_LOCATION)时按 android.permission. 补全。
     */
    fun runtimeGranted(dump: String?, packageName: String, permission: String, userId: Int): Boolean? {
        if (dump.isNullOrBlank()) return null
        val full = fullName(permission)
        val lines = dump.lines()
        val start = lines.indexOfFirst { Regex("^\\s*Package \\[${Regex.escape(packageName)}\\] \\(.*\\):\\s*$").matches(it) }
        if (start < 0) return null
        val end = (start + 1 until lines.size).firstOrNull { PackageDumpQuery.endsPackageSection(lines[it]) } ?: lines.size
        val section = lines.subList(start + 1, end)
        val userAt = section.indexOfFirst { Regex("^\\s*User $userId:.*").matches(it) }
        if (userAt < 0) return null
        val userEnd = (userAt + 1 until section.size).firstOrNull { Regex("^\\s*User \\d+:").containsMatchIn(section[it]) } ?: section.size
        val hit = Regex("^\\s*" + Regex.escape(full) + ": granted=(true|false)\\b.*$")
        val values = section.subList(userAt + 1, userEnd).mapNotNull { hit.matchEntire(it)?.groupValues?.get(1) }.distinct()
        return values.singleOrNull()?.toBooleanStrict()
    }

    private fun fullName(permission: String) = if ('.' in permission) permission else "android.permission.$permission"

    /** `appops get` 输出里 [op] 的模式(`COARSE_LOCATION: allow; time=…`);读不出为 null。 */
    fun appOpMode(output: String?, op: String): String? {
        if (output.isNullOrBlank()) return null
        val hit = Regex("^\\s*" + Regex.escape(op) + ": ([a-z]+)\\b.*$", RegexOption.IGNORE_CASE)
        return output.lines().mapNotNull { hit.matchEntire(it)?.groupValues?.get(1)?.lowercase() }.distinct().singleOrNull()
    }

    /** 核对不上的那几处,写成一句给模型看的原因。 */
    fun describe(failed: List<Check>): String = failed.joinToString("; ") { c ->
        val what = when (val ch = c.change) {
            is Change.Runtime -> "${ch.permission} for ${ch.packageName} (user ${ch.userId})"
            is Change.AppOp -> "appop ${ch.op} for ${ch.packageName} (user ${ch.userId})"
        }
        "$what is ${c.actual ?: "unreadable"}, expected ${c.expected}"
    }
}
