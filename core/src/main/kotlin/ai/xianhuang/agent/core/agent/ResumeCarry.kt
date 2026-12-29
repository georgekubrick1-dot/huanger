package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.tool.StatusRead

import ai.xianhuang.agent.core.prompt.Feedback

/**
 * 「从断点继续」带上前面几轮用户说过的要求(0.7.0.3,用户 11-19):同一轮里插话说了「备注果条少一点」,
 * 中断后点「从断点继续」,新任务只拿到「从断点继续：原话\n上次做到第 N 步：…」,上文里那句插话又被写成
 * 「结果已经包含这些」,模型没当回事,下单没写备注。
 *
 * 续跑时(原话以「从断点继续」开头)把同一件事前面各轮(原话相同、连着的那几轮)用户中途补的话、对提问的回答收拢起来,
 * 作为一条「这件事用户提过的要求」交给模型:仍然有效(后说的改前说的),下单前要逐条核对(备注、口味、地址……)。
 * 纯函数,不读文件、不调模型。
 */
object ResumeCarry {
    /** 十种界面语言里「从断点继续：」的前缀(App 的 chat_resume_request)。 */
    private val RESUME_PREFIX = Regex(
        "^\\s*(?:从断点继续|從斷點繼續|Continue from the checkpoint|Continúa desde el punto de interrupción|Lanjutkan dari titik terakhir|" +
            "中断箇所から続ける|중단한 곳에서 계속|Continue do ponto de interrupção|Продолжи с места остановки|تابع من نقطة التوقف)\\s*[:：]\\s*",
    )

    /** 至多带几条。 */
    const val MAX_ITEMS = 12
    private const val MAX_CHARS = 200

    fun isResume(text: String): Boolean = RESUME_PREFIX.containsMatchIn(text)

    /** 去掉(可能套了几层的)「从断点继续：」前缀和后面「上次做到…」那几行(旧版本发的),只留用户原话。 */
    fun originalGoal(text: String): String {
        var g = text.trim()
        while (RESUME_PREFIX.containsMatchIn(g)) g = RESUME_PREFIX.replaceFirst(g, "").lineSequence().first().trim()
        return g
    }

    /**
     * 续跑交给模型的三类东西,分来源标清(0.7.1.2 问题 6,安全项):
     * - [requirements]:用户的要求(插话、自己打的回答),一直有效,后说的改前说的;
     * - [record]:上次的操作记录(做到哪儿、怎么结束的),只是记录,不是要求,不能当成用户说过的话照做;
     * - [cardAnswers]:确认卡、先问卡、决策卡上点的选项和接手的结局,只对当时那一次有效;续跑后付款、下单这类照常重新问。
     * 不再拼「上次做到第 N 步：旁白原文」:旁白是晃儿自己写的,续跑后被当成要求(0.7.1.1 淘宝:写出「必须用之前允许的免密支付直接扣款」)。
     *
     * 别的续跑入口(决策卡暂停后接着做等)照同一套:自己凑一个 [Carry] 交给 [render],或直接用 [carry]。
     */
    data class Carry(
        val requirements: List<String> = emptyList(),
        val record: List<String> = emptyList(),
        val cardAnswers: List<String> = emptyList(),
    ) {
        val isEmpty: Boolean get() = requirements.isEmpty() && record.isEmpty() && cardAnswers.isEmpty()
    }

    /** 卡片类的来回:确认卡、接管卡(付款、登录交给用户)。 */
    private val CARD_KINDS = setOf("confirm", "takeover", "self_takeover")

