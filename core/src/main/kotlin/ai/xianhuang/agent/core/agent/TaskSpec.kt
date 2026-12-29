package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.agenda.AgendaOnly
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.prompt.Feedback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** 任务档位:每档有自己的步数和时间预算、核对时最多退回几次;中程以上开工前先发「我打算这样做」。 */
enum class Tier(val wire: String, val steps: Int, val minutes: Int, val pushbacks: Int) {
    Quick("quick", 8, 3, 1),
    Mid("mid", 40, 6, 3),
    Long("long", 120, 20, 6),
    Ultra("ultra", 200, 60, 6);

    /** 开工前要不要发计划卡片。 */
    val announces: Boolean get() = this != Quick

    companion object {
        fun of(s: String?): Tier? = entries.firstOrNull { it.wire == s?.trim()?.lowercase() }
    }
}

/**
 * 目标说明:快模型在开工前写一次(见 [TaskSpecWriter]),之后用户插话只更新它,不再重新判断意图。
 * [doneCriteria] 交给停下前的核对(见 [GoalTracker]);[confirmFirst] 是必须停下来问用户的点;[plan] 是给用户看的 3–5 步做法。
 */
internal data class TaskSpec(
    val intent: IntentGate.Intent,
    val goal: String,
    val deliverable: String = "",
    val doneCriteria: List<String> = emptyList(),
    val constraints: List<String> = emptyList(),
    val anchor: String = "",
    val missing: List<String> = emptyList(),
    val confirmFirst: List<String> = emptyList(),
    val tier: Tier = Tier.Mid,
    val skills: List<String> = emptyList(),
    val appHint: String = "",
    val plan: List<String> = emptyList(),
    val etaMinutes: Int? = null,
    /** 相关预算在用户原话/记忆中的逐字引文；writer 校验来源，不信模型编的上限。 */
    val budgetSource: String = "",
    /**
     * 用户明说这件事不设步数/时间上限(「不设步数上限办完为止」)的逐字引文(0.7.3.10):有引文且核对过出自用户的话
     * ([TaskSpecWriter.checkedNoLimitSource])才算数;档位预算这时只记进度,不因步数、时间停下问用户或收尾。
     */
    val noLimitSource: String = "",
    /**
     * [doneCriteria] 里由场景技能并进来的那几条(0.7.3.11):技能的标准是给整个场景写的,这次请求可能只要其中一小块
     * (「只看明天最高气温」配上「给出气温、降水和建议」)。和目标说明自己的标准排在同一张「逐条核对」的单子里时,
     * 主模型没做的那块会在回答里解释一句为什么没做(0.7.3.8 回归第 19 行)。[render] 把它们单列、写明只管请求要的部分。
     * 停下前的核对同样按来源分开看(见 [scope]):真机回归里删定时任务被技能的「建好后回读」判成没办成。
     */
    val skillCriteria: List<String> = emptyList(),
    /**
     * 只在按插话更新时有意义(0.7.3.16):用户只是顺口问一句、评论一句,没改要办的事(确认卡弹着时问「为什么要拨这个开关」)。
     * 为 true 时 [TaskSpecWriter.update] 交回原来的目标说明,主循环提醒模型答完接着办。
     */
    val sideQuestion: Boolean = false,
    /** 用户要的是屏上一串条目(哪些、分别是什么、前三名、挑三个)时是哪一类、要几个;只要一个数的(有几个)和不是列表的为 null(见 [ListAnswerGuard])。 */
    val list: ListAsk? = null,
    /** 选中的场景技能里最高的档位(技能头部的 tier,见 [withSkills]);没有技能为 null。只用来算 [budgetTier]。 */
    val skillTier: Tier? = null,
) {
    /**
     * 给步数和时间用的档位(0.7.3.20):技能写的档位比 [tier] 高时往上一档,最多到 long;不往下降。
     * 技能写着这类事通常要几步(查票 mid),快模型看着原话短常定成 quick,查到一半就停下来问要不要继续。
     * 只抬一档:技能的档位是给整个场景写的,只问其中一小块的用不着整份;ultra 是跨几小时的守候,不拿来给这一次加步数。
     * [tier] 自己不变:计划卡片发不发、核对最多退回几次照旧看它。
     */
    val budgetTier: Tier get() =
        if (skillTier == null || skillTier.ordinal <= tier.ordinal || tier.ordinal >= Tier.Long.ordinal) tier else Tier.entries[tier.ordinal + 1]

    /** 只读任务照技能抬了档的,预算用完就问用户,不再自动续(见 [TierBudget])。要动手的照旧先续一份,把做了一半的保存好。 */
    internal val budgetAutoUsed: Int get() = if (budgetTier != tier && intent == IntentGate.Intent.Read) TierBudget.READ_AUTO_EXTENSIONS else 0

    /** 用户明说不设步数/时间上限。 */
    val unbounded: Boolean get() = noLimitSource.isNotBlank()

    /**
     * 并入场景技能的确认点与完成标准(去重,标准最多 [MAX_CRITERIA] 条)。只读任务不并技能的确认点:
     * 技能的确认点管的是动手那一步(「只让清理空间时卸载哪些 App」),只读请求里并进来,主模型读全后会照着去问一个没人要的问题
     * (铺量 #26:查存储读全后问要不要清理,空等 10 分钟)。
     */
    fun merge(confirmPoints: List<String>, criteria: List<String>): TaskSpec {
        val own = doneCriteria.map(String::trim).filter(String::isNotEmpty).distinct()
        val all = (own + criteria.map(String::trim).filter(String::isNotEmpty)).distinct().take(MAX_CRITERIA)
        return copy(
            confirmFirst = (confirmFirst + confirmPoints.takeIf { intent != IntentGate.Intent.Read }.orEmpty())
                .map(String::trim).filter(String::isNotEmpty).distinct().take(MAX_LIST),
            doneCriteria = all,
            // 目标说明自己就写了的那条不算技能的;之前并过的技能标准(再并一次确认点时)照旧记着
            skillCriteria = all.filter { it in skillCriteria || it !in own },
        )
    }

    /** 并入选中的场景技能([picked] 里不是场景技能的不算):确认点、完成标准(见 [merge])和档位(见 [budgetTier])。 */
    fun withSkills(picked: List<ai.xianhuang.agent.core.knowledge.GuideInfo>): TaskSpec {
        val scenes = picked.filter { it.scenario }
        return merge(scenes.flatMap { it.confirmPoints }, scenes.flatMap { it.doneCriteria })
            .copy(skillTier = scenes.mapNotNull { Tier.of(it.tier) }.maxOrNull())
    }

    /** 给主模型看的目标说明(开局一次,更新后再给一次)。 */
    fun render(): String = buildString {
        appendLine("Goal: $goal")
        if (deliverable.isNotBlank()) appendLine("Deliverable: $deliverable")
        if (anchor.isNotBlank()) appendLine("Read first (existing state to build on): $anchor")
        if (constraints.isNotEmpty()) appendLine("Constraints: " + constraints.joinToString("; "))
        val fromSkill = skillCriteria.filter { it in doneCriteria }
        val own = doneCriteria - fromSkill.toSet()
        if (own.isNotEmpty()) {
            appendLine("Done when (checked one by one before you stop):")
            own.forEachIndexed { i, c -> appendLine("  ${i + 1}. $c") }
        }
        if (fromSkill.isNotEmpty()) {
            // 技能的标准单列:只管这次请求要的那部分,请求没要的不做、回答里也不提
            appendLine("The loaded skill's usual standard (written for its whole scenario; it applies only as far as this request goes, " +
                "and a part the request does not ask for is left out of the work and of the answer):")
            fromSkill.forEach { appendLine("  - $it") }
        }
        if (confirmFirst.isNotEmpty()) appendLine("Stop and ask the user first at: " + confirmFirst.joinToString("; "))
        if (missing.isNotEmpty()) appendLine(
            // 讨论(讲解、大概的方案、推荐):没说的偏好不是先问的理由,按假设答、说明假设;没有它就答不出来的选择才先问(0.7.3.11)
            if (intent == IntentGate.Intent.Discuss) "Not stated by the user (the answer assumes a sensible value for each and says so; " +
                "a question comes first only for a choice without which no answer can be worked out): " + missing.joinToString("; ")
            else "Missing information (ask with options if it changes the result; do the parts that do not depend on it first): " + missing.joinToString("; "))
        if (appHint.isNotBlank()) appendLine("Likely app: $appHint")
        val given = budgetTier
        val steps = if (intent == IntentGate.Intent.Act && given == Tier.Quick) TierBudget.WRITE_QUICK_STEPS else given.steps
        val minutes = if (intent == IntentGate.Intent.Act && given == Tier.Quick) TierBudget.WRITE_QUICK_MINUTES else given.minutes
        if (unbounded) append("Tier: ${given.wire} (no step limit: the user asked to keep going until it is done)")
        else append("Tier: ${given.wire} (step limit: about $steps planned steps / $minutes min)")
    }

    /** 给用户看的计划卡片正文(中文,界面直接显示)。 */
    fun planCard(etaMs: Long? = null): String = buildString {
        append("我打算这样做:\n")
        val steps = plan.ifEmpty { listOf(goal) }
        steps.forEachIndexed { i, s -> append("${i + 1}. ").append(s).append('\n') }
        if (confirmFirst.isNotEmpty()) append("会先问你:").append(confirmFirst.joinToString("、")).append('\n')
        etaText(etaMs)?.let { append("大概 ").append(it).append("。") }
        append("方向不对随时说。")
    }

    /**
     * [etaMs] 是状态栏此刻写的预计总时长(见 [ai.xianhuang.agent.core.tool.ToolConfig.etaMs]),两处写同一个数;没有估算为 null,卡片就不写时长。
     * 不用模型猜的 [etaMinutes]:它和实际差得多(ADR 0084)。
     */
    fun etaText(etaMs: Long?): String? {
        val s = (etaMs ?: return null) / 1000
        val h = s / 3600
        val m = s % 3600 / 60
        return when {
            s <= 0 -> null
            h > 0 -> if (m > 0) "$h 小时 $m 分钟" else "$h 小时"
            m > 0 -> if (s % 60 > 0) "$m 分 ${s % 60} 秒" else "$m 分钟"
            else -> "$s 秒"
        }
    }

    fun toJson(): JsonObject = buildJsonObject {
        put("intent", intent.name.lowercase())
        put("goal", goal)
        if (deliverable.isNotBlank()) put("deliverable", deliverable)
        putJsonArray("done_criteria") { doneCriteria.forEach { add(JsonPrimitive(it)) } }
        putJsonArray("constraints") { constraints.forEach { add(JsonPrimitive(it)) } }
        if (anchor.isNotBlank()) put("anchor", anchor)
        putJsonArray("missing") { missing.forEach { add(JsonPrimitive(it)) } }
        putJsonArray("confirm_first") { confirmFirst.forEach { add(JsonPrimitive(it)) } }
        put("tier", tier.wire)
        putJsonArray("skills") { skills.forEach { add(JsonPrimitive(it)) } }
        if (appHint.isNotBlank()) put("app_hint", appHint)
        putJsonArray("plan") { plan.forEach { add(JsonPrimitive(it)) } }
        etaMinutes?.let { put("eta_minutes", it) }
        if (budgetSource.isNotBlank()) put("budget_source", budgetSource)
        if (noLimitSource.isNotBlank()) put("no_limit_source", noLimitSource)
        list?.let { put("list", it.wire) }
    }

    companion object {
        const val MAX_CRITERIA = 6
        const val MAX_LIST = 6

        /**
         * 每一步运行时状态里的完成标准一行(0.7.3.19):这次请求自己的和场景技能并进来的分开写,编号连着排(和核对器的编号一致)。
         * 以前摊平成一张单子每步都出现,「技能的标准只管请求要的那部分」那句只在开局([render])说过一次。
         * 农场 12-23、12-24:只问「多少钱」的题,列表价已经在手,又去逐家看房型、早餐、取消政策直到超时(出行住宿 17 次失败里 5 次)。
         * 没有标准为 null。
         */
        fun criteriaLine(s: TaskSpec): String? {
            val fromSkill = s.skillCriteria.filter { it in s.doneCriteria }
            val own = s.doneCriteria - fromSkill.toSet()
            fun numbered(xs: List<String>, from: Int) = xs.mapIndexed { i, t -> "${from + i + 1}) $t" }.joinToString(" ")
            return listOfNotNull(
                own.takeIf { it.isNotEmpty() }?.let { "Done criteria: " + numbered(it, 0) },
                fromSkill.takeIf { it.isNotEmpty() }?.let { "$SKILL_STANDARD_LEAD " + numbered(it, own.size) },
            ).joinToString(" ").takeIf { it.isNotEmpty() }
        }

        /** [criteriaLine] 里技能标准前面那句:只管这次请求要的那部分。 */
        const val SKILL_STANDARD_LEAD = "The loaded skill's usual standard (it applies only as far as this request goes; a part the request does not ask for is left undone):"
        private const val MAX_ITEM = 200

        /** 读快模型的回复;读不出 goal 或 intent 为 null。 */
        fun parse(raw: String): TaskSpec? {
            val start = raw.indexOf('{'); val end = raw.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            val o = runCatching { Json.parseToJsonElement(raw.substring(start, end + 1)) as? JsonObject }.getOrNull() ?: return null
            fun one(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.take(MAX_ITEM * 2).orEmpty()
            fun many(k: String, max: Int = MAX_LIST) = when (val v = o[k]) {
                is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.take(MAX_ITEM) }.filter(String::isNotEmpty).take(max)
                is JsonPrimitive -> listOfNotNull(v.contentOrNull?.trim()?.takeIf(String::isNotEmpty)?.take(MAX_ITEM))
                else -> emptyList()
            }
            val intent = IntentGate.parse(one("intent")) ?: return null
            val goal = one("goal").takeIf { it.isNotEmpty() } ?: return null
            return TaskSpec(
                intent = intent, goal = goal, deliverable = one("deliverable"),
                doneCriteria = many("done_criteria", MAX_CRITERIA), constraints = many("constraints"),
                anchor = one("anchor"), missing = many("missing"), confirmFirst = many("confirm_first"),
                tier = Tier.of(one("tier")) ?: Tier.Mid, skills = many("skills"), appHint = one("app_hint"),
                plan = many("plan", 5), etaMinutes = (o["eta_minutes"] as? JsonPrimitive)?.intOrNull?.coerceIn(1, 24 * 60),
                budgetSource = one("budget_source"), noLimitSource = one("no_limit_source"),
                sideQuestion = one("side_question") == "true",
                list = ListAsk.parse(one("list")),
            )
        }
    }
}

