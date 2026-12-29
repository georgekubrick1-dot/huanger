package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.action.ActionRisk
import ai.xianhuang.agent.core.agenda.AgendaOnly
import ai.xianhuang.agent.core.agenda.CycleCareControl
import ai.xianhuang.agent.core.trigger.PlanOwner
import ai.xianhuang.agent.core.action.Risk as ApprovalRisk
import ai.xianhuang.agent.core.observation.Untrusted
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.int
import ai.xianhuang.agent.core.tool.bool
import ai.xianhuang.agent.core.tool.okObj
import ai.xianhuang.agent.core.tool.notDoneObj
import ai.xianhuang.agent.core.tool.markRefused
import ai.xianhuang.agent.core.tool.markVerified
import ai.xianhuang.agent.core.tool.str
import ai.xianhuang.agent.core.tool.strArray
import ai.xianhuang.agent.core.trigger.ConditionNotify
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.nextCalendarAt
import ai.xianhuang.agent.core.trigger.normalizedCalendarTimes
import ai.xianhuang.agent.core.trigger.upcoming
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlin.random.Random
import kotlin.random.nextInt
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

internal object ScheduleTask : AgentTool {
    override val verb = Verb.ScheduleTask
    override val risk = Risk.External
    override val approvalRisk = ApprovalRisk(ActionRisk.External)
    override val offScreen = true
    override val logged = true
    override val def = ToolDef("schedule_task", Prompts.tool("schedule_task"), mapOf(
        "op" to str("create (default), list, edit, pause, resume, delete, run_now, or reschedule.",
            listOf("create", "list", "edit", "pause", "resume", "delete", "run_now", "reschedule")),
        "triggerId" to str("Plan ID returned by list or create; required for edit/pause/resume/delete/run_now/reschedule."),
        "goal" to str("What to do when the time arrives."),
        "at" to str("Optional first time as ISO 8601 with the UTC offset shown in Local time (e.g. 2026-11-10T16:38:00+08:00), never Z unless the offset is +00:00. Required on create unless repeatAt or repeatTimes is given."),
        "intervalMinutes" to int("Repeat interval in minutes; omit for one time. For edit only, 0 removes the interval; pass a future at with it.", 0, 525600),
        "repeatAt" to str("Daily local clock time HH:mm, e.g. 09:00. Use for 'every day at 9' rather than a 1440-minute interval; only when the user asks to repeat, a named day like tomorrow is a one-time at. For edit only, an empty string removes calendar repetition."),
        "repeatTimes" to strArray("Several daily local clock times HH:mm in ONE plan, e.g. [\"08:00\",\"20:00\"] for 'morning and evening'. Instead of repeatAt, not with it. For edit, [] removes calendar repetition.", MAX_CLOCKS),
        "repeatZone" to str("IANA time zone for repeatAt/repeatTimes, e.g. Asia/Shanghai; defaults to this device's zone."),
        "weekdays" to strArray("Optional days for repeatAt/repeatTimes: MON,TUE,WED,THU,FRI,SAT,SUN. Omit for every day; for edit, [] means every day.", 7),
        "condition" to str("Optional read only condition to check using web or sandbox before running the goal. For edit, an empty string removes it."),
        "notifyWhen" to str("With condition: becomes_met (default) runs the goal only when the condition changes from not met to met; each_time_met runs it on every check that finds it met.",
            listOf("becomes_met", "each_time_met")),
        "cooldownMinutes" to int("With condition: minimum minutes between two runs of the goal; a met check inside the cooldown is skipped, and the next check after it ends can run the goal. For edit, 0 removes it.", 0, 525600),
        "reminder" to str("Optional fixed reminder text. If provided, deliver it directly at the scheduled time without running the model. For edit, an empty string turns it back into a normal task."),
        "allowDuplicate" to bool("Create even if an active task already does the same thing at the same time; only after the user asked for a second one."),
        "whenIdle" to bool("If true, run only while no foreground task is active; the watchdog retries while busy."),
        "enabled" to bool("edit only: true also resumes a paused plan, false pauses it; omit to keep its paused/enabled state."),
    ), emptyList())

    /**
     * 本机所有计划,当前对话的排前面、按 id 去重。计划按设备全局管理(抽屉里建的计划各挂在一个新对话下),
     * 宿主的 list 已经不按对话过滤,再拼 all() 会重复;宿主没实现 all() 时退回 list(移植上游 Mika #478)。
     */
    private fun plansOf(admin: ai.xianhuang.agent.core.trigger.ScheduleAdmin, thread: String): List<TriggerDefinition> =
        (admin.list(thread) + admin.all()).distinctBy { it.id }

