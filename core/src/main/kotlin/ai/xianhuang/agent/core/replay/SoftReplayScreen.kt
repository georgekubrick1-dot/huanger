package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.action.PaymentAuth
import ai.xianhuang.agent.core.action.RiskPreview
import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.memory.SensitiveFilter
import ai.xianhuang.agent.core.routebook.GoalEvidence
import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates

/** 软回放里决策模型可选的一个屏上控件:[id] 是 c1..cN,坐标和编号只在宿主这边([element])。 */
data class SoftCandidate(val id: String, val element: UiElement, val what: String, val where: String)

/**
 * 软回放的确定性部分,不调任何模型:哪些屏直接交还主模型([blocker])、哪些控件能当候选([candidates])、
 * 屏幕关键文字怎么摘([keyTexts])。离线测评(2026-11)里决策模型在验证码、登录墙、支付密码、刷脸这几类屏上
 * 把握到 0.8 也会选错,还会把「领取」一类按钮当成该点的:这些都由这里先拦,不交给模型判断。
 */
object SoftReplayScreen {
    /** 最多给几个控件候选。 */
    const val MAX_CANDIDATES = 20
    /** 写进问题说明里的屏幕文字上限(字符)。 */
    const val MAX_SCREEN_CHARS = 1_200
    private const val MAX_TEXT = 30
    private const val MAX_WHAT = 24

    /**
     * 屏上出现就交还主模型的字样:验证码、滑块、登录、密码、刷脸 / 指纹、支付、授权、手机号、实名一类。
     * 宁可多交还(多一次大模型调用),不让决策模型在这类屏上点任何东西。
     */
    private val BLOCKER = Regex(
        "验证码|校验码|动态码|短信码|获取验证|安全验证|人机验证|身份验证|滑块|拖动|向右滑|拼图|请完成验证|" +
            "登录|登陆|注册|一键登|本机号码|手机号|电话号码|绑定手机|" +
            "密码|口令|刷脸|人脸|面容|指纹|实名|身份证|" +
            "支付|付款|收银台|银行卡|" +
            "授权|允许.{0,8}(访问|获取|使用)|权限",
    )
    private val BLOCKER_EN = Regex(
        "(?<![a-z])(captcha|verification|verify|log ?in|sign ?in|sign ?up|password|passcode|face ?id|touch ?id|fingerprint|payment|checkout|authori[sz]e|permission|phone number)(?![a-z])",
        RegexOption.IGNORE_CASE,
    )

    /**
     * 不管把握多高都不放进候选的按钮:领取、同意、授权、开通一类会替用户接受什么、开通什么、拿走什么的动作
     * (离线测评里没有弹窗的屏也会被选成「领取弹窗」)。
     */
    private val CONSENT = Regex(
        "领取|领券|领红包|抢购|抢券|同意|授权|允许|接受|开通|签约|绑定|订阅|关注|加入|报名|参与|安装|下载|升级|更新|兑换|使用优惠|立即使用|去使用",
    )
    private val CONSENT_EN = Regex(
        "(?<![a-z])(claim|agree|accept|allow|authori[sz]e|subscribe|sign up|join|install|download|upgrade|update|redeem|follow)(?![a-z])",
        RegexOption.IGNORE_CASE,
    )

    /** 这一屏要直接交还主模型时返回命中的依据,否则为 null。 */
    fun blocker(s: ScreenSnapshot): String? {
        if (s.protected) return "protected page"
        if (s.elements.any { it.secret }) return "password field"
        PaymentAuth.detect(s)?.let { return it }
        IrreversibleDetector.paymentPage(s)?.let { return it }
        for (e in s.elements) {
            for (t in listOfNotNull(e.name, e.placeholder, e.resourceId?.substringAfterLast('/'))) {
                // 商品卡片上的销量(「300+人付款」)是页面内容,不是付款:搜索结果页不因它交还(和付款页判断同一条规则)
                val f = Hant.fold(t).replace(IrreversibleDetector.SALES_COUNT, "")
                BLOCKER.find(f)?.let { return it.value }
                BLOCKER_EN.find(f)?.let { return it.value }
            }
        }
        return null
    }

    /** 按名字算「领取 / 同意 / 授权」一类的按钮。 */
    fun consent(name: String): Boolean {
        val f = Hant.fold(name)
        return CONSENT.containsMatchIn(f) || CONSENT_EN.containsMatchIn(f)
    }