/** 把目标说明的完成标准交给停下前的核对,连同哪几条是技能并进来的(核对器只在请求要那一部分时才算它们)。 */
internal fun GoalTracker.scope(spec: TaskSpec) {
    criteria = spec.doneCriteria
    skillCriteria = spec.skillCriteria.filter { it in spec.doneCriteria }
}

/**
 * 写目标说明的快模型(和意图判断同一个轻量模型)。开局 [write] 一次;用户插话时 [update]:按插话改对应字段,
 * 意图不往回改成讨论(已经在办的事,插话是补充、纠正)。判不出(超时、回复读不懂)为 null,调用方退回旧的三分类。
 */
internal class TaskSpecWriter(
    private val judge: ChatModel,
    private val fallback: ChatModel? = null,
    private val timeoutMs: Long = OPENING_TIMEOUT_MS,
) {
    /**
     * 上一次 [write]/[update] 是因为等不到回复(超时)才没写出来。上游卡住时意图判断多半也卡,
     * 调用方据此不再串行去问意图,直接按默认开始(铺量 #35/#41:开头三次辅助调用各等 8 秒才被取消)。
     */
    @Volatile var lastTimedOut = false
        private set

    private fun buildWriteInput(task: String, priorTurns: List<Turn>, scenarios: String?, nowLine: String, memory: String?): String {
        val prior = Conversation.context(priorTurns, maxTurns = 3, maxTokens = 800)
            ?.parts?.filterIsInstance<Part.Text>()?.joinToString("\n") { it.text }.orEmpty()
        val older = earlierRequests(priorTurns, prior)
        return buildString {
            append(nowLine).append("\n")
            calendar(nowLine, task).forEach { append(it).append("\n") }
            append("\n")
            if (!scenarios.isNullOrBlank()) append("<scenario_skills>\n").append(scenarios).append("\n</scenario_skills>\n\n")
            if (!memory.isNullOrBlank()) append("<memory>\n").append(untag(memory)).append("\n</memory>\n\n")
            if (prior.isNotEmpty()) append("<earlier>\n").append(untag(prior)).append("\n</earlier>\n\n")
            if (older.isNotEmpty()) append("<earlier_requests>\n").append(untag(older.joinToString("\n") { "- $it" })).append("\n</earlier_requests>\n\n")
            append("<message>\n").append(untag(task)).append("\n</message>")
        }
    }

    /**
     * 日期对星期表(0.7.3.7 T3,R1-17):本周、下周、下下周各从周一到周日,从今天起三周的日期和星期;
     * 原话里有「下周一」这类说法的,另起一行给算好的日期。读不出今天的日期为空。
     */
    private fun calendar(nowLine: String, words: String): List<String> {
        val today = WeekdayDates.today(nowLine) ?: return emptyList()
        val (thisWeek, nextWeek, after) = WeekdayDates.weeks(today)
        val table = Feedback.format("task_spec_calendar", "this_week" to thisWeek, "next_week" to nextWeek, "week_after" to after,
            "days" to WeekdayDates.days(today))
        val said = WeekdayDates.said(words, today).takeIf { it.isNotEmpty() } ?: return listOf(table)
        return listOf(table, Feedback.format("task_spec_calendar_said", "pairs" to said.joinToString(", ") { "${it.phrase} = ${WeekdayDates.format(it.date)}" }))
    }

    /** 写出的日期和原话「下周一」这类说法对不上的改回算出的日期(见 [WeekdayDates.fixSpec])。 */
    private fun weekdayDates(spec: TaskSpec, words: String, nowLine: String): TaskSpec =
        WeekdayDates.today(nowLine)?.let { WeekdayDates.fixSpec(spec, words, it) } ?: spec

    private fun normalizeWritten(raw: TaskSpec, task: String, priorTurns: List<Turn>, memory: String?, nowLine: String): TaskSpec {
        val prior = Conversation.context(priorTurns, maxTurns = 3, maxTokens = 800)
            ?.parts?.filterIsInstance<Part.Text>()?.joinToString("\n") { it.text }.orEmpty()
        val userSaid = listOf(task) + priorTurns.filterNot(TopicScope::notUserTurn).map { turn -> turn.userText }
        return raw.let { checkedBudgetSource(it, userSaid + listOfNotNull(memory)) }.let { checkedNoLimitSource(it, userSaid) }
            .let { atLeastLongForCollecting(it, task) }.let { notXianyu(it, task + "\n" + prior) }
            .let { namedToolIsRead(it, task) }.let(::noStopsForReading).let { directForAlarmsAndEvents(it, task) }
            .let { agendaOnly(it, task) }.let { userClock(it, task) }.let { weekdayDates(it, task, nowLine) }
            .let { it.copy(list = it.list?.checked(task + "\n" + prior)) }
    }

    /** [memory]:这次任务带的记忆块(用户说过的偏好、固定要求);选 App、判断缺什么时用。 */
    suspend fun write(task: String, priorTurns: List<Turn>, scenarios: String?, nowLine: String, memory: String? = null): TaskSpec? {
        val input = buildWriteInput(task, priorTurns, scenarios, nowLine, memory)
        return ask(input)?.let { normalizeWritten(it, task, priorTurns, memory, nowLine) }
    }

    /**
     * 非阻塞开局写目标说明:先等 [timeoutMs];超时后不取消上游请求,返回后台 [Deferred](最迟再等 [LATE_TIMEOUT_MS]),
     * 供主循环在后续步骤补上技能与只读标记。调用方退出时必须取消未完成的 [Deferred]。
     */
    suspend fun writeAsync(
        scope: CoroutineScope,
        task: String,
        priorTurns: List<Turn>,
        scenarios: String?,
        nowLine: String,
        memory: String? = null,
        /** 开工前最多等多久(null 按 [timeoutMs]);0 是不等(纯聊天、问答,0.7.3.7 D3),写好了按迟到的补上,不算超时。 */
        waitMs: Long? = null,
        postProcess: (TaskSpec) -> TaskSpec = { it },
    ): Pair<TaskSpec?, Deferred<TaskSpec?>?> {
        lastTimedOut = false
        val input = buildWriteInput(task, priorTurns, scenarios, nowLine, memory)
        val deferred = scope.async {
            askWithTimeout(input, LATE_TIMEOUT_MS)?.let { postProcess(normalizeWritten(it, task, priorTurns, memory, nowLine)) }
        }
        val wait = waitMs ?: timeoutMs
        val immediate = if (wait > 0) withTimeoutOrNull(wait) { deferred.await() } else null
        if (deferred.isCompleted) {
            lastTimedOut = false
            return (immediate ?: deferred.await()) to null
        }
        lastTimedOut = wait > 0
        return null to deferred
    }

    suspend fun update(current: TaskSpec, words: String, nowLine: String): TaskSpec? {
        val input = buildString {
            append(nowLine).append("\n")
            calendar(nowLine, words).forEach { append(it).append("\n") }
            append("\n")
            append("<current_spec>\n").append(current.toJson().toString()).append("\n</current_spec>\n\n")
            append("The user added this while the task is running. Update the spec: keep what still holds, change the fields the new words change. ")
            append("The new words belong to this task; do not turn it into a discussion. ")
            append("Always write \"side_question\" as the first field: true when <message> only asks about or comments on the work (why this step or switch, what it does, how long, how far) ")
            append("and then every other field stays exactly as in <current_spec>; false when it stops the work, corrects it, adds to it or asks for something to be done.\n\n")
            append("<message>\n").append(untag(words)).append("\n</message>")
        }
        val next = ask(input) ?: return null
        // 顺口一问:要办的事和完成标准一条也不改(以前整张单子被换成「解释为什么」,答完就按办成收尾)
        if (next.sideQuestion && current.intent != IntentGate.Intent.Discuss) return current.copy(sideQuestion = true)
        // 已经在办的事,插话不把它改成只讨论;技能没写时沿用
        val intent = if (next.intent == IntentGate.Intent.Discuss && current.intent != IntentGate.Intent.Discuss) current.intent else next.intent
        // 不设上限只认这句插话里的原话;插话没提时沿用开局的(改目标说明的模型常把没变的字段漏掉)
        val noLimit = checkedNoLimitSource(next, listOf(words)).noLimitSource.ifBlank { current.noLimitSource }
        val normalized = weekdayDates(noStopsForReading(next.copy(intent = intent, skills = next.skills.ifEmpty { current.skills },
            // 插话没提条目时沿用开局的(没变的字段常被漏掉)
            noLimitSource = noLimit, list = next.list?.checked(current.goal + "\n" + words) ?: current.list)), words, nowLine)
        val source = if (AgendaOnly.requested(words)) words else current.goal + "\n" + words
        val updated = agendaOnly(normalized, source, AgendaOnly.requested(listOf(current.goal, words)))
        // 改目标说明的模型看到的是一整张标准单子,分不出哪几条是技能的:原样留下来的那几条照旧记成技能的
        // (它按插话改写过的算这次请求自己的)。不带过去的话,插话之后技能的标准又会被当成请求自己的标准去核对
        return updated.copy(skillCriteria = current.skillCriteria.filter { it in updated.doneCriteria }, skillTier = current.skillTier)
    }

    private suspend fun ask(input: String): TaskSpec? {
        lastTimedOut = false
        val (spec, timedOut) = askCandidates(input, timeoutMs)
        if (spec == null && timedOut) lastTimedOut = true
        return spec
    }

    private suspend fun askWithTimeout(input: String, maxWaitMs: Long): TaskSpec? =
        askCandidates(input, maxWaitMs).first

    private suspend fun askCandidates(input: String, maxWaitMs: Long): Pair<TaskSpec?, Boolean> {
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.User))
        for (candidate in listOfNotNull(judge, fallback)) {
            var timedOut = true
            val spec = try {
                withTimeoutOrNull(maxWaitMs) {
                    val reply = candidate.complete(Prompts.role("task_spec"), messages, emptyList())
                    timedOut = false
                    TaskSpec.parse(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                timedOut = false
                null
            }
            if (spec != null) return spec to false
            // 超时不再换下一个模型串行等:上游卡住时换谁都一样慢,按默认开始
            if (timedOut) return null to true
        }
        return null to false
    }

    companion object {
        /**
         * 用户没明说要买([ban] 仍在)时,更新后的目标说明不能把「禁止下单」丢掉、也不能改成要下单的任务:
         * 意图回到原来的,禁止项照旧留在 constraints 里,目标、交付和完成标准里提议下单的去掉。没在禁购为原样。
         */
        internal fun keepPurchaseBan(next: TaskSpec, current: TaskSpec, ban: ai.xianhuang.agent.core.action.PurchaseBan): TaskSpec {
            if (!ban.active) return next
            val kept = current.constraints.filter(ai.xianhuang.agent.core.action.PurchaseBan::forbids)
                .ifEmpty { listOf(ban.source.ifBlank { "禁止下单" }) }
            val offers = ai.xianhuang.agent.core.action.PurchaseBan::offersPurchase
            return next.copy(
                intent = if (next.intent == IntentGate.Intent.Act && current.intent != IntentGate.Intent.Act) current.intent else next.intent,
                goal = if (offers(next.goal)) current.goal else next.goal,
                deliverable = if (offers(next.deliverable)) current.deliverable else next.deliverable,
                doneCriteria = next.doneCriteria.filterNot(offers).ifEmpty { current.doneCriteria },
                constraints = (next.constraints.filterNot(offers) + kept).distinct(),
                confirmFirst = next.confirmFirst.filterNot(offers),
                plan = next.plan.filterNot(offers).ifEmpty { current.plan },
                skills = next.skills.filterNot { it.removePrefix("skill:") in ORDER_SKILLS }.ifEmpty { current.skills },
            )
        }

        /** 只为下单而写的场景技能(禁购时不换上)。 */
        private val ORDER_SKILLS = setOf("food-order")

        internal fun agendaOnly(spec: TaskSpec, words: String, recordOnly: Boolean = AgendaOnly.requested(words)): TaskSpec {
            if (!recordOnly) return spec
            fun keep(values: List<String>) = values.filterNot(AgendaOnly::hasExecution)
            return spec.copy(goal = words,
                deliverable = spec.deliverable.takeUnless(AgendaOnly::hasExecution) ?: words,
                doneCriteria = keep(spec.doneCriteria).ifEmpty { listOf(words) },
                constraints = (keep(spec.constraints) + listOf(Feedback["agenda.record_only"])).distinct(),
                skills = spec.skills.filterNot { it.removePrefix("skill:") == ReminderRoute.REMINDER },
                plan = keep(spec.plan).ifEmpty { listOf(words) })
        }

        internal fun checkedBudgetSource(spec: TaskSpec, sources: List<String>): TaskSpec =
            if (spec.budgetSource.isBlank() || sources.any { spec.budgetSource in it }) spec else spec.copy(budgetSource = "")

        /**
         * 「不设上限」的引文必须逐字出自 [userSaid](用户这句和同一件事之前几轮用户的原话,不含记忆、页面和晃儿的话),
         * 对不上就去掉:模型编的或从别处抄来的不算(0.7.3.10,和 [checkedBudgetSource] 同一做法)。
         */
        internal fun checkedNoLimitSource(spec: TaskSpec, userSaid: List<String>): TaskSpec {
            val quote = spec.noLimitSource.trim()
            if (quote.isEmpty()) return if (spec.noLimitSource.isEmpty()) spec else spec.copy(noLimitSource = "")
            return if (userSaid.any { quote in it }) spec.copy(noLimitSource = quote) else spec.copy(noLimitSource = "")
        }

        /** <earlier> 之外、同一话题里更早几轮用户的原话(各截 [EARLIER_REQUEST_CHARS] 字,至多 [EARLIER_REQUESTS] 条):续接的「继续」能看到最初那句要求。 */
        internal fun earlierRequests(priorTurns: List<Turn>, shown: String): List<String> =
            priorTurns.filterNot(TopicScope::notUserTurn).map { it.userText.trim() }
                .filter { it.isNotEmpty() && it !in shown }
                .takeLast(EARLIER_REQUESTS)
                .map { if (it.length <= EARLIER_REQUEST_CHARS) it else it.take(EARLIER_REQUEST_CHARS / 2) + "…" + it.takeLast(EARLIER_REQUEST_CHARS / 2) }

        private const val EARLIER_REQUESTS = 4
        private const val EARLIER_REQUEST_CHARS = 400

        /**
         * 开局写目标说明最多等多久;正常 1–3 秒,等不到就按默认开始(铺量 #41 每次等 8 秒才取消)。
         * 0.7.3.20 从 4 秒放到 6 秒:12-24、12-25 农场 1168 次里 71 次迟到,其中 48 次再等 2 秒就到;没有目标说明的运行通过率低 8–10 个百分点。
         */
        const val OPENING_TIMEOUT_MS = 6_000L
        /** 迟到的目标说明后台最多再等到何时,超时自然放弃。 */
        const val LATE_TIMEOUT_MS = 20_000L

        private val WRITE_ACTION = Regex(
            "(?:发|回复|转发|发送)(?:一?[条个封段])?(?:微信|消息|短信|邮件|朋友圈|动态|评论|弹幕|私信)|" +
                "给.{1,10}(?:发消息|发微信|发短信|发邮件|打电话|回消息|回复)|" +
                "(?:拨打|打(?:一?个|通)?电话)|发布|发表|提交|签到|打卡|" +
                "(?:删除|删掉|删了|清空|清除|取消(?:订单|预约|收藏|关注|订阅|闹钟)|退订|退款|退出登录|卸载|安装)|" +
                // 「记录」后面跟着「的 / 过 / 里 / 了 / 中」是名词或说过去的事(「记录过几次经期」「记录的经期」),是在问,不是要记(0.7.3.7 S1)
                "(?:新建|创建|添加|加一?个|设一?个|设个|定一?个|定个|设置一?个|记一下|记到|记进|记录(?![的过里了中])).{0,8}(?:闹钟|日程|日历|提醒|待办|备忘|经期|姨妈|体温|体重|身高|路书)|" +
                "(?:修改|更改|调整|调大|调小|调高|调低|调到|改成|换成|重命名)|" +
                "(?:开启|打开|关闭|关掉).{0,6}(?:开关|蓝牙|Wi-?Fi|热点|定位|勿扰|静音|飞行模式|自动|省电|深色|夜间|通知|权限|闹钟)|" +
                "(?:加入购物车|加购|收藏这|关注这|领一?下?券|领取优惠券)",
            RegexOption.IGNORE_CASE,
        )
        private val WRITE_NEGATED = Regex("(?:别|不要|不用|不准|不许|禁止|勿|先别|暂不)[^，,。；;！!？?\\s]{0,6}(?:加入购物车|加购|收藏|关注|领券|领取|发送|删除|取消|修改|设置|下单|购买|买|支付|付款)")
        private val RIDE_BOOK = Regex("(?:打车|叫车|叫个车|打个车|约车)\\s*(?:去|到)")
        private val PRICE_OR_TIME_QUERY = Regex("多少钱|价格|费用|贵不贵|预估|大概|大约|多久|多远|几分钟|查一下|查看|看看")
        private val READ_ACTION = Regex(
            "查一下|查询|查查|查看|查一查|帮我查|帮我看|看一下|看一看|看看|搜一下|搜索|搜搜|找一下|找找|读一下|翻一下|统计|汇总|比价|比一比|对比|列出|告诉我|报一下",
        )
        private val READ_QUESTION = Regex(
            "多少钱|多少元|多少步|多少分|多久|多远|哪天|什么时候|几点|有哪些|有什么|有啥|有没有|是不是|排第几|第几名|前几|第[一二三1-9]|评分|最新|最近|下次|预测|余额|还剩多少|账单|订单|物流|航班|车次|天气|温度|气温|股价|汇率|排行|榜单|攻略|评价|口碑|热搜|头条|记录|历史|版本号|电量|步数|睡眠|心率|体重|身高|经期|生理期|排卵",
        )

        /**
         * 规则意图兜底(APP-5):task_spec 超时或不可用时,不丢失只读保护。
         * 先判明确写操作(返回 Act);非写操作且命中禁购/查询/提问特征(返回 Read);纯闲聊或拿不准返回 null。
         */
        internal fun ruleIntent(task: String): IntentGate.Intent? {
            val folded = ai.xianhuang.agent.core.uistate.Hant.fold(task).trim()
            if (folded.isEmpty()) return null
            val cleaned = WRITE_NEGATED.replace(folded, "")
            val wantsBuy = ai.xianhuang.agent.core.action.PurchaseIntent.requested(listOf(folded))
            val wantsRide = RIDE_BOOK.containsMatchIn(cleaned) && !PRICE_OR_TIME_QUERY.containsMatchIn(folded) &&
                !ai.xianhuang.agent.core.action.PurchaseBan.forbids(folded)
            if (wantsBuy || wantsRide || WRITE_ACTION.containsMatchIn(cleaned)) return IntentGate.Intent.Act
            if (ai.xianhuang.agent.core.action.PurchaseBan.forbids(folded) ||
                READ_ACTION.containsMatchIn(folded) ||
                READ_QUESTION.containsMatchIn(folded) ||
                NAMED_APP_NOW.containsMatchIn(folded)
            ) return IntentGate.Intent.Read
            return null
        }

        /** 收集、统计、汇总一类的说法:要翻很多条才答得出(「最常点哪几家」「这个月花了多少」「汇总一下」)。 */
        private val COLLECTING = Regex("最常|最多|统计|汇总|总结一下|排行|排名|哪几家|哪些店|多少次|几次|一共|总共|花了多少|所有.{0,6}(订单|记录|消息|账单)|最近.{0,6}(订单|记录|账单|消息)")

        /**
         * 只读的收集、统计、汇总任务至少按 long 档(快模型常把它定成 quick/mid,预算很快用完):
         * 意图是 read、原话或目标里有这类说法时才抬,不降档。
         */
        internal fun atLeastLongForCollecting(spec: TaskSpec, task: String): TaskSpec =
            if (spec.intent == IntentGate.Intent.Read && spec.tier.ordinal < Tier.Long.ordinal &&
                (COLLECTING.containsMatchIn(task) || COLLECTING.containsMatchIn(spec.goal))) spec.copy(tier = Tier.Long)
            else spec

        /** 用户自己提到闲鱼(或咸鱼、idlefish)才算。 */
        private val XIANYU_SAID = Regex("闲鱼|咸鱼|idlefish", RegexOption.IGNORE_CASE)

        /**
         * 快模型常把「闲晃」(本 App)和「闲鱼」(二手 App)弄混,最典型的是「路书」:路书是闲晃自己的功能,
         * 「创建一个米游社签到的路书」被写成「在闲鱼 App 里创建路书」,开局计划给用户看的就是「打开闲鱼」(GLD 11-09 的记录)。
         * 用户自己(本句或之前几轮)没提闲鱼时,目标说明里的闲鱼一律换回闲晃,app_hint 若是闲鱼就清空,交给主模型按原话判断。
         */
        internal fun notXianyu(spec: TaskSpec, said: String): TaskSpec {
            if (XIANYU_SAID.containsMatchIn(said)) return spec
            fun fix(s: String) = s.replace("闲鱼", "闲晃")
            fun fixAll(l: List<String>) = l.map(::fix)
            val mentions = (listOf(spec.goal, spec.deliverable, spec.anchor, spec.appHint) + spec.doneCriteria + spec.constraints +
                spec.missing + spec.confirmFirst + spec.plan).any { it.contains("闲鱼") }
            if (!mentions) return spec
            return spec.copy(
                goal = fix(spec.goal), deliverable = fix(spec.deliverable), anchor = fix(spec.anchor),
                doneCriteria = fixAll(spec.doneCriteria), constraints = fixAll(spec.constraints), missing = fixAll(spec.missing),
                confirmFirst = fixAll(spec.confirmFirst), plan = fixAll(spec.plan),
                appHint = if (spec.appHint.contains("闲鱼")) "" else spec.appHint,
            )
        }

        /** 点名用手机上某个 App 现在去做(「用手机自带的计算器算…」「在日历里看看…」)。 */
        private val NAMED_APP_NOW = Regex("(用|在|打开)(手机|平板)?(自带的?|里的?|上的?)?(计算器|日历|时钟|天气|文件管理|设置|相册|备忘录|便签)")

        /**
         * 用户点名用手机上的 App 做的,不是闲聊:快模型常把「用计算器算 10000 减 3847」判成 discuss,主模型就心算作答
         * (eval068 calc-sub-train)。判成 discuss 时改成 read。
         */
        internal fun namedToolIsRead(spec: TaskSpec, task: String): TaskSpec =
            if (spec.intent == IntentGate.Intent.Discuss && NAMED_APP_NOW.containsMatchIn(task)) spec.copy(intent = IntentGate.Intent.Read) else spec

        /**
         * 只读任务没有要停下来问的点:读全了就回答,相关的下一步(清理、卸载、下单)最多在回答末尾提一句。
         * 快模型常把没被要求的后续动作写进 confirm_first(铺量 #26「会先问你:卸载哪些 App」),这里去掉;真缺的信息走 missing。
         */
        internal fun noStopsForReading(spec: TaskSpec): TaskSpec =
            if (spec.intent == IntentGate.Intent.Read && spec.confirmFirst.isNotEmpty()) spec.copy(confirmFirst = emptyList()) else spec

        /** 要新建闹钟、日程的说法(和开局给直达工具的口径一致,见 PhoneCapability 的 systemActionTools)。 */
        private val ALARM_OR_EVENT = Regex("闹钟|日程|日历")
        /** 明说手机日历的(和 PhoneCapability 的 CALENDAR_TASK 同一口径);单说「日程」是闲晃自己的日程页。 */
        private val PHONE_CALENDAR = Regex("日历|(?:手机|系统|自带)(?:里|上)?(?:的)?日程")
        private val CREATE = Regex("新建|建一个|建个|添加|加一个|加个|设一个|设个|设置|定一个|定个|创建|记一下|记个|记到|记进|加到")
        /** 规划里「打开时钟/日历 App、进入闹钟页、点添加」这类手点步骤,以及「必须用自带时钟 App」这类做法限制。 */
        private val OPEN_CLOCK_OR_CALENDAR = Regex(
            "(打开|进入|启动|使用|用).{0,8}(时钟|日历|闹钟)(\\s*App|应用|页面|标签页?)?|" +
                "点击?.{0,4}(添加|新建|加号|\\+)|(闹钟|日历)(列表|页面|界面|设置界面)"
        )
        /** 单说「日程」时规划里指向手机日历的行(写进日历、用 phone_add_calendar_event):落点是闲晃日程页,不是手机日历。 */
        private val PHONE_CALENDAR_STEP = Regex("日历|phone_add_calendar_event|phone_calendar_bulk_insert")

        /**
         * 新建闹钟、日程:「手机自带的时钟/日历」说的是落在哪,不是怎么做(task_spec.md 已写明,快模型仍常写反:
         * eval069 w8d alarm-once-test、slim S3 alarm-create-label 的 constraints 写「必须使用手机自带的时钟 App」、
         * plan 写「打开时钟 → 点添加」,主模型照着一格格拨,31 步、0.56 元)。这里把做法限制和手点步骤去掉,
         * 完成标准里「打开时钟/查看闹钟列表」一类也去掉(直达工具的结果就是证据,不另开界面回读)。
         * 单说「日程」(没说日历、手机/系统日程)是闲晃自己的日程页:指向手机日历的行也去掉,规划换成用 plan_add 记
         * (0.7.1 真机:「新建一个日程」规划成打开日历,第 1 步就去操作手机)。
         * 只在原话是新建闹钟、日程,且不是网页时做;只读的(看看日历里有什么)不动。
         */
        internal fun directForAlarmsAndEvents(spec: TaskSpec, task: String): TaskSpec {
            if (spec.intent != IntentGate.Intent.Act || !ALARM_OR_EVENT.containsMatchIn(task) || !CREATE.containsMatchIn(task)) return spec
            val alarm = task.contains("闹钟")
            val agenda = !alarm && !PHONE_CALENDAR.containsMatchIn(task)
            fun keep(l: List<String>) = l.filterNot { OPEN_CLOCK_OR_CALENDAR.containsMatchIn(it) || agenda && PHONE_CALENDAR_STEP.containsMatchIn(it) }
            val constraints = keep(spec.constraints)
            val criteria = keep(spec.doneCriteria)
            val plan = keep(spec.plan)
            if (constraints == spec.constraints && criteria == spec.doneCriteria && plan == spec.plan) return spec
            val steps = when {
                alarm -> listOf("用系统的设闹钟功能一步设好(时间、重复、名称一起给)", "按返回结果告诉你设好了什么")
                agenda -> listOf("用 plan_add 记到闲晃的日程页", "按返回结果告诉你记好了什么")
                else -> listOf("打开日历预填好的新日程页,核对后保存", "按返回结果告诉你设好了什么")
            }
            val fallbackCriteria = if (agenda) listOf("闲晃的日程页里记下了这一条,时间无误")
            else spec.doneCriteria.filterNot { it.contains("打开") }
            return spec.copy(
                constraints = constraints,
                doneCriteria = criteria.ifEmpty { fallbackCriteria },
                // 规划里有手点步骤时,剩下的多半也是手点(调时间、关重复、输名称),整份换掉
                plan = if (plan == spec.plan) spec.plan else steps,
            )
        }

        /** 用户原话里的钟点:「7点23分」「7点半」「07:23」;前面可带时段(上午、下午、晚上…)。 */
        private val SAID_CLOCK = Regex("(凌晨|早上|早晨|上午|中午|下午|傍晚|晚上|今晚|明晚|夜里)?\\s*(?<!\\d)([01]?\\d|2[0-3])(?:\\s*[点时:：]\\s*(半|[0-5]?\\d)?\\s*分?)")
        private val SPEC_CLOCK = Regex("(?<!\\d)([01]?\\d|2[0-3])[:：]([0-5]\\d)(?!\\d)")
        private val AFTERNOON = setOf("下午", "傍晚", "晚上", "今晚", "明晚", "夜里")

        /**
         * 目标说明里的钟点和用户原话不一致、只差 12 小时(用户说「7点23分」、没说下午晚上,快模型写成 19:23)时换回用户说的。
         * 0.7.2.10 回归 r3 7605 A6:「把时钟里明天7点23分那个叫A6回归的闹钟删掉」→ task_spec 写「明天19:23」。
         * 用户自己说了下午、晚上,或者说的就是 19 点,不动。
         */
        internal fun userClock(spec: TaskSpec, task: String): TaskSpec {
            val said = SAID_CLOCK.findAll(task).mapNotNull { m ->
                val h = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
                val min = m.groupValues[3].let { if (it == "半") 30 else it.toIntOrNull() ?: 0 }
                Triple(h, min, m.groupValues[1])
            }.toList()
            if (said.isEmpty()) return spec
            fun fix(s: String) = SPEC_CLOCK.replace(s) { m ->
                val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
                val wrong = said.firstOrNull { (sh, sm, period) -> sm == min && sh in 1..11 && h == sh + 12 && period !in AFTERNOON }
                if (wrong != null) "%02d:%02d".format(wrong.first, min) else m.value
            }
            fun fixAll(l: List<String>) = l.map(::fix)
            val next = spec.copy(goal = fix(spec.goal), deliverable = fix(spec.deliverable), anchor = fix(spec.anchor),
                doneCriteria = fixAll(spec.doneCriteria), constraints = fixAll(spec.constraints), missing = fixAll(spec.missing),
                confirmFirst = fixAll(spec.confirmFirst), plan = fixAll(spec.plan))
            return if (next == spec) spec else next
        }

        private val TAG = Regex("</?\\s*(message|earlier|earlier_requests|current_spec|scenario_skills|memory)\\s*>", RegexOption.IGNORE_CASE)
        private fun untag(s: String) = s.replace(TAG, "")
    }
}