    /** ISO 时间:带偏移按偏移;没带偏移的当本机本地时间(不当 UTC)。 */
    internal fun parseAt(text: String, zone: ZoneId = ZoneId.systemDefault()): Long =
        PlanAdd.parseTime(text.trim()) ?: java.time.LocalDateTime.parse(text.trim()).atZone(zone).toInstant().toEpochMilli()

    override fun available(ctx: ToolContext) = ctx.config.scheduleTrigger != null || ctx.config.scheduleAdmin != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution = capRefusal(perform(a, ctx), ctx)

    /** 同一原因被拒到第几次起算失败(第 1、2 次照旧只是拒绝,不算失败)。 */
    internal const val REFUSAL_CAP = 3

    /**
     * 0.7.3.8(R1 问题 4):「记：周五交房租」模型认定是每周五,repeat_not_requested 被拒 11 次、repeat_clock_conflict 3 次,
     * 一直重试——拒绝不算失败(counts_as_failure:false),每次都把守卫的连续失败数清零,拦不住。
     * 本任务里同一原因第 [REFUSAL_CAP] 次被拒起,结果改成算失败、不可恢复,错误码统一为 schedule_refused_again:
     * 连着几次就走守卫已有的不可恢复阶梯(第 1 次提醒、第 3 次叫停,叫停后照常收尾说明)。
     * 只多算失败,不放行任何原来拒的调用;换了参数、不再被拒的调用照常办。
     */
    private fun capRefusal(r: ToolExecution, ctx: ToolContext): ToolExecution {
        val c = r.content
        if ((c["status"] as? JsonPrimitive)?.contentOrNull != "refused") return r
        val reason = (c["reason"] as? JsonPrimitive)?.contentOrNull ?: return r
        val n = (ctx.scheduleRefusals[reason] ?: 0) + 1
        ctx.scheduleRefusals[reason] = n
        if (n < REFUSAL_CAP) return r
        return r.with(content = JsonObject(c + buildJsonObject {
            // 原因和原来的说明照旧留着;错误码和次数是给守卫、也是给模型的事实
            put("counts_as_failure", true); put("recoverable", false); put("error", REFUSED_AGAIN); put("refusedTimes", n)
        }))
    }

    private const val REFUSED_AGAIN = "schedule_refused_again"

    /** 用户的话(本对话各句;没有时用任务目标)。 */
    private fun userWords(ctx: ToolContext) = ctx.config.utterances?.all?.takeIf { it.isNotEmpty() } ?: listOfNotNull(ctx.config.runSpec?.goal)

    /** 用户点名了某一天、没说重复,却要按钟点重复:说清会怎样重复(每天还是每周几)。 */
    private fun repeatNotRequested(days: List<Int>) = Feedback.format("schedule.repeat_not_requested",
        "every" to if (days.isEmpty()) "every day" else "every " + days.joinToString("/") { DAYS[it - 1] })

