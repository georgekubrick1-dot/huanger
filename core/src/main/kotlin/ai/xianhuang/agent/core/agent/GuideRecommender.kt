package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.takeWhole
import ai.xianhuang.agent.core.tool.StatusRead

import ai.xianhuang.agent.core.agenda.AgendaOnly
import ai.xianhuang.agent.core.knowledge.KNOWLEDGE_KINDS
import ai.xianhuang.agent.core.knowledge.KnowledgeIndex
import ai.xianhuang.agent.core.knowledge.PERSONAL_KIND
import ai.xianhuang.agent.core.knowledge.RECOMMEND_MIN_SCORE
import ai.xianhuang.agent.core.knowledge.SKILL_KINDS
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.knowledge.GuideInfo
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import ai.xianhuang.agent.core.tool.Verb

internal const val SKILL_INDEX_HEADER = "All skills you have, one line each (when one fits this task, read its full text with skill_read before acting on it):"
internal const val KNOWLEDGE_INDEX_HEADER = "App and website knowledge you can refer to (read the full text with knowledge_read when needed):"
private const val RECOMMEND_COUNT = 3

/**
 * 任务开始时的索引(开局上下文里写一次,中途不改):
 * App/站点知识按任务文字检索,沿用原来的取法(与技能一起取前 3 条,只留知识);
 * 技能不挑,全部列出——内置在前、个人技能在后,各按名字排,每份一行(id、显示名、描述),
 * 用不用、用哪份由模型按描述判断,要用时自己用 skill_read 读全文。
 */
internal object GuideRecommender {
    fun id(info: GuideInfo) = "${info.kind}:${info.name}"
    fun line(info: GuideInfo) = "- ${id(info)}(${info.display}):${info.description.takeWhole(DESCRIPTION_MAX)}"

    /** 一行描述最多这么多字;个人技能最多列这么多份(和这次任务相关的优先),其余由 skill_search 找。 */
    const val DESCRIPTION_MAX = 120
    const val MAX_PERSONAL = 20

    /** 知识与技能各列在自己的标题下;两样都没有为 null。个人技能只有在用和试用的(见 [GuideCatalog.items])。 */
    fun index(catalog: GuideCatalog, task: String, loaded: Set<String> = emptySet()): String? {
        val knowledge = catalog.find(task, limit = RECOMMEND_COUNT, minScore = RECOMMEND_MIN_SCORE).filter { it.kind in KNOWLEDGE_KINDS }
        val all = catalog.items.filter { it.kind in SKILL_KINDS }
        // 场景技能和通用能力不逐条列(太多):已加载的不再列,其余场景技能按领域并成几行,要用时 skill_read
        val builtin = all.filter { it.kind == KnowledgeIndex.SKILL && it.level == null }.sortedBy { it.name }
        val scenarioLines = all.filter { it.kind == KnowledgeIndex.SKILL && it.scenario && it.name !in loaded }
            .groupBy { it.area.orEmpty() }.toSortedMap()
            .map { (d, list) -> "  [$d] " + list.sortedBy { it.name }.joinToString(", ") { "skill:${it.name}(${it.display})" } }
        val personal = all.filter { it.kind != KnowledgeIndex.SKILL }
        // 个人技能多了以后索引会随之涨:先放和这次任务相关的,再按名字补满上限
        val relevant = if (personal.size > MAX_PERSONAL) catalog.find(task, limit = MAX_PERSONAL, among = personal.map { it.kind }.toSet())
            .map { it.name }.toSet() else emptySet()
        val kept = personal.sortedWith(compareBy({ it.name !in relevant }, { it.name })).take(MAX_PERSONAL).sortedBy { it.name }
        val more = personal.size - kept.size
        val skills = builtin + kept
        return listOf(KNOWLEDGE_INDEX_HEADER to knowledge, SKILL_INDEX_HEADER to skills).filter { it.second.isNotEmpty() }
            .takeIf { it.isNotEmpty() }
            ?.joinToString("\n") { (header, items) ->
                header + "\n" + items.joinToString("\n", transform = ::line) +
                    (if (header == SKILL_INDEX_HEADER && scenarioLines.isNotEmpty()) "\n$SCENARIO_INDEX_HEADER\n" + scenarioLines.joinToString("\n") else "") +
                    if (header == SKILL_INDEX_HEADER && more > 0) "\n- … $more more personal skills; find them with skill_search." else ""
            }
    }