    /**
     * 屏上可当候选的控件,按和 [hints](路书剩下步骤、目标的文字)的相似度、再按自上而下排,最多 [MAX_CANDIDATES] 个。
     * 不收:不可点、禁用、输入框、密码框、开关勾选框(改设置)、看不出名字的、领取同意一类([consent])、
     * 执行入口会判成不可逆或免验证扣款的(付款、下单、发送、删除……,只交还不点),以及 [exclude] 里的
     * (已做过的路书步骤、这次软回放点过的、路线下一步本身)。
     */
    fun candidates(s: ScreenSnapshot, hints: List<String>, exclude: (UiElement) -> Boolean): List<SoftCandidate> {
        val hint = hints.flatMap { RouteMatcher.bigrams(it) }.toSet()
        return s.elements
            .filter { e -> e.clickable && !e.editable && !e.secret && UiStates.DISABLED !in e.states && !GoalEvidence.isSwitch(e) && e.bounds.size == 4 }
            .mapNotNull { e -> label(e, s)?.let { e to it } }
            .filter { (e, name) -> !consent(name) && !irreversible(e, s) && !exclude(e) && SensitiveFilter.hit(name) == null }
            .distinctBy { (e, name) -> name to region(e) }
            .sortedWith(compareByDescending<Pair<UiElement, String>> { (_, name) -> RouteMatcher.jaccard(hint, RouteMatcher.bigrams(name)) }
                .thenBy { (e, _) -> e.bounds[1] }.thenBy { (e, _) -> e.bounds[0] })
            .take(MAX_CANDIDATES)
            .mapIndexed { i, (e, name) -> SoftCandidate("c${i + 1}", e, "${kind(e)} 「$name」", region(e)) }
    }

    /** 点它会被执行入口判成付款、下单、发送、删除一类(或免验证扣款):不进候选。 */
    fun irreversible(e: UiElement, s: ScreenSnapshot): Boolean = RiskPreview.tapIsRisky(e, s)

    /** 控件在候选里的名字:自己的名字,没有时取落在它里面的文字;都没有为 null。 */
    internal fun label(e: UiElement, s: ScreenSnapshot): String? {
        val own = e.name.trim()
        val text = own.ifEmpty {
            s.elements.filter { it !== e && !it.clickable && it.name.isNotBlank() && inside(it, e) }.joinToString(" ") { it.name.trim() }
        }
        return text.take(MAX_WHAT).ifBlank { null }
    }

    private fun inside(x: UiElement, c: UiElement) = x.bounds.size == 4 && c.bounds.size == 4 &&
        x.bounds[0] >= c.bounds[0] && x.bounds[1] >= c.bounds[1] && x.bounds[2] <= c.bounds[2] && x.bounds[3] <= c.bounds[3]

    private fun kind(e: UiElement): String {
        val r = e.role.lowercase()
        return when {
            "tab" in r -> "tab"
            "image" in r || "icon" in r -> "icon"
            "item" in r || "row" in r || "cell" in r -> "list item"
            "link" in r -> "link"
            else -> "button"
        }
    }

    /** 屏上的大致位置(0–999 坐标分三行三列)。 */
    fun region(e: UiElement): String {
        val cx = (e.bounds[0] + e.bounds[2]) / 2
        val cy = (e.bounds[1] + e.bounds[3]) / 2
        val v = when { cy < 333 -> "top"; cy < 666 -> "middle"; else -> "bottom" }
        val h = when { cx < 333 -> "left"; cx < 666 -> "center"; else -> "right" }
        return "$v $h"
    }

    /**
     * 写进问题说明的屏幕关键文字:输入框里的字、密码框、像验证码卡号的字都不要;按和 [hints] 的相关程度排,
     * 超出 [MAX_SCREEN_CHARS] 先裁不相关的(背景、列表内容),留下的按屏上顺序写。
     */
    fun keyTexts(s: ScreenSnapshot, hints: List<String>): String {
        val hint = hints.flatMap { RouteMatcher.bigrams(it) }.toSet()
        val texts = s.elements.asSequence()
            .filter { !it.editable && !it.secret && it.name.isNotBlank() }
            .map { it.name.trim().replace('\n', ' ').take(MAX_TEXT) }
            .filter { SensitiveFilter.hit(it) == null }
            .distinct().toList()
        val ranked = texts.withIndex().sortedByDescending { (_, t) -> RouteMatcher.jaccard(hint, RouteMatcher.bigrams(t)) }
        val kept = mutableListOf<IndexedValue<String>>()
        var used = 0
        for (t in ranked) {
            if (used + t.value.length + 3 > MAX_SCREEN_CHARS) continue
            kept += t; used += t.value.length + 3
        }
        return kept.sortedBy { it.index }.joinToString(" | ") { it.value }
    }
}
