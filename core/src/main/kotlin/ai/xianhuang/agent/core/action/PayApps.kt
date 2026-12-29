package ai.xianhuang.agent.core.action

/**
 * 支付 App 的名单,全仓只有这一份(0.7.3.7 G1:以前散在 PaymentResult、PaymentAuth、TypingFallback、PurchaseDispatchBoundary 几处,
 * 内容还不一样)。按包名认收银台不取消:支付密码键盘、刷脸验证、免密签约这些页面上常常没有金额和收款方,只看字会漏拦。
 */
object PayApps {
    /** 收银台 App:支付宝、微信、云闪付、常见银行和钱包。下单的 App 拉起它们付这一笔;付款结果也在这里看。 */
    val CASHIER: Set<String> = setOf(
        "com.eg.android.AlipayGphone", "com.tencent.mm", "com.unionpay",
        "com.android.bankabc", "com.chinamworld.main", "cmb.pb", "com.icbc", "com.chinamworld.bocmbci",
        "com.bankcomm.Bankcomm", "com.ecitic.bank.mobile", "com.cebbank.mobilebank", "cn.com.spdb.mobilebank.per",
        "com.cib.cibmb", "com.pingan.paces.ccms", "com.yitong.mbank.psbc", "com.jd.jrapp", "com.huawei.wallet",
    )

    /**
     * 其中密码键盘页常防截屏、读不到字的几家(支付宝、云闪付、农行、建行、招行):在它们里面,屏上没有付款字样也按付款语境认
     * 受保护的页、密码框、安全键盘(交本人),也不拿剪贴板往里贴字。微信不在里面:微信大部分页面是聊天,不是付款。
     */
    val KEYPAD: Set<String> = setOf("com.eg.android.AlipayGphone", "com.unionpay", "com.android.bankabc", "com.chinamworld.main", "cmb.pb")

    /** [pkg] 是收银台 App:在 [CASHIER] 里。 */
    fun cashier(pkg: String?): Boolean = pkg != null && pkg in CASHIER

    /** [pkg] 是收银台或银行 App:在 [CASHIER] 里,或包名里带 bank(没列全的银行)。 */
    fun cashierOrBank(pkg: String?): Boolean = pkg != null && (pkg in CASHIER || pkg.contains("bank", ignoreCase = true))

    /** [pkg] 是密码键盘页常读不到字的那几家([KEYPAD])。 */
    fun keypad(pkg: String?): Boolean = pkg != null && pkg in KEYPAD
}
