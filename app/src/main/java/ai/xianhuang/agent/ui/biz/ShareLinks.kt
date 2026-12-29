package ai.xianhuang.agent.ui.biz

/**
 * 分享链接:店铺、景区、路线分享出去是 `https://xianhuang.fun/open/<类型>/<id>`(类型 shop / scenic / route)。
 * 点开时已装闲晃、系统认了 App Links 就直接进 App;否则落到主站的落地页(`tools/share-landing/`),
 * 页上「打开闲晃」用 `xianhuang://open/<类型>/<id>` 拉起 App。主站 `/s/` 是景区预约 H5,不能用。
 * 两种地址都只认这三类公开页,别的路径(私聊、消息盒子、编辑资料……)一律不开,链接也不触发任何动作。
 * scenic 和后端 `/v1/places/spots/scenic/:id` 的类型名一致,进的是 [BizPage.Spot] 的景区详情;酒店不分享。
 * 纯字符串处理,不依赖安卓,单测直接跑。
 */
object ShareLinks {
    const val HOST = "xianhuang.fun"
    const val PATH_PREFIX = "/open/"
    const val SCHEME = "xianhuang"
    const val SCHEME_HOST = "open"

    /** 后端店铺 / 路线 id 是 1–64 位字符串(店铺取自核心数据的 place_id,路线是 cuid);只放行 URL 路径里不用转义的字符。 */
    private val ID = Regex("[A-Za-z0-9._:~-]{1,64}")

    private fun validId(id: String) = ID.matches(id) && id.any { it != '.' }

    /** 能分享的页面;不能分享的返回 null。 */
    fun url(page: BizPage): String? = segments(page)?.let { (kind, id) -> "https://$HOST$PATH_PREFIX$kind/$id" }

    /** 分享面板里的一段话:第一行说明,后面是要点,最后是链接。 */
    fun message(lead: String, details: List<String?>, page: BizPage): String? {
        val link = url(page) ?: return null
        return (listOf(lead) + details.filterNot { it.isNullOrBlank() } + link).joinToString("\n")
    }

    /** 店铺分享:店名、地址、链接。和 RN 店铺页(`rn/src/biz/shareLink.ts`)一样。 */
    fun shopMessage(shop: ShopItem): String? = message("闲晃店铺「${shop.name}」", listOf(shop.address), BizPage.Shop(shop.id))

    /** 景区分享:名字、地址、链接。酒店不分享(返回 null)。和 RN 景区页一样。 */
    fun spotMessage(spot: SpotItem): String? {
        if (spot.type != SpotType.Scenic) return null
        return message("闲晃景区「${spot.name}」", listOf(spot.address), BizPage.Spot(SpotType.Scenic, spot.id))
    }

    /** 路线分享:标题、出发时间、几站、链接。草稿不分享。和 RN 路线页一样。 */
    fun routeMessage(route: RouteItem): String? {
        if (route.isDraft) return null
        val stops = route.nodes.takeIf { it.isNotEmpty() }?.let { n -> "共${n.size}站：" + n.joinToString(" → ") { it.title } }
        val departure = BizCopy.dateTime(route.departureAt)?.let { "出发：$it" }
        return message("闲晃路线「${route.title}」", listOf(departure, stops), BizPage.Route(route.id))
    }

    /**
     * 把打开 App 的地址翻译成要进的页面:`https://xianhuang.fun/open/shop/<id>`、`xianhuang://open/scenic/<id>` 之类。
     * [scheme]、[host] 不区分大小写,[path] 是 URI 的路径部分(可带结尾斜杠)。认不出的返回 null。
     */
    fun parse(scheme: String?, host: String?, path: String?): BizPage? {
        val s = scheme?.lowercase() ?: return null
        val h = host?.lowercase() ?: return null
        val p = path ?: return null
        val rest = when {
            s == "https" && (h == HOST || h == "www.$HOST") && p.startsWith(PATH_PREFIX) -> p.removePrefix(PATH_PREFIX)
            s == SCHEME && h == SCHEME_HOST -> p.removePrefix("/")
            else -> return null
        }
        val parts = rest.trimEnd('/').split('/')
        if (parts.size != 2) return null
        val (kind, id) = parts
        if (!validId(id)) return null
        return when (kind) {
            SHOP -> BizPage.Shop(id)
            SCENIC -> BizPage.Spot(SpotType.Scenic, id)
            ROUTE -> BizPage.Route(id)
            else -> null
        }
    }

    private const val SHOP = "shop"
    private const val SCENIC = "scenic"
    private const val ROUTE = "route"

    private fun segments(page: BizPage): Pair<String, String>? = when (page) {
        is BizPage.Shop -> SHOP to page.id
        is BizPage.Spot -> if (page.type == SpotType.Scenic) SCENIC to page.id else null
        is BizPage.Route -> ROUTE to page.id
        else -> null
    }?.takeIf { validId(it.second) }
}
