package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.agenda.*
import ai.xianhuang.agent.core.agent.EffectExpect
import ai.xianhuang.agent.core.agent.EffectKind
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.*
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.util.UUID
import kotlinx.serialization.json.*

const val PLAN_ADD = "plan_add"

/** Conversation-scoped agenda CRUD; durable local save is not a cloud acknowledgement. */
internal object PlanAdd : AgentTool {
    override val verb = Verb.PlanAdd
    override val label = "记到日程"
    override val risk = Risk.Read
    override val offScreen = true
    private fun nullable(property: JsonObject): JsonObject = JsonObject(property + ("type" to JsonArray(listOf(property.getValue("type"), JsonPrimitive("null")))))
    override val def = ToolDef(PLAN_ADD, Prompts.tool(PLAN_ADD), mapOf(
        "op" to str("Default add. list = this conversation's items (scope=all: the whole 日程 page); list_all = read-only overview of all unfinished items, reminders and the phone calendar.", listOf("add", "list", "list_all", "update", "complete", "done", "delete")),
        "id" to str("From add/list; required for update/complete/delete. Any item on the 日程 page, also from another conversation."),
        "ids" to strArray("delete only: every id the user's one request deletes (把喝水和交电费的提醒都删掉), in one call instead of one delete per item.", MAX_DELETE),
        "scope" to str("list only: current (default) = this conversation; all = the whole 日程 page.", listOf("current", "all")),
        "clientId" to str("Optional stable per-item id; reuse for add retries, distinct for separate vouchers.", maxLength = 64),
        "title" to str("One line, up to 120 characters."),
        "at" to str("Nullable start, ISO 8601 with the UTC offset of Local time (+08:00 style), never Z; null = undecided."),
        "end" to str("Nullable end, same format as at."),
        "expiresAt" to str("Nullable voucher expiry, independent of start/end."),
        "place" to str("Optional place, up to 300 characters."),
        "kind" to str("Business kind QUEUE/ORDER/TASK; legacy categories also accepted.", AgendaKind.WIRES + AgendaBusinessKind.entries.map { it.name }),
        "status" to str("Only evidence-backed status; payment is not redemption.", AgendaStatus.entries.map { it.name }),
        "note" to str("Optional note, up to 300 characters."),
        "merchant" to str("Merchant, up to 60 characters."),
        "spec" to str("Specification, up to 120 characters."),
        "quantity" to int("Positive integer quantity.", 1),
        "amountCents" to int("Amount in fen (1 yuan = 100 fen): ¥36.8 is 3680.", 0),
        "amountEstimated" to bool("Whether amount is an estimate."),
        "queueNo" to str("Queue number, up to 16 characters."),
        "etaAt" to str("Nullable estimated arrival, same format as at."),
        "payUrl" to str("Payment link, up to 1000 characters; does not authorize payment."),
        "sourceApp" to str("Source app, up to 32 characters."),
        "sourceOrderNo" to str("Source order, up to 64 characters; not a unique item key."),
        "allowDuplicate" to bool("add only: create even though the same item is already on the 日程 page; only when the user says it is a separate booking."),
        "remindAt" to str("add/update: when to remind, format as at (may equal it); null removes it. For an alarm instead, call phone_set_alarm first; its result lists sameAgenda when this item is still there."),
        "from" to str("list_all only: window start, same format as at; default today 00:00."),
        "to" to str("list_all only: window end, same format as at; default 7 days after from."),
        "remindBeforeMinutes" to int("add/update: remind this many minutes before at instead of remindAt; 0 = at the start time.", 0, 1440),
    ).mapValues { (key, value) -> if (key in setOf("at", "end", "expiresAt", "place", "note", "merchant", "spec", "quantity", "amountCents", "queueNo", "etaAt", "payUrl", "sourceApp", "sourceOrderNo", "remindAt")) nullable(value) else value }, emptyList())

