package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaStore
import ai.xianhuang.agent.core.trigger.TriggerSnapshot
import ai.xianhuang.agent.core.trigger.TriggerWindowState
import ai.xianhuang.agent.core.trigger.rescheduledTo
import ai.xianhuang.agent.core.trigger.upcoming
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.task.ExactAlarmGuide
import ai.xianhuang.agent.task.TriggerRuntime
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * RN 安排页经原生桥(`XhHostModule` 的 getPlans、setScheduleEnabled……)读写本机的安排:定时任务(`TriggerRuntime` 的账本)
 * 和晃儿记下的事(`HuangerApp.agenda`)。调度、改时间、立即执行全用现有的 Kotlin 逻辑,JS 不碰存储、不重写调度;
 * 卡片上的文字也在这里用 [ScheduleCopy] / [PlanTimeline] 算好(和 Compose 安排页同一份,跟着 App 语言)。
 *
 * 每个改动都返回改完后的整份([snapshot]),页面拿它重画;改不了时抛异常,消息就是 Compose 页显示的那句。
 */
class RnPlans internal constructor(
    private val read: () -> TriggerSnapshot,
    private val exact: () -> Boolean,
    private val agenda: AgendaStore,
    private val changeEnabled: (String, Boolean) -> Unit,
    private val delete: (String) -> Unit,
    private val changeTime: (String, Long) -> Unit,
    private val executeNow: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val deleteGroup: (String) -> Unit = {},
    /** 安排生成的对话(0.6.17,周期任务每次新开的),已删的对话不在里面;安排详情据此列出历次执行。 */
    private val planChats: () -> List<ai.xianhuang.agent.core.trigger.PlanChat> = { emptyList() },
) {
    constructor(context: Context, agenda: AgendaStore) : this(
        read = { TriggerRuntime.snapshot(context) },
        exact = { TriggerRuntime.canScheduleExactly(context) },
        agenda = agenda,
        // 经期关怀提醒的手动改动要记下(CycleCareUserEdits),别的照常
        changeEnabled = { id, on -> ai.xianhuang.agent.task.CycleCareUserEdits.setEnabled(context, id, on) },
        delete = { ai.xianhuang.agent.task.CycleCareUserEdits.remove(context, it) },
        changeTime = { id, at -> ai.xianhuang.agent.task.CycleCareUserEdits.reschedule(context, id, at) },
        executeNow = { TriggerRuntime.runNow(context, it) },
        deleteGroup = { ai.xianhuang.agent.task.CycleCareUserEdits.removeGroup(context, it) },
        planChats = {
            val conversations = ai.xianhuang.agent.chat.ConversationStore.shared(context)
            TriggerRuntime.ledger(context).chats().filter { conversations.turns(it.conversationId, includeRunning = true).isNotEmpty() }
        },
    )

    /** 改时间时填的不是以后的有效时间。 */
    class InvalidTime(message: String) : IllegalArgumentException(message)

    /**
     * 整份安排:`exact`(准时闹钟权限)、`schedules`(定时任务,账本原顺序;同组的带 `group` 和组里那一行的文字)、
     * `groups`(同组的几条合成一张卡用的标题,外卖跟进写「外卖跟进 · 店名」)、`agenda`(记下的事)、`labels`(界面文字)。
     * 形状见 `rn/src/pages/plan/types.ts`。
     */
    fun snapshot(): JsonObject {
        val s = read()
        val schedules = PlanTimeline.schedules(s.triggers, s.windows)
        // 「进行中 / 已停用」按卡数:同组的(外卖跟进)算一张,还有开着的成员就算进行中(同 Compose RepeatingSchedules)
        val (singles, groups) = ScheduleGroups.split(schedules)
        val running = singles.count { it.plan.enabled } + groups.count { it.enabled }
        val cards = singles.size + groups.size
        val chats = runCatching { planChats() }.getOrDefault(emptyList())
        return buildJsonObject {
            put("exact", exact())
            putJsonArray("schedules") {
                schedules.forEach { e ->
                    val plan = e.plan
                    addJsonObject {
                        put("id", plan.id)
                        put("threadId", plan.threadId)
                        put("title", plan.reminderText ?: plan.goal)
                        put("goal", plan.goal)
                        put("enabled", plan.enabled)
                        put("nextAtMs", plan.nextAtMs)
                        put("canToggle", ScheduleCopy.canToggle(plan, s.windows))
                        put("tag", ScheduleCopy.tag(plan))
                        put("line", ScheduleCopy.schedule(plan, e.last))
                        put("last", ScheduleCopy.last(plan, e.last))
                        put("delivered", e.last?.state == TriggerWindowState.Delivered)
                        put("editTime", ScheduleCopy.time(plan.nextAtMs))
                        // 历次执行新开的对话,新的在前(PlanChats.forPlan);没有为空数组
                        putJsonArray("chats") {
                            ai.xianhuang.agent.core.trigger.PlanChats.forPlan(chats, plan.id).forEach { c ->
                                addJsonObject { put("conversationId", c.conversationId); put("title", c.title); put("dueAtMs", c.dueAtMs) }
                            }
                        }
                        // 「看对话」定位到建这条计划的那一轮(0.6.17)
                        plan.anchorRun()?.let { put("originRun", it) }
                        plan.group?.takeIf(String::isNotBlank)?.let { g ->
                            put("group", g)
                            put("memberLabel", ScheduleGroups.memberLabel(plan))
                            put("memberLine", ScheduleGroups.memberLine(e))
                        }
                    }
                }
            }
            putJsonArray("groups") {
                groups.forEach { g -> addJsonObject {
                    put("group", g.group)
                    put("title", ScheduleGroups.title(g))
                    put("threadId", g.threadId)
                } }
            }
            putJsonArray("agenda") {
                agenda.all().distinctBy { it.id }.forEach { addJsonObject { agendaItem(it) } }
            }
            putJsonObject("labels") {
                put("viewTimeline", tr(R.string.plans_view_timeline))
                put("viewRepeating", tr(R.string.plans_view_repeating))
                put("openChat", tr(R.string.plans_open_chat))
                put("pastRuns", tr(R.string.plans_past_runs))
                put("runNow", tr(R.string.plans_run_now))
                put("editTime", tr(R.string.plans_edit_time))
                put("delete", tr(R.string.confirm_delete))
                put("cancel", tr(R.string.cancel))
                put("save", tr(R.string.save))
                put("editTitle", tr(R.string.plans_edit_title))
                put("editLabel", tr(R.string.plans_edit_label))
                put("preview", tr(R.string.plans_preview))
                put("deleteTitle", tr(R.string.plans_delete_title))
                put("alarmTitle", ExactAlarmGuide.TITLE)
                put("alarmBody", tr(R.string.plans_alarm_body))
                put("turnOn", tr(R.string.turn_on_go))
                put("running", tr(R.string.plans_running_n, running))
                put("stopped", tr(R.string.plans_stopped_n, cards - running))
                put("empty", tr(R.string.plans_empty))
                put("noneRunning", tr(R.string.plans_none_running))
                put("noneStopped", tr(R.string.plans_none_stopped))
                put("footer", tr(R.string.plans_footer))
                put("groupDelete", tr(R.string.plans_group_delete))
                put("groupDeleteTitle", tr(R.string.plans_group_delete_title))
                put("groupDeleteBody", tr(R.string.plans_group_delete_body))
                // 顶上三个筛选(0.6.17):个数在 RN 里算(行程走后端),这里给带 {n} 的句子
                put("filterComing", tr(R.string.plans_filter_coming, "{n}"))
                put("filterTodo", tr(R.string.plans_filter_todo, "{n}"))
                put("filterPast", tr(R.string.plans_filter_past, "{n}"))
                put("filterEmpty", tr(R.string.plans_filter_empty))
            }
        }
    }

    private fun JsonObjectBuilder.agendaItem(item: AgendaItem) {
        put("id", item.id)
        put("threadId", item.threadId)
        put("runId", item.runId)
        put("createdAtMs", item.createdAtMs)
        put("title", item.title)
        put("atMs", item.atMs)
        put("endMs", item.endMs)
        put("done", item.done)
        put("when", PlanTimeline.agendaWhen(item))
        put("kind", PlanTimeline.kindLabel(item.kind))
        put("kindKey", item.kind.wire)
        put("businessKind", item.businessKind.name)
        put("status", item.status.name)
        put("syncState", item.syncState.name)
        put("expiresAtMs", item.expiresAtMs)
        put("place", item.place?.takeIf(String::isNotBlank))
        put("note", item.note?.takeIf(String::isNotBlank))
        put("merchant", item.merchant)
        put("spec", item.spec)
        put("quantity", item.quantity)
        put("amountCents", item.amountCents)
        put("amountEstimated", item.amountEstimated)
        put("queueNo", item.queueNo)
        put("etaAtMs", item.etaAtMs)
        put("sourceApp", item.sourceApp)
        put("sourceOrderNo", item.sourceOrderNo)
    }

    /** 开关:暂停或恢复(改不了的,如跑过的一次性任务,保持原样,和 Compose 一样不另提示)。 */
    fun setEnabled(id: String, enabled: Boolean): JsonObject { changeEnabled(id, enabled); return snapshot() }

    /** 立即执行一次(不改下次时间);在跑、已删时抛出「这条任务仍在执行」「定时任务已删除」。 */
    fun runNow(id: String): JsonObject { executeNow(id); return snapshot() }

    /** 删定时任务;建它的那一轮记下的同名安排一起删(见 `ReminderAgenda`),不然安排页还显示「待执行」。 */
    fun remove(id: String): JsonObject {
        val plan = read().triggers.firstOrNull { it.id == id }
        delete(id)
        plan?.let { runCatching { ai.xianhuang.agent.core.general.ReminderAgenda.removeLinked(it, agenda) } }
        return snapshot()
    }

    /** 整组删除(外卖跟进的查单 + 问反馈一起撤),同 [TriggerRuntime.removeGroup]。 */
    fun removeGroup(group: String): JsonObject { deleteGroup(group); return snapshot() }

    /**
     * 改时间输入框的预览:输入是以后的有效本地时间(`yyyy-MM-dd HH:mm`)时,改完后的接下来 3 次;否则 `valid` 为 false。
     * 与保存共用 [rescheduledTo],预览的就是会存下的。
     */
    fun preview(id: String, value: String): JsonObject {
        val plan = read().triggers.firstOrNull { it.id == id }
        val at = ScheduleCopy.parse(value)?.takeIf { it > now() }
        val times = if (plan != null && at != null) upcoming(plan.rescheduledTo(at), at, 3) else emptyList()
        return buildJsonObject {
            put("valid", at != null)
            putJsonArray("times") { times.forEach { add(ScheduleCopy.time(it)) } }
        }
    }

    /** 保存改的时间;不是以后的有效时间时抛 [InvalidTime](「请输入未来的有效时间」),什么都不改。 */
    fun reschedule(id: String, value: String): JsonObject {
        val at = ScheduleCopy.parse(value)
        if (at == null || at <= now()) throw InvalidTime(tr(R.string.plans_need_future))
        changeTime(id, at)
        return snapshot()
    }

    /** 记下的事标记完成。 */
    fun markAgendaDone(id: String): JsonObject {
        agenda.update(id) {
            require(it.status.canChangeTo(ai.xianhuang.agent.core.agenda.AgendaStatus.DONE)) { "请回原对话处理当前安排状态" }
            it.copy(done = true, status = ai.xianhuang.agent.core.agenda.AgendaStatus.DONE,
                syncState = ai.xianhuang.agent.core.agenda.AgendaSyncState.PENDING)
        }
        runCatching { deleteGroup(ai.xianhuang.agent.core.agenda.AgendaReminder.group(id)) }
        return snapshot()
    }

    /** 删记下的事;它自带的提醒(组 `agenda:<id>`)一起撤。 */
    fun removeAgenda(id: String): JsonObject {
        runCatching { deleteGroup(ai.xianhuang.agent.core.agenda.AgendaReminder.group(id)) }
        agenda.remove(id); return snapshot()
    }

    /** 桥上一次调用的结果:成功时 [json] 是整份安排的 JSON 文本,失败时 [code]、[message](给用户看的话)。 */
    data class Result(val json: String?, val code: String?, val message: String?)

    companion object {
        const val BAD_TIME = "bad_time"
        const val FAILED = "plans_failed"

        /** 跑一次读写;改时间不合法是 [BAD_TIME],别的失败(任务在跑、已删……)是 [FAILED],没有消息时写「操作失败」。 */
        fun call(block: () -> JsonObject): Result = try {
            Result(block().toString(), null, null)
        } catch (e: InvalidTime) {
            Result(null, BAD_TIME, e.message)
        } catch (e: Exception) {
            Result(null, FAILED, e.message?.takeIf(String::isNotBlank) ?: tr(R.string.op_failed))
        }
    }
}

