package ai.xianhuang.agent.account

import android.content.Context
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * 左侧栏「AI Phone Use 大赛」入口显示与否(后端 `GET /v1/huanger/campaigns/current`,docs/huanger-campaign.md)。
 * 有进行中的活动才显示;结果记在本机,下次打开侧栏第一帧先用上次的(不闪),再向后端问一次。
 * 请求失败、没登录时沿用上次结果(没问过时不显示)。
 */
object CampaignEntryStore {
    private const val PREFS = "campaign_entry"
    private const val KEY = "live"
    private const val TTL_MS = 60_000L
    @Volatile private var lastFetchAt = 0L

    /** `{current: {...}}` → true,`{current: null}` → false,认不出 → null。 */
    fun parse(o: JsonObject): Boolean? = when (val c = o["current"]) {
        null -> null
        is JsonNull -> false
        is JsonObject -> true
        else -> null
    }

    fun cached(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    /** 问一次后端(一分钟内不重复问);返回此刻该不该显示入口。 */
    suspend fun refresh(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (nowMs - lastFetchAt < TTL_MS) return prefs.getBoolean(KEY, false)
        val live = HuangerAccount.get(context).campaignLive()
        if (live != null) {
            lastFetchAt = nowMs
            prefs.edit().putBoolean(KEY, live).apply()
        }
        return live ?: prefs.getBoolean(KEY, false)
    }

    /** 报名成功等场景下让下次打开侧栏立刻重新问。 */
    fun invalidate() { lastFetchAt = 0L }
}
