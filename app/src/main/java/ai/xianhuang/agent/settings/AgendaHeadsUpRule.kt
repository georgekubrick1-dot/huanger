package ai.xianhuang.agent.settings

import ai.xianhuang.agent.R
import android.app.NotificationManager

/**
 * 安排提醒能不能准时、在屏幕顶部弹出(heads-up),纯逻辑,便于单测。
 *
 * - [Granted]:通知总开关开着、「安排提醒」频道是会弹出的级别、「闹钟和提醒」准许了,并且这台手机没有单独的、读不到的悬浮开关;
 * - [Unverifiable]:读得到的都满足,只剩品牌 ROM 另有的「悬浮通知 / 横幅通知」开关,App 读不到;
 * - [Missing]:总开关关着、频道被关掉 / 调低了,或没准许「闹钟和提醒」(到点可能晚到、不提醒)。
 */
enum class HeadsUpState { Granted, Unverifiable, Missing }

/** 「去开启」要先做的那一步(按顺序:先让通知发得出来,再让它准时,再让它弹出来)。 */
enum class HeadsUpStep {
    /** 安卓 13 起先要运行时权限 POST_NOTIFICATIONS。 */
    RequestPermission,
    /** 总开关关着(权限已给过或安卓 12 及以下):去应用通知设置页。 */
    OpenAppNotifications,
    /**
     * 安卓 12 起的特殊权限「闹钟和提醒」(`canScheduleExactAlarms`)没准许:到点的提醒、外卖跟进可能晚到甚至不来。
     * 去它自己的授权页;和通知里的悬浮开关不是一回事(0.7.3.8 用户报:说明卡把人带到全开着的通知页,真正没开的是这一项)。
     */
    OpenExactAlarm,
    /** 「安排提醒」频道被关或被调低:去该频道的系统设置页。 */
    OpenChannel,
    /** 品牌 ROM 的悬浮开关:读不到,只能请用户去应用通知设置页(在这些系统上就是品牌自己的那一页)看一眼。 */
    OpenBrandSwitch;

    /** 说的是「通知能不能弹出来」这条线(权限、总开关、频道、品牌开关);「闹钟和提醒」不是。 */
    val notification: Boolean get() = this != OpenExactAlarm
}

object AgendaHeadsUpRule {
    /** 第 1 次生成安排时问;之后没授权时每 5 次再问一次(第 1、6、11……次)。 */
    const val EVERY = 5

    /**
     * 第 [count] 次生成安排(从 1 数起,持久化计数)时要不要弹说明。
     * - 已授权不弹;
     * - 读得到的缺项(总开关、频道、闹钟和提醒):第 1、6、11……次弹(授权后又被关掉也按同一规则接着数);
     * - 只差读不到的品牌开关:只在第 1 次问一次;用户点「去看看」去过品牌页([brandVisited])就算数,不再问。
     */
    fun shouldAsk(count: Int, state: HeadsUpState, brandVisited: Boolean = false): Boolean = when (state) {
        HeadsUpState.Granted -> false
        HeadsUpState.Missing -> count >= 1 && (count - 1) % EVERY == 0
        HeadsUpState.Unverifiable -> count == 1 && !brandVisited
    }

    /**
     * 由系统读到的情况得出状态。[channelImportance] 为空表示频道还没建,按建立时的高级别算;
     * [exactAlarm] 是「闹钟和提醒」准许了没有(安卓 11 及以下没有这项,传 true)。
     */
    fun state(appAllowed: Boolean, channelImportance: Int?, brandHasHiddenSwitch: Boolean, exactAlarm: Boolean = true): HeadsUpState {
        val channelOk = (channelImportance ?: NotificationManager.IMPORTANCE_HIGH) >= NotificationManager.IMPORTANCE_HIGH
        return when {
            !appAllowed || !channelOk || !exactAlarm -> HeadsUpState.Missing
            brandHasHiddenSwitch -> HeadsUpState.Unverifiable
            else -> HeadsUpState.Granted
        }
    }