    private suspend fun perform(a: Args, ctx: ToolContext): ToolExecution {
        val thread = ctx.config.conversationId ?: return ToolExecution(notDoneObj { markRefused(); put("scheduled", false); put("reason", "no_thread") })
        val op = a.str("op") ?: "create"
        if (op != "create") {
            val admin = ctx.config.scheduleAdmin ?: return ToolExecution(notDoneObj { markRefused(); put("reason", "unavailable") })
            if (op == "list") return ToolExecution(okObj {
                put("plans", buildJsonArray { plansOf(admin, thread).forEach { plan ->
                    add(buildJsonObject {
                        put("id", plan.id); put("threadId", plan.threadId); put("enabled", plan.enabled)
                        // 谁建的、哪一组、该用哪个工具改(0.7.1.2):系统建的计划 goal 是内部指令,只给一行标题
                        val owner = PlanOwner.of(plan)
                        put("owner", owner); plan.group?.let { put("group", it) }
                        val title = PlanOwner.title(plan)
                        if (title != null) put("title", title) else put("goal", plan.goal)
                        when (owner) {
                            PlanOwner.CYCLE_CARE -> put("manage", Feedback["schedule.manage_cycle_care"])
                            PlanOwner.ORDER_FOLLOWUP -> put("manage", Feedback["schedule.manage_order_followup"])
                            PlanOwner.SYSTEM -> put("manage", Feedback["schedule.manage_system"])
                        }
                        put("nextAtMs", plan.nextAtMs); put("nextAt", Instant.ofEpochMilli(plan.nextAtMs).toString())
                        plan.reminderText?.let { put("reminder", it) }
                        plan.intervalMs?.let { put("intervalMinutes", it / 60_000) }
                        clocks(plan)
                        plan.calendarZone?.let { put("repeatZone", it) }
                        if (plan.calendarDays.isNotEmpty()) put("weekdays", buildJsonArray { plan.calendarDays.forEach { add(JsonPrimitive(DAYS[it - 1])) } })
                        plan.conditionGoal?.let { put("condition", it); put("notifyWhen", plan.notifyWhen.wire) }
                        plan.cooldownMs?.let { put("cooldownMinutes", it / 60_000) }
                        plan.lastValue?.let { put("lastValue", Untrusted.wrap(it)) }
                        plan.baselineValue?.let { put("baselineValue", Untrusted.wrap(it)) }
                    })
                } })
            })
            val id = a.str("triggerId") ?: return ToolExecution(notDoneObj { markRefused(); put("changed", false); put("reason", "missing_trigger_id") })
            val limits = ctx.config.scheduleLimits
            if (op == "edit") return edit(a, ctx, admin, thread, id)
            if (op == "resume" && plansOf(admin, thread).any { it.id == id && !it.enabled } &&
                (admin.enabledCount() ?: 0) >= limits.maxSchedules) return ToolExecution(notDoneObj { markRefused();
                put("changed", false); put("reason", "too_many_schedules"); put("maxSchedules", limits.maxSchedules)
            })
            // 删提醒前先记下它:同一轮 plan_add 记的同名安排要一起删(ReminderAgenda)
            val doomed = if (op == "delete") plansOf(admin, thread).firstOrNull { it.id == id } else null
            // 经期关怀的提醒:暂停 / 恢复整组走关怀自己的开关(单条停了,下次推算又会排回来)
            val cyclePort = ctx.config.cycleCare?.takeIf { CycleCareControl.stageOf(id) != null }
            val now = System.currentTimeMillis()
            var rescheduledAt: Long? = null
            val changed = when (op) {
                // 成没成看状态有没有写进去,不看撤了几条 / 有没有新排上(T-23)
                "pause" -> if (cyclePort != null) { CycleCareControl.paused(cyclePort); true } else admin.setEnabled(thread, id, false)
                "resume" -> if (cyclePort != null) CycleCareControl.resumed(cyclePort, thread, now) else admin.setEnabled(thread, id, true)
                "delete" -> admin.remove(thread, id) || admin.removeAny(id)
                "run_now" -> admin.runNow(thread, id)
                "reschedule" -> {
                    val at = runCatching { parseAt(a.str("at") ?: error("missing time")) }.getOrNull()
                        ?: return ToolExecution(notDoneObj { markRefused(); put("changed", false); put("reason", "invalid_time") })
                    if (at <= now) return ToolExecution(notDoneObj { markRefused(); put("changed", false); put("reason", "time_not_future") })
                    rescheduledAt = offMinute(at)
                    admin.reschedule(thread, id, rescheduledAt)
                }
                else -> return ToolExecution(notDoneObj { markRefused(); put("changed", false); put("reason", "invalid_op") })
            }
            // 用户改期 / 删掉的经期提醒记下来,之后的推算不按旧值排回去;删了的不自动排下一阶段(T-21);
            // 记不下(没有锚点)如实报 remembered=false(T-22)
            val remembered = if (changed && cyclePort != null) when (op) {
                "reschedule" -> CycleCareControl.moved(cyclePort, id, rescheduledAt!!)
                "delete" -> CycleCareControl.deleted(cyclePort, id)
                else -> null
            } else null
            val agendaRemoved = if (changed && doomed != null) ctx.config.agendaStore?.let { ReminderAgenda.removeLinked(doomed, it) }.orEmpty() else emptyList()
            return ToolExecution((if (changed) ::okObj else ::notDoneObj) {
                put("changed", changed)
                // F3E B4:改动是定时任务库自己返回改成了(本应用存储,按编号核实);没改成是 refused
                if (changed) markVerified("store_id", "$op $id", storeExpect(id, op)) else markRefused()
                if (cyclePort != null && changed) {
                    put("owner", PlanOwner.CYCLE_CARE)
                    when (op) {
                        "reschedule" -> put("remembered", remembered == true)
                        // 只如实说:这一阶段跳过了,没有排新的;怎么跟用户说由技能决定
                        // T-21 去掉硬编码:排没排新的、还剩哪条,都按删完之后计划库里的实际情况给(evidence 里也列出)
                        "delete" -> {
                            val left = cyclePort.allTriggers().filter { it.enabled && it.group == ai.xianhuang.agent.core.agenda.CycleCareFollowup.GROUP && it.id != id }
                            put("remembered", remembered == true); put("stageSkipped", remembered == true)
                            put("nextCycleReminderScheduled", left.isNotEmpty())
                            markVerified("store_id", "deleted $id; cycle reminders left: " + left.joinToString(",") { it.id }.ifEmpty { "none" }, storeExpect(id, op))
                        }
                        "pause" -> put("cycleCareActive", false)
                        "resume" -> put("cycleCareActive", true)
                    }
                }
                if (agendaRemoved.isNotEmpty()) put("agendaRemoved", buildJsonArray { agendaRemoved.forEach { add(JsonPrimitive(it)) } })
                // 计划在、却没改成:只有恢复认领过(跑过或正在跑)的一次性计划会这样
                if (!changed) put("reason", if (op == "resume" && plansOf(admin, thread).any { it.id == id }) "already_ran" else "plan_not_found")
            })
        }
        val userWords = userWords(ctx)
        if (AgendaOnly.requested(userWords)) return ToolExecution(notDoneObj { markRefused();
            put("scheduled", false); put("reason", "agenda_record_only")
            put("message", Feedback["agenda.record_only"])
        })
        val goal = a.str("goal", max = 4000) ?: return ToolExecution(notDoneObj { markRefused(); put("scheduled", false); put("reason", "missing_goal") })
        // 本次已用 order_followup 建了外卖跟进:再用普通计划给同一单加查单/提醒,会多出一条不受只看不办约束的运行
        if (ctx.followupGroups.isNotEmpty()) return ToolExecution(notDoneObj { markRefused();
            put("scheduled", false); put("reason", "covered_by_order_followup")
            put("message", "This order already has its follow-ups from order_followup (a look-only check before the expected time and a question after). " +
                "Do not add other scheduled tasks for it; tell the user what order_followup created.")
        })
        val first = a.str("at")
        val limits = ctx.config.scheduleLimits
        val rawTimes = a.strList("repeatTimes", 1, MAX_CLOCKS, itemMax = 8)
        val rawAt = a.str("repeatAt")
        if (rawAt != null && rawTimes != null) return ToolExecution(notDoneObj { markRefused(); put("scheduled", false); put("reason", "repeat_clock_conflict") })
        val clocks = try { checkedClocks(rawTimes ?: rawAt?.let(::listOf), limits.minIntervalMinutes) } catch (e: PlanError) {
            return ToolExecution(notDoneObj { markRefused(); put("scheduled", false); put("reason", e.reason); e.message?.let { put("message", it) } })
        }
        val repeatAt = clocks?.first()
        // 用户点名了某一天(明天、周五)却没说重复:按钟点重复的计划会天天提醒(0.6.14 Note 13R「明天」建成「每天」)。
        // 一次性的计划只有一个时刻,几个时刻就建几条,各给 at。
        // 0.7.3.8:说明按实际的重复方式写(带 weekdays 的是每周几,不是每天;R1 r4 原句写「每天」,对不上模型要建的每周五)
        if (clocks != null && ai.xianhuang.agent.core.trigger.RepeatRequest.oneDayOnly(userWords)) return ToolExecution(notDoneObj { markRefused();
            put("scheduled", false); put("reason", "repeat_not_requested")
            put("message", repeatNotRequested(weekdayNumbers(a)))
        })
        val interval = a.int("intervalMinutes", 1, 525600)?.toLong()?.times(60_000)
        if (repeatAt != null && interval != null) return ToolExecution(notDoneObj { markRefused();
            put("scheduled", false); put("reason", "repeat_and_interval_conflict")
        })
        if (interval != null && interval < limits.minIntervalMinutes * 60_000L) return ToolExecution(notDoneObj { markRefused();
            put("scheduled", false); put("reason", "interval_too_short"); put("minIntervalMinutes", limits.minIntervalMinutes)
            put("message", "Repeating tasks must be at least ${limits.minIntervalMinutes} minutes apart. Tell the user and offer that interval instead.")
        })
        val enabled = ctx.config.scheduleAdmin?.enabledCount()
        if (enabled != null && enabled >= limits.maxSchedules) return ToolExecution(notDoneObj { markRefused();
            put("scheduled", false); put("reason", "too_many_schedules"); put("maxSchedules", limits.maxSchedules)
            put("message", "The user already has $enabled active scheduled tasks, the limit is ${limits.maxSchedules}. " +
                "List them and ask which one to pause or delete first; the user can also pause or delete them in Huanger: 日程 › 定时任务, tap a task.")
            ctx.config.scheduleAdmin?.all()?.filter { it.enabled }?.takeIf { it.isNotEmpty() }?.let { active ->
                put("active", buildJsonArray { active.forEach { add(brief(it)) } })
            }
        })
        val zone = a.str("repeatZone") ?: ZoneId.systemDefault().id
        val days = a.strList("weekdays", 1, 7)?.map { day ->
            DAYS.indexOf(day.uppercase()) + 1
        }.orEmpty()
        if (days.any { it == 0 } || (repeatAt == null && days.isNotEmpty())) return ToolExecution(notDoneObj { markRefused();
            put("scheduled", false); put("reason", "invalid_weekdays")
        })
        // 不在整分那一秒触发:日历计划每天错开同样的几秒,其余的首次时间落在整分上就往后挪几秒
        val jitter = if (repeatAt != null) Random.nextInt(JITTER_SECONDS) else 0
        val at = runCatching {
            val firstMs = first?.let { parseAt(it) }
            if (repeatAt == null) offMinute(firstMs ?: error("missing time"))
            else {
                ZoneId.of(zone)
                nextCalendarAt(clocks, zone, days, maxOf(System.currentTimeMillis(), (firstMs ?: 0) - 1) - jitter * 1000L) + jitter * 1000L
            }
        }.getOrElse { return ToolExecution(notDoneObj { markRefused(); put("scheduled", false); put("reason", "invalid_time") }) }
        val condition = a.str("condition", max = 2000)
        val reminder = a.str("reminder", max = 2000)
        if (reminder != null && condition != null) return ToolExecution(notDoneObj { markRefused();
            put("scheduled", false); put("reason", "reminder_and_condition_conflict")
        })
        val notifyRaw = a.str("notifyWhen")
        val cooldown = a.int("cooldownMinutes", 1, 525600)?.toLong()?.times(60_000)
        if ((notifyRaw != null || cooldown != null) && condition == null) return ToolExecution(notDoneObj { markRefused();
            put("scheduled", false); put("reason", "condition_option_without_condition")
        })
        val notifyWhen = if (notifyRaw == null) ConditionNotify.BecomesMet else ConditionNotify.ofWire(notifyRaw)
            ?: return ToolExecution(notDoneObj { markRefused(); put("scheduled", false); put("reason", "invalid_notify_when") })
        val trigger = TriggerDefinition(UUID.randomUUID().toString(), thread, goal, at, interval, condition,
            idleOnly = a.bool("whenIdle", false), reminderText = reminder,
            calendarTime = repeatAt, calendarZone = if (repeatAt != null) zone else null, calendarDays = days, jitterSec = jitter,
            notifyWhen = notifyWhen, cooldownMs = cooldown, calendarTimes = clocks?.takeIf { it.size > 1 }.orEmpty(),
            // 只跑一次的复查是这一轮的后续,到点跑的并进这一轮的「运行过程」;重复的计划每次是新的一件事,不并
            originRun = ctx.config.runSpec?.id?.value?.takeIf { interval == null && repeatAt == null },
            // 点开对话定位到建它的这一轮:重复的也记(不并运行过程,只定位)
            sourceRun = ctx.config.runSpec?.id?.value?.takeIf { it != "legacy" })
        // 同一时间、同一件事的计划已经开着:不再建一份(重复的还占名额),让模型问用户换掉还是留两条
        if (!a.bool("allowDuplicate", false)) ctx.config.scheduleAdmin?.all()?.firstOrNull { it.enabled && sameSchedule(it, trigger) }?.let { dup ->
            ctx.scheduleExisted = true
            return ToolExecution(notDoneObj { markRefused();
                put("scheduled", false); put("reason", "duplicate_schedule"); put("existing", brief(dup))
                put("message", "An active scheduled task already does this at the same time. Tell the user it already exists " +
                    "and ask whether to keep it, replace it (delete the old one with its triggerId, then create), or add a second one (create again with allowDuplicate true).")
            })
        }
        val create = ctx.config.scheduleTrigger ?: return ToolExecution(notDoneObj { markRefused();
            put("scheduled", false); put("reason", "unavailable")
        })
        val saved = create(trigger)
        ctx.schedulesCreated++
        return ToolExecution(okObj {
            // F3E B4:新建的计划由定时任务库返回编号(本应用存储);没拿到准点闹钟权限的照样建好了,只是可能晚
            markVerified("store_id", "created ${trigger.id}", storeExpect(trigger.id, "create"))
            put("scheduled", true); put("triggerId", trigger.id); put("atMs", at)
            put("repeats", repeatAt != null || interval != null)
            // 刚新建的:回答说「建好了、几点提醒」,不要写成核对了一条早就有的(0.6.14 Note 13R「核对过了/仍在生效」)
            put("created", "new")
            put("reply", "This plan was just created, not found. Tell the user it is set up (e.g. 已经帮你建好，明天 08:00 提醒你), with its time(s) and whether it repeats; " +
                "do not say you re-checked it or that it is still/already active.")
            if (!saved.onTime) {
                put("exactAlarm", false)
                put("userNotified", saved.userNotified)
                put("message", "Saved, but the phone has not granted Huanger the alarms & reminders permission, so this task may run late or not start at all. " +
                    (if (saved.userNotified) "Huanger has just shown the user a notification that opens the setting. "
                    else "The user has not been shown a prompt for it this time. ") +
                    "Tell the user plainly that scheduled tasks need this permission and that it can be turned on from 日程 › 定时任务 in Huanger.")
            }
        })
    }