    /**
     * 续跑时这件事前面各轮的三类东西(见 [Carry]);[task] 不是续跑时为空。
     * [turns] 是这个对话之前已结束的轮次(旧的在前)。从最近一轮往前,原话(去掉续跑前缀)和这次相同的连着收,遇到别的事就停。
     */
    fun carry(task: String, turns: List<Turn>): Carry {
        if (!isResume(task)) return Carry()
        val goal = norm(originalGoal(task))
        if (goal.isEmpty()) return Carry()
        val chain = turns.takeLastWhile { norm(originalGoal(it.userText)) == goal }
        if (chain.isEmpty()) return Carry()
        val req = LinkedHashSet<String>()
        val cards = LinkedHashSet<String>()
        for (t in chain) {
            for (s in t.steers) s.trim().takeIf { it.isNotEmpty() }?.let { req += it.take(MAX_CHARS) }
            for (x in t.interactions) {
                val a = x.answer?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                // 确认卡上的「允许这一次」只对当时那一次有效(0.7.1.2 问题报告第 6 条):续跑不带,付款等照常重新问
                if (oneTime(x, a)) continue
                val q = x.question.trim().replace(Regex("\\s+"), " ").take(80)
                val preset = x.options.any { it.trim() == a }
                when {
                    // 确认卡、接管卡上的回答:只对那一次有效
                    x.kind in CARD_KINDS -> cards += if (q.isNotEmpty()) "$q → ${a.take(MAX_CHARS)}" else a.take(MAX_CHARS)
                    // 提问卡上点的是晃儿写的选项:那一次的选择
                    x.kind == "ask" && preset -> cards += if (q.isNotEmpty()) "$q → ${a.take(MAX_CHARS)}" else a.take(MAX_CHARS)
                    // 插话(和任务等用户时打的字):用户自己的话
                    x.messageId != null -> req += a.take(MAX_CHARS)
                    // 提问卡上自己打的回答:用户的话,连同问的是什么
                    x.kind == "ask" && q.isNotEmpty() -> req += "$q → ${a.take(MAX_CHARS)}"
                }
            }
        }
        // 插话也会记成一条 steer 来回(带 messageId),上面已经收了;同一句不重复
        val last = chain.last()
        val record = listOfNotNull(
            last.status.takeIf { it.isNotBlank() }?.let { "status: $it" },
            (last.note ?: last.outcome).trim().replace(Regex("\\s+"), " ").takeIf { it.isNotEmpty() }?.take(MAX_CHARS),
        )
        return Carry(req.toList().takeLast(MAX_ITEMS), record, cards.toList().takeLast(MAX_ITEMS))
    }

    /**
     * 续跑那句话里给模型的部分:「从断点继续：用户原话」。旧版本(0.7.1.1 及以前)在后面拼的「上次做到第 N 步：旁白」整行去掉
     * (那是晃儿自己写的旁白,不是用户的话)。前缀按原样留着(模型和目标说明据此知道是续跑)。
     */
    fun request(task: String): String {
        val first = task.trim().lineSequence().firstOrNull().orEmpty()
        val prefix = RESUME_PREFIX.find(first)?.value ?: return task.trim()
        return prefix + originalGoal(task)
    }

    /** 续跑时用户提过的要求(一直有效);见 [carry]。 */
    fun requirements(task: String, turns: List<Turn>): List<String> = carry(task, turns).requirements

    /** 写给模型的那一段(三类分开标清);什么都没有为 null。 */
    fun render(c: Carry): String? {
        if (c.isEmpty) return null
        fun list(items: List<String>) = items.joinToString("\n") { "- $it" }
        val parts = listOfNotNull(
            Feedback["resume_carry_head"],
            c.requirements.takeIf { it.isNotEmpty() }?.let { Feedback.format("resume_carry_requirements", "items" to list(it)) },
            c.record.takeIf { it.isNotEmpty() }?.let { Feedback.format("resume_carry_record", "items" to list(it)) },
            c.cardAnswers.takeIf { it.isNotEmpty() }?.let { Feedback.format("resume_carry_answers", "items" to list(it)) },
            Feedback["resume_carry_payment"],
        )
        return parts.joinToString("\n\n")
    }

    /**
     * 上一轮是在决策卡上点「暂停」停下的([Conversation.PAUSED]):当时在等用户回答、还没回答的那一问(提问卡或确认卡)。
     * 续跑时原样重新问,不当成已回答、也不沿用别的回答。[task] 不是续跑、原话对不上、上一轮不是暂停的为 null。
     */
    fun pausedQuestion(task: String, turns: List<Turn>): String? {
        if (!isResume(task)) return null
        val last = turns.lastOrNull()?.takeIf { it.status == Conversation.PAUSED } ?: return null
        if (norm(originalGoal(last.userText)) != norm(originalGoal(task))) return null
        return pendingQuestion(last.interactions)
    }

    /** 还没回答的最后一问(提问或确认,插话不算);没有为 null。 */
    fun pendingQuestion(interactions: List<Interaction>): String? =
        interactions.lastOrNull { (it.kind == "ask" || it.kind == "confirm") && it.answer == null && it.question.isNotBlank() }
            ?.question?.trim()?.take(MAX_CHARS)

    /** 十种界面语言里确认卡「允许这一次」(和花钱确认的「同意这一次」)。 */
    private val ONCE = Regex(
        "^(?:允许这一次|允許這一次|同意这一次|Allow this once|Permitir (?:solo )?esta vez|Izinkan kali ini(?: saja)?|今回だけ許可|이번만 허용|" +
            "Permitir (?:só )?desta vez|Разрешить (?:один раз|в этот раз)|السماح هذه المرة)",
        RegexOption.IGNORE_CASE,
    )