    /** 给写目标说明的快模型看的场景技能清单:每份一行,id、名字、触发词。 */
    fun scenarios(catalog: GuideCatalog): String? = catalog.items.filter { it.kind == KnowledgeIndex.SKILL && it.scenario }
        .sortedWith(compareBy({ it.area }, { it.name }))
        .takeIf { it.isNotEmpty() }
        ?.joinToString("\n") { "${it.name}: ${it.display} [${it.area}] — " + it.terms.take(8).joinToString("/") }

    /**
     * 目标说明点名的场景技能和它们引用的通用能力:按「场景在前、能力在后」给出,
     * 场景至多 [MAX_SCENARIOS] 份,能力去重。
     */
    fun pick(catalog: GuideCatalog, named: List<String>, task: String): List<GuideInfo> {
        val skills = catalog.items.filter { it.kind == KnowledgeIndex.SKILL }
        val byName = skills.associateBy { it.name }
        var scenes = named.mapNotNull { byName[it.removePrefix("skill:")] }.filter { it.scenario }.distinct()
        // 空列表表示没有合适技能,不能凭模糊检索补选并把无关技能的完成标准并入用户目标。
        scenes = ReminderRoute.route(task, scenes, byName)
        scenes = scenes.take(MAX_SCENARIOS)
        val abilities = scenes.flatMap { it.uses }.distinct().mapNotNull(byName::get).filter { it.ability }
        return scenes + abilities
    }

    const val MAX_SCENARIOS = 2
    const val SCENARIO_INDEX_HEADER = "Scenario skills by area (read one with skill_read when the task matches and it was not loaded):"

    /** skill_read 成功读了个人技能时给出技能名。 */
    fun viewedPersonal(verb: Verb?, content: JsonObject): String? {
        if (verb != Verb.SkillRead || !StatusRead.succeeded(content, readTool = true)) return null
        if ((content["kind"] as? JsonPrimitive)?.contentOrNull != PERSONAL_KIND) return null
        return (content["name"] as? JsonPrimitive)?.contentOrNull
    }
}

/**
 * 提醒和闹钟分流:「提醒我」「X 点叫我」用闲晃自己的定时提醒(schedule_task,技能 [REMINDER]),
 * 只有用户明确说「闹钟」时才去手机时钟(技能 [ALARM])。快模型选了闹钟技能、或没选上提醒技能时在这里纠正。
 */
internal object ReminderRoute {
    const val REMINDER = "todo-reminder"
    const val ALARM = "alarm-clock"
    private val ALARM_WORDS = Regex("闹钟|闹铃")
    private val REMINDER_WORDS = Regex("提醒|叫我|喊我|叫醒|别让我忘|记得让我")

    enum class Kind { Alarm, Reminder, Other }

    fun kind(task: String): Kind = when {
        ALARM_WORDS.containsMatchIn(task) -> Kind.Alarm
        REMINDER_WORDS.containsMatchIn(task) -> Kind.Reminder
        else -> Kind.Other
    }

    /** 按 [task] 改选中的场景技能:提醒请求换掉闹钟技能并保证有提醒技能;闹钟请求换掉提醒技能并保证有闹钟技能。 */
    fun route(task: String, scenes: List<GuideInfo>, byName: Map<String, GuideInfo>): List<GuideInfo> {
        if (AgendaOnly.requested(task)) return scenes.filterNot { it.name == REMINDER }
        val (want, drop) = when (kind(task)) {
            Kind.Reminder -> REMINDER to ALARM
            Kind.Alarm -> ALARM to REMINDER
            Kind.Other -> return scenes
        }
        val kept = scenes.filter { it.name != drop }
        val wanted = byName[want] ?: return kept
        return if (kept.any { it.name == want }) kept else listOf(wanted) + kept
    }
}
