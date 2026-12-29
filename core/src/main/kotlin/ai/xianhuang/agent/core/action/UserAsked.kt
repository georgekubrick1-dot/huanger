package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates

/**
 * 「看用户说没说」:加购物车、收藏、取消收藏/关注、领券、联系商家这几类动作,用户这次的原话里要求了才做。主任务和子任务同一套规则
 * (比价子任务拿到的是主任务转交的用户原话)。只判点的那个按钮叫什么、用户说过什么;不计件数、不设上限。
 */
object UserAsked {
    /**
     * [call](0.7.2.12 电话选 A):打电话。只用 [explicitlyAsked] 看用户说没说(不在 [TARGETS] 里:拨出键由
     * [ai.xianhuang.agent.core.gate.IrreversibleDetector.isCall] 认,没说时走先问卡 [AskFirst.Kind.Call],不是直接拒)。
     */
    enum class Kind { cart, favorite, unfavorite, coupon, contact, call }

    /** 按钮名(去掉空白、繁体折成简体后)是哪一类;「购物车」「我的收藏」这类入口不算。 */
    private val TARGETS: Map<Kind, Regex> = linkedMapOf(
        Kind.cart to Regex("^(?:立即|马上)?(?:加入|加到|放入|添加到?)(?:购物车|购物袋)[^\\s]{0,4}$|^加购[^\\s]{0,4}$|^(?i)add to (?:cart|bag)$"),
        // GD-3:「取消收藏」「取消关注」「已收藏」开关归为改数据（放 favorite 之前，避免与收藏混淆）
        Kind.unfavorite to Regex("^(?:取消收藏|移除收藏|删(?:除|掉)收藏|取消关注|不再关注|已收藏|.{1,8}[(（]?已收藏[)）]?)$|^(?i)(?:removefromfavorites?|unfavorite|unfollow)$"),
        Kind.favorite to Regex("^(?:加入|添加)?收藏(?:商品|店铺|宝贝|本店)?$|^(?i)(?:add to )?(?:favorites?|wishlist)$"),
        Kind.coupon to Regex("^(?:立即|马上|去|一键|戳我|点我|点击)?领(?:取|券|劵)?(?:优惠券|中心)?$|^(?:立即|马上|一键)?领取(?:优惠券|红包|券)?$|^领[券劵](?:购买|购|下单|中心)?$|^(?:立即|马上|一键|开心)?(?:领|收下)\\d+(?:\\.\\d+)?元(?:红包|优惠券|券)$|^(?:开心|立即)?收下(?:红包)?$|^(?i)(?:claim|get coupon)$"),
        Kind.contact to Regex("^(?:联系|咨询|询问)(?:商家|卖家|店家|客服|掌柜)$|^(?:在线)?客服$|^问(?:一下|问)?(?:商家|卖家|店家|客服)$|^(?i)(?:contact seller|chat with seller)$"),
    )

    /** 用户原话里要求这一类的说法。 */
    private val ASKED: Map<Kind, Regex> = mapOf(
        Kind.cart to Regex("购物车|加购|加车|放车里|(?i)\\bcart\\b"),
        Kind.favorite to Regex("收藏|(?i)favorite|wishlist"),
        Kind.unfavorite to Regex("取消收藏|移[除出]收藏|删[除掉]收藏|取消关注|不再关注|取关|(?i)unfavorite|unfollow|remove from favorites?"),
        Kind.coupon to Regex("券|红包|优惠|(?i)coupon"),
        Kind.contact to Regex("(问|咨询|联系|找)(一下|问)?(商家|卖家|店家|客服|掌柜|店铺)|问问店|(?i)(ask|contact) (the )?(seller|shop|store)"),
        Kind.call to Regex("打(个|一个|一下|通)?电话|电话(打|拨)|拨(打|号|通|个|一下)|致电|回电|语音通话|视频通话|(?i)\\b(call|dial)\\b"),
    )

    private val BOTTOM_NAV_WORDS = setOf("首页", "我的", "消息", "发现", "推荐", "卖闲置", "发布", "动态", "主页", "分类", "社区", "频道", "商城", "逛逛")
    private val TAB_SIBLING_WORDS = BOTTOM_NAV_WORDS + setOf("关注", "粉丝", "历史", "足迹", "点赞", "赞过", "浏览", "喜欢", "书签", "下载", "记录", "活动", "睡眠", "在售", "已买", "订单", "全部", "商品", "店铺", "笔记", "视频")
    private val PRODUCT_BAR_WORDS = Regex("加入购物车|加购|立即购买|领券购买|免拼购买|立即下单|去购买|马上买|立即支付|确认购买")
    private val PURE_COUNT = Regex("^\\d+(?:\\.\\d+)?[万千百wWkK]?\\+?$")

