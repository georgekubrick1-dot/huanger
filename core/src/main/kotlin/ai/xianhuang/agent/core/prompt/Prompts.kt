package ai.xianhuang.agent.core.prompt

import java.util.concurrent.ConcurrentHashMap

/**
 * 随 App 发布的提示词,都在资源目录 prompts/ 下,分层见 prompts/README.md:
 * system/ 身份(L0)、capabilities/ 各能力一段(L1)、tools/ 每个工具的说明、feedback/ 工具与主循环给模型的反馈、
 * roles/ 内部角色(列标准、核查、描述、定位……)。
 * 文字里的 {{name}} 由调用方填;漏填的直接报错,不把占位符发给模型。
 */
object Prompts {
    private val cache = ConcurrentHashMap<String, String>()

    /** 资源原文(去掉首尾空白)。 */
    fun read(path: String): String = cache.getOrPut(path) {
        checkNotNull(Prompts::class.java.getResourceAsStream("/prompts/$path")) { "missing prompts/$path" }
            .bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
    }

    fun system(name: String): String = read("system/$name.md")

    fun capability(name: String): String = read("capabilities/$name.md")

    fun role(name: String): String = read("roles/$name.md")

    /** 看屏判分的角色名(见 [ai.xianhuang.agent.core.agent.RunJudge]);它的请求不加随机(见 OpenAiCompatModel)。 */
    const val RUN_JUDGE = "run_judge"

    /** 看屏判分近看一次([ai.xianhuang.agent.core.agent.RunJudge])时跟在切图后面的说明:[shot] 是截图编号,[first] 是第一次的回复。 */
    fun closerLook(shot: Int, first: String): String = fill(read("checks/closer-look.md"), mapOf("shot" to shot, "first" to first))

    /** 看屏判分第一次的回复读不懂、再问一次时补在材料后面的一句。 */
    fun judgeAgain(): String = read("checks/judge-again.md")

    /** 全部内部角色(prompts/roles/ 下的文件名);app_knowledge_input 是给角色的输入模板,不是系统提示词。 */
    val ROLES = listOf(
        "app_classifier", "describe", "intent_gate", "locate", "memory_extract", "playway_match", "goal_judge", "skill_draft", "app_knowledge",
        "app_knowledge_input", "verifier", "outcome_judge", "run_judge", "user_screen", "stop_summary", "conversation_title", "topic_shift",
        "message_route", "task_spec", "lushu_pick",
        "notice_triage", "notice_learn", "notice_notes", "notice_day", "notice_week", "notice_month",
        "memory_dream", "view_image", "message_react", "card_reply",
        // AI 电话:电话里怎么说、挂断后怎么整理(宿主的 calls 包在用)
        "call_voice", "call_voice_en", "call_summary",
    )

    /** 一份角色文件里用分隔行隔开的第二段(locate 的复看)单独算一个角色名。 */
    private const val CONFIRM_MARK = "<!-- confirm -->"

    /** 每个角色系统提示词的开头(到第一个占位符为止,最多 80 字):按它认出一次请求是哪个角色。 */
    private val roleHeads: List<Pair<String, String>> by lazy {
        ROLES.filter { it != "app_knowledge_input" }.flatMap { name ->
            val parts = role(name).split(CONFIRM_MARK).map { it.trim() }
            parts.mapIndexed { i, text -> (if (i == 0) name else "${name}_confirm") to head(text) }
        }
    }

    private fun head(text: String): String = text.substringBefore("{").take(80)

    /**
     * 这段系统提示词是哪个内部角色的(见 [ROLES],locate 的复看是 `locate_confirm`);不是任何角色(主对话、子任务)为 null。
     * 闲晃网关按它选模型(请求头 `X-Huanger-Role`),这样改写角色提示词不会让网关认不出场景。
     */
    fun roleOf(system: String, toolNames: List<String> = emptyList()): String? {
        val s = system.trimStart()
        // A tool-using numeric child is still a light, data-only request; no other tools qualify.
        if (toolNames == listOf("calculate_numbers") && s.trimEnd() == read("child/numeric.md")) return "numeric"
        return roleHeads.firstOrNull { (_, h) -> h.isNotEmpty() && s.startsWith(h) }?.first
    }

    /** 入口工具那一组收着时的短说明(prompts/entries/<工具名>.md)。 */
    fun entry(tool: String): String = read("entries/$tool.md")

    /** load_tools 目录里一个少用工具的专用摘要(prompts/catalog/<工具名>.md);没有为 null。 */
    fun catalog(tool: String): String? =
        if (Prompts::class.java.getResource("/prompts/catalog/$tool.md") == null) null else read("catalog/$tool.md")

    /** 一个工具发给模型的说明(prompts/tools/<file>.md),填好占位符。 */
    fun tool(file: String, vararg vars: Pair<String, Any?>): String = fill(read("tools/$file.md"), vars.toMap())

    /** 一遍替换:填进去的值(屏上的字、用户的话)里即使有 {{…}} 也原样保留。 */
    fun fill(template: String, vars: Map<String, Any?>): String = PLACEHOLDER.replace(template) { m ->
        val k = m.groupValues[1]
        check(k in vars) { "unfilled placeholder {{$k}} in: ${template.take(80)}" }
        vars[k].toString()
    }

    // 名字允许驼峰(userWords、maxSteps):只认小写时 {{userWords}} 不被当成占位符,原样发给了子任务和模型
    private val PLACEHOLDER = Regex("\\{\\{([a-z][A-Za-z0-9_]*)\\}\\}")
}
