package ai.xianhuang.agent.cap.sandbox

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermission

/**
 * 根文件系统分两层(见 docs/decisions/0054):
 *
 * - **引擎层**:[ENGINE] 列出的固定路径,归随 App 自带的运行环境所有(Alpine 系统、Python、Node 与 apk 数据库)。
 *   换版本时整条路径换成新的。
 * - **基础层**:其余一切,即用户的东西(`/root`、`/home`、`/usr/local`、`/opt`、`/srv`、`/var`、`/tmp` 等)和空的骨架目录。
 *   只在首次安装时整份解出;升级时只补上缺的,已有的一律不动。
 *
 * 升级是一个事务,进度记在 `files/sandbox/upgrade/journal.json`(先落盘再改名):
 * 准备(解到 `upgrade/new` 并校验) → 待切换(逐条路径换上,旧的挪到 `upgrade/old`) → 带过用户留在引擎路径里的文件 →
 * 写版本 → 完成(删掉 `upgrade/`)。每一步按目录里实际有什么判断做到了哪,重做无害,所以断电、被杀后从记录的那一步续做。
 * 待切换阶段出错就回滚(把 `upgrade/old` 挪回去),回滚本身也记在日志里、可续做。
 *
 * 只在拿着 [SandboxDirs.tree] 的独占许可时调用:那时沙箱里没有命令在跑,目录不会被并发改动。
 */
class RuntimeLayers internal constructor(private val dirs: SandboxDirs) {
    val staging: File get() = File(dirs.root, "upgrade")
    val fresh: File get() = File(staging, "new")
    val old: File get() = File(staging, "old")
    private val journalFile: File get() = File(staging, "journal.json")

    enum class Phase { Preparing, Pending, Carrying, Versioned, RollingBack }

    /** [oldPaths]:准备时根文件系统里有的引擎路径;[newPaths]:新运行环境里有的引擎路径。 */
    data class Journal(val phase: Phase, val from: String?, val to: String, val oldPaths: List<String>, val newPaths: List<String>)

    fun journal(): Journal? = readJournal(journalFile)

