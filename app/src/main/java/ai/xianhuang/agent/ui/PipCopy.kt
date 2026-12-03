package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr

/** 小画面上的说明文字。 */
object PipCopy {
    /**
     * 画面拿不到时的说明。[app] 是自己禁止截屏(FLAG_SECURE)的那个 App:说清是它禁止的,不是闲晃把屏幕盖黑了;
     * 认不出是哪个 App 时只说这一页截不到画面。
     */
    fun secureHint(app: String?): String =
        if (app.isNullOrBlank()) tr(R.string.pip_secure_hint) else tr(R.string.pip_secure_by_app, app)

    /**
     * 画面上要盖的那行说明:App 自己禁止截屏时说是它禁的;App 已挪到主屏由用户操作时(副屏这时是空的、看着是黑的)说在主屏上;
     * 都不是为 null(照实显示画面,闲晃自己不遮)。
     */
    fun frameNote(secureApp: String?, onMain: Boolean, selfOnMain: Boolean = false, blockedApp: String? = null, noPicture: Boolean = false): String? = when {
        // 前台模式下主屏就是闲晃自己:小窗里不画自己(画了就是一层套一层的画中画),只写一句
        selfOnMain -> tr(R.string.pip_self_on_main)
        // 屏上是用户禁用的 App:不放真画面,只写是哪个 App(见 [ai.xianhuang.agent.task.BlockedPreview])
        !blockedApp.isNullOrBlank() -> blockedHint(blockedApp)
        !secureApp.isNullOrBlank() -> secureHint(secureApp)
        onMain -> tr(R.string.pip_on_main)
        // 连着全黑又认不出是哪个 App 禁的(副屏这会儿没合成出内容):占位说一句,不放黑画面
        noPicture -> tr(R.string.pip_no_picture)
        else -> null
    }

    /** 黑画面换成占位:连着全黑、又不是哪个 App 自己禁止截屏(那种照旧放画面、盖一行字说是它禁的)。 */
    fun hidesFrame(noPicture: Boolean, secureApp: String?): Boolean = noPicture && secureApp.isNullOrBlank()

    /** 预览画面上是用户禁用的 App 时那块占位上的字:「这是你禁用的「X」」,[app] 是 App 的显示名。 */
    fun blockedHint(app: String): String = tr(R.string.pip_blocked_app, app)

    /** 前台模式的主屏画面:最上面的任务是闲晃自己([self])时不往小窗送(见 [frameNote])。读不到任务为 false,照常显示。 */
    fun showsSelf(topPackage: String?, self: String): Boolean = topPackage != null && topPackage == self
}
