package ai.xianhuang.agent.account

import ai.xianhuang.agent.core.trigger.ScheduleLimits
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 网关按账号下发的限额(GET /me/limits);缺的项用默认。 */
data class GuardLimits(
    val maxSchedules: Int = 10,
    val minScheduleMinutes: Int = 15,
    val actionDaily: Int = 30,
    val stepsPerHour: Int = 600,
    val devicesPerAccount: Int = 3,
    /** 会员权益:同时跑几个任务;后端没给为 null。 */
    val parallelTasks: Int? = null,
    /** 后端开了联网搜索(`/search`);没开或旧后端为 false,这时不提供 web_search。 */
    val webSearch: Boolean = false,
) {
    val schedules: ScheduleLimits get() = ScheduleLimits(maxSchedules, minScheduleMinutes)

    companion object {
        fun parse(text: String?): GuardLimits {
            val o = text?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return GuardLimits()
            fun i(k: String, d: Int) = o[k]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toInt()?.takeIf { it > 0 } ?: d
            val d = GuardLimits()
            return GuardLimits(i("maxSchedules", d.maxSchedules), i("minScheduleMinutes", d.minScheduleMinutes).coerceAtLeast(1),
                i("actionDaily", d.actionDaily), i("stepsPerHour", d.stepsPerHour), i("devicesPerAccount", d.devicesPerAccount),
                o["parallelTasks"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toInt()?.takeIf { it > 0 },
                runCatching { o["webSearch"]?.jsonPrimitive?.contentOrNull == "true" }.getOrDefault(false))
        }
    }
}

/** 报一次动作后网关的结论:今天第几次、上限、要不要用户确认、要不要暂停。 */
data class ActionVerdict(val count: Int, val limit: Int, val confirm: Boolean, val pause: Boolean)

/** 账号绑过的一台设备;[current] 是这台手机。 */
data class BoundDevice(val did: String, val device: String, val boundAt: Long, val lastAt: Long, val current: Boolean)

/** 提交过的申请:类型(unbind / limits / appeal)、状态(pending / approved / rejected)、运营的回复。 */
data class AccountRequest(val id: String, val kind: String, val status: String, val content: String, val createdAt: Long, val note: String?, val did: String? = null)

data class AccountDevices(val limit: Int, val items: List<BoundDevice>, val requests: List<AccountRequest>) {
    companion object {
        fun parse(o: JsonObject): AccountDevices {
            fun JsonObject.s(k: String) = this[k]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
            fun JsonObject.l(k: String) = s(k)?.toDoubleOrNull()?.toLong() ?: 0L
            val items = (o["items"] as? JsonArray).orEmpty().mapNotNull { e ->
                val x = e as? JsonObject ?: return@mapNotNull null
                BoundDevice(x.s("did") ?: return@mapNotNull null, x.s("device").orEmpty(), x.l("boundAt"), x.l("lastAt"), x.s("current") == "true")
            }
            val requests = (o["requests"] as? JsonArray).orEmpty().mapNotNull { e ->
                val x = e as? JsonObject ?: return@mapNotNull null
                AccountRequest(x.s("id") ?: return@mapNotNull null, x.s("kind").orEmpty(), x.s("status").orEmpty(), x.s("content").orEmpty(),
                    x.l("created_at"), x.s("note"), x.s("did"))
            }
            return AccountDevices(o.l("limit").toInt().takeIf { it > 0 } ?: 3, items, requests)
        }
    }
}

/**
 * 同类动作的上限(见 [ai.xianhuang.agent.core.action.ActionQuota]):做成一次在后台报给网关,记下它回的结论;
 * 下一次同平台同类动作按记下的结论放行、要确认或暂停。报不上(断网、没登录)就按本机计数和默认上限估计。
 */
class GatewayActionQuota(
    private val report: (String, String) -> ActionVerdict?,
    private val limit: () -> Int,
    private val launch: (() -> Unit) -> Unit,
    private val today: () -> String = { java.time.LocalDate.now().toString() },
) : ai.xianhuang.agent.core.action.ActionQuota {
    private val verdicts = java.util.concurrent.ConcurrentHashMap<String, ActionVerdict>()
    private val local = java.util.concurrent.ConcurrentHashMap<String, Int>()

    override fun state(site: String, kind: ai.xianhuang.agent.core.action.SocialKind): ai.xianhuang.agent.core.action.QuotaState {
        val key = "${today()}|$site|${kind.wire}"
        val v = verdicts[key]
        val count = maxOf(v?.count ?: 0, local[key] ?: 0)
        val cap = v?.limit?.takeIf { it > 0 } ?: limit()
        // 下一次做完会是第 count+1 次:超过上限要确认,超过 3 倍暂停(和网关一致)
        return when {
            count + 1 > cap * 3 -> ai.xianhuang.agent.core.action.QuotaState.Pause
            count + 1 > cap -> ai.xianhuang.agent.core.action.QuotaState.Confirm
            else -> ai.xianhuang.agent.core.action.QuotaState.Ok
        }
    }

    override fun done(site: String, kind: ai.xianhuang.agent.core.action.SocialKind) {
        val key = "${today()}|$site|${kind.wire}"
        local.merge(key, 1, Int::plus)
        launch { report(site, kind.wire)?.let { verdicts[key] = it } }
    }
}