/**
 * 档位预算:步数或时间用到 80% 时提醒一次(告诉用户做到哪了),用完时再提醒一次(见 [noticeKey]),之后再给一份预算。
 * 续给的一份是上一份的两倍(步数和时间,至多 [MAX_MULTIPLIER] 倍档位),等用户(追问、接管、确认)的时间不计入(见 [exclude])。
 * 只读任务:第一次用完自动续上(不问),第二次问一次,之后剩得不多时提醒收尾、再用完就收尾汇报(不再问)。
 * 要动手的任务(写、下单、发送):第一次用完自动续上一次(多半停在填了一半的表单上,这时问用户只会丢掉做了一半的事),
 * 之后每次用完都问。[writes] 的 quick 档从 [WRITE_QUICK_STEPS] 步、[WRITE_QUICK_MINUTES] 分钟起
 * (设闹钟、加日程一类要拨滚轮、保存、回读,8 步常不够)。硬上限仍是循环的 maxSteps。
 * [unbounded](用户明说不设步数/时间上限,见 [TaskSpec.noLimitSource]):每用完一份只发 [Signal.Progress](记一笔进度),
 * 不提醒、不问用户、不收尾;干活时长兜底、点数上限、付款确认、卡死与重复动作的收尾这些别的保护照旧。
 */
