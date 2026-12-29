package ai.xianhuang.agent.cap.sandbox

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import android.content.Context
import android.os.Build
import android.util.Log
import ai.xianhuang.agent.settings.NetProxyStore
import ai.xianhuang.agent.core.cap.sandbox.RootfsExtractor
import ai.xianhuang.agent.core.cap.sandbox.SandboxStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.DigestInputStream
import java.security.MessageDigest

/** 随安装包自带的运行环境:assets 里的 tar.xz,版本与 SHA-256 由 tools/sandbox/build-runtime.py 生成。 */
class RuntimeBundle(
    val version: String,
    val sha256: String,
    /** 解出的普通文件总字节数与条目数上限(防止坏包把空间灌满)。 */
    val maxBytes: Long,
    val maxEntries: Int,
    val open: () -> InputStream,
) {
    companion object {
        fun bundled(context: Context): RuntimeBundle = RuntimeBundle(
            BundledRuntime.VERSION, BundledRuntime.SHA256,
            BundledRuntime.FILE_BYTES + BundledRuntime.FILE_BYTES / 4 + (64L shl 20), BundledRuntime.ENTRIES + 1000,
        ) { context.assets.open(BundledRuntime.ASSET) }
    }
}

/** 通知与设置页上显示的步骤名。 */
internal val InstallStep.label: String get() = when (this) {
    InstallStep.Check -> tr(R.string.install_check)
    InstallStep.Extract -> tr(R.string.install_extract)
    InstallStep.Configure -> tr(R.string.install_configure)
    InstallStep.Skills -> tr(R.string.install_skills)
    InstallStep.Done -> tr(R.string.result_completed)
}

/**
 * 准备运行环境:检查 → 解出自带的根文件系统 → 配置 → 同步技能 → 完成。不联网。
 * 每步完成记进 [SandboxState],下次从记录那一步的下一步开始;失败时状态为 Broken(原因)并抛出。
 *
 * 解包这一步:还没有根文件系统就整份解出;已经有了(Huanger 升级、或引擎文件坏了要修)就只换引擎层,
 * 用户的东西(`/root`、`/usr/local`、自己 pip 装的包……)留着,按 [RuntimeLayers] 的事务做,
 * 断电、被杀后从日志续做,换上后验不过就换回旧的。工作区本来就在根文件系统外面,不动。
 * 用户自己 `apk add` 过的包归 apk 管,随旧引擎换掉:换上新引擎时记下它们(旧的 /etc/apk/world 比新的多出来的),
 * 在允许联网时重装;下不到索引(网络不通)就留着清单下次再试,下到了就每个包都有定论(移植 Mika #1154、#1165)。
 *
 * 参数除 [dirs]、[state]、[bundle] 外是测试用的接缝,默认值即真机行为。
 */
