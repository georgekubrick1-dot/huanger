package ai.xianhuang.agent.core.screentrace

/**
 * 屏图原料不记的包:整包跳过,一个字节都不落盘。银行和理财、邮箱、短信、通讯录、电话、相册、桌面和通知栏(会带出消息内容)、
 * 输入法(候选词就是用户正在打的字)、密码管理和验证器,还有闲晃自己(对话内容)。
 * 聊天(微信、QQ、钉钉这些)和支付、钱包(支付宝、云闪付、各家钱包)照常记(用户 2026-11-22 定:能到的页都收,微信、支付宝也收);
 * 它们的页上文字只留内置界面词,见 [TraceScrub]。
 */
object TracePackages {
    /** 写明的包。 */
    val EXACT: Set<String> = setOf(
        // 银行
        "cmb.pb", "com.cmbchina.ccd.pluto.cmbActivity", "com.icbc", "com.chinamworld.main", "com.chinamworld.bocmbci", "com.android.bankabc",
        "com.bankcomm.Bankcomm", "com.yitong.mbank.psbc", "com.ecitic.bank.mobile", "cn.com.spdb.mobilebank.per", "com.cib.cibmb",
        "com.pingan.paces.ccms", "com.cebbank.mobile.cemb", "cn.com.cmbc.newmbank", "com.cgbchina.xpt", "com.hxb.mobile.client", "com.webank.wemoney",
        // 证券、理财、借贷
        "com.eastmoney.android.berlin", "com.hexin.plat.android", "com.antfortune.wealth", "com.lufax.android", "com.xiaomi.jr", "com.duxiaoman.wallet",
        // 邮箱、短信、通讯录、电话
        "com.tencent.androidqqmail", "com.netease.mail", "com.google.android.gm", "com.android.email",
        "com.android.mms", "com.google.android.apps.messaging", "com.android.contacts", "com.android.dialer", "com.android.phone",
        // 系统界面、通知栏
        "com.android.systemui",
        // 密码管理、验证器
        "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.x8bit.bitwarden", "com.agilebits.onepassword",
    )

    /** 按包名里的词认:银行、钱包、支付、理财,短信、通讯录、电话、相册,桌面,输入法,闲晃自己。 */
    private val PATTERN = Regex(
        "bank|finance|securit|stock|licai|loan|credit|insurance" +
            "|(^|\\.)(mms|sms|messaging|contacts|dialer|incallui|gallery|gallery3d|photos|album|email|mail)(\\.|$)" +
            "|launcher|^com\\.miui\\.home$|inputmethod|(^|\\.)ime(\\.|$)|keyboard|sogou\\.input|iflytek\\.inputmethod|baidu\\.input" +
            "|xianhuang|authenticator|password|keychain|vault",
        RegexOption.IGNORE_CASE,
    )

    fun excluded(packageName: String?): Boolean {
        val p = packageName?.trim().orEmpty()
        return p.isEmpty() || p in EXACT || PATTERN.containsMatchIn(p)
    }
}