    fun write(j: Journal) {
        staging.mkdirs()
        val o = JsonObject(mapOf(
            "phase" to JsonPrimitive(j.phase.name), "from" to JsonPrimitive(j.from), "to" to JsonPrimitive(j.to),
            "oldPaths" to JsonArray(j.oldPaths.map(::JsonPrimitive)), "newPaths" to JsonArray(j.newPaths.map(::JsonPrimitive)),
        ))
        val tmp = File(journalFile.path + ".tmp")
        FileOutputStream(tmp).use { it.write(o.toString().toByteArray()); it.fd.sync() }
        Files.move(tmp.toPath(), journalFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        syncDir(staging)
    }

    /** 引擎路径里现在有的(准备时记进日志)。 */
    fun presentEngine(base: File): List<String> = ENGINE.filter { present(base, it) }

    /**
     * 待切换:每条引擎路径先把根文件系统里的挪到 `upgrade/old`,再把 `upgrade/new` 里的挪进来;最后补上基础层缺的。
     * 已挪过的不再挪(看 old/new 里还有没有),所以中途断掉再跑一遍结果相同。
     */
    fun swap(j: Journal) {
        for (p in ENGINE) {
            // 先让上一级都是真目录:`usr` 被换成链接时 File(rootfs, "usr/lib") 会跟到别处去
            realDirs(dirs.rootfs, parentOf(p))
            val live = File(dirs.rootfs, p)
            val saved = File(old, p)
            // 准备时就没有的路径不挪出去:那是这次换进来的新东西
            if (p in j.oldPaths && !exists(saved) && exists(live)) {
                realDirs(old, parentOf(p))
                move(live, saved)
            }
            val incoming = File(fresh, p)
            if (p in j.newPaths && exists(incoming)) {
                // 正常不会有:旧的已挪走。万一有(准备时没有、之后冒出来的),按句柄删掉,不跟进链接
                if (exists(live)) deleteInRootfs(p)
                move(incoming, live)
            }
        }
        mergeBase("")
        syncDir(dirs.rootfs)
    }

    /**
     * 回滚:根文件系统里的引擎路径换回 `upgrade/old` 里的;准备时没有的删掉。同样可以重做。
     * 基础层补上的空目录不撤(它们本来就该有)。
     */
    fun rollback(j: Journal) {
        for (p in ENGINE) {
            realDirs(dirs.rootfs, parentOf(p))
            val live = File(dirs.rootfs, p)
            val saved = File(old, p)
            if (p in j.oldPaths) {
                if (!exists(saved)) continue // 已换回(或还没挪出去)
                if (exists(live)) deleteInRootfs(p)
                move(saved, live)
            } else if (exists(live) && !exists(File(fresh, p))) {
                // 这次新加的路径,已换进来:删掉
                deleteInRootfs(p)
            }
        }
        syncDir(dirs.rootfs)
    }

    /**
     * 带过用户留在引擎路径里的文件:旧引擎里不归 apk 管的(旧的 `/lib/apk/db/installed` 里没有列出的)、新引擎里又没有的,
     * 挪到新引擎的同一位置。这样 `pip install --break-system-packages` 装进 `/usr/lib/python3.x/site-packages` 的包、
     * 它们放进 `/usr/bin` 的命令、自己写的 `/etc/pip.conf` 都留着;用 `apk add` 装的包归 apk 管,随旧引擎一起换掉
     * (新的 apk 数据库里也没有它们,两边一致)。新引擎里连上一级目录都没有了的(比如 Python 换了小版本)不带。
     * 旧的 apk 数据库读不到时什么都不带:分不清哪些是用户的。返回带过去的条目数。
     */
    fun carry(): Int {
        val db = File(old, "lib/apk/db/installed")
        if (!Files.isRegularFile(db.toPath(), LinkOption.NOFOLLOW_LINKS)) return 0
        val (files, dirsOwned) = apkOwned(db.readText())
        var n = 0
        fun walk(rel: String) {
            val names = File(old, rel).list()?.sorted() ?: return
            for (name in names) {
                val c = "$rel/$name"
                val src = File(old, c)
                val owned = c in files || c in dirsOwned
                val dst = File(dirs.rootfs, c)
                when {
                    // 两边都是目录:往下比(哪怕目录是用户建的,新引擎里也有同名的)
                    Files.isDirectory(src.toPath(), LinkOption.NOFOLLOW_LINKS) && Files.isDirectory(dst.toPath(), LinkOption.NOFOLLOW_LINKS) -> walk(c)
                    owned -> Unit
                    exists(dst) -> Unit // 新引擎里有同名的:新的为准
                    else -> { move(src, dst); n++ }
                }
            }
        }
        for (p in ENGINE) {
            if (present(old, p) && present(dirs.rootfs, p) &&
                Files.isDirectory(File(old, p).toPath(), LinkOption.NOFOLLOW_LINKS) &&
                Files.isDirectory(File(dirs.rootfs, p).toPath(), LinkOption.NOFOLLOW_LINKS)) walk(p)
        }
        syncDir(dirs.rootfs)
        return n
    }

    /** 删掉整个 `upgrade/`(里面的东西沙箱碰不到,但旧引擎里可能有只读目录与链接:同样按句柄删、不跟进)。 */
    fun discard() {
        dirs.gate.deleteTree(dirs.root, staging.name)
    }

    /** 基础层:`upgrade/new` 里不属于引擎的、根文件系统里没有的,挪过去;两边都是目录就往下比;其余(用户的)不动。 */
    private fun mergeBase(rel: String) {
        val names = File(fresh, rel).takeIf { Files.isDirectory(it.toPath(), LinkOption.NOFOLLOW_LINKS) }?.list()?.sorted() ?: return
        for (name in names) {
            val c = if (rel.isEmpty()) name else "$rel/$name"
            if (isEngine(c)) continue
            val src = File(fresh, c)
            val dst = File(dirs.rootfs, c)
            when {
                // 下面还有引擎路径(比如 usr):只往下比,不整个挪
                ENGINE.any { it.startsWith("$c/") } -> if (Files.isDirectory(dst.toPath(), LinkOption.NOFOLLOW_LINKS)) mergeBase(c)
                !exists(dst) -> move(src, dst)
                Files.isDirectory(src.toPath(), LinkOption.NOFOLLOW_LINKS) && Files.isDirectory(dst.toPath(), LinkOption.NOFOLLOW_LINKS) -> mergeBase(c)
                else -> Unit
            }
        }
    }

    /**
     * 让 [base] 下的 [rel] 每一级都是真目录:沙箱里的命令能把 `/usr` 换成指向宿主别处的链接,
     * 不查就会把文件挪到外面去。不是目录的(链接、文件)经关口删掉(只删链接本身)再建目录。
     */
    private fun realDirs(base: File, rel: String) {
        if (!Files.isDirectory(base.toPath(), LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(base.toPath())
        var cur = base
        for (seg in rel.split('/').filter { it.isNotEmpty() }) {
            val next = File(cur, seg)
            if (exists(next) && !Files.isDirectory(next.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                dirs.gate.deleteTree(cur, seg)
            }
            if (!exists(next)) { ownerWritable(cur); Files.createDirectory(next.toPath()) }
            cur = next
        }
    }

    private fun deleteInRootfs(rel: String) {
        val parent = parentOf(rel)
        dirs.gate.deleteTree(if (parent.isEmpty()) dirs.rootfs else File(dirs.rootfs, parent), rel.substringAfterLast('/'))
    }

    private fun move(from: File, to: File) {
        // 改名要能写两边的上一级;目录换上一级还要能写它自己(改 ..)。沙箱里的命令可能把这些改成只读(#629)
        ownerWritable(from.parentFile)
        ownerWritable(to.parentFile)
        ownerWritable(from)
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            throw IOException("cannot move ${from.relativeTo(dirs.root)} to ${to.relativeTo(dirs.root)}: $e", e)
        }
    }

    companion object {
        /**
         * 引擎层的固定路径(相对根文件系统)。彼此不嵌套;`usr/local` 不在内(用户的)。
         * 运行环境里除这些以外只能有空目录与 `/usr/local/bin/huanger` 这类安装时重写的文件(`BundledRuntimeTest` 核对)。
         */
        val ENGINE = listOf("bin", "etc", "lib", "sbin", "usr/bin", "usr/include", "usr/lib", "usr/sbin", "usr/share")

        fun isEngine(rel: String): Boolean = ENGINE.any { rel == it || rel.startsWith("$it/") }

        /** apk 数据库里列出的文件(`F:` 目录 + `R:` 文件名)与目录(`F:`)。 */
        internal fun apkOwned(installed: String): Pair<Set<String>, Set<String>> {
            val files = HashSet<String>()
            val owned = HashSet<String>()
            var dir = ""
            for (line in installed.lineSequence()) {
                when {
                    line.startsWith("F:") -> {
                        dir = line.substring(2).trim('/')
                        var d = dir
                        // 列出的目录的各级上层也算(apk 建的)
                        while (d.isNotEmpty()) { owned += d; d = parentOf(d) }
                    }
                    line.startsWith("R:") && dir.isNotEmpty() -> files += "$dir/${line.substring(2)}"
                    line.startsWith("R:") -> files += line.substring(2)
                    line.isEmpty() -> dir = ""
                }
            }
            return files to owned
        }

        fun readJournal(f: File): Journal? {
            val o = runCatching { Json.parseToJsonElement(f.readText()).jsonObject }.getOrNull() ?: return null
            val phase = o["phase"]?.jsonPrimitive?.contentOrNull?.let { n -> Phase.entries.firstOrNull { it.name == n } } ?: return null
            val to = o["to"]?.jsonPrimitive?.contentOrNull ?: return null
            fun list(k: String) = runCatching { o[k]!!.jsonArray.map { it.jsonPrimitive.content } }.getOrDefault(emptyList())
            return Journal(phase, o["from"]?.jsonPrimitive?.contentOrNull, to, list("oldPaths"), list("newPaths"))
        }

        private fun parentOf(rel: String): String = rel.substringBeforeLast('/', "")

        private fun exists(f: File) = Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)

        /** 真目录(不是链接)补上属主读写进入权限;别的不动。 */
        private fun ownerWritable(dir: File?) {
            val p = dir?.toPath() ?: return
            if (!Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) return
            val perms = Files.getPosixFilePermissions(p, LinkOption.NOFOLLOW_LINKS)
            val want = perms + listOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)
            if (want != perms) Files.setPosixFilePermissions(p, want)
        }

        /** [base] 下的 [rel] 存在(本身可以是链接),且上面每一级都是真目录。 */
        internal fun present(base: File, rel: String): Boolean {
            var cur = base
            val segs = rel.split('/').filter { it.isNotEmpty() }
            for ((i, seg) in segs.withIndex()) {
                cur = File(cur, seg)
                if (i < segs.lastIndex && !Files.isDirectory(cur.toPath(), LinkOption.NOFOLLOW_LINKS)) return false
            }
            return exists(cur)
        }

        /** 目录项改名落盘;读不开目录的系统上不做(尽力而为,日志本身已 fsync)。 */
        internal fun syncDir(dir: File) {
            runCatching { FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) } }
        }
    }
}