    /** 列表里给模型看的一条计划。 */
    private fun brief(plan: TriggerDefinition) = buildJsonObject {
        put("id", plan.id); put("goal", plan.goal)
        plan.reminderText?.let { put("reminder", it) }
        clocks(plan)
        plan.intervalMs?.let { put("intervalMinutes", it / 60_000) }
        put("nextAt", Instant.ofEpochMilli(plan.nextAtMs).toString())
    }

    /** 一个钟点写 repeatAt,几个写 repeatTimes(和参数一致)。 */
    private fun kotlinx.serialization.json.JsonObjectBuilder.clocks(plan: TriggerDefinition) {
        if (plan.calendarTimes.isNotEmpty()) put("repeatTimes", buildJsonArray { plan.calendarTimes.forEach { add(JsonPrimitive(it)) } })
        else plan.calendarTime?.let { put("repeatAt", it) }
    }

    private class PlanError(val reason: String, message: String? = null) : Exception(message)

    /**
     * 钟点校验:整分 HH:mm,去重排好;相邻两个(连同跨零点那一对)至少隔 [minGapMinutes] 分钟,
     * 和循环任务的最短间隔一样,不让一个计划变成每分钟一次。null 进 null 出。
     */
    private fun checkedClocks(raw: List<String>?, minGapMinutes: Int): List<String>? {
        if (raw == null) return null
        val clocks = runCatching { normalizedCalendarTimes(raw) }.getOrElse { throw PlanError("invalid_time") }
        val minutes = clocks.map { LocalTime.parse(it).let { t -> t.hour * 60 + t.minute } }
        val gaps = minutes.zipWithNext { x, y -> y - x } + if (minutes.size > 1) listOf(minutes.first() + 1440 - minutes.last()) else emptyList()
        if (gaps.any { it < minGapMinutes }) throw PlanError("clocks_too_close",
            "The times in one plan must be at least $minGapMinutes minutes apart. Tell the user and offer times further apart.")
        return clocks
    }