class RootfsInstaller(
    private val dirs: SandboxDirs,
    private val state: SandboxState,
    private val bundle: RuntimeBundle,
    private val abis: () -> List<String> = { Build.SUPPORTED_ABIS.toList() },
    private val freeBytes: () -> Long = { dirs.root.parentFile?.usableSpace ?: 0L },
    /** 跑 `libhuangerrun.so --self-test`,返回(退出码, 输出)。 */
    private val selfTest: suspend () -> Pair<Int, String> = { runSelfTest(dirs) },
    /** 宿主上这个 /proc 文件能不能读;读不到的生成替身。 */
    private val procReadable: (String) -> Boolean = ::hostCanRead,
    private val prepareDev: (File) -> Unit = { ProotDevices.prepareRootfsDev(it, dirs.gate) },
    /** 桥客户端脚本(装到 /usr/local/bin/huanger);null = 安装包里没有,安装失败。 */
    private val clientScript: () -> ByteArray? = { null },
    private val dnsServers: () -> List<String> = { emptyList() },
    private val syncSkills: suspend () -> Unit = {},
    /** 换上新引擎后在里面跑一条命令验一下;返回 null 表示好,否则是原因。 */
    private val probe: suspend () -> String? = { probeRootfs(dirs) },
    /** 测试用:事务每走完一步调一次(在这里抛异常 = 进程在这一步之后被杀)。 */
    private val afterPhase: (RuntimeLayers.Phase) -> Unit = {},
    /** 换运行环境后重装用户装过的包:在沙箱里跑 `apk <参数>`,返回(退出码, 输出);不给时不重装。 */
    private val runApk: (suspend (List<String>) -> Pair<Int, String>)? = null,
) {
    private val fresh get() = File(dirs.root, "rootfs.new")
    private val old get() = File(dirs.root, "rootfs.old")
    private val layers = RuntimeLayers(dirs)
    /** 这次换上新引擎后验不过的原因(只在本进程里,日志里只记阶段)。 */
    private var lastProblem: String? = null
    private val pendingPackages get() = state.pendingPackageRestore
    /** 有待重装的包、而且现在能联网去装。 */
    private val restoreDue get() = runApk != null && pendingPackages.isFile && state.networkAllowed

    /** 和重置、技能同步、跑命令等一切写 `files/sandbox/` 的操作经 [SandboxTree] 互斥。 */
    suspend fun install(onProgress: (InstallStep, Int) -> Unit) = dirs.tree.exclusive {
        withContext(Dispatchers.IO) {
            val upToDate = state.installedVersion == bundle.version
            if (state.completedStep() == InstallStep.Done && state.status.value is SandboxStatus.Ready && upToDate) {
                // 补装期间独占着沙箱目录:显示成「准备中」,要用沙箱的先等它,而不是就绪了却卡在锁上
                if (restoreDue) {
                    state.installing(InstallStep.Configure.label, PERCENT.getValue(InstallStep.Configure))
                    try {
                        reinstallUserPackages()
                    } finally {
                        state.cleared()
                    }
                }
                onProgress(InstallStep.Done, 100)
                return@withContext
            }
            var step = state.completedStep()?.let { done -> STEPS.getOrNull(STEPS.indexOf(done) + 1) } ?: InstallStep.Check
            // 装好的是旧版本(Huanger 升级了):从解包重来,旧的在新的解好之前照常留着
            if (state.completedStep() == InstallStep.Done && !upToDate) step = InstallStep.Check
            try {
                for (s in STEPS.drop(STEPS.indexOf(step))) {
                    onProgress(s, PERCENT.getValue(s))
                    state.installing(s.label, PERCENT.getValue(s))
                    run(s)
                    state.markStep(s, bundle.version)
                }
            } catch (e: CancellationException) {
                state.markBroken(tr(R.string.install_interrupted))
                throw e
            } catch (e: UpgradeRolledBack) {
                // 旧引擎原样换回来了,能接着用:恢复成旧版本的就绪(下次启动再试升级);原来就不能用的照样是损坏
                if (e.from != null) state.markStep(InstallStep.Done, e.from) else state.markBroken(e.message ?: "")
                throw e
            } catch (e: Exception) {
                state.markBroken(e.message ?: e.javaClass.simpleName)
                throw e
            } finally {
                state.cleared()
            }
        }
    }

    /** 删除整个 `files/sandbox/`(只读目录先改成可写,不跟随符号链接),回到未安装。 */
    suspend fun reset() = dirs.exclusiveWrite {
        state.resetting()
        try {
            // 这些目录沙箱里的命令碰得到:按句柄删,不跟进中途换成的链接
            deleteReachable(dirs.root)
            deleteReachable(dirs.tmp)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 删不掉也把状态标成「损坏」并报出原因,而不是让 App 崩掉(#629)
            state.markBroken(tr(R.string.sandbox_reset_failed, e.message ?: e.javaClass.simpleName))
        } finally {
            state.cleared()
        }
    }

    /** 删除所有对话的工作区。 */
    suspend fun clearWorkspaces() = dirs.exclusiveWrite { deleteReachable(dirs.work) }

    private suspend fun run(s: InstallStep) {
        when (s) {
            InstallStep.Check -> check()
            InstallStep.Extract -> extract()
            InstallStep.Configure -> configure()
            InstallStep.Skills -> syncSkills()
            InstallStep.Done -> deleteReachable(old)
        }
    }

    /**
     * 解包这一步。先了结上次没做完的升级(版本对得上就接着做,对不上——又换了一次安装包——就按它停在哪一步收尾或换回),
     * 再看要整份解出、只换引擎,还是什么都不用做。0.7.1 之前的安装器留下的 `rootfs.new`、`rootfs.old` 一并清掉。
     */
    private suspend fun extract() {
        deleteReachable(fresh)
        // 0.7.1 之前的安装器在「旧的挪成 rootfs.old、新的还没换上」之间被杀:旧的连同用户的东西都在 rootfs.old 里,先挪回来
        if (!Files.exists(dirs.rootfs.toPath(), LinkOption.NOFOLLOW_LINKS) && Files.isDirectory(old.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            Files.move(old.toPath(), dirs.rootfs.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
        deleteReachable(old)
        layers.journal()?.let { j ->
            if (j.to == bundle.version) return resume(j)
            settle(j)
        }
        if (!Files.exists(dirs.rootfs.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            layers.discard()
            extractAndSwap()
            state.recordEngine(bundle.version)
            return
        }
        val healthy = Files.exists(File(dirs.rootfs, "bin/sh").toPath(), LinkOption.NOFOLLOW_LINKS)
        if (state.engineVersion == bundle.version && healthy && layers.journal() == null) {
            layers.discard()
            return
        }
        val from = state.engineVersion.takeIf { healthy && state.installedVersion != null }
        val j = RuntimeLayers.Journal(RuntimeLayers.Phase.Preparing, from, bundle.version, layers.presentEngine(dirs.rootfs), emptyList())
        layers.write(j)
        resume(j)
    }

    /** 按日志从 [j] 那一步做到完成。 */
    private suspend fun resume(start: RuntimeLayers.Journal) {
        var j = start
        while (true) {
            j = when (j.phase) {
                RuntimeLayers.Phase.Preparing -> prepare(j)
                RuntimeLayers.Phase.Pending -> switchOver(j)
                RuntimeLayers.Phase.Carrying -> {
                    rememberUserPackages()
                    layers.carry()
                    state.recordEngine(j.to)
                    j.copy(phase = RuntimeLayers.Phase.Versioned).also(layers::write)
                }
                RuntimeLayers.Phase.Versioned -> {
                    layers.discard()
                    return
                }
                RuntimeLayers.Phase.RollingBack -> {
                    layers.rollback(j)
                    layers.discard()
                    throw UpgradeRolledBack(j.from, tr(R.string.install_upgrade_rolled_back, j.to), lastProblem)
                }
            }
            afterPhase(j.phase)
        }
    }

    /** 准备:新的整份解到 `upgrade/new` 并校验(出错删掉,旧的没动过)。 */
    private fun prepare(j: RuntimeLayers.Journal): RuntimeLayers.Journal {
        deleteReachable(layers.fresh)
        deleteReachable(layers.old)
        unpackVerified(layers.fresh)
        if (!Files.exists(File(layers.fresh, "bin/sh").toPath(), LinkOption.NOFOLLOW_LINKS)) {
            deleteReachable(layers.fresh)
            throw IOException(tr(R.string.install_unpack_failed, "bin/sh"))
        }
        // 重新数一遍:续做时根文件系统里有的引擎路径还是准备开始时那些(什么都还没挪)
        return j.copy(phase = RuntimeLayers.Phase.Pending, oldPaths = layers.presentEngine(dirs.rootfs),
            newPaths = layers.presentEngine(layers.fresh)).also(layers::write)
    }

    /** 待切换:换上新引擎、补上基础层缺的,再验;换的途中或验不过都换回旧的。 */
    private suspend fun switchOver(j: RuntimeLayers.Journal): RuntimeLayers.Journal {
        val problem = try {
            layers.swap(j)
            j.newPaths.firstOrNull { !RuntimeLayers.present(dirs.rootfs, it) }?.let { "/$it missing" }
                ?: probe()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
        if (problem == null) return j.copy(phase = RuntimeLayers.Phase.Carrying).also(layers::write)
        lastProblem = problem
        runCatching { android.util.Log.w("RootfsInstaller", "engine ${j.to} failed verification, rolling back: $problem") }
        return j.copy(phase = RuntimeLayers.Phase.RollingBack).also(layers::write)
    }

    /** 上次的升级是给别的版本做的:还没换的扔掉,换了一半的换回,换完了的收尾。 */
    private fun settle(j: RuntimeLayers.Journal) {
        when (j.phase) {
            RuntimeLayers.Phase.Preparing -> Unit
            RuntimeLayers.Phase.Pending, RuntimeLayers.Phase.RollingBack -> layers.rollback(j)
            RuntimeLayers.Phase.Carrying -> { rememberUserPackages(); layers.carry(); state.recordEngine(j.to) }
            RuntimeLayers.Phase.Versioned -> Unit
        }
        layers.discard()
    }

    /**
     * 整份解出(首次安装,还没有根文件系统):解到 `rootfs.new`,对得上校验才改名成 `rootfs`,对不上全删。
     * 中途被杀:下次从解包重来,残留的 `rootfs.new` 先删掉。
     */
    private fun extractAndSwap() {
        unpackVerified(fresh)
        Files.move(fresh.toPath(), dirs.rootfs.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    /** 解到 [dest],边解边算整个文件的 SHA-256;对不上(或解不开)删掉 [dest] 并抛出。 */
    private fun unpackVerified(dest: File) {
        RootfsExtractor.deleteTree(dest)
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            DigestInputStream(BufferedInputStream(bundle.open(), 1 shl 16), digest).use { raw ->
                // 解包器读完会关流;这里还要把剩下的读完算校验,所以不让它关到 raw
                val keepOpen = object : FilterInputStream(raw) { override fun close() = Unit }
                RootfsExtractor.extractTar(XZInputStream(keepOpen), dest, maxBytes = bundle.maxBytes, maxEntries = bundle.maxEntries)
                val buf = ByteArray(1 shl 16)
                while (raw.read(buf) >= 0) Unit // xz 尾部没读到的字节也要算进校验
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != bundle.sha256) throw IOException(tr(R.string.install_checksum))
        } catch (e: Exception) {
            RootfsExtractor.deleteTree(dest)
            throw IOException(tr(R.string.install_unpack_failed, e.message), e)
        }
    }

    private suspend fun check() {
        if ("arm64-v8a" !in abis()) throw IOException(tr(R.string.install_unsupported))
        val free = freeBytes()
        // 升级时新旧两份同时在盘上
        val need = 2 * bundle.maxBytes
        if (free < need) throw IOException(tr(R.string.install_no_space, need shr 20, free / (1 shl 20)))
        val (code, out) = selfTest()
        val lines = out.lines().map { it.trim() }
        if (code != 0 || lines.firstOrNull() != "huangerrun ok") {
            throw IOException(tr(R.string.install_cannot_start, lines.lastOrNull { it.isNotEmpty() } ?: tr(R.string.install_exit_code, code)))
        }
        // 断网过滤器不可用不挡安装:联网关着时命令会被拒绝,这里只记下原因给设置页
        state.recordIsolation(lines.firstOrNull { it.startsWith("seccomp unavailable") }?.removePrefix("seccomp unavailable:")?.trim())
    }

    private suspend fun configure() {
        writeInRootfs("etc/hosts", "127.0.0.1 localhost\n::1 localhost\n")
        writeInRootfs("etc/resolv.conf", dnsServers().ifEmpty { FALLBACK_DNS }.joinToString("") { "nameserver $it\n" })
        val client = clientScript() ?: throw IOException(tr(R.string.install_no_client))
        writeInRootfs("usr/local/bin/huanger", client, executable = true)
        prepareDev(dirs.rootfs)
        writeProcStandIns()
        reinstallUserPackages()
    }

    /**
     * 新引擎已换上、旧的还在 `upgrade/old`:旧的 /etc/apk/world 比新的多出来的条目记进待重装清单。
     * 和上次没重装完的合在一起;这一步续做时再记一遍也一样(去重)。
     */
    private fun rememberUserPackages() {
        val extra = userPackages(readWorld(layers.old), readWorld(dirs.rootfs))
        val pending = (readPending() + extra).distinct()
        if (pending.isNotEmpty()) pendingPackages.writeText(pending.joinToString("\n", postfix = "\n"))
    }

    /** 重装待重装清单里的包;网络不通(或中途出错)时清单留着下次再试,否则这次之后删掉清单。失败不挡安装。 */
    private suspend fun reinstallUserPackages() {
        val apk = runApk?.takeIf { restoreDue } ?: return
        try {
            val packages = readPending()
            if (packages.isNotEmpty() && !restore(apk, packages)) return
            Files.deleteIfExists(pendingPackages.toPath())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            warn("reinstalling user packages failed", e)
        }
    }

    /**
     * 先下索引:下不到算网络不通,返回 false(整份留着)。下到了,每个包这次都有定论:先一起装(`apk add` 全有或全无),
     * 不行再逐个装,逐个也装不上的(新版 Alpine 里没有了、改名了、冲突等)记日志放弃,不让一个坏包拖住其他包、也不无限重试。
     */
    private suspend fun restore(apk: suspend (List<String>) -> Pair<Int, String>, packages: List<String>): Boolean {
        val (updated, updateOut) = apk(listOf("update", "-q"))
        if (updated != 0) {
            warn("package index unreachable ($updated), keeping $packages for later: ${updateOut.takeLast(2000)}")
            return false
        }
        val (code, out) = apk(listOf("add", "-q") + packages)
        if (code == 0) return true
        if (packages.size == 1) {
            warn("dropping user package $packages ($code): ${out.takeLast(2000)}")
            return true
        }
        for (p in packages) {
            val (c, o) = apk(listOf("add", "-q", p))
            if (c != 0) warn("dropping user package $p ($c): ${o.takeLast(2000)}")
        }
        return true
    }

    /** 记日志;单元测试里 android.util.Log 不可用,不让它挡安装。 */
    private fun warn(msg: String, e: Throwable? = null) {
        runCatching { if (e == null) Log.w(TAG, msg) else Log.w(TAG, msg, e) }
    }

    private fun readPending(): List<String> = if (pendingPackages.isFile) worldEntries(pendingPackages.readText()) else emptyList()

    /** 根文件系统里的 /etc/apk/world(经关口读,不跟进链接);没有或读不了为空。 */
    private fun readWorld(rootfs: File): List<String> =
        runCatching { dirs.gate.openRead(rootfs, "etc/apk/world").use { String(it.input().readBytes(), Charsets.UTF_8) } }
            .map(::worldEntries).getOrDefault(emptyList())

    /** 根文件系统里的文件:经关口在同一目录写好新的再整份换上;原来那一项是链接(哪怕悬空)、硬链接都只是被换掉。 */
    private fun writeInRootfs(rel: String, text: String) = writeInRootfs(rel, text.toByteArray(), executable = false)

    private fun writeInRootfs(rel: String, bytes: ByteArray, executable: Boolean) {
        try {
            dirs.gate.replace(dirs.rootfs, rel, bytes, mode = if (executable) 493 /* 0755 */ else 420 /* 0644 */)
        } catch (e: ai.xianhuang.agent.core.workspace.SandboxError) {
            throw IOException("$rel cannot be written in the rootfs (${e.code})")
        }
    }

    /** 删掉 [dir] 整棵树(它的上一层是 Huanger 自己的目录);经关口按句柄逐层走。 */
    private fun deleteReachable(dir: File) {
        val parent = dir.parentFile ?: return
        dirs.gate.deleteTree(parent, dir.name)
    }

    /** 安卓不让普通 App 读的 /proc 文件,生成格式正确的静态替身,运行时绑过去。 */
    private fun writeProcStandIns() {
        RootfsExtractor.deleteTree(dirs.procStandIns)
        dirs.procStandIns.mkdirs()
        for ((name, content) in procStandInContents()) {
            if (!procReadable("/proc/$name")) File(dirs.procStandIns, name).writeText(content)
        }
    }

    companion object {
        private const val TAG = "RootfsInstaller"
        /** 每次 `apk` 的时限:下索引、下包。 */
        private const val RESTORE_TIMEOUT_SEC = 600

        /** world 文件里的条目(空白分隔,可带版本约束,如 `foo>=1.2`)。 */
        internal fun worldEntries(text: String): List<String> = text.split(Regex("\\s+")).filter { it.isNotEmpty() }

        /** 用户自己装过、新运行环境没自带的包:旧 world 比新 world 多出来的条目,按旧的顺序。 */
        internal fun userPackages(oldWorld: List<String>, newWorld: List<String>): List<String> {
            val bundled = newWorld.toSet()
            return oldWorld.filter { it !in bundled }.distinct()
        }

        private val STEPS = InstallStep.entries.toList()
        private val PERCENT = mapOf(
            InstallStep.Check to 0, InstallStep.Extract to 5, InstallStep.Configure to 90, InstallStep.Skills to 95, InstallStep.Done to 100,
        )

        /** 真机用的安装器:自带的运行环境、assets 里的桥客户端、当前网络的 DNS。 */
        fun create(context: Context): RootfsInstaller {
            val app = context.applicationContext
            val dirs = SandboxDirs(app)
            return RootfsInstaller(
                dirs, SandboxState.get(app), RuntimeBundle.bundled(app),
                clientScript = { runCatching { app.assets.open("sandbox/huanger").use { it.readBytes() } }.getOrNull() },
                dnsServers = { AndroidSandbox.dns(app) },
                syncSkills = { SkillsSync.sync(dirs) },
                runApk = { args ->
                    val network = SandboxState.get(app).networkAllowed
                    launchApk(dirs, network, if (network) NetProxyStore.get(app).get() else "", args)
                },
            )
        }

        /** 在(已换上、已配置好的)沙箱里跑 `apk <args>`;参数直接作为 argv 传,不拼进命令。 */
        private suspend fun launchApk(dirs: SandboxDirs, network: Boolean, proxy: String, args: List<String>): Pair<Int, String> {
            val ws = File(dirs.tmp, "apk-restore")
            dirs.ensureBindSources(ws)
            val cmd = ProcRunner.argv(
                dirs, ws, "", RESTORE_TIMEOUT_SEC, network, dirs.procStandIns.list()?.sorted().orEmpty(),
                listOf("/bin/sh", "-c", "exec apk \"\$@\"", "sh") + args,
            )
            val o = AndroidSandbox.launch(cmd, ProcRunner.env(dirs, null, null, "apk-restore", proxy), RESTORE_TIMEOUT_SEC * 1000L + 10_000)
            return o.exitCode to String(o.output, Charsets.UTF_8)
        }

        /** 在换上的根文件系统里跑一条 shell 命令(联网参数开着:验的是引擎,不靠断网过滤器,也不真去联网)。 */
        private suspend fun probeRootfs(dirs: SandboxDirs): String? {
            val ws = File(dirs.root, "upgrade/probe")
            dirs.ensureBindSources(ws)
            val marker = "huanger-engine-ok"
            val standIns = dirs.procStandIns.list()?.sorted().orEmpty()
            val cmd = ProcRunner.argv(dirs, ws, "", 60, true, standIns, listOf("/bin/sh", "-c", "echo $marker"))
            val o = AndroidSandbox.launch(cmd, ProcRunner.env(dirs, null, null, "upgrade-probe"), 70_000)
            val out = String(o.output, Charsets.UTF_8)
            return if (o.exitCode == 0 && out.lines().any { it.trim() == marker }) null
            else "exit ${o.exitCode}: ${out.lines().lastOrNull { it.isNotBlank() }?.take(200).orEmpty()}"
        }

        private fun hostCanRead(path: String): Boolean = runCatching { File(path).inputStream().use { it.read() }; true }.getOrDefault(false)

        private suspend fun runSelfTest(dirs: SandboxDirs): Pair<Int, String> {
            val o = AndroidSandbox.launch(listOf(dirs.lib("libhuangerrun.so").path, "--self-test"), emptyMap(), 15_000)
            return o.exitCode to String(o.output, Charsets.UTF_8)
        }

        private fun procStandInContents(): Map<String, String> {
            val cpus = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            val bootSec = System.currentTimeMillis() / 1000
            return linkedMapOf(
                "stat" to buildString {
                    append("cpu  0 0 0 0 0 0 0 0 0 0\n")
                    for (i in 0 until cpus) append("cpu$i 0 0 0 0 0 0 0 0 0 0\n")
                    append("intr 0\nctxt 0\nbtime $bootSec\nprocesses 1\nprocs_running 1\nprocs_blocked 0\nsoftirq 0 0 0 0 0 0 0 0 0 0 0\n")
                },
                "loadavg" to "0.00 0.00 0.00 1/1 1\n",
                "uptime" to "1.00 1.00\n",
                "version" to "Linux version ${System.getProperty("os.version") ?: "0"} (huanger@sandbox) #1 SMP PREEMPT\n",
                "vmstat" to "nr_free_pages 0\nnr_inactive_anon 0\nnr_active_anon 0\nnr_inactive_file 0\nnr_active_file 0\npgpgin 0\npgpgout 0\npswpin 0\npswpout 0\n",
            )
        }
    }
}

/** 新引擎验不过,旧的已原样换回;[from] 是换回来的版本(没有可换回的为 null)。 */
internal class UpgradeRolledBack(val from: String?, message: String, val reason: String? = null) : IOException(message)
