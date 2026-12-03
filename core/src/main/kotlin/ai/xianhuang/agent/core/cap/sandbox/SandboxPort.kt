package ai.xianhuang.agent.core.cap.sandbox

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import ai.xianhuang.agent.core.knowledge.ScriptEntry
import ai.xianhuang.agent.core.workspace.SandboxError
import ai.xianhuang.agent.core.workspace.WorkspaceFileGate
import ai.xianhuang.agent.core.workspace.SandboxTree
import kotlinx.serialization.json.JsonObject

/** 沙箱命令请求手机工具时,交回本任务的动作执行入口。 */
fun interface PhoneCommandHandler {
    suspend fun call(tool: String, args: JsonObject): JsonObject
}

sealed interface SandboxStatus {
    data class Unsupported(val reason: String) : SandboxStatus
    data object NotInstalled : SandboxStatus
    data class Installing(val percent: Int, val step: String) : SandboxStatus
    data class Ready(val network: Boolean) : SandboxStatus
    data class Broken(val reason: String) : SandboxStatus
}

/** Agent 接触 Linux 沙箱的唯一入口;路径都是沙箱里的路径([SandboxPaths])。 */
interface SandboxPort {
    /** 沙箱目录的树锁:往工作区写的都在它的许可里写。 */
    val tree: SandboxTree

    fun status(): SandboxStatus

    /** 用户是否允许沙箱联网(运行环境还没准备好时也知道);默认按就绪状态里的。 */
    fun networkAllowed(): Boolean = (status() as? SandboxStatus.Ready)?.network == true

    /** [cwd]:`/workspace` 下的相对路径,null 为 `/workspace` 本身。 */
    suspend fun run(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long, onProgress: (String) -> Unit): CommandResult

    /**
     * 启动一条长驻命令(stdio MCP server),stdin/stdout/stderr 直接接到进程。默认不支持;
     * 实现必须把进程关在沙箱里,不能让它拿到 App 私有目录。
     */
    suspend fun openProcess(workspace: String, argv: List<String>, cwd: String? = null): SandboxProcess =
        throw SandboxError("sandbox_stdio_unsupported", "This device cannot run stdio MCP servers.", recoverable = true)

    /** Fixed offline authority at actual stdio launch; never fall back to mutable network preference. */
    suspend fun openOfflineProcess(workspace: String, argv: List<String>, cwd: String? = null): SandboxProcess =
        throw SandboxError("sandbox_offline_contract_unavailable", "This sandbox cannot guarantee offline stdio execution.", recoverable = true)

    /** 当前任务提供手机工具入口时，命令可通过桥接调用；旧实现仍可只实现 [run]。 */
    suspend fun runWithPhone(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long,
        onProgress: (String) -> Unit, phone: PhoneCommandHandler?): CommandResult =
        run(workspace, argv, cwd, timeoutMs, onProgress)

    /** Enforced offline execution, independent of mutable user network preferences. No fallback to runWithPhone. */
    suspend fun runOfflineWithPhone(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long,
        onProgress: (String) -> Unit, phone: PhoneCommandHandler?): CommandResult =
        throw SandboxError("sandbox_offline_contract_unavailable", "This sandbox cannot guarantee offline execution.", recoverable = true)

    /** 沙箱路径对应的宿主文件;越界(含符号链接指到外面)或 [forWrite] 时不在工作区下,返回 null。只用来判断,读写走 [files]。 */
    fun hostPath(workspace: String, sandboxPath: String, forWrite: Boolean): File?

    /** 宿主侧读写沙箱目录里的文件都过这一道:打开一次、在句柄上核实、再在这个句柄上读写。 */
    val files: WorkspaceFileGate

    /** 规范化后的沙箱路径 → (宿主根目录, 根下相对路径),交给 [files];技能目录只读,越界为 null。工作区目录不存在时建上。 */
    fun hostRoot(workspace: String, normalized: String, forWrite: Boolean): Pair<File, String>?

    /** 存到手机的「下载/Huanger」,返回 "Download/Huanger/<名字>"。 */
    suspend fun share(file: File, name: String): String

    fun freeBytes(): Long
    fun workspaceBytes(workspace: String): Long

    /**
     * 存完整输出到 /workspace/.huanger/out-<n>.txt,返回沙箱路径。经 [files] 新建(.huanger 被换成链接等时抛异常,不写任何东西)。
     */
    fun saveOutput(workspace: String, text: String): String

    /** [skillPath]:`/opt/huanger/skills` 下的技能目录(相对路径);读随 App 打包的那份清单,没有为空。 */
    fun scriptManifest(skillPath: String): List<ScriptEntry>

    /**
     * 运行环境还没准备好(首次启动解包中、或还没开始)时:开始准备并等它,最多 [timeoutMs];返回等完后的状态。
     * 不支持的设备、准备失败时尽快返回。默认实现不等。
     */
    suspend fun awaitReady(timeoutMs: Long): SandboxStatus = status()

    /** 把 `/opt/huanger/skills` 核对成随 App 打包的那份:多出、缺少、改过的都重新同步。失败只记下,不抛。 */
    suspend fun prepare() {}

    /** [skillPath] 下的 [file] 与打包的那份逐字节相同;不同就重新同步一次再核,仍不同为 false。 */
    suspend fun verifyScript(skillPath: String, file: String): Boolean = true
}

/** [SandboxPort.openProcess] 返回的长驻进程;关闭时整棵进程树结束。 */
interface SandboxProcess : Closeable {
    val stdin: OutputStream
    val stdout: InputStream
    val stderr: InputStream
}

/**
 * 按此刻的联网设置启动一条命令(每次执行都重新读 [SandboxPort.networkAllowed],设置改了下一条命令就生效):
 * 开着走联网入口 [SandboxPort.runWithPhone];关着走强制断网入口 [SandboxPort.runOfflineWithPhone],不退回联网入口。
 * 见 docs/decisions/0026-沙箱联网开关打开后完全放开.md。
 */
suspend fun SandboxPort.runPerPreference(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long,
    onProgress: (String) -> Unit, phone: PhoneCommandHandler?): CommandResult =
    if (networkAllowed()) runWithPhone(workspace, argv, cwd, timeoutMs, onProgress, phone)
    else runOfflineWithPhone(workspace, argv, cwd, timeoutMs, onProgress, phone)

/** stdio MCP server 同 [runPerPreference]:开着走 [SandboxPort.openProcess],关着走 [SandboxPort.openOfflineProcess]。 */
suspend fun SandboxPort.openPerPreference(workspace: String, argv: List<String>, cwd: String? = null): SandboxProcess =
    if (networkAllowed()) openProcess(workspace, argv, cwd) else openOfflineProcess(workspace, argv, cwd)