    override fun available(ctx: ToolContext) = ctx.config.agendaStore != null && ctx.config.conversationId != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val store = ctx.config.agendaStore ?: return fail("unavailable", "The plans page is not available in this task.")
        val thread = ctx.config.conversationId ?: return fail("no_thread", "This task has no conversation to link the item to.")
        val op = a.str("op") ?: "add"
        if (op == "list") {
            val everything = a.str("scope") == "all"
            val items = (if (everything) store.all() else store.list(thread)).sortedWith(compareBy<AgendaItem> { it.atMs == null }.thenBy { it.atMs })
            return ok {
                markShown("listed ${items.size} items")
                put("scope", if (everything) "all" else "current_conversation")
                put("items", buildJsonArray { items.forEach { add(json(it).let { j ->
                    if (!everything) j else JsonObject(j + ("thisConversation" to JsonPrimitive(it.threadId == thread)))
                }) } })
                if (items.isEmpty() && !everything) put("guidance", Feedback["agenda.empty_current_conversation"])
            }
        }
        if (op == "list_all") return listAll(a, ctx, store, thread)
        if (op !in setOf("add", "update", "complete", "done", "delete")) throw ArgError("op", "invalid operation")
        // 一句话删几条:一次调用删完(先问卡也只弹一张,列出每一条;0.7.2.1 Redmi 回归问题 7)
        if (op == "delete" && a.o["ids"] is JsonArray) {
            val ids = (a.strList("ids", 1, MAX_DELETE, itemMax = 64).orEmpty() + listOfNotNull(a.str("id"))).distinct()
            val found = ids.mapNotNull { store.get(it) }
            if (found.isEmpty()) return fail("item_not_found", "No plans item with these ids; use op=list (scope=all for the whole 日程 page).")
            found.forEach { dropReminder(it, ctx) }
            val deleted = found.filter { store.remove(it.id) }.map { it.id }
            return ok {
                // F3E B4:日程库返回删掉了哪些(本应用存储,按编号核实);一条也没删掉时不声明,按旧推导
                if (deleted.isNotEmpty()) markVerified("store_id", "deleted ${deleted.joinToString(",")}", storeExpect(deleted.joinToString(","), EffectKind.Delete))
                put("deleted", deleted.isNotEmpty()); put("deletedIds", buildJsonArray { deleted.forEach { add(it) } })
                (ids - found.map { it.id }.toSet()).takeIf { it.isNotEmpty() }?.let { miss -> put("notFound", buildJsonArray { miss.forEach { add(it) } }) }
                put("savedLocally", true); put("syncState", "PENDING")
            }
        }
        val mine = if (op == "add") null else {
            val id = a.str("id") ?: throw ArgError("id", "required")
            // 按 id 操作日程里的任一条(0.7.1.2「晃儿要能完全控制日程」):别的对话记下的也能改、能删
            store.get(id) ?: return fail("item_not_found", "No plans item with this id; use op=list (scope=all for the whole 日程 page).")
        }
        if (op == "delete") {
            dropReminder(mine!!, ctx)
            val gone = store.remove(mine.id)
            return ok {
                if (gone) markVerified("store_id", "deleted ${mine.id}", storeExpect(mine.id, EffectKind.Delete))
                put("deleted", gone); put("savedLocally", true); put("syncState", "PENDING")
            }
        }
        val old = mine ?: AgendaItem(UUID.randomUUID().toString(), thread,
            runId = ctx.config.runSpec?.id?.value?.takeIf { it != "legacy" },
            title = a.str("title", max = 120)?.trim() ?: throw ArgError("title", "required"), createdAtMs = System.currentTimeMillis()).let {
                it.copy(clientId = a.str("clientId", max = 64) ?: it.id, explicitClientId = a.str("clientId") != null)
            }
        val kind = a.str("kind")
        val legacyKind = kind?.let { AgendaKind.ofWire(it) }
        val businessKind = kind?.let { k -> AgendaBusinessKind.entries.firstOrNull { it.name == k } }
        if (kind != null && legacyKind == null && businessKind == null) throw ArgError("kind", "invalid kind")
        val status = if (op == "done" || op == "complete") AgendaStatus.DONE else a.str("status")?.let { s ->
            AgendaStatus.entries.firstOrNull { it.name == s } ?: throw ArgError("status", "invalid status")
        } ?: old.status
        if (!old.status.canChangeTo(status)) throw ArgError("status", "invalid transition from ${old.status}")
        fun text(k: String, value: String?, max: Int): String? = if (k in a.o) a.str(k, max = max)?.trim() else value
        fun date(k: String, value: Long?): Long? = if (k in a.o) time(a, k) else value
        val item = old.copy(
            title = a.str("title", max = 120)?.trim() ?: old.title,
            atMs = date("at", old.atMs), endMs = date("end", old.endMs), expiresAtMs = date("expiresAt", old.expiresAtMs),
            place = text("place", old.place, 300), note = text("note", old.note, 300),
            kind = legacyKind ?: old.kind, businessKind = businessKind ?: old.businessKind, status = status, done = status == AgendaStatus.DONE,
            merchant = text("merchant", old.merchant, 60), spec = text("spec", old.spec, 120),
            quantity = if ("quantity" in a.o) a.int("quantity", 1, Int.MAX_VALUE) else old.quantity,
            amountCents = if ("amountCents" in a.o) a.int("amountCents", 0, Int.MAX_VALUE) else old.amountCents,
            amountEstimated = a.bool("amountEstimated", old.amountEstimated), queueNo = text("queueNo", old.queueNo, 16),
            etaAtMs = date("etaAt", old.etaAtMs), payUrl = text("payUrl", old.payUrl, 1000),
            sourceApp = text("sourceApp", old.sourceApp, 32), sourceOrderNo = text("sourceOrderNo", old.sourceOrderNo, 64),
            syncState = AgendaSyncState.PENDING,
        )
        if (item.atMs != null && item.endMs != null && item.endMs < item.atMs) throw ArgError("end", "must not be before at")
        if ("remindAt" in a.o && "remindBeforeMinutes" in a.o) throw ArgError("remindBeforeMinutes", "give remindAt or remindBeforeMinutes, not both")
        if ("remindBeforeMinutes" in a.o && item.atMs == null) throw ArgError("remindBeforeMinutes", "needs at")
        // 同一件事已经在安排里(可能是别的对话建的,比如看了两次携程):不再建第二条(0.6.18.4)
        if (mine == null && !a.bool("allowDuplicate", false) && store.all().none { it.clientId == item.clientId }) {
            AgendaDedup.find(item, store.all())?.let { dup ->
                val here = dup.threadId == thread
                // 没建:ok=false 但不算失败(0732 修法 F4),原因在 duplicate / message 里
                return ToolExecution(notDoneObj { markRefused();
                    put("added", false); put("duplicate", true); put("existing", json(dup))
                    put("sameConversation", here)
                    if (here) put("id", dup.id)
                    put("message", if (here) "This item is already on the 日程 page; use op=update with this id to change it instead of adding another."
                        else "This item is already on the user's 日程 page (recorded from another conversation). Do not add it again; tell the user it is already there. Only add a second one with allowDuplicate=true if the user explicitly says it is a separate booking.")
                })
            }
        }
        val (stored, added) = if (mine == null) store.add(item) else (store.update(mine.id) { item } ?: return fail("item_not_found", "Item disappeared.")) to false
        if (mine == null && stored.threadId != thread) return fail("item_not_found", "This clientId belongs to another conversation; use a different clientId.")
        ctx.agendaWritten++
        // 一件事一条:提醒挂在这条日程上(组 agenda:<id>),不另建一条定时任务
        val reminder = if (mine == null && !added) Reminder.Unchanged else syncReminder(a, ctx, mine, stored, thread)
        val saved = if (reminder.triggerId != stored.reminderTriggerId && (reminder is Reminder.Set || reminder is Reminder.Removed))
            store.update(stored.id) { it.copy(reminderTriggerId = reminder.triggerId) } ?: stored else stored
        return ok {
            // F3E B4:条目存进本机日程库(按编号核实);要的提醒没设上时是 partial(条目在、提醒没有)
            val kind = if (mine == null) EffectKind.Create else EffectKind.Edit
            if (reminder is Reminder.NotSet) markPartial(listOf("item ${saved.id}"), listOf("reminder: ${reminder.reason}"), "store_id", "saved ${saved.id}",
                storeExpect(saved.id, kind))
            else markVerified("store_id", "saved ${saved.id}", storeExpect(saved.id, kind))
            put("id", saved.id); put("item", json(saved)); put("savedLocally", true); put("syncState", saved.syncState.name)
            put("at", saved.atMs?.let { JsonPrimitive(Instant.ofEpochMilli(it).toString()) } ?: JsonNull)
            // 0.7.1.1:只给 UTC(07:00Z)时,回答说「15:00」核对找不到出处,被退回重答,回复重复两条。同时给用户所在时区的本地时间
            saved.atMs?.let { put("atLocal", localText(it, ctx.zone)) }
            saved.endMs?.let { put("endLocal", localText(it, ctx.zone)) }
            when (reminder) {
                is Reminder.Set -> put("reminder", buildJsonObject {
                    put("triggerId", reminder.triggerId); put("remindAtLocal", localText(reminder.atMs, ctx.zone))
                    put("label", AgendaReminder.label(saved.atMs, reminder.atMs)); put("new", reminder.created)
                    if (!reminder.onTime) put("exactAlarm", false)
                })
                is Reminder.Removed -> put("reminderRemoved", true)
                is Reminder.NotSet -> { put("reminder", JsonNull); put("reminderNotSet", reminder.reason); reminder.message?.let { put("reminderMessage", it) } }
                Reminder.Unchanged -> saved.reminderTriggerId?.let { tid -> remindAt(ctx, tid)?.let { at ->
                    put("reminder", buildJsonObject { put("triggerId", tid); put("remindAtLocal", localText(at, ctx.zone)); put("label", AgendaReminder.label(saved.atMs, at)) })
                } }
            }
            if (mine == null) { put("added", added); if (!added) put("duplicate", true) } else put("changed", true)
        }
    }

    /** 账本里的期望:本机日程库里这条(本应用存储,交回答前不用再读)。 */
    private fun storeExpect(id: String, kind: EffectKind) = EffectExpect.StoreId("agenda", id).toJson(kind)

    /** list_all 每类最多列几条;多了给 truncated=true。 */
    internal const val LIST_ALL_MAX = 30

    /**
     * 只读总览(用户问「我这周有什么日程」):全账号没结束的日程(各对话的都算,带 fromThisConversation)、
     * 不挂在日程上的提醒和定时任务、已有权限时的手机日历,默认今天 00:00 起 7 天,另带没定时间的。
     * 经期关怀的计划不列(隐私,另有 cycle_care);改动仍只限本对话的条目。
     */
    private fun listAll(a: Args, ctx: ToolContext, store: AgendaStore, thread: String): ToolExecution {
        // 不用 LocalDate.ofInstant:安卓 14 才有,安卓 10–13 上一调就 NoSuchMethodError 闪退(0.7.3.2 荣耀安卓 12 真机两次)
        val from = time(a, "from") ?: Instant.ofEpochMilli(ctx.clock()).atZone(ctx.zone).toLocalDate().atStartOfDay(ctx.zone).toInstant().toEpochMilli()
        val to = time(a, "to") ?: (from + 7L * 24 * 3_600_000)
        if (to <= from) throw ArgError("to", "must be after from")
        val reminders = ctx.config.scheduleAdmin?.let { admin -> runCatching { admin.all() }.getOrDefault(emptyList()) }.orEmpty()
        val reminderAt = AgendaReminder.times(reminders)
        fun inWindow(at: Long, end: Long?) = at < to && (end ?: at) >= from
        val items = store.all().filter { !it.deleted && !it.status.terminal && (it.atMs == null || inWindow(it.atMs, it.endMs)) }
            .sortedWith(compareBy<AgendaItem> { it.atMs == null }.thenBy { it.atMs })
        val others = reminders.filter { it.enabled && !AgendaReminder.isAgendaReminder(it) && !isCycle(it) && it.nextAtMs in from until to }
            .sortedBy { it.nextAtMs }
        val calendar = ctx.config.calendarEvents?.let { port -> runCatching { port(from, to) }.getOrNull() }
            ?.filter { inWindow(it.beginMs, it.endMs) }?.sortedBy { it.beginMs }
        return ok {
            markShown("list_all")
            put("scope", "all_conversations"); put("readOnly", true)
            put("fromLocal", localText(from, ctx.zone)); put("toLocal", localText(to, ctx.zone))
            put("items", buildJsonArray { items.take(LIST_ALL_MAX).forEach { item -> add(buildJsonObject {
                put("id", item.id); put("threadId", item.threadId); put("fromThisConversation", item.threadId == thread)
                put("title", item.title); put("status", item.status.name); put("kind", item.businessKind.name)
                put("atLocal", item.atMs?.let { JsonPrimitive(localText(it, ctx.zone)) } ?: JsonNull)
                item.endMs?.let { put("endLocal", localText(it, ctx.zone)) }
                item.place?.let { put("place", it) }
                item.merchant?.let { put("merchant", it) }
                reminderAt[item.id]?.let { at -> put("reminder", buildJsonObject { put("remindAtLocal", localText(at, ctx.zone)); put("label", AgendaReminder.label(item.atMs, at)) }) }
            }) } })
            put("reminders", buildJsonArray { others.take(LIST_ALL_MAX).forEach { plan -> add(buildJsonObject {
                put("triggerId", plan.id); put("text", plan.reminderText ?: plan.goal); put("nextAtLocal", localText(plan.nextAtMs, ctx.zone))
                put("repeating", plan.intervalMs != null || plan.calendarTime != null || plan.calendarDays.isNotEmpty())
                put("fromThisConversation", plan.threadId == thread)
            }) } })
            if (calendar == null) put("systemCalendar", JsonNull) else put("systemCalendar", buildJsonArray { calendar.take(LIST_ALL_MAX).forEach { e -> add(buildJsonObject {
                put("title", e.title); put("startLocal", localText(e.beginMs, ctx.zone)); put("endLocal", localText(e.endMs, ctx.zone))
                if (e.allDay) put("allDay", true)
                e.location?.takeIf { it.isNotBlank() }?.let { put("location", it) }
            }) } })
            if (items.size > LIST_ALL_MAX || others.size > LIST_ALL_MAX || (calendar?.size ?: 0) > LIST_ALL_MAX) put("truncated", true)
            put("guidance", if (calendar == null) "Read-only. Answer with the items and reminders; the phone calendar was not read (no calendar permission), so say so in one short clause instead of claiming it is empty. Only fromThisConversation items can be changed here."
                else "Read-only. Answer with the items, reminders and phone calendar events together. Only fromThisConversation items can be changed here.")
        }
    }

    private fun isCycle(plan: TriggerDefinition): Boolean =
        plan.group?.startsWith(CycleCareFollowup.GROUP_PREFIX) == true || plan.id.startsWith(CycleCareFollowup.GROUP_PREFIX)

    private sealed interface Reminder {
        val triggerId: String? get() = null
        data class Set(override val triggerId: String, val atMs: Long, val created: Boolean, val onTime: Boolean = true) : Reminder
        object Removed : Reminder
        data class NotSet(val reason: String, val message: String? = null) : Reminder
        object Unchanged : Reminder
    }

    private fun remindAt(ctx: ToolContext, triggerId: String): Long? =
        ctx.config.scheduleAdmin?.all()?.firstOrNull { it.id == triggerId && it.enabled }?.nextAtMs

    /** 撤掉这条日程的提醒(按 id 和按组都撤,旧数据没写回 id 也撤得掉)。 */
    /** 一次 delete 最多删几条。 */
    const val MAX_DELETE = 10

    internal fun dropReminder(item: AgendaItem, ctx: ToolContext): Boolean {
        val admin = ctx.config.scheduleAdmin ?: return false
        val byId = item.reminderTriggerId?.let { id -> runCatching { admin.removeAny(id) || admin.remove(item.threadId, id) }.getOrDefault(false) } ?: false
        val byGroup = runCatching { admin.removeGroup(item.threadId, AgendaReminder.group(item.id)) }.getOrDefault(0) > 0
        return byId || byGroup
    }

    /**
     * 按这次的参数和日程的新样子定提醒:结束(完成/取消)撤掉;remindAt=null 撤掉;给了 remindAt / remindBeforeMinutes 建或改;
     * 都没给而开始时间改了,已有的提醒按原来的提前量跟着挪。
     */
    private fun syncReminder(a: Args, ctx: ToolContext, old: AgendaItem?, item: AgendaItem, thread: String): Reminder {
        val existing = item.reminderTriggerId?.let { id -> ctx.config.scheduleAdmin?.all()?.firstOrNull { it.id == id } }
        if (item.status.terminal) {
            // 完成、取消:提醒一起撤(按组撤,旧数据没写回 id 的也撤)
            val dropped = dropReminder(item, ctx)
            return if (item.reminderTriggerId != null || dropped) Reminder.Removed else Reminder.Unchanged
        }
        val explicitNull = "remindAt" in a.o && a.o["remindAt"] is JsonNull
        if (explicitNull) { dropReminder(item, ctx); return if (item.reminderTriggerId != null) Reminder.Removed else Reminder.Unchanged }
        val target: Long = when {
            "remindAt" in a.o -> time(a, "remindAt")!!
            "remindBeforeMinutes" in a.o -> item.atMs!! - a.int("remindBeforeMinutes", 0, 1440)!! * 60_000L
            existing != null && old?.atMs != null && item.atMs != null && old.atMs != item.atMs -> existing.nextAtMs + (item.atMs - old.atMs)
            else -> return Reminder.Unchanged
        }
        // 用户明说只记不提醒(AgendaOnly):不建提醒
        val userWords = ctx.config.utterances?.all?.takeIf { it.isNotEmpty() } ?: listOfNotNull(ctx.config.runSpec?.goal)
        if (existing == null && AgendaOnly.requested(userWords)) return Reminder.NotSet("agenda_record_only", Feedback["agenda.record_only"])
        if (target <= ctx.clock()) return Reminder.NotSet("remind_time_past", "The reminder time has already passed; the item was saved without a reminder. Tell the user, or offer a later reminder time.")
        val at = ScheduleTask.offMinute(target)
        val admin = ctx.config.scheduleAdmin
        if (existing != null && admin != null) {
            val edited = runCatching { admin.edit(existing.threadId, existing.id) { it.copy(nextAtMs = at, goal = item.title, reminderText = item.title, enabled = true) } }.getOrNull()
            if (edited != null) return Reminder.Set(existing.id, edited.plan.nextAtMs, created = false, onTime = edited.scheduled.onTime)
            dropReminder(item, ctx)
        }
        val create = ctx.config.scheduleTrigger ?: return Reminder.NotSet("reminder_unavailable",
            "Reminders are not available in this task; the item was saved without one. Tell the user it will not notify them.")
        val enabled = admin?.enabledCount()
        if (enabled != null && enabled >= ctx.config.scheduleLimits.maxSchedules) return Reminder.NotSet("too_many_schedules",
            "The user already has the maximum number of active reminders and scheduled tasks; the item was saved without a reminder. Tell the user and ask which one to pause or delete.")
        val trigger = TriggerDefinition(UUID.randomUUID().toString(), thread, item.title, at, reminderText = item.title,
            group = AgendaReminder.group(item.id), originRun = ctx.config.runSpec?.id?.value?.takeIf { it != "legacy" })
        val scheduled = create(trigger)
        ctx.schedulesCreated++
        return Reminder.Set(trigger.id, at, created = true, onTime = scheduled.onTime)
    }

    private fun time(a: Args, k: String): Long? {
        val s = a.str(k)?.trim() ?: return null
        return parseTime(s) ?: throw ArgError(k, "must be ISO 8601 with timezone")
    }
    internal fun parseTime(s: String): Long? = runCatching { Instant.parse(s).toEpochMilli() }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { ZonedDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()

    /**
     * 记进日程页的那一条当作事实进账本(和闹钟、日历工具一样):回答说「记好了 明天 15:00 和王总开会」时核对能找到出处。
     * 0.7.1 线上:没有这条,核对判「15:00」无出处退回重答,回复重复两条。
     */
    override fun observations(o: JsonObject, r: ToolExecution, log: ai.xianhuang.agent.core.tool.EvidenceLog): List<ai.xianhuang.agent.core.observation.Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        val item = r.content["item"] as? JsonObject ?: return emptyList()
        val title = (item["title"] as? JsonPrimitive)?.contentOrNull ?: return emptyList()
        val at = (r.content["atLocal"] as? JsonPrimitive)?.contentOrNull
        val end = (r.content["endLocal"] as? JsonPrimitive)?.contentOrNull?.substringAfter(' ')?.substringBefore(' ')
        val whenText = listOfNotNull(at, end?.let { "到 $it" }).joinToString(" ")
        val remind = (r.content["reminder"] as? JsonObject)?.let { rem ->
            val label = (rem["label"] as? JsonPrimitive)?.contentOrNull
            val time = (rem["remindAtLocal"] as? JsonPrimitive)?.contentOrNull
            if (time == null) null else ",${label ?: "提醒"}(${time})"
        }.orEmpty()
        // 同步状态也写进事实:同一轮回复只按这一次说,核对能找到出处,不会先说「没同步」再改口「已同步」
        val sync = syncText((r.content["syncState"] as? JsonPrimitive)?.contentOrNull)
        return listOf(ai.xianhuang.agent.core.observation.Observation(ai.xianhuang.agent.core.observation.ObsKind.Fact,
            "日程页里记下了「$title」${if (whenText.isBlank()) "" else " $whenText"}$remind,$sync", source = ai.xianhuang.agent.core.observation.CORE_SOURCE))
    }

    /**
     * 对用户说的同步状态:本次结果是什么就说什么。PENDING 只是写的那一刻还没传(后台随后同步;日程云同步没开时一直不传),
     * 不说「联网后自动同步」:手机明明在线时这话误导人(0.7.2.1 魅族回归问题 4)。只说已记进日程,不提网络和同步。
     */
    internal fun syncText(state: String?): String = when (state) {
        "SYNCED" -> "已同步到云端"
        "CONFLICT" -> "已存在本机,和云端的记录有冲突待核对"
        else -> "已记进日程"
    }

    /** 用户所在时区的本地时间,形如 2026-11-21 15:00 周六(回答里说的「15:00」能在工具结果里对上)。 */
    internal fun localText(ms: Long, zone: java.time.ZoneId): String =
        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm EEE", java.util.Locale.CHINA).format(Instant.ofEpochMilli(ms).atZone(zone))

    private fun json(item: AgendaItem): JsonObject = buildJsonObject {
        Json.encodeToJsonElement(AgendaItem.serializer(), item).jsonObject.forEach { (k, v) -> put(k, v) }
        put("kind", item.kind.wire)
        put("at", item.atMs?.let { JsonPrimitive(Instant.ofEpochMilli(it).toString()) } ?: JsonNull)
        put("end", item.endMs?.let { JsonPrimitive(Instant.ofEpochMilli(it).toString()) } ?: JsonNull)
        put("expiresAt", item.expiresAtMs?.let { JsonPrimitive(Instant.ofEpochMilli(it).toString()) } ?: JsonNull)
    }
}