    /**
     * op=edit:改同一个计划(id 不变),只改传了的字段;没传的、暂停状态、条件的观测历史和基准都保留。
     * 空值有明确意思:condition="" 去掉条件,reminder="" 改回普通任务,cooldownMinutes=0 去掉冷却,
     * repeatAt=""/repeatTimes=[] 去掉按钟点重复,intervalMinutes=0 去掉间隔。
     */
    private fun edit(a: Args, ctx: ToolContext, admin: ai.xianhuang.agent.core.trigger.ScheduleAdmin, thread: String, id: String): ToolExecution {
        fun fail(reason: String, message: String? = null) = ToolExecution(notDoneObj { markRefused(); markRefused();
            put("changed", false); put("reason", reason); message?.let { put("message", it) }
        })
        val limits = ctx.config.scheduleLimits
        val now = System.currentTimeMillis()
        val edited = try {
            admin.edit(thread, id) { cur -> editedPlan(a, cur, limits.minIntervalMinutes, now, ai.xianhuang.agent.core.trigger.RepeatRequest.oneDayOnly(userWords(ctx))) }
        } catch (e: PlanError) { return fail(e.reason, e.message) } ?: return fail("plan_not_found")
        val plan = edited.plan
        // 经期关怀的提醒改了时间:记下用户的改动(和 reschedule 一样)
        ctx.config.cycleCare?.takeIf { CycleCareControl.stageOf(id) != null && edited.plan.enabled }?.let { CycleCareControl.moved(it, id, plan.nextAtMs) }
        return ToolExecution(okObj {
            markVerified("store_id", "edit ${plan.id}", storeExpect(plan.id, "edit"))
            put("changed", true); put("triggerId", plan.id); put("enabled", plan.enabled)
            put("nextAt", Instant.ofEpochMilli(plan.nextAtMs).toString())
            clocks(plan)
            put("upcoming", buildJsonArray { upcoming(plan, now, 3).forEach { add(JsonPrimitive(Instant.ofEpochMilli(it).toString())) } })
            if (!edited.scheduled.onTime) {
                put("exactAlarm", false); put("userNotified", edited.scheduled.userNotified)
                put("message", "Saved, but the phone has not granted Huanger the alarms & reminders permission, so this task may run late or not start at all. Tell the user plainly.")
            }
        })
    }

