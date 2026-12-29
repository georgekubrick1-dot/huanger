package ai.xianhuang.agent.biz

import android.content.Context
import ai.xianhuang.agent.core.biz.BizApi
import ai.xianhuang.agent.core.biz.Membership
import ai.xianhuang.agent.core.biz.MembershipUpgrade
import ai.xianhuang.agent.ui.biz.Celebrations
import ai.xianhuang.agent.ui.biz.UpgradeItem
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 会员的「闲晃天数」(后端线名「闲晃 X 天」,见 TrackNames)与升级庆祝(后端 docs/membership.md):
 * - App 回到前台时调 `POST /v1/membership/me/active-day`(后端当天只计一次,这里同一天也只发一次);带回的升级直接弹。
 * - 实时推送 `membership.upgraded` 也弹。
 * - 离线错过的:每个进程第一次回前台时取一次 `/me`,按各线与总等级的 maxLevelAt 比上次庆祝过的时间补弹;
 *   第一次用(本机没记过)只记下时间,不把历史升级当新的弹。
 * 庆祝排在 [celebrations],界面弹完调 `shown()`。
 */
class MembershipPulse(context: Context, private val api: () -> BizApi, private val scope: CoroutineScope) {
    private val prefs = context.applicationContext.getSharedPreferences("membership", Context.MODE_PRIVATE)
    val celebrations = Celebrations(object : Celebrations.ShownStore {
        override fun load(): Set<String> = prefs.getStringSet(KEY_SHOWN, emptySet()).orEmpty()
        override fun save(keys: Set<String>) { prefs.edit().putStringSet(KEY_SHOWN, keys.toSet()).apply() }
    })
    @Volatile private var caughtUp = false

    /** 界面回到前台(登录着才调)。 */
    fun onForeground(today: String = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString()) {
        scope.launch {
            if (prefs.getString(KEY_DAY, null) != today) {
                runCatching { api().membership.activeDay() }.onSuccess { r ->
                    prefs.edit().putString(KEY_DAY, today).apply()
                    celebrate(r.upgrades)
                }
            }
            if (!caughtUp) runCatching { api().membership.me() }.onSuccess { m -> caughtUp = true; catchUp(m) }
        }
    }

    /** 实时推送来的升级。 */
    fun onRealtime(upgrades: List<UpgradeItem>) {
        // 只排进去;已经弹过的由 Celebrations 按 (线, 等级) 挡掉。补弹的时间基准只用服务端的 maxLevelAt(见 catchUp),
        // 不记本机时间:本机时间和服务端毫秒精度的时间比,会把同一次升级判成「新的」反复补弹
        celebrations.add(upgrades)
    }

    /** 退出登录:下个账号从头记。 */
    fun reset() {
        prefs.edit().clear().apply()
        caughtUp = false
        celebrations.clear()
    }

    private fun celebrate(list: List<MembershipUpgrade>) {
        if (list.isEmpty()) return
        celebrations.add(list.map(::item))
    }

    private fun catchUp(m: Membership) {
        val (missed, latest) = missed(m, prefs.getString(KEY_SEEN, null))
        celebrations.add(missed)
        latest?.let(::markSeen)
    }

    private fun markSeen(at: String) {
        val old = prefs.getString(KEY_SEEN, null)
        if (old == null || later(at, old)) prefs.edit().putString(KEY_SEEN, at).apply()
    }

    companion object {
        private const val KEY_DAY = "activeDay"
        private const val KEY_SEEN = "celebratedAt"
        private const val KEY_SHOWN = "celebratedLevels"

        fun item(u: MembershipUpgrade) = UpgradeItem(u.code, ai.xianhuang.agent.ui.biz.TrackNames.display(u.code, u.name).ifBlank { if (u.kind == "TOTAL") "总等级" else u.code.orEmpty() }, u.toLevel)

        /**
         * 上次庆祝过之后升过级的线(和总等级),以及所有 maxLevelAt 里最新的那个。
         * [seen] 为 null(本机第一次)时不补弹,只返回最新时间让调用方记下。
         */
        fun missed(m: Membership, seen: String?): Pair<List<UpgradeItem>, String?> {
            val all = m.tracks.mapNotNull { t -> t.maxLevelAt?.let { it to UpgradeItem(t.code, ai.xianhuang.agent.ui.biz.TrackNames.display(t.code, t.name), t.level) } } +
                listOfNotNull(m.total.maxLevelAt?.let { it to UpgradeItem(null, "总等级", m.total.level) })
            val latest = all.map { it.first }.maxWithOrNull { a, b -> if (later(a, b)) 1 else if (later(b, a)) -1 else 0 }
            if (seen == null) return emptyList<UpgradeItem>() to latest
            return all.filter { later(it.first, seen) && it.second.toLevel > 0 }.map { it.second } to latest
        }

        private fun later(a: String, b: String): Boolean {
            val x = runCatching { Instant.parse(a) }.getOrNull() ?: return false
            val y = runCatching { Instant.parse(b) }.getOrNull() ?: return true
            return x.isAfter(y)
        }
    }
}
