package ai.xianhuang.agent.core.routebook

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 录制路书录好的草稿,按路线编号(recorded-…)落盘,App 重启、覆盖安装后结果卡片上的「去分享」还能用(0.6.11 已知问题,0.6.12 修)。
 * 草稿是原始控件树(格式类敏感信息已遮盖,去隐私在服务端),和本机运行记录一样只放在 App 私有目录里。
 * 只留最近 [KEEP_DAYS] 天、最多 [MAX] 份(和「还没分享的」只列最近 7 天一致);分享或跳过后由调用方 [remove]。
 */
class RecordedDrafts(private val dir: File, private val now: () -> Long = System::currentTimeMillis) {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, ShareDraft>()

    fun put(routeId: String, draft: ShareDraft) {
        if (!RecordedRoute.isRecorded(routeId) || !safe(routeId)) return
        cache[routeId] = draft
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "$routeId.json.tmp")
            tmp.writeText(JSON.encodeToString(Stored.serializer(), Stored.of(draft)))
            if (!tmp.renameTo(File(dir, "$routeId.json"))) tmp.delete()
            prune()
        }
    }

    fun get(routeId: String): ShareDraft? {
        if (!safe(routeId)) return null
        cache[routeId]?.let { return it }
        val f = File(dir, "$routeId.json").takeIf { it.isFile && fresh(it) } ?: return null
        return runCatching { JSON.decodeFromString(Stored.serializer(), f.readText()).toDraft() }.getOrNull()
            ?.also { cache[routeId] = it }
    }

    fun contains(routeId: String): Boolean = get(routeId) != null

    fun remove(routeId: String) {
        if (!safe(routeId)) return
        cache.remove(routeId)
        File(dir, "$routeId.json").delete()
    }

    private fun fresh(f: File) = now() - f.lastModified() <= KEEP_DAYS * DAY_MS

    private fun prune() {
        val files = dir.listFiles { f -> f.name.endsWith(".json") }?.sortedByDescending { it.lastModified() } ?: return
        files.forEachIndexed { i, f -> if (i >= MAX || !fresh(f)) { cache.remove(f.name.removeSuffix(".json")); f.delete() } }
    }

    /** 路线编号直接当文件名用:只收字母数字和 -,防止 ../ 之类。 */
    private fun safe(id: String) = id.isNotEmpty() && id.length <= 120 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    companion object {
        const val DIR = "recorded-drafts"
        const val KEEP_DAYS = 7L
        const val MAX = 30
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }

    /** 落盘的形状:ShareDraft 里不可序列化的几样(预览、判定)在这里拆成基本字段。 */
    @Serializable
    private data class Stored(
        val task: String,
        val tree: DraftTree,
        val preview: List<Pair<String, String>>,
        val achieved: Boolean, val reason: String, val judge: String, val stage: String,
        val source: String? = null,
        val app: String? = null,
        val blindOnly: Boolean = false,
    ) {
        fun toDraft() = ShareDraft(
            task, tree, preview.map { PreviewStep(it.first, it.second) },
            GoalVerdict(achieved, reason, judge, GoalJudge.Stage.entries.firstOrNull { it.wire == stage } ?: GoalJudge.Stage.Incomplete),
            source, app, blindOnly,
        )

        companion object {
            fun of(d: ShareDraft) = Stored(
                d.task, d.tree, d.preview.map { it.action to it.label },
                d.verdict.achieved, d.verdict.reason, d.verdict.judge, d.verdict.stage.wire,
                d.source, d.app, d.blindOnly,
            )
        }
    }
}
