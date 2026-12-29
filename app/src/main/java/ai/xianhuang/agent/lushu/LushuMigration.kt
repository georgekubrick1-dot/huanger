package ai.xianhuang.agent.lushu

import java.io.File

/**
 * 0.7.2.12 路书改名 lushu、做法改名 playway 的本机数据一次迁移(不做兼容,旧名读不到就当没有)。
 *
 * 在文件层面做,不经 SharedPreferences:必须在任何一份相关 prefs 被读进内存之前跑(`HuangerApp.continueCreate` 第一步),
 * 也在按账号封存的解开之后跑——老版本封存的包里是旧文件名,解开后会再出现,所以每次启动都查一遍(只查几个路径,没活时不写盘),
 * 不靠「做过一次」的标记。新旧并存时一律以新的为准,旧的删掉。
 *
 * - prefs 文件:routebook-consent / -prefs / -ask / -level / -level-v2 → lushu-*。
 * - 授权版本号:lushu-consent 里的 route-v1 / route-v3 → lushu-v1 / lushu-v3(内测用户视为已同意新版本,不重新授权)。
 * - 提速开关:feature_flags 里存的 routeHint / routeAuto(本机值、手动名单、服务端下发表)→ playwayHint / playwayAuto。
 * - 勋章庆祝记录:membership 里的 ROUTE_PIONEER → LUSHU_PIONEER(不重复弹已经弹过的升级)。
 * - 目录:files/routebook → files/lushu,files/routes → files/playways;改名失败退回逐个复制、再删旧的。
 * - RN 列表缓存 routebook-*.json 直接删,下次重新拉取。
 */
object LushuMigration {
    data class Report(val moved: List<String>, val rewritten: List<String>, val deleted: List<String>) {
        val changed: Boolean get() = moved.isNotEmpty() || rewritten.isNotEmpty() || deleted.isNotEmpty()
    }

    val PREFS: List<Pair<String, String>> = listOf(
        "routebook-consent" to "lushu-consent",
        "routebook-prefs" to "lushu-prefs",
        "routebook-ask" to "lushu-ask",
        "routebook-level" to "lushu-level",
        "routebook-level-v2" to "lushu-level-v2",
    )
    val DIRS: List<Pair<String, String>> = listOf("files/routebook" to "files/lushu", "files/routes" to "files/playways")

    /** 文件内容里要改的字样(按 prefs 文件分);都是完整 token,不会碰到出行路线的名字。 */
    private val REWRITES: Map<String, List<Pair<Regex, String>>> = mapOf(
        "lushu-consent" to listOf(Regex(">route-v([0-9]+)<") to ">lushu-v$1<"),
        "feature_flags" to listOf(Regex("\\brouteHint\\b") to "playwayHint", Regex("\\brouteAuto\\b") to "playwayAuto"),
        "membership" to listOf(Regex("\\bROUTE_PIONEER\\b") to "LUSHU_PIONEER"),
    )

    /** [dataDir] 即 applicationInfo.dataDir,[cacheDir] 即 Context.cacheDir。[rename] 只为单测注入失败。 */
    fun run(dataDir: File, cacheDir: File, rename: (File, File) -> Boolean = { a, b -> a.renameTo(b) }): Report {
        val moved = ArrayList<String>()
        val rewritten = ArrayList<String>()
        val deleted = ArrayList<String>()
        val prefsDir = File(dataDir, "shared_prefs")
        for ((old, new) in PREFS) {
            val from = File(prefsDir, "$old.xml")
            File(prefsDir, "$old.xml.bak").let { if (it.exists() && it.delete()) deleted += relative(dataDir, it) }
            if (!from.isFile) continue
            val to = File(prefsDir, "$new.xml")
            if (to.exists()) {
                from.delete(); deleted += relative(dataDir, from)
            } else {
                moveFile(from, to, rename); moved += relative(dataDir, from)
            }
        }
        for ((name, rules) in REWRITES) {
            val f = File(prefsDir, "$name.xml")
            if (!f.isFile) continue
            val text = f.readText()
            val next = rules.fold(text) { t, (rx, to) -> rx.replace(t, to) }
            if (next != text) {
                val tmp = File(prefsDir, "$name.xml.lushu-tmp")
                tmp.writeText(next)
                if (!rename(tmp, f)) { f.writeText(next); tmp.delete() }
                rewritten += relative(dataDir, f)
            }
        }
        for ((old, new) in DIRS) {
            val from = File(dataDir, old)
            if (!from.exists()) continue
            moveTree(from, File(dataDir, new), rename)
            moved += old
        }
        File(cacheDir, "rn-cache").listFiles()?.forEach { acct ->
            acct.listFiles()?.filter { it.name.startsWith("routebook-") }?.forEach { if (it.delete()) deleted += relative(cacheDir, it) }
        }
        return Report(moved, rewritten, deleted)
    }

    private fun relative(root: File, f: File) = f.relativeTo(root).path

    private fun moveFile(from: File, to: File, rename: (File, File) -> Boolean) {
        to.parentFile?.mkdirs()
        if (rename(from, to)) return
        from.copyTo(to, overwrite = false)
        check(to.length() == from.length()) { "copy ${from.name} incomplete" }
        from.delete()
    }

    /** 目标不存在就整体改名;存在就逐个合并,冲突留新的;最后删旧目录。 */
    private fun moveTree(from: File, to: File, rename: (File, File) -> Boolean) {
        if (!to.exists()) {
            to.parentFile?.mkdirs()
            if (rename(from, to)) return
        }
        if (from.isFile) {
            if (!to.exists()) moveFile(from, to, rename) else from.delete()
            return
        }
        to.mkdirs()
        from.listFiles()?.forEach { moveTree(it, File(to, it.name), rename) }
        from.deleteRecursively()
    }
}