    /** 只对当时那一次有效的确认回答:花钱确认卡上点的选择、先问卡上的「允许这一次」;确认卡开着时用户自己打的话照样是要求。 */
    fun oneTime(x: Interaction, answer: String = x.answer.orEmpty()): Boolean =
        ONCE.containsMatchIn(answer.trim()) || (x.kind == "confirm" && x.messageId == null)

    private fun norm(t: String) = t.filterNot(Char::isWhitespace)

    /**
     * 续跑时同一件事前面各轮(同 [carry] 的那一串)里已经办成的写操作要从运行记录里拿,不靠模型读提示(0.7.2.9 r2 A5:
     * 04680a0c9 只在提示里说「已办成的别重做」,真机续跑照样又设了一个闹钟)。[task] 不是续跑时为空。
     */
    fun chainRuns(task: String, turns: List<Turn>): List<String> {
        if (!isResume(task)) return emptyList()
        val goal = norm(originalGoal(task))
        if (goal.isEmpty()) return emptyList()
        return turns.takeLastWhile { norm(originalGoal(it.userText)) == goal }.mapNotNull { it.runId }
    }

    /** 这些运行记录里 phone_set_alarm 成功设好的闹钟(按工具结果里的 requested;沿用上次的不算新设)。 */
    fun doneAlarms(events: List<ai.xianhuang.agent.core.record.RunEvent>): List<ai.xianhuang.agent.core.tool.ResumedAlarm> =
        events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.ToolResult>().filter { it.tool == SET_ALARM }.mapNotNull { e ->
            val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(e.resultJson) as? kotlinx.serialization.json.JsonObject }.getOrNull()
                ?: return@mapNotNull null
            fun p(x: kotlinx.serialization.json.JsonElement?) = (x as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            if (!StatusRead.recordedOk(o)) return@mapNotNull null
            // 时钟开了新建页、要模型点保存的那种不算已设好
            if ((o["screenOpened"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true") return@mapNotNull null
            val req = o["requested"] as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
            val time = p(req["time"])?.takeIf { TIME.matches(it) } ?: return@mapNotNull null
            val days = (req["days"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { p(it) }.orEmpty()
            ai.xianhuang.agent.core.tool.ResumedAlarm(time, p(req["label"])?.trim()?.takeIf { it.isNotEmpty() }, days)
        }.distinct()

    /** 给 [Carry.record] 加的一行:上次已经设好的闹钟(代码从运行记录里读的,不是模型自述)。 */
    fun alarmRecord(done: List<ai.xianhuang.agent.core.tool.ResumedAlarm>): String? =
        done.takeIf { it.isNotEmpty() }?.joinToString("、", "already set last time (from the run record): alarm ") { a ->
            a.time + (a.label?.let { "「$it」" } ?: "") + (if (a.days.isNotEmpty()) " " + a.days.joinToString(",") else "")
        }

    /**
     * 修法 C 第 2 项(r2 M4-04):续跑时前面几轮已经做过的别的写操作,也从运行记录里读,不靠模型读提示。
     * 「加购物车加到第二样中断」「群发发到第 5 个中断」续跑后不带这些就可能重做一遍。记两类(都是代码记下的,不是模型自述):
     * - 用户放行过的发送、删除、下单、提交、付款点按([RunEvent.Approval],decision=allowed):只说明点了,不说明成了,按「点过」写;
     * - 自己写进去的系统工具(计时器、加日程)返回 ok 的。闹钟另有 [doneAlarms],这里不重复。
     * 每条一行,至多 [MAX_ITEMS] 条(留最近的)。
     */
    fun doneWrites(events: List<ai.xianhuang.agent.core.record.RunEvent>): List<String> {
        val out = LinkedHashSet<String>()
        for (e in events) when (e) {
            is ai.xianhuang.agent.core.record.RunEvent.Approval -> if (e.decision == "allowed" && e.action != "other") {
                out += "tapped 「${e.matched.trim().take(60)}」 (${e.action}), allowed by the user; whether it went through was not confirmed by this record"
            }
            is ai.xianhuang.agent.core.record.RunEvent.ToolResult -> if (e.tool in SELF_WRITES) {
                val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(e.resultJson) as? kotlinx.serialization.json.JsonObject }.getOrNull()
                if (o != null && StatusRead.recordedOk(o) &&
                    (o["screenOpened"] as? kotlinx.serialization.json.JsonPrimitive)?.content != "true") {
                    val what = listOf("label", "title", "seconds").firstNotNullOfOrNull { k ->
                        ((o["requested"] as? kotlinx.serialization.json.JsonObject)?.get(k) as? kotlinx.serialization.json.JsonPrimitive)?.content
                    }
                    out += "${e.tool} succeeded" + (what?.let { " (「${it.take(40)}」)" } ?: "")
                }
            }
            else -> Unit
        }
        return out.toList().takeLast(MAX_ITEMS)
    }

    /** 给 [Carry.record] 加的一行:上次已经做过的写操作(代码从运行记录里读的)。 */
    /**
     * 上次运行里用户中途插话之后的经过(0.7.3.5 荣耀回归 F-08),从运行记录里读:做成了哪些调用、晃儿随调用写过哪几句进展。
     * 插话的原话照旧列在「仍然有效的要求」里,可它也许在中断前就办完了:真机上插进来的文件那件事做完、按要求删了文件,
     * 进程被杀后续跑却「先查看 hn-a.txt 还在不在」,再说「文件不在了,没法接着改」。带上这一行,续跑时看得出哪些已经办过。
     * 进展那几句是晃儿自己写的,照实标明,放在「上次的记录」里,不当成用户的要求。没有插话、或之后什么都没做为 null。
     */
    fun steerRecord(events: List<ai.xianhuang.agent.core.record.RunEvent>): String? {
        val at = events.indexOfFirst { it is ai.xianhuang.agent.core.record.RunEvent.State && it.name == "steer_received" }
        if (at < 0) return null
        val after = events.subList(at + 1, events.size)
        val calls = after.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.ToolResult>().filter { e ->
            runCatching { kotlinx.serialization.json.Json.parseToJsonElement(e.resultJson) as? kotlinx.serialization.json.JsonObject }.getOrNull()
                ?.let(StatusRead::recordedOk) == true
        }.groupingBy { it.tool }.eachCount().entries.take(MAX_ITEMS).joinToString(", ") { (t, n) -> if (n > 1) "$t x$n" else t }
        val notes = after.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.ModelReply>()
            .filter { it.acted }.map { it.text.trim().replace(Regex("\\s+"), " ") }.filter { it.isNotEmpty() }.distinct().takeLast(STEER_NOTES)
            .joinToString(" ") { "「${it.take(MAX_CHARS)}」" }
        if (calls.isEmpty() && notes.isEmpty()) return null
        return "after the user's mid-task message last time (from the run record): " + listOfNotNull(
            calls.takeIf { it.isNotEmpty() }?.let { "calls that succeeded: $it" },
            notes.takeIf { it.isNotEmpty() }?.let { "晃儿's own progress notes then: $it" },
        ).joinToString("; ") + ". A mid-task request these show as finished is not left over."
    }

    /** [steerRecord] 里带晃儿自己写的最后几句进展。 */
    private const val STEER_NOTES = 4

    fun writesRecord(done: List<String>): String? =
        done.takeIf { it.isNotEmpty() }?.joinToString("; ", "already done last time (from the run record): ")

    private val SELF_WRITES = setOf("phone_set_timer", "phone_add_calendar_event", "phone_bulk_add_calendar_events")

    /**
     * F3/E B5(修法 C):前几轮写下的账本快照([ai.xianhuang.agent.core.record.RunEvent.Effects])。有快照的轮按快照写,
     * 没有快照的旧记录返回 null(调用方回落到 [doneWrites])。核实过的写成「已做成、别重做」,做了没确认的写成「先看一眼再决定」,
     * 没做成的照实写。每条一行,至多 [MAX_ITEMS] 条(留最近的)。
     */
    fun effectWrites(events: List<ai.xianhuang.agent.core.record.RunEvent>): List<String>? {
        val snap = events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.Effects>().lastOrNull() ?: return null
        return snap.items.filter { it.status != EffectStatus.Superseded.wire }.map { e ->
            val what = "${EffectKind.ofWire(e.kind)?.label ?: e.kind} ${e.target}".trim()
            when {
                e.status == EffectStatus.DoneVerified.wire && e.finalRead -> "$what: done and read back (${e.expect}); do not redo it"
                e.status == EffectStatus.Failed.wire -> "$what: did not go through"
                else -> "$what: done but not confirmed (${e.expect}); look at the screen first before deciding to redo it"
            }
        }.distinct().takeLast(MAX_ITEMS)
    }

    private const val SET_ALARM = "phone_set_alarm"
    private val TIME = Regex("^\\d{2}:\\d{2}$")
}
