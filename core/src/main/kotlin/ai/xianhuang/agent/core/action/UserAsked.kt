package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant

/**
 * 「看用户说没说」:加购物车、收藏、领券、联系商家这几类动作,用户这次的原话里要求了才做。主任务和子任务同一套规则
 * (比价子任务拿到的是主任务转交的用户原话)。只判点的那个按钮叫什么、用户说过什么;不计件数、不设上限。
 */
object UserAsked {
    enum class Kind { cart, favorite, coupon, contact }

    /** 按钮名(去掉空白、繁体折成简体后)是哪一类;「购物车」「我的收藏」「领券中心」这类入口不算。 */
    private val TARGETS: Map<Kind, Regex> = linkedMapOf(
        Kind.cart to Regex("^(?:立即|马上)?(?:加入|加到|放入|添加到?)(?:购物车|购物袋)[^\\s]{0,4}$|^加购[^\\s]{0,4}$|^(?i)add to (?:cart|bag)$"),
        Kind.favorite to Regex("^(?:加入|添加)?收藏(?:商品|店铺|宝贝|本店)?$|^(?i)(?:add to )?(?:favorites?|wishlist)$"),
        Kind.coupon to Regex("^(?:立即|马上|去|一键)?领(?:取|券|劵)?(?:优惠券)?$|^(?:立即|马上|一键)?领取(?:优惠券|红包|券)?$|^领券(?:购买|下单)?$|^(?:立即|马上|一键|开心)?(?:领|收下)\\d+(?:\\.\\d+)?元(?:红包|优惠券|券)$|^(?:开心|立即)?收下(?:红包)?$|^(?i)(?:claim|get coupon)$"),
        Kind.contact to Regex("^(?:联系|咨询|询问)(?:商家|卖家|店家|客服|掌柜)$|^(?:在线)?客服$|^问(?:一下|问)?(?:商家|卖家|店家|客服)$|^(?i)(?:contact seller|chat with seller)$"),
    )

    /** 用户原话里要求这一类的说法。 */
    private val ASKED: Map<Kind, Regex> = mapOf(
        Kind.cart to Regex("购物车|加购|加车|放车里|(?i)\\bcart\\b"),
        Kind.favorite to Regex("收藏|(?i)favorite|wishlist"),
        Kind.coupon to Regex("券|红包|优惠|(?i)coupon"),
        Kind.contact to Regex("(问|咨询|联系|找)(一下|问)?(商家|卖家|店家|客服|掌柜|店铺)|问问店|(?i)(ask|contact) (the )?(seller|shop|store)"),
    )

    /** 点的按钮叫 [name]:属于要用户说了才做的哪一类;不属于为 null。 */
    fun kindOf(name: String?): Kind? {
        val n = name?.let { Hant.fold(it).filterNot(Char::isWhitespace) }?.takeIf { it.isNotEmpty() } ?: return null
        return TARGETS.entries.firstOrNull { it.value.containsMatchIn(n) }?.key
    }

    /**
     * 用户原话 [said] 里要求了 [kind] 没有。要买、下单的话也算同意加购物车和用券(下单路上要用);联系商家只认明说要问商家。
     * 不收集用户的话时(测试、外部调用)[said] 为 null,按说了算。
     */
    fun asked(kind: Kind, said: List<String>?): Boolean {
        val words = said ?: return true
        val folded = words.map { unNegated(kind, Hant.fold(it)) }
        if (folded.any { ASKED.getValue(kind).containsMatchIn(it) }) return true
        return (kind == Kind.cart || kind == Kind.coupon) && PurchaseIntent.requested(words)
    }

    /** 用户原话里明说了 [kind](不把「要买、下单」当成同意加购物车);不收集用户的话时按说了算。 */
    fun explicitlyAsked(kind: Kind, said: List<String>?): Boolean {
        val words = said ?: return true
        return words.map { unNegated(kind, Hant.fold(it)) }.any { ASKED.getValue(kind).containsMatchIn(it) }
    }

    /** 否定说法前缀(「别加购」「不要领券」「不用收藏」):后面跟着的那一类不算要求。 */
    private const val NEG = "(?:别|不要|不用|不必|无需|勿|禁止|不许|不能|不)[^，,。；;！!？?\\s]{0,3}?"

    /**
     * 去掉原话里被否定的说法再看要求了没有(S3 2026-11-19:「只看价格，别加购也别下单」里的「加购」被当成要加购,
     * 淘宝详情页的「加入购物车」没被拦)。
     */
    private fun unNegated(kind: Kind, text: String): String = Regex(NEG + "(?:" + ASKED.getValue(kind).pattern + ")").replace(text, "")
}