class TierBudget(
    val tier: Tier,
    private val startMs: Long,
    private val writes: Boolean = false,
    var unbounded: Boolean = false,
    /**
     * 开局就算续过的次数:只读任务照技能抬了档([TaskSpec.budgetTier])时为 1,用完直接问用户,不再自动续一份两倍的。
     * quick 原来是 8 步加自动续的 16 步;抬到 mid 一份就有 40 步,农场 451 次续过的 quick 运行九成在 37 步内收尾。
     */
    private val autoUsed: Int = 0,
) {
    private var baseStep = 0
    private var baseMs = startMs
    private var warned = false
    var extensions = 0
        private set

    /** 这次信号给模型的提醒(见 [noticeKey]),算上开局就当续过的 [autoUsed] 次。 */
    internal fun notice(signal: Signal, intent: IntentGate.Intent?): String = noticeKey(signal, intent, extensions + autoUsed)

    enum class Signal { Warn, Exceeded, Progress }

    companion object {
        /** 只读任务超预算时先自动续上几次,再问用户。 */
        const val READ_AUTO_EXTENSIONS = 1
        /** 要动手的任务超预算时先自动续上几次,再问用户。 */
        const val WRITE_AUTO_EXTENSIONS = 1
        /** 要动手的 quick 任务一份的步数与分钟数(只读的 quick 仍是 [Tier.Quick])。 */
        const val WRITE_QUICK_STEPS = 16
        const val WRITE_QUICK_MINUTES = 5
        /** 只读任务因预算问用户最多几次;问过之后再用完就收尾汇报。 */
        const val READ_BUDGET_ASKS = 1
        /** 续给的预算每次翻倍,最多到档位的这么多倍。 */
        const val MAX_MULTIPLIER = 8

        /** 循环见到它就不再问模型、直接收尾(见 Closeout.Budget)。 */
        const val CLOSEOUT_KEY = "budget_closeout"

        /**
         * 发给模型的提醒([extensions] 是这次信号之后已续过几次):
         * - 要动手的任务:80% 时 budget_warn;前 [WRITE_AUTO_EXTENSIONS] 次用完 budget_extended_write(自动续上、不问,
         *   先把做了一半的保存好),之后用完 budget_exceeded(问用户还要不要接着做);
         * - 只读任务(读、查、总结,不写不花钱):前 [READ_AUTO_EXTENSIONS] 次用完 budget_extended(自动续上、不问),
         *   再 [READ_BUDGET_ASKS] 次 budget_exceeded;问过之后 80% 时 budget_wrap_up(准备收尾、不问),再用完 [CLOSEOUT_KEY]。
         */
        internal fun noticeKey(signal: Signal, intent: IntentGate.Intent?, extensions: Int): String {
            val read = intent == IntentGate.Intent.Read
            val asksUsed = extensions > READ_AUTO_EXTENSIONS + READ_BUDGET_ASKS
            return when {
                signal == Signal.Warn -> if (read && extensions >= READ_AUTO_EXTENSIONS + READ_BUDGET_ASKS) "budget_wrap_up" else "budget_warn"
                !read -> if (extensions <= WRITE_AUTO_EXTENSIONS) "budget_extended_write" else "budget_exceeded"
                extensions <= READ_AUTO_EXTENSIONS -> "budget_extended"
                !asksUsed -> "budget_exceeded"
                else -> CLOSEOUT_KEY
            }
        }

        /** 第 [extensions] 份预算是档位的几倍:1、2、4…,至多 [MAX_MULTIPLIER]。 */
        internal fun multiplier(extensions: Int): Int = (1 shl extensions.coerceIn(0, 30)).coerceAtMost(MAX_MULTIPLIER)
    }

    private val baseSteps = if (writes && tier == Tier.Quick) WRITE_QUICK_STEPS else tier.steps
    private val baseMinutes = if (writes && tier == Tier.Quick) WRITE_QUICK_MINUTES else tier.minutes

    /** 这一份的步数。 */
    val steps: Int get() = baseSteps * multiplier(extensions)
    /** 这一份的分钟数。 */
    val minutes: Int get() = baseMinutes * multiplier(extensions)

    fun check(step: Int, nowMs: Long): Signal? {
        val usedSteps = step - baseStep
        val usedMs = nowMs - baseMs
        val stepRatio = usedSteps.toDouble() / steps
        val timeRatio = usedMs.toDouble() / (minutes * 60_000L)
        val ratio = maxOf(stepRatio, timeRatio)
        if (unbounded) {
            if (ratio < 1.0) return null
            baseStep = step; baseMs = nowMs; warned = false; extensions++
            return Signal.Progress
        }
        if (ratio >= 1.0) {
            // 再给一份(上一份的两倍):用户说接着做就照这一份算,不再每步都提醒
            baseStep = step; baseMs = nowMs; warned = false; extensions++
            return Signal.Exceeded
        }
        if (!warned && ratio >= 0.8) { warned = true; return Signal.Warn }
        return null
    }

    /** 等用户的那段时间([ms])不算这一份预算的用时:用户慢慢回答不该让下一份一开始就用完。 */
    fun exclude(ms: Long) {
        if (ms > 0) baseMs += ms
    }

    /**
     * 迟到的目标说明换掉开局的兜底预算(0.7.3.10):换成 [tier] 档,已用的步数、时间(含扣掉的等用户时间)、续过几次照旧接着算,
     * 不从零重新计。
     */
    internal fun retier(tier: Tier, writes: Boolean, unbounded: Boolean, autoUsed: Int = 0): TierBudget =
        TierBudget(tier, startMs, writes, unbounded, if (extensions > 0) 0 else autoUsed).also {
            it.baseStep = baseStep; it.baseMs = baseMs; it.warned = warned; it.extensions = extensions
        }

    /** 运行时状态里的一行。 */
    fun line(step: Int, nowMs: Long): String {
        if (unbounded) {
            val total = ((nowMs - startMs) / 1000).coerceAtLeast(0)
            return "No step limit (${tier.wire}; the user asked to keep going until it is done): step $step, ${total / 60}m${total % 60}s so far"
        }
        val secs = ((nowMs - baseMs) / 1000).coerceAtLeast(0)
        return "Step limit (${tier.wire}): step ${step - baseStep} of about $steps, ${secs / 60}m${secs % 60}s of about $minutes min" +
            if (extensions > 0) " (extended $extensions×)" else ""
    }

    /** 已用的分钟数(从开工算)。 */
    fun elapsedMinutes(nowMs: Long): Long = (nowMs - startMs) / 60_000
}
