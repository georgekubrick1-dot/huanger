package ai.xianhuang.agent.core.cap.sandbox

import java.io.File
import java.nio.file.Files
import ai.xianhuang.agent.core.workspace.NioFdSys
import ai.xianhuang.agent.core.workspace.SandboxPaths
import ai.xianhuang.agent.core.knowledge.ScriptEntry
import ai.xianhuang.agent.core.workspace.WorkspaceFileGate
import ai.xianhuang.agent.core.workspace.SandboxTree

/** 宿主目录放在临时目录里的沙箱;命令不真跑,按 [next] 回结果并记下收到的参数。 */
class FakeSandbox(var status: SandboxStatus = SandboxStatus.Ready(network = false)) : SandboxPort {
    class Run(val workspace: String, val argv: List<String>, val cwd: String?, val timeoutMs: Long)

    override val tree = SandboxTree()
    val root: File = Files.createTempDirectory("fake-sandbox").toFile()
    val skillsDir = File(root, "skills").apply { mkdirs() }
    val runs = mutableListOf<Run>()
    var phoneHandler: PhoneCommandHandler? = null
    val shared = mutableListOf<Pair<File, String>>()
    var next: (Run) -> CommandResult = { CommandResult(0, false, false, 10, "", 0, false) }
    var free: Long = 10L shl 30
    var used: Long = 0
    val manifests = mutableMapOf<String, List<ScriptEntry>>()
    private var outputs = 0

    fun workspaceDir(ws: String) = File(root, "work/$ws").apply { mkdirs() }

    override fun status() = status

    /** awaitReady 之后的状态(模拟后台准备好了或失败了);null = 不变。 */
    var afterWait: SandboxStatus? = null
    var waits = 0

    override suspend fun awaitReady(timeoutMs: Long): SandboxStatus {
        waits++
        afterWait?.let { status = it }
        return status
    }

    override suspend fun run(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long, onProgress: (String) -> Unit): CommandResult {
        val r = Run(workspace, argv, cwd, timeoutMs)
        runs += r
        return next(r)
    }

    /** 走联网入口([runWithPhone])的次数;它按真实实现的样子把结果标成此刻的联网状态。 */
    var onlineRuns = 0
    override suspend fun runWithPhone(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long,
        onProgress: (String) -> Unit, phone: PhoneCommandHandler?): CommandResult {
        onlineRuns++
        phoneHandler = phone
        return run(workspace, argv, cwd, timeoutMs, onProgress).copy(network = networkAllowed())
    }

    var offlineRuns = 0
    override suspend fun runOfflineWithPhone(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long,
        onProgress: (String) -> Unit, phone: PhoneCommandHandler?): CommandResult {
        offlineRuns++
        phoneHandler = phone
        return run(workspace, argv, cwd, timeoutMs, onProgress).also {
            check(!it.network) { "Fake offline launch returned a network-enabled result" }
        }
    }

    override fun hostPath(workspace: String, sandboxPath: String, forWrite: Boolean): File? {
        val p = SandboxPaths.normalize(sandboxPath) ?: return null
        return when {
            SandboxPaths.isWritable(p) -> SandboxPaths.resolveHost(workspaceDir(workspace), p.removePrefix(SandboxPaths.WORKSPACE).trimStart('/'))
            forWrite -> null
            else -> SandboxPaths.resolveHost(skillsDir, p.removePrefix(SandboxPaths.SKILLS).trimStart('/'))
        }
    }

    override val files = WorkspaceFileGate(NioFdSys)

    override fun hostRoot(workspace: String, normalized: String, forWrite: Boolean): Pair<File, String>? = when {
        SandboxPaths.isWritable(normalized) -> workspaceDir(workspace) to normalized.removePrefix(SandboxPaths.WORKSPACE).trimStart('/')
        forWrite -> null
        else -> skillsDir to normalized.removePrefix(SandboxPaths.SKILLS).trimStart('/')
    }

    override suspend fun share(file: File, name: String): String { shared += file to name; return "Download/Huanger/$name" }
    override fun freeBytes() = free
    override fun workspaceBytes(workspace: String) = used

    override fun saveOutput(workspace: String, text: String): String {
        val rel = ".huanger/out-${++outputs}.txt"
        val f = SandboxPaths.resolveHost(workspaceDir(workspace), rel) ?: throw java.io.IOException("$rel escapes the workspace")
        f.parentFile.mkdirs()
        f.writeText(text)
        return "${SandboxPaths.WORKSPACE}/.huanger/out-$outputs.txt"
    }

    override fun scriptManifest(skillPath: String): List<ScriptEntry> = manifests[skillPath].orEmpty()

    var prepares = 0
    /** 与打包的那份不一致(且恢复不了)的脚本:"<技能>/<文件>"。 */
    val tampered = mutableSetOf<String>()
    override suspend fun prepare() { prepares++ }
    override suspend fun verifyScript(skillPath: String, file: String) = "$skillPath/$file" !in tampered
}
