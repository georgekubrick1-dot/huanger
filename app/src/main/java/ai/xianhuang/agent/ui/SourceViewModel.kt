package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.record.RunStore
import java.io.File

data class SourceEntry(
    val step: Int,
    val place: String?,
    val title: String?,
    val text: String?,
    val screenshots: List<Int>,
    /** 认得出的工具结果换成的人话摘要;null 时界面退回折叠的原文。 */
    val digest: List<DigestLine>? = null,
    /** 读到这条的时刻(运行记录里的毫秒时间戳);旧记录没有时为 null。 */
    val readAtMs: Long? = null,
)

data class SourceUi(val legacyText: String?, val entries: List<SourceEntry>)

/** 从已保存的运行记录还原回答来源；旧记录没有 Sources 时保留最后一组截图。 */
class SourceViewModel(
    private val store: RunStore,
    private val runId: String?,
    private val legacyText: String?,
    private val appLabel: (String) -> String = { it },
) {
    fun load(): SourceUi {
        val events = runId?.let(store::events).orEmpty()
        val observations = events.filterIsInstance<RunEvent.Observed>().associateBy { it.id }
        val sources = events.filterIsInstance<RunEvent.Sources>().lastOrNull()?.items.orEmpty()
        val entries = if (sources.isNotEmpty()) oneCardPerRead(sources, observations).map { source ->
            val observed = observations[source.obsId]
            SourceEntry(
                step = source.step,
                place = source.place?.let { evidencePlace(it, appLabel) },
                title = source.title ?: observed?.title,
                text = observed?.text?.takeIf(String::isNotBlank),
                screenshots = source.mediaIds.distinct(),
                digest = SourceDigest.of(observed?.source ?: source.source, observed?.text),
                readAtMs = observed?.atMs?.takeIf { it > 0 },
            )
        } else {
            val last = events.filterIsInstance<RunEvent.Media>().groupBy { it.step }.maxByOrNull { it.key }
            last?.let { (step, shots) ->
                listOf(SourceEntry(step, shots.lastOrNull { it.place != null }?.place?.let { evidencePlace(it, appLabel) },
                    null, null, shots.map { it.mediaId }.distinct()))
            }.orEmpty()
        }
        return SourceUi(legacyText, entries)
    }

    fun screen(id: Int): File? = runId?.let { store.screen(it, id) }
}

/**
 * 同一步读同一处东西只留一张卡片(0.6.14 S8):读网页一次调用记两条观察,一条正文(有网址、标题),一条网址和标题的事实(没有地方),
 * 来源页原来各出一张。同一步里、同一能力已经有带地方的那条时,没有地方、没有标题的那条不单列。
 */
internal fun oneCardPerRead(
    sources: List<ai.xianhuang.agent.core.verify.AnswerSource>, observations: Map<Int, RunEvent.Observed>,
): List<ai.xianhuang.agent.core.verify.AnswerSource> {
    fun origin(s: ai.xianhuang.agent.core.verify.AnswerSource) = observations[s.obsId]?.source ?: s.source
    fun placed(s: ai.xianhuang.agent.core.verify.AnswerSource) = s.place != null || s.title != null || observations[s.obsId]?.title != null
    val withPlace = sources.filter(::placed).map { it.step to origin(it) }.toSet()
    return sources.filter { placed(it) || (it.step to origin(it)) !in withPlace }
}

private fun evidencePlace(place: String, appLabel: (String) -> String): String = when {
    place.startsWith("网站 ") -> place.removePrefix("网站 ")
    place.startsWith("http://") || place.startsWith("https://") -> runCatching { java.net.URI(place).host }.getOrNull() ?: place
    ai.xianhuang.agent.core.tool.PACKAGE_NAME_RE.matches(place) -> appLabel(place)
    else -> place
}