    /**
     * GD-3: 位于屏幕底部(>=840)、同一水平带内存在至少 3 个等宽不重叠可点槽位的固定底栏导航项
     * (不依赖同行文字,覆盖转转底栏图标无文字场景;同行含购买/加购词的商品详情购买底栏排除)。
     */
    internal fun isBottomNavSlot(target: UiElement?, screen: ScreenSnapshot?): Boolean {
        val t = target ?: return false
        val s = screen ?: return false
        if (!t.clickable || t.bounds.size != 4) return false
        val top = t.bounds[1]; val bottom = t.bounds[3]
        if (top < 840) return false
        val tw = t.bounds[2] - t.bounds[0]
        val th = bottom - top
        if (tw !in 110..360 || th !in 30..160) return false
        val cy = (top + bottom) / 2
        val row = s.elements.filter { e ->
            e.bounds.size == 4 && cy in e.bounds[1]..e.bounds[3] && (e.bounds[3] - e.bounds[1]) <= 200
        }
        if (row.any { PRODUCT_BAR_WORDS.containsMatchIn(Hant.fold(it.name).filterNot(Char::isWhitespace)) }) return false
        val peers = s.elements.filter { e ->
            e.clickable && e.bounds.size == 4 &&
                kotlin.math.abs(e.bounds[1] - top) <= 24 &&
                kotlin.math.abs(e.bounds[3] - bottom) <= 24 &&
                run {
                    val w = e.bounds[2] - e.bounds[0]
                    w in 110..360 && kotlin.math.abs(w - tw) <= maxOf(40, tw / 3)
                }
        }.sortedBy { it.bounds[0] }
        val nonOverlapping = mutableListOf<UiElement>()
        for (p in peers) {
            val prev = nonOverlapping.lastOrNull()
            if (prev == null || p.bounds[0] >= prev.bounds[2] - 20) nonOverlapping += p
        }
        return nonOverlapping.size >= 3
    }

    /**
     * GD-3: 光秃秃的「收藏」出现在底栏、Tab 或带数量（同格/上下相邻纯数字）时，按导航入口放行，不当成「加收藏」。
     * 明确的「加入收藏」「收藏商品」或商品详情页购买底栏上的「收藏」仍按加收藏拦截。
     */
    fun isFavoriteEntry(target: UiElement?, screen: ScreenSnapshot?): Boolean {
        val t = target ?: return false
        val s = screen ?: return false
        val n = Hant.fold(t.name).filterNot(Char::isWhitespace)
        if (n != "收藏") return false
        val hasBounds = t.bounds.size == 4
        val row = if (hasBounds) {
            val cy = (t.bounds[1] + t.bounds[3]) / 2
            s.elements.filter { e -> e !== t && e.bounds.size == 4 && cy in e.bounds[1]..e.bounds[3] && (e.bounds[3] - e.bounds[1]) <= 200 }
        } else emptyList()
        if (row.any { PRODUCT_BAR_WORDS.containsMatchIn(Hant.fold(it.name).filterNot(Char::isWhitespace)) }) return false
        if (navEntry(t, s)) return true
        // 4. 带数量（个人页统计格：容器内或正上方/正下方有纯数字计数）
        if (hasBounds) {
            val l = t.bounds[0]; val top = t.bounds[1]; val r = t.bounds[2]; val bottom = t.bounds[3]
            val hasCount = s.elements.any { e ->
                e !== t && e.bounds.size == 4 && PURE_COUNT.matches(Hant.fold(e.name).filterNot(Char::isWhitespace)) && run {
                    val ecx = (e.bounds[0] + e.bounds[2]) / 2
                    val insideX = ecx in l..r
                    val insideBox = e.bounds[0] >= l && e.bounds[1] >= top && e.bounds[2] <= r && e.bounds[3] <= bottom
                    val stackedNear = insideX && ((e.bounds[3] in (top - 100)..top) || (e.bounds[1] in bottom..(bottom + 100)))
                    insideBox || stackedNear
                }
            }
            if (hasCount) return true
        }
        return false
    }

    /**
     * 选项卡、导航栏、底栏上的入口(点它是换页,不是那个动作):1. 角色 / 资源 ID 明写是 Tab 或导航栏项(已选中的 Tab 也是入口);
     * 2. 底栏导航(屏幕底部且同行有首页 / 我的 / 消息一类主导航项,或底部等宽多槽位);3. 标签栏(同行至少 2 个常见导航、统计标签词)。
     * 商品详情页的购买底栏不算。收藏入口([isFavoriteEntry])和本任务点的关注([SelfFollows.followButton])都按它认。
     */
    internal fun navEntry(t: UiElement, s: ScreenSnapshot): Boolean {
        val hasBounds = t.bounds.size == 4
        val row = if (hasBounds) {
            val cy = (t.bounds[1] + t.bounds[3]) / 2
            s.elements.filter { e -> e !== t && e.bounds.size == 4 && cy in e.bounds[1]..e.bounds[3] && (e.bounds[3] - e.bounds[1]) <= 200 }
        } else emptyList()
        if (row.any { PRODUCT_BAR_WORDS.containsMatchIn(Hant.fold(it.name).filterNot(Char::isWhitespace)) }) return false
        val roleLower = t.role.lowercase()
        val idLower = t.resourceId?.lowercase().orEmpty()
        if ("tab" in roleLower || "tab" in idLower || "nav" in idLower) return true
        if (hasBounds && t.bounds[1] >= 840) {
            if (row.any { Hant.fold(it.name).filterNot(Char::isWhitespace) in BOTTOM_NAV_WORDS }) return true
            if (isBottomNavSlot(t, s)) return true
        }
        return row.count { Hant.fold(it.name).filterNot(Char::isWhitespace) in TAB_SIBLING_WORDS } >= 2
    }

    /**
     * GD-3: 处于「已收藏 / 已勾选」状态的收藏开关（如 UC 菜单里的「收藏地址」checked/selected 开关），
     * 点下去会取消用户原有收藏（导航 Tab 上的选中态不算，由 [isFavoriteEntry] 排除）。
     */
    fun isCheckedFavoriteToggle(target: UiElement?, screen: ScreenSnapshot?): Boolean {
        val t = target ?: return false
        if (UiStates.CHECKED !in t.states && UiStates.SELECTED !in t.states) return false
        val n = Hant.fold(t.name).filterNot(Char::isWhitespace)
        if ("收藏" !in n) return false
        if (isFavoriteEntry(t, screen)) return false
        return true
    }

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