    /** 「去开启」先做哪一步;都满足时为空。实际缺哪项就说哪项、去哪项的页面,读不到的品牌开关排最后。 */
    fun step(
        sdkInt: Int, permissionGranted: Boolean, appAllowed: Boolean, channelImportance: Int?, brandHasHiddenSwitch: Boolean,
        exactAlarm: Boolean = true,
    ): HeadsUpStep? {
        val channelOk = (channelImportance ?: NotificationManager.IMPORTANCE_HIGH) >= NotificationManager.IMPORTANCE_HIGH
        return when {
            sdkInt >= 33 && !permissionGranted -> HeadsUpStep.RequestPermission
            !appAllowed -> HeadsUpStep.OpenAppNotifications
            !exactAlarm -> HeadsUpStep.OpenExactAlarm
            !channelOk -> HeadsUpStep.OpenChannel
            brandHasHiddenSwitch -> HeadsUpStep.OpenBrandSwitch
            else -> null
        }
    }

    /**
     * 从系统页回来后还要不要再弹说明:换到了下一步(有进展)才再弹一次;同一步没做成、或刚去过品牌页,就不再追着问
     * (品牌开关读不到,去过一次就算数)。下一步只剩读不到的品牌开关时,只从通知那条线接着问(刚开了闹钟和提醒不接着问它),
     * 去过品牌页的也不问。
     */
    fun askAgainAfterReturn(previous: HeadsUpStep, now: HeadsUpStep?, brandVisited: Boolean = false): Boolean =
        now != null && now != previous && previous != HeadsUpStep.OpenBrandSwitch &&
            !(now == HeadsUpStep.OpenBrandSwitch && (brandVisited || !previous.notification))

    /** 待弹的说明此刻怎么办。 */
    enum class Display {
        /** 有任务在进行(含等用户回卡片、接管):先不弹,免得盖住任务界面;任务都结束了再弹。 */
        Wait,
        Show,
        /** 现在读到已经没什么要开的了,或只剩去过一次的品牌页:收起,不弹。 */
        Drop,
    }

    /** [tasksRunning]:此刻有任务在跑或在排队。[step] 是此刻读到的那一步。 */
    fun display(tasksRunning: Boolean, step: HeadsUpStep?, brandVisited: Boolean): Display = when {
        tasksRunning -> Display.Wait
        step == null -> Display.Drop
        step == HeadsUpStep.OpenBrandSwitch && brandVisited -> Display.Drop
        else -> Display.Show
    }
}

/**
 * 说明卡的账:生成过几次安排、上一次是哪一轮、有没有待弹的、去没去过品牌页。纯数据,存取在 [AgendaHeadsUp]。
 * [brandVisited]:读不到开关的品牌,用户点过一次「去看看」(去过品牌页)就算数,以后不再为它弹。
 */
