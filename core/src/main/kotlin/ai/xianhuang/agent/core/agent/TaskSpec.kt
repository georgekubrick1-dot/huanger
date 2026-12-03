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
) {
    /**
     * 并入场景技能的确认点与完成标准(去重,标准最多 [MAX_CRITERIA] 条)。只读任务不并技能的确认点:
     * 技能的确认点管的是动手那一步(「只让清理空间时卸载哪些 App」),只读请求里并进来,主模型读全后会照着去问一个没人要的问题
     * (铺量 #26:查存储读全后问要不要清理,空等 10 分钟)。
     */
    fun merge(confirmPoints: List<String>, criteria: List<String>): TaskSpec = copy(
        confirmFirst = (confirmFirst + confirmPoints.takeIf { intent != IntentGate.Intent.Read }.orEmpty())
            .map(String::trim).filter(String::isNotEmpty).distinct().take(MAX_LIST),
        doneCriteria = (doneCriteria + criteria).map(String::trim).filter(String::isNotEmpty).distinct().take(MAX_CRITERIA),
    )

    /** 给主模型看的目标说明(开局一次,更新后再给一次)。 */
    fun render(): String = buildString {
        appendLine("Goal: $goal")
        if (deliverable.isNotBlank()) appendLine("Deliverable: $deliverable")
        if (anchor.isNotBlank()) appendLine("Read first (existing state to build on): $anchor")
        if (constraints.isNotEmpty()) appendLine("Constraints: " + constraints.joinToString("; "))
        if (doneCriteria.isNotEmpty()) {
            appendLine("Done when (checked one by one before you stop):")
            doneCriteria.forEachIndexed { i, c -> appendLine("  ${i + 1}. $c") }
        }
        if (confirmFirst.isNotEmpty()) appendLine("Stop and ask the user first at: " + confirmFirst.joinToString("; "))
        if (missing.isNotEmpty()) appendLine("Missing information (ask with options if it changes the result; do the parts that do not depend on it first): " + missing.joinToString("; "))
        if (appHint.isNotBlank()) appendLine("Likely app: $appHint")
        val steps = if (intent == IntentGate.Intent.Act && tier == Tier.Quick) TierBudget.WRITE_QUICK_STEPS else tier.steps
        val minutes = if (intent == IntentGate.Intent.Act && tier == Tier.Quick) TierBudget.WRITE_QUICK_MINUTES else tier.minutes
        append("Tier: ${tier.wire} (step limit: about $steps planned steps / $minutes min)")
    }

    /** 给用户看的计划卡片正文(中文,界面直接显示)。 */
    fun planCard(): String = buildString {
        append("我打算这样做:\n")
        val steps = plan.ifEmpty { listOf(goal) }
        steps.forEachIndexed { i, s -> append("${i + 1}. ").append(s).append('\n') }
        if (confirmFirst.isNotEmpty()) append("会先问你:").append(confirmFirst.joinToString("、")).append('\n')
        append("大概 ").append(etaText()).append("。方向不对随时说。")
    }

    fun etaText(): String {
        val m = etaMinutes?.takeIf { it > 0 } ?: tier.minutes
        return if (m <= 1) "1 分钟" else "$m 分钟"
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
    }

    companion object {
        const val MAX_CRITERIA = 6
        const val MAX_LIST = 6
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
                budgetSource = one("budget_source"),
            )
        }
    }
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

    /** [memory]:这次任务带的记忆块(用户说过的偏好、固定要求);选 App、判断缺什么时用。 */
    suspend fun write(task: String, priorTurns: List<Turn>, scenarios: String?, nowLine: String, memory: String? = null): TaskSpec? {
        val prior = Conversation.context(priorTurns, maxTurns = 3, maxTokens = 800)
            ?.parts?.filterIsInstance<Part.Text>()?.joinToString("\n") { it.text }.orEmpty()
        val input = buildString {
            append(nowLine).append("\n\n")
            if (!scenarios.isNullOrBlank()) append("<scenario_skills>\n").append(scenarios).append("\n</scenario_skills>\n\n")
            if (!memory.isNullOrBlank()) append("<memory>\n").append(untag(memory)).append("\n</memory>\n\n")
            if (prior.isNotEmpty()) append("<earlier>\n").append(untag(prior)).append("\n</earlier>\n\n")
            append("<message>\n").append(untag(task)).append("\n</message>")
        }
        return ask(input)?.let { checkedBudgetSource(it, listOf(task) + priorTurns.filterNot(TopicScope::notUserTurn).map { turn -> turn.userText } + listOfNotNull(memory)) }
            ?.let { atLeastLongForCollecting(it, task) }?.let { notXianyu(it, task + "\n" + prior) }
            ?.let { namedToolIsRead(it, task) }?.let(::noStopsForReading)?.let { directForAlarmsAndEvents(it, task) }
            ?.let { agendaOnly(it, task) }?.let { userClock(it, task) }
    }

    suspend fun update(current: TaskSpec, words: String, nowLine: String): TaskSpec? {
        val input = buildString {
            append(nowLine).append("\n\n")
            append("<current_spec>\n").append(current.toJson().toString()).append("\n</current_spec>\n\n")
            append("The user added this while the task is running. Update the spec: keep what still holds, change the fields the new words change. ")
            append("The new words belong to this task; do not turn it into a discussion.\n\n")
            append("<message>\n").append(untag(words)).append("\n</message>")
        }
        val next = ask(input) ?: return null
        // 已经在办的事,插话不把它改成只讨论;技能没写时沿用
        val intent = if (next.intent == IntentGate.Intent.Discuss && current.intent != IntentGate.Intent.Discuss) current.intent else next.intent
        val normalized = noStopsForReading(next.copy(intent = intent, skills = next.skills.ifEmpty { current.skills }))
        val source = if (AgendaOnly.requested(words)) words else current.goal + "\n" + words
        return agendaOnly(normalized, source, AgendaOnly.requested(listOf(current.goal, words)))
    }

    private suspend fun ask(input: String): TaskSpec? {
        lastTimedOut = false
        val messages = listOf(Message(Role.User, listOf(Part.Text(input)), Author.User))
        for (candidate in listOfNotNull(judge, fallback)) {
            var timedOut = true
            val spec = try {
                withTimeoutOrNull(timeoutMs) {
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
            if (spec != null) return spec
            // 超时不再换下一个模型串行等:上游卡住时换谁都一样慢,按默认开始
            if (timedOut) { lastTimedOut = true; return null }
        }
        return null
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

        /** 开局写目标说明最多等多久;正常 1–3 秒,等不到就按默认开始(铺量 #41 每次等 8 秒才取消)。 */
        const val OPENING_TIMEOUT_MS = 4_000L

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

        private val TAG = Regex("</?\\s*(message|earlier|current_spec|scenario_skills|memory)\\s*>", RegexOption.IGNORE_CASE)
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
 */
class TierBudget(val tier: Tier, private val startMs: Long, private val writes: Boolean = false) {
    private var baseStep = 0
    private var baseMs = startMs
    private var warned = false
    var extensions = 0
        private set

    enum class Signal { Warn, Exceeded }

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

    /** 运行时状态里的一行。 */
    fun line(step: Int, nowMs: Long): String {
        val secs = ((nowMs - baseMs) / 1000).coerceAtLeast(0)
        return "Step limit (${tier.wire}): step ${step - baseStep} of about $steps, ${secs / 60}m${secs % 60}s of about $minutes min" +
            if (extensions > 0) " (extended $extensions×)" else ""
    }

    /** 已用的分钟数(从开工算)。 */
    fun elapsedMinutes(nowMs: Long): Long = (nowMs - startMs) / 60_000
}