    /** 账本里的期望:定时任务库里这条计划(本应用存储,按编号核实,交回答前不用再读);删、停、改期按操作记 kind。 */
    private fun storeExpect(id: String, op: String) = ai.xianhuang.agent.core.agent.EffectExpect.StoreId(STORE, id).toJson(when (op) {
        "create" -> ai.xianhuang.agent.core.agent.EffectKind.Create
        "delete" -> ai.xianhuang.agent.core.agent.EffectKind.Delete
        "pause", "resume" -> ai.xianhuang.agent.core.agent.EffectKind.Set
        else -> ai.xianhuang.agent.core.agent.EffectKind.Edit
    })

    private const val STORE = "schedule"

    private fun Args.given(k: String) = o[k] != null && o[k] !is JsonNull

    /** weekdays 参数换成 1(周一)…7(周日);认不出的为 0,没给为空。 */
    private fun weekdayNumbers(a: Args): List<Int> =
        runCatching { a.strList("weekdays", 0, 7) }.getOrNull()?.map { DAYS.indexOf(it.uppercase()) + 1 }?.filter { it > 0 }.orEmpty()

    /**
     * [oneDayOnly]:用户点名了某一天、没说重复(见 RepeatRequest)。0.7.3.8(R1 r5):新建每周五被拒 4 次后,模型先建一条一次性的,
     * 再用 op=edit 加上 repeatAt + weekdays,绕过了新建时的拦截,最后答「每周五重复」。所以原来不按钟点重复的计划
     * 改成按钟点重复,和新建一样拒;原来就按钟点重复的计划改钟点、改星期不拦(那是用户之前要的重复)。
     */
    private fun editedPlan(a: Args, cur: TriggerDefinition, minGap: Int, now: Long, oneDayOnly: Boolean = false): TriggerDefinition {
        val goal = a.str("goal", max = 4000) ?: cur.goal
        val reminder = if (a.given("reminder")) a.str("reminder", min = 0, max = 2000)!!.trim().ifEmpty { null } else cur.reminderText
        val condition = if (a.given("condition")) a.str("condition", min = 0, max = 2000)!!.trim().ifEmpty { null } else cur.conditionGoal
        if (reminder != null && condition != null) throw PlanError("reminder_and_condition_conflict")
        // 钟点
        if (a.given("repeatAt") && a.given("repeatTimes")) throw PlanError("repeat_clock_conflict")
        val clockGiven = a.given("repeatAt") || a.given("repeatTimes")
        val rawClocks = when {
            a.given("repeatTimes") -> a.strList("repeatTimes", 0, MAX_CLOCKS, itemMax = 8)!!
            a.given("repeatAt") -> a.str("repeatAt", min = 0)!!.trim().let { if (it.isEmpty()) emptyList() else listOf(it) }
            else -> cur.calendarClocks()
        }
        var clocks = if (rawClocks.isEmpty()) emptyList() else checkedClocks(rawClocks, minGap)!!
        if (oneDayOnly && clockGiven && clocks.isNotEmpty() && cur.calendarTime == null)
            throw PlanError("repeat_not_requested", repeatNotRequested(weekdayNumbers(a).ifEmpty { cur.calendarDays }))
        // 间隔
        val minutes = a.int("intervalMinutes", 0, 525600)
        if (minutes != null && minutes in 1 until minGap) throw PlanError("interval_too_short",
            "Repeating tasks must be at least $minGap minutes apart. Tell the user and offer that interval instead.")
        var interval = when { minutes == null -> cur.intervalMs; minutes == 0 -> null; else -> minutes * 60_000L }
        if (clockGiven && clocks.isNotEmpty()) {
            if (minutes != null && minutes > 0) throw PlanError("repeat_and_interval_conflict")
            interval = null
        } else if (minutes != null && minutes > 0) clocks = emptyList()
        val zone = a.str("repeatZone") ?: cur.calendarZone ?: ZoneId.systemDefault().id
        runCatching { ZoneId.of(zone) }.getOrElse { throw PlanError("invalid_time") }
        val days = a.strList("weekdays", 0, 7)?.map { DAYS.indexOf(it.uppercase()) + 1 } ?: cur.calendarDays
        if (days.any { it == 0 } || (clocks.isEmpty() && a.given("weekdays") && days.isNotEmpty())) throw PlanError("invalid_weekdays")
        // 条件选项
        val notifyWhen = a.str("notifyWhen")?.let { ConditionNotify.ofWire(it) ?: throw PlanError("invalid_notify_when") } ?: cur.notifyWhen
        val cooldownArg = a.int("cooldownMinutes", 0, 525600)
        val cooldown = when { cooldownArg == null -> cur.cooldownMs; cooldownArg == 0 -> null; else -> cooldownArg * 60_000L }
        if (condition == null && (a.given("notifyWhen") || (cooldownArg ?: 0) > 0)) throw PlanError("condition_option_without_condition")
        // 下次时间:只有改了时间相关的字段才重算
        val atMs = a.str("at")?.let { runCatching { parseAt(it) }.getOrElse { throw PlanError("invalid_time") } }
        val timing = atMs != null || clockGiven || minutes != null || a.given("repeatZone") || a.given("weekdays")
        val jitter = if (clocks.isNotEmpty()) (if (cur.calendarTime != null) cur.jitterSec else Random.nextInt(JITTER_SECONDS)) else 0
        val nextAt = when {
            !timing -> cur.nextAtMs
            clocks.isNotEmpty() -> nextCalendarAt(clocks, zone, days, maxOf(now, (atMs ?: 0) - 1) - jitter * 1000L) + jitter * 1000L
            atMs != null -> { if (atMs <= now) throw PlanError("time_not_future"); offMinute(atMs) }
            cur.calendarTime == null && cur.nextAtMs > now -> cur.nextAtMs
            interval != null -> offMinute(now + interval)
            // 从按钟点重复改成一次性却没给时间:不知道哪一刻
            else -> throw PlanError("missing_time", "Give at (a future ISO time) when turning this plan into a one-time plan.")
        }
        val enabled = a.bool("enabled", cur.enabled)
        // 过了点的一次性计划:恢复也不会再跑,要给新的 at
        if (enabled && !cur.enabled && clocks.isEmpty() && interval == null && nextAt <= now) throw PlanError("time_not_future")
        val conditionKept = condition != null && condition == cur.conditionGoal
        return cur.copy(
            goal = goal, reminderText = reminder, conditionGoal = condition, nextAtMs = nextAt, intervalMs = interval,
            calendarTime = clocks.firstOrNull(), calendarTimes = clocks.takeIf { it.size > 1 }.orEmpty(),
            calendarZone = if (clocks.isNotEmpty()) zone else null, calendarDays = if (clocks.isNotEmpty()) days else emptyList(),
            jitterSec = jitter, idleOnly = a.bool("whenIdle", cur.idleOnly), enabled = enabled,
            notifyWhen = if (condition != null) notifyWhen else ConditionNotify.BecomesMet,
            cooldownMs = if (condition != null) cooldown else null,
            // 换了条件或去掉条件:上次是否满足、观测值、基准都不再算数;条件没变就留着
            lastConditionMet = if (conditionKept) cur.lastConditionMet else null,
            lastValue = if (conditionKept) cur.lastValue else null,
            baselineValue = if (conditionKept) cur.baselineValue else null,
            baselineAtMs = if (conditionKept) cur.baselineAtMs else null,
            lastFiredAtMs = if (conditionKept) cur.lastFiredAtMs else null,
        )
    }

