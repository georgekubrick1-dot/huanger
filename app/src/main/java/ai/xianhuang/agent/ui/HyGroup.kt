package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R

/**
 * 侧栏「晃友群」(0.7.2.0):企业微信群活码。开源版里的链接和二维码是占位,换成自己的群。换群只改这里的 [URL] 和 [QR](res/drawable-nodpi/hy_group_qr.jpg)。
 * 服务端活动横幅(EventBannerStore,`GET /v1/huanger/app/event-banner`)只下发图片和链接、没有群码位;要后台换群得另加 placement,本次不做。
 */
object HyGroup {
    /** 活码解出来的加群链接;在微信或企业微信里打开才进加群页,系统浏览器只显示「请在微信或企业微信中打开」。 */
    const val URL = "https://work.weixin.qq.com/gm/00000000000000000000000000000000"
    val QR: Int get() = R.drawable.hy_group_qr
    /** 存进相册的文件名(Pictures/Xianhuang/)。 */
    const val QR_FILE = "xianhuang_hy_group_qr.jpg"

    const val WECHAT = "com.tencent.mm"
    const val WEWORK = "com.tencent.wework"
    /**
     * 不用 weixin://dl/scan:微信 8.0.80 虽然接这个链接,但第三方 App 拉起后落到「对不起,当前页面无法访问」(13R 实测),
     * 所以退路是打开微信首页,提示从「+ › 扫一扫 › 相册」选刚存的码。
     */

    /**
     * 一次拉起尝试:[uri] 不为空时 ACTION_VIEW + BROWSABLE 打开它,[pkg] 为空时交给系统挑(通常是浏览器);
     * [uri] 为空时打开 [pkg] 的桌面入口(getLaunchIntentForPackage)。
     */
    data class Attempt(val kind: Kind, val uri: String?, val pkg: String?) {
        /** Intent 的各项(纯数据,JVM 单测能直接比);[HyGroupActions.intent] 照它造 Intent。 */
        val action: String get() = "android.intent.action.VIEW"
        val category: String get() = "android.intent.category.BROWSABLE"
        /** 从 Application context 拉起要 FLAG_ACTIVITY_NEW_TASK(0x10000000)。 */
        val flags: Int get() = 0x10000000
    }

    enum class Kind {
        /** 微信直接打开 https 加群链接;微信 8.0.80 没给 https 注册 intent-filter,实测找不到界面(START_INTENT_NOT_RESOLVED)。 */
        WechatLink,
        /** 企业微信打开加群链接。 */
        WeworkLink,
        /** 打开微信首页,先把二维码存进相册,提示从「+ › 扫一扫 › 相册」选。 */
        WechatApp,
        /** 去掉包名交给系统浏览器;浏览器里进不了群,提示截图扫码。 */
        Browser,
    }

    /**
     * 「打开微信加群」依次试的顺序:微信打开链接 → 企业微信打开链接 → 打开微信首页(码存相册) → 系统浏览器。
     * 没装的 App 直接跳过([installed] 看包名;Android 11+ 要在 manifest `<queries>` 里声明)。
     */
    fun plan(installed: (String) -> Boolean): List<Attempt> = buildList {
        val wechat = installed(WECHAT)
        if (wechat) add(Attempt(Kind.WechatLink, URL, WECHAT))
        if (installed(WEWORK)) add(Attempt(Kind.WeworkLink, URL, WEWORK))
        if (wechat) add(Attempt(Kind.WechatApp, null, WECHAT))
        add(Attempt(Kind.Browser, URL, null))
    }

    /** 按 [plan] 依次试,第一个 [start] 成功的就停,返回它;都打不开返回 null。 */
    inline fun open(plan: List<Attempt>, start: (Attempt) -> Boolean): Attempt? = plan.firstOrNull(start)

    /** 打开之后要不要补一句提示:打开微信首页时要从扫一扫的相册选码,浏览器里要截图扫码;都失败时也提示截图扫码。 */
    enum class Hint { None, PickFromAlbum, ScreenshotToScan }

    fun hint(opened: Attempt?): Hint = when (opened?.kind) {
        Kind.WechatLink, Kind.WeworkLink -> Hint.None
        Kind.WechatApp -> Hint.PickFromAlbum
        Kind.Browser, null -> Hint.ScreenshotToScan
    }
}