/**
 * RN 安排页顶上「时间线 | 重复的」与 [BizNavigator.planView] 同步:页面切换时经桥报上来([reported]),宿主记下但不重建页面;
 * 从外面打开旧的定时任务页(`BizPage.Schedules`,通知、深链)把 planView 改成「重复的」时([observed] 看到不是页面报的值),
 * 换一份属性([props],带序号,同一视图再来一次也是新属性),RN 页按新的视图重建。
 */
@androidx.compose.runtime.Stable
class RnPlanViewSync(initial: PlanView) {
    private var seq = 0
    private var shown: PlanView = initial
    var props: Map<String, Any?> by androidx.compose.runtime.mutableStateOf(propsOf(initial, 0))
        private set

    /** 页面报上来的切换(`Timeline` / `Repeating`);认不出的不理。 */
    fun reported(view: String, nav: BizNavigator) {
        val v = PlanView.entries.firstOrNull { it.name == view } ?: return
        shown = v
        nav.planView = v
    }

    /** 宿主的 planView 变了:不是页面自己切的就让页面换过去。 */
    fun observed(view: PlanView) {
        if (view == shown) return
        shown = view
        props = propsOf(view, ++seq)
    }

    private fun propsOf(view: PlanView, n: Int): Map<String, Any?> = mapOf("view" to view.name, "seq" to n)
}