    /** 两条计划算重复:重复方式一样(每天同一钟点同几天,或同样的间隔且下次相差不到 1 分钟,或一次性且相差不到 1 分钟),做的事规范化后一样。 */
    internal fun sameSchedule(a: TriggerDefinition, b: TriggerDefinition): Boolean {
        val when_ = when {
            // 有一个钟点相同就算同一时间;同一个计划自己的几个钟点不算重复
            a.calendarTime != null || b.calendarTime != null ->
                a.id != b.id && a.calendarClocks().any(b.calendarClocks()::contains) &&
                    a.calendarDays.toSet() == b.calendarDays.toSet() && a.calendarZone == b.calendarZone
            else -> a.intervalMs == b.intervalMs && kotlin.math.abs(a.nextAtMs - b.nextAtMs) < 60_000L
        }
        if (!when_ || (a.conditionGoal == null) != (b.conditionGoal == null)) return false
        return similar(norm(a.reminderText ?: a.conditionGoal ?: a.goal), norm(b.reminderText ?: b.conditionGoal ?: b.goal))
    }

    /**
     * 同一时间的两条算不算同一件事:模型每次写的提醒语不一样(「该吃药啦」/「吃药」),只比全等会漏。
     * 去掉语气字后一边完整包含另一边(且至少 2 个字)才算;只是字有重合(「开会」/「开车」)不算——
     * 误合并会丢提醒,比多一条更糟。
     */
    internal fun similar(x: String, y: String): Boolean {
        if (x == y) return true
        val a = x.filterNot { it in FILLER }; val b = y.filterNot { it in FILLER }
        if (a.length < 2 || b.length < 2) return false
        return a in b || b in a
    }

    /** 提醒语里常见、不区分事情的字。 */
    private const val FILLER = "该了啦吧呀哦喔嘛呢我你提醒记得要去请一下"

    private val PUNCT = Regex("[\\s\\p{P}\\p{S}]+")
    private fun norm(text: String) = text.replace(PUNCT, "").lowercase()

    private val DAYS = listOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")
    /** 一个计划最多几个钟点。 */
    private const val MAX_CLOCKS = 24

    /** 错开的秒数取 3..57 里的一个。 */
    private const val JITTER_FIRST = 3
    private val JITTER_SECONDS = JITTER_FIRST until 58

    /** 落在整分(秒和毫秒都是 0)的时间往后挪几秒。 */
    internal fun offMinute(atMs: Long): Long = if (atMs % 60_000L == 0L) atMs + Random.nextInt(JITTER_SECONDS) * 1000L else atMs
}
