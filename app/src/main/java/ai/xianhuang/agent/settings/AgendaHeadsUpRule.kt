package ai.xianhuang.agent.settings

import android.app.NotificationManager

/**
 * 安排提醒能不能在屏幕顶部弹出(heads-up),纯逻辑,便于单测。
 *
 * - [Granted]:通知总开关开着、「安排提醒」频道是会弹出的级别,并且这台手机没有单独的、读不到的悬浮开关;
 * - [Unverifiable]:总开关和频道都满足,但品牌 ROM 另有「悬浮通知 / 横幅通知」开关,App 读不到;
 * - [Missing]:总开关关着,或频道被关掉 / 调低了。
 */
enum class HeadsUpState { Granted, Unverifiable, Missing }

/** 「去开启」要先做的那一步。 */
enum class HeadsUpStep {
    /** 安卓 13 起先要运行时权限 POST_NOTIFICATIONS。 */
    RequestPermission,
    /** 总开关关着(权限已给过或安卓 12 及以下):去应用通知设置页。 */
    OpenAppNotifications,
    /** 「安排提醒」频道被关或被调低:去该频道的系统设置页。 */
    OpenChannel,
    /** 品牌 ROM 的悬浮开关:去应用通知设置页(在这些系统上就是品牌自己的那一页)。 */
    OpenBrandSwitch,
}

object AgendaHeadsUpRule {
    /** 第 1 次生成安排时问;之后没授权时每 5 次再问一次(第 1、6、11……次)。 */
    const val EVERY = 5

    /**
     * 第 [count] 次生成安排(从 1 数起,持久化计数)时要不要弹说明。
     * - 已授权不弹;
     * - 缺总开关或频道:第 1、6、11……次弹(授权后又被关掉也按同一规则接着数);
     * - 只差读不到的品牌开关:只在第 1 次问一次,之后不再强迫用户。
     */
    fun shouldAsk(count: Int, state: HeadsUpState): Boolean = when (state) {
        HeadsUpState.Granted -> false
        HeadsUpState.Missing -> count >= 1 && (count - 1) % EVERY == 0
        HeadsUpState.Unverifiable -> count == 1
    }

    /** 由系统读到的情况得出状态。[channelImportance] 为空表示频道还没建,按建立时的高级别算。 */
    fun state(appAllowed: Boolean, channelImportance: Int?, brandHasHiddenSwitch: Boolean): HeadsUpState {
        val channelOk = (channelImportance ?: NotificationManager.IMPORTANCE_HIGH) >= NotificationManager.IMPORTANCE_HIGH
        return when {
            !appAllowed || !channelOk -> HeadsUpState.Missing
            brandHasHiddenSwitch -> HeadsUpState.Unverifiable
            else -> HeadsUpState.Granted
        }
    }

    /** 「去开启」先做哪一步;已授权时为空。 */
    fun step(sdkInt: Int, permissionGranted: Boolean, appAllowed: Boolean, channelImportance: Int?, brandHasHiddenSwitch: Boolean): HeadsUpStep? {
        val channelOk = (channelImportance ?: NotificationManager.IMPORTANCE_HIGH) >= NotificationManager.IMPORTANCE_HIGH
        return when {
            sdkInt >= 33 && !permissionGranted -> HeadsUpStep.RequestPermission
            !appAllowed -> HeadsUpStep.OpenAppNotifications
            !channelOk -> HeadsUpStep.OpenChannel
            brandHasHiddenSwitch -> HeadsUpStep.OpenBrandSwitch
            else -> null
        }
    }

    /**
     * 从系统页回来后还要不要再弹说明:换到了下一步(有进展)才再弹一次;同一步没做成、或刚去过品牌页,就不再追着问
     * (品牌开关读不到,去过一次就算数)。
     */
    fun askAgainAfterReturn(previous: HeadsUpStep, now: HeadsUpStep?): Boolean =
        now != null && now != previous && previous != HeadsUpStep.OpenBrandSwitch
}

/**
 * 各品牌把「通知在屏幕顶部弹出」那个开关叫什么(2026-11 在官方帮助页核对)。
 * [hiddenSwitch]:这个开关是品牌 ROM 自己的、App 读不到;三星和原生安卓的「弹出」就是频道本身的级别,读得到。
 */
enum class HeadsUpSwitch(val hiddenSwitch: Boolean) {
    /** 小米 / Redmi / POCO(HyperOS、MIUI):「悬浮通知」。 */
    Xiaomi(true),
    /** 华为 / 荣耀(HarmonyOS、EMUI、MagicOS):「横幅通知」。 */
    HuaweiHonor(true),
    /** OPPO / 一加 / realme(ColorOS、realme UI):「横幅通知」。 */
    Oppo(true),
    /** vivo / iQOO(OriginOS、Funtouch OS):「悬浮通知」。 */
    Vivo(true),
    /** 三星(One UI):「弹出式通知」。 */
    Samsung(false),
    /** 其他 / 原生安卓:「在屏幕上弹出」。 */
    Other(false);

    companion object {
        /** 品牌标准值(见 [ai.xianhuang.agent.routebook.DeviceBrand.normalize])→ 开关。 */
        fun ofBrand(normalized: String): HeadsUpSwitch = when (normalized) {
            "xiaomi" -> Xiaomi
            "huawei", "honor" -> HuaweiHonor
            "oppo", "oneplus", "realme" -> Oppo
            "vivo" -> Vivo
            "samsung" -> Samsung
            else -> Other
        }

        /** 厂商名优先,认不出时再看品牌名(有的机型厂商写代工厂)。 */
        fun of(manufacturer: String?, brand: String?): HeadsUpSwitch {
            val norm = ai.xianhuang.agent.routebook.DeviceBrand::normalize
            return ofBrand(norm(manufacturer)).takeUnless { it == Other } ?: ofBrand(norm(brand))
        }
    }
}
