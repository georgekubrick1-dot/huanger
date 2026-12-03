package ai.xianhuang.agent.realtime

import ai.xianhuang.agent.about.AppVersion

/**
 * 收到 `app.release`(后端 docs/release-push.md)后要不要提醒、怎么提醒(纯逻辑,不碰安卓):
 * - 本机已是这个版本或更新:不提醒(versionCode 优先;后端给的版本名比本机新但 versionCode 不新时也以 versionCode 为准);
 * - 同一版本只提醒一次:记住提醒过的最高 versionCode,不比它新的都不再提醒(后端已按账号去重,这里挡重连重放和多账号切换);
 * - 怎么提醒见 [delivery](0.6.17 起):能弹系统通知就弹(前台、后台都弹,高重要程度频道,横幅 / 吊顶);
 *   弹不了(没通知权限、频道被关)退回 App 内轻提示:前台马上给,后台等回到前台再给。
 */
class ReleasePushPolicy(
    private val currentVersionName: String,
    private val currentVersionCode: Int,
    private val store: Store,
) {
    /** 提醒过的最高 versionCode 存在哪里(安卓用 SharedPreferences,测试用内存)。 */
    interface Store {
        fun lastNotifiedCode(): Int
        fun setLastNotifiedCode(code: Int)
    }

    /** [Skip] 不提醒;[Notify] 要提醒(具体怎么提醒看 [delivery])。[InApp] 只为兼容旧调用,与 [Notify] 同义。 */
    enum class Decision { Skip, Notify, InApp }

    /** 一次提醒落到哪里。 */
    enum class Delivery {
        /** 系统通知(高重要程度频道,有权限时横幅弹出)。 */
        System,
        /** App 在前台、但弹不了系统通知:马上给一句 App 内提示。 */
        InAppNow,
        /** App 在后台、又弹不了系统通知:记下,回到前台时再给 App 内提示。 */
        InAppLater,
    }

    /** 本机比 [e] 旧。 */
    fun isOlder(e: RealtimeEvent.AppRelease): Boolean =
        if (currentVersionCode > 0) currentVersionCode < e.versionCode else AppVersion.isNewer(e.versionName, currentVersionName)

    @Synchronized
    fun decide(e: RealtimeEvent.AppRelease, appVisible: Boolean): Decision {
        if (!isOlder(e)) return Decision.Skip
        if (e.versionCode <= store.lastNotifiedCode()) return Decision.Skip
        store.setLastNotifiedCode(e.versionCode)
        return Decision.Notify
    }

    companion object {
        fun delivery(canNotify: Boolean, appVisible: Boolean): Delivery = when {
            canNotify -> Delivery.System
            appVisible -> Delivery.InAppNow
            else -> Delivery.InAppLater
        }
    }

    class MemoryStore(private var code: Int = 0) : Store {
        override fun lastNotifiedCode(): Int = code
        override fun setLastNotifiedCode(code: Int) { this.code = code }
    }
}
