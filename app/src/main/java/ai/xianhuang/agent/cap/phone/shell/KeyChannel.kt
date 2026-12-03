package ai.xianhuang.agent.cap.phone.shell

/**
 * 按键注入实际走到的通道:UHID 虚拟键盘 → 定向注入(副屏顶部任务的 uid)→ 非定向注入 → shell `input keyevent`。
 * 只用于诊断日志,定位真机上返回键注入失效时卡在哪一级(移植上游 Mika cd578ebc1)。日志只记屏号、uid、通道和结果,不记按键内容以外的东西。
 */
internal object KeyChannel {
    const val UHID = "uhid"
    const val TARGETED = "targeted"
    const val UNTARGETED = "untargeted"
    const val SHELL = "shell"

    fun describe(displayId: Int, uid: Int?, channel: String, ok: Boolean): String =
        "injectKey BACK display=$displayId uid=${uid ?: "-"} channel=$channel ok=$ok"
}
