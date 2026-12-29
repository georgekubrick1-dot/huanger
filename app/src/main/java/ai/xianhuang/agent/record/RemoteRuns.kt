package ai.xianhuang.agent.record

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * 云同步从同一账号别的设备拉下来的运行记录(`files/runs/<编号>/`)。
 *
 * 这些目录只是给「查看过程」看的副本:本机的运行账本(`runs-v3.json`)里没有它们,本机从不执行、续跑或重放。
 * 拉下来时在目录里放一个 [MARKER](写着来自哪台设备),这样
 * - 界面不会把「只有 task_started、没有 task_ended」的记录当成本机正在进行(见 [RunTimelineViewModel]);
 * - 原设备之后同步上来更完整的记录(有了结局)时可以覆盖这份副本;本机自己写的记录(没有标记)一律不覆盖。
 */
object RemoteRuns {
    const val MARKER = "elsewhere.json"
    private val RUN_FILE = Regex("""runs/([A-Za-z0-9_-]{1,80})/(.+)""")

    /**
     * 把归档里的一个 `runs/...` 文件写到 [filesDir] 下。本机没有这个运行目录:写入并打上来源标记;
     * 已有、且是别的设备拉来的(有标记):内容不同就换成新的(原设备的最终状态为准);本机自己的运行:不动。
     * 写了返回 true。不是 `runs/` 下的文件返回 false,由调用方照原来的规则处理。
     */
    fun write(filesDir: File, name: String, data: ByteArray, device: String?, now: Long = System.currentTimeMillis()): Boolean {
        val m = RUN_FILE.matchEntire(name) ?: return false
        val dir = File(filesDir, "runs/${m.groupValues[1]}")
        val dest = File(dir, m.groupValues[2])
        val ours = dir.isDirectory && !File(dir, MARKER).isFile
        if (ours) return false
        if (!File(dir, MARKER).isFile) {
            dir.mkdirs()
            File(dir, MARKER).writeText(buildJsonObject { put("device", device.orEmpty()); put("pulledAt", now) }.toString())
        }
        if (dest.isFile && dest.readBytes().contentEquals(data)) return false
        dest.parentFile!!.mkdirs()
        val tmp = File(dest.parentFile, "${dest.name}.sync")
        tmp.writeBytes(data)
        if (!tmp.renameTo(dest)) { dest.writeBytes(data); tmp.delete() }
        return true
    }

    /** 同 [write],内容在临时文件 [source] 里(拉取大对话时不进内存):按流比较、按流写。 */
    fun write(filesDir: File, name: String, source: File, device: String?, now: Long = System.currentTimeMillis()): Boolean {
        val m = RUN_FILE.matchEntire(name) ?: return false
        val dir = File(filesDir, "runs/${m.groupValues[1]}")
        val dest = File(dir, m.groupValues[2])
        val ours = dir.isDirectory && !File(dir, MARKER).isFile
        if (ours) return false
        if (!File(dir, MARKER).isFile) {
            dir.mkdirs()
            File(dir, MARKER).writeText(buildJsonObject { put("device", device.orEmpty()); put("pulledAt", now) }.toString())
        }
        if (dest.isFile && sameContent(dest, source)) return false
        dest.parentFile!!.mkdirs()
        val tmp = File(dest.parentFile, "${dest.name}.sync")
        source.inputStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
        return true
    }

    private fun sameContent(a: File, b: File): Boolean {
        if (a.length() != b.length()) return false
        a.inputStream().buffered().use { x -> b.inputStream().buffered().use { y ->
            // 两边都带缓冲,逐字节比(长度已相同;运行记录文件不大)
            while (true) {
                val p = x.read()
                if (p != y.read()) return false
                if (p < 0) return true
            }
        } }
    }

    /** 这次运行是从别的设备拉来的:那台设备的名字(不知道为空串);本机自己的运行为 null。 */
    fun origin(filesDir: File, runId: String): String? {
        if (!Regex("[A-Za-z0-9_-]{1,80}").matches(runId)) return null
        val f = File(filesDir, "runs/$runId/$MARKER")
        if (!f.isFile) return null
        return runCatching { ((Json.parseToJsonElement(f.readText()) as? JsonObject)?.get("device") as? JsonPrimitive)?.contentOrNull }
            .getOrNull().orEmpty()
    }
}
