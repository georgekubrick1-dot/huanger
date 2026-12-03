package ai.xianhuang.agent.cap.phone.a11y

/**
 * 无障碍连接「连着却是瞎的」:服务实例在,但系统给它的窗口列表在每一块屏上都是空的。
 *
 * 正常时主屏至少有状态栏、导航栏这些系统窗口,所以「所有屏加起来一个窗口都没有」不会是某个 App 的窗口特别
 * (防截屏、启动画面只让那一个窗口读不到根节点,窗口本身还在列表里),只能是这条连接坏了。
 * 0.7.2.1 Redmi Note 13R(Android 16)11-22 的评测里 59 场有 10 场是这样(13r-t1-zfb-bill-q0-X1-092843 等):
 * system_server 报「Attempted to add Accessibility overlay window with unknown token null」,整场 43 次读屏窗口列表全空。
 * 只用来把话说对(见 core 的 unreadable_window.accessibility),不放行任何动作。
 */
internal object BlindConnection {
    /** [windowsPerDisplay]:系统报上来的每块屏的窗口数;一块屏都没报(空列表)也算瞎。没连着不算(那是断了)。 */
    fun blind(connected: Boolean, windowsPerDisplay: List<Int>): Boolean = connected && windowsPerDisplay.all { it == 0 }
}
