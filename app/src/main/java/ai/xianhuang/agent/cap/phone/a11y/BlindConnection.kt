package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.shell.BlindWatch

/**
 * 无障碍连接「连着却是瞎的」:服务实例在,但系统给它的窗口列表在每一块屏上都是空的。
 *
 * 正常时主屏至少有状态栏、导航栏这些系统窗口,所以「所有屏加起来一个窗口都没有」不会是某个 App 的窗口特别
 * (防截屏、启动画面只让那一个窗口读不到根节点,窗口本身还在列表里),只能是这条连接坏了。
 * 0.7.2.1 Redmi Note 13R(Android 16)11-22 的评测里 59 场有 10 场是这样(13r-t1-zfb-bill-q0-X1-092843 等):
 * system_server 报「Attempted to add Accessibility overlay window with unknown token null」,整场 43 次读屏窗口列表全空。
 * 只用来把话说对(见 core 的 unreadable_window.accessibility),不放行任何动作。
 */
/**
 * C-3 无障碍失明一等触发原因:
 * - [ALL_DISPLAYS_EMPTY]: 服务连着，但所有屏一个窗口都没有（全屏假连接）。
 * - [TARGET_DISPLAY_BLIND]: 主屏有窗口，但目标虚拟屏上有前台 App 却没有任何窗口（虚拟屏失明）。
 * - [SERVICE_DISCONNECTED]: 服务实例已断开（instance.value == null）。
 */
internal enum class BlindReason(val wire: String) {
    ALL_DISPLAYS_EMPTY("all_displays_empty"),
    TARGET_DISPLAY_BLIND("target_display_blind"),
    SERVICE_DISCONNECTED("service_disconnected"),
}

internal object BlindConnection {
    /** 这样瞎着持续多久才去修:只有目标屏空着时多等(App 启动中窗口还没报上来,见 [BlindWatch.OTHER_DISPLAY_SPAN_MS]),其余照旧。 */
    fun spanMs(reason: BlindReason?): Long =
        if (reason == BlindReason.TARGET_DISPLAY_BLIND) BlindWatch.OTHER_DISPLAY_SPAN_MS else BlindWatch.MIN_SPAN_MS

    /**
     * 只是新页的窗口还没报上来,不是连接坏了:只有晃儿的屏空着,自愈没有失败过([lost]),也还没久到算连接坏了([sustained])。
     * 所有屏都空、服务断开的一律不算,照旧说连接坏了。
     */
    fun windowPending(reason: BlindReason?, lost: Boolean, sustained: Boolean): Boolean =
        reason == BlindReason.TARGET_DISPLAY_BLIND && !lost && !sustained

    /** [windowsPerDisplay]:系统报上来的每块屏的窗口数;一块屏都没报(空列表)也算瞎。没连着不算(那是断了)。 */
    fun blind(connected: Boolean, windowsPerDisplay: List<Int>): Boolean = connected && windowsPerDisplay.all { it == 0 }

    /**
     * C-3 综合诊断无障碍失明/断连状态:
     * 1. [connected] == false -> [BlindReason.SERVICE_DISCONNECTED]（不再把断连当正常而重置自愈计数）;
     * 2. 所有屏窗口数均为 0 -> [BlindReason.ALL_DISPLAYS_EMPTY];
     * 3. 目标屏有前台 App ([targetDisplayHasForegroundApp]) 且目标屏窗口数为 0 -> [BlindReason.TARGET_DISPLAY_BLIND]。
     */
    fun diagnose(
        connected: Boolean,
        windowsPerDisplay: List<Int>,
        targetDisplayHasForegroundApp: Boolean = false,
        targetDisplayWindows: Int = 0,
    ): BlindReason? = when {
        !connected -> BlindReason.SERVICE_DISCONNECTED
        windowsPerDisplay.all { it == 0 } -> BlindReason.ALL_DISPLAYS_EMPTY
        targetDisplayHasForegroundApp && targetDisplayWindows == 0 -> BlindReason.TARGET_DISPLAY_BLIND
        else -> null
    }
}
