package ai.xianhuang.agent.calls

/**
 * 通话时界面留在发起这通电话的对话里:拨出后系统的通话界面会盖上来,等它出来再把对话带回前台。
 * 这里只放「要不要带、用什么命令带」的判断;动手在 [CallRuntime](先自己启动,被系统拦下再经内置助手)。
 */
internal object CallForeground {
    /** 通话界面盖上来要一会儿:拨出被系统接住后等这么久再带回对话,免得两边抢前台。 */
    const val AFTER_DIALER_MS = 1_200L
    /** 自己启动后等这么久看有没有回到前台。 */
    const val SETTLE_MS = 900L

    /** 屏幕亮着、没锁屏、闲晃不在前台时才带回;锁屏、息屏不强行亮屏。 */
    fun shouldReturn(appInFront: Boolean, screenOn: Boolean, locked: Boolean): Boolean = !appInFront && screenOn && !locked

    /** 以 shell 身份打开 [activity] 并定位到 [conversationId] 的命令;对话编号不是寻常字符时不带(只回到 App)。 */
    fun command(packageName: String, activity: String, extraKey: String, conversationId: String?): String {
        val extra = conversationId?.takeIf { SAFE.matches(it) }?.let { " --es $extraKey $it" }.orEmpty()
        // 0x34000000 = NEW_TASK | CLEAR_TOP | SINGLE_TOP,和通知点开对话用的一样
        return "am start -n $packageName/$activity -f 0x34000000$extra"
    }

    private val SAFE = Regex("[A-Za-z0-9_.:-]{1,80}")
}