data class HeadsUpLedger(
    val count: Int = 0,
    val lastRun: String? = null,
    val pending: Boolean = false,
    val brandVisited: Boolean = false,
) {
    /** 生成了一条安排。同一轮([runKey] 相同)只数一次;[state] 现读(读不到当已授权);[suppressed](dev 包)只记数不弹。 */
    fun created(runKey: String?, state: () -> HeadsUpState, suppressed: Boolean): HeadsUpLedger {
        if (runKey != null && runKey == lastRun) return this
        val n = count + 1
        val ask = !suppressed && AgendaHeadsUpRule.shouldAsk(n, state(), brandVisited)
        return copy(count = n, lastRun = runKey, pending = pending || ask)
    }

    /** 点了「去开启 / 去看看」:收起;去的是品牌页就记下。 */
    fun went(step: HeadsUpStep): HeadsUpLedger =
        copy(pending = false, brandVisited = brandVisited || step == HeadsUpStep.OpenBrandSwitch)

    /** 点了「以后再说」,或已经不用再弹。 */
    fun dismissed(): HeadsUpLedger = copy(pending = false)

    /**
     * 从系统页回来:换到了下一步才再弹一次(不增加计数,见 [AgendaHeadsUpRule.askAgainAfterReturn])。
     * [rerouted]:刚才去的频道页上没有要开的那一行、已经记下下次先去应用通知页([AgendaHeadsUp.noteGate]);
     * 还是频道这一步也再弹一次,让用户再点「去开启」走新的那条路(只这一回,记下之后不会再走到没有那一行的页)。
     */
    fun returned(previous: HeadsUpStep, now: HeadsUpStep?, suppressed: Boolean, rerouted: Boolean = false): HeadsUpLedger =
        if (!suppressed && (AgendaHeadsUpRule.askAgainAfterReturn(previous, now, brandVisited) ||
                (rerouted && previous == HeadsUpStep.OpenChannel && now == HeadsUpStep.OpenChannel))) copy(pending = true) else this

    fun display(tasksRunning: Boolean, step: HeadsUpStep?): AgendaHeadsUpRule.Display =
        if (!pending) AgendaHeadsUpRule.Display.Drop else AgendaHeadsUpRule.display(tasksRunning, step, brandVisited)
}

/**
 * 各品牌把「通知在屏幕顶部弹出」那个开关叫什么(2026-11 在官方帮助页核对)。
 * [hiddenSwitch]:这个开关是品牌 ROM 自己的、App 读不到;三星和原生安卓的「弹出」就是频道本身的级别,读得到。
 * [appGate]:应用通知页上还有一个应用级的同名总开关,它关着时频道页上不显示频道自己的那一行(只填实机核对过的;
 * 没核对过的机型靠在频道页上现认,见 [SpotHint.rowMissing] 和 [AgendaHeadsUp.gateSeen])。
 */
enum class HeadsUpSwitch(val hiddenSwitch: Boolean, val appGate: Boolean = false) {
    /** 小米 / Redmi / POCO(HyperOS、MIUI):「悬浮通知」。应用级的关着时频道页没有这一行(HyperOS 3 实机,0.7.3.8 回归第十二节)。 */
    Xiaomi(true, appGate = true),
    /** 华为 / 荣耀(HarmonyOS、EMUI、MagicOS):「横幅通知」。 */
    HuaweiHonor(true),
    /** OPPO / 一加 / realme(ColorOS、realme UI):「横幅通知」。 */
    Oppo(true),
    /** vivo / iQOO(OriginOS、Funtouch OS):「悬浮通知」。应用级的管不管频道页那一行没实机核对,不填 [appGate],现认。 */
    Vivo(true),
    /** 三星(One UI):频道页上叫「显示为弹出窗口」(One UI 8 实机核对,0.7.3.8 回归 N2)。 */
    Samsung(false),
    /** 其他 / 原生安卓:「在屏幕上弹出」。 */
    Other(false);

    /** 这个开关在系统里的叫法(字符串资源);说明卡和「闹钟和提醒」通知都用它。 */
    val nameRes: Int get() = when (this) {
        Xiaomi -> R.string.headsup_switch_xiaomi
        HuaweiHonor -> R.string.headsup_switch_huawei
        Oppo -> R.string.headsup_switch_oppo
        Vivo -> R.string.headsup_switch_vivo
        Samsung -> R.string.headsup_switch_samsung
        Other -> R.string.headsup_switch_other
    }

    companion object {
        /** 品牌标准值(见 [ai.xianhuang.agent.lushu.DeviceBrand.normalize])→ 开关。 */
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
            val norm = ai.xianhuang.agent.lushu.DeviceBrand::normalize
            return ofBrand(norm(manufacturer)).takeUnless { it == Other } ?: ofBrand(norm(brand))
        }
    }
}
