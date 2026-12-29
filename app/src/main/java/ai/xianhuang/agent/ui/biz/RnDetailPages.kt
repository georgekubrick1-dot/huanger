package ai.xianhuang.agent.ui.biz

/**
 * 已迁到 React Native 的业务详情页(店铺、景区 / 酒店、景区与酒店列表、精选榜单、路线详情、发布、报名管理、成员):
 * 开发者开关「业务页用 React Native」打开时,`BizHost()` 里这些 [BizPage] 换成这里给的 RN 页(登记名见
 * `rn/src/pages/registry.ts`),属性取自 [BizPage] 的字段。从哪进来都一样:别的 RN 页、旧 Compose 页、对话里的卡片、
 * 消息盒子、系统通知和 [BizLinks] 都是先变成 [BizPage] 再进 `BizHost()`。开关关着时完全走旧 Compose 页。
 */
object RnDetailPages {
    const val SHOP = "XhShopDetail"
    const val SPOT = "XhSpotDetail"
    const val SPOTS = "XhSpots"
    const val CURATIONS = "XhCurations"
    const val CURATION = "XhCuration"
    const val ROUTE = "XhRouteDetail"
    const val ROUTE_PUBLISH = "XhRoutePublish"
    const val ROUTE_APPLICATIONS = "XhRouteApplications"
    const val ROUTE_MEMBERS = "XhRouteMembers"

    /** 一张 RN 页:登记名和初始属性。 */
    data class Target(val name: String, val props: Map<String, Any?>)

    /** 这张业务页的 RN 版;还没迁的为 null(照旧画 Compose)。 */
    fun of(p: BizPage): Target? = when (p) {
        is BizPage.Shop -> Target(SHOP, mapOf("id" to p.id))
        is BizPage.Spot -> Target(SPOT, mapOf("type" to p.type.name, "id" to p.id))
        is BizPage.Spots -> Target(SPOTS, mapOf("type" to p.type.name))
        // 没选城市时用默认城市,和 Compose 的 CurationsScreen(p.city ?: DEFAULT_CITY) 一样
        is BizPage.Curations -> Target(CURATIONS, mapOf("city" to (p.city ?: BizPage.DEFAULT_CITY)))
        is BizPage.Curation -> Target(CURATION, mapOf("listId" to p.listId, "title" to p.title))
        is BizPage.Route -> Target(ROUTE, mapOf("id" to p.id))
        is BizPage.RoutePublish -> Target(ROUTE_PUBLISH, mapOf("id" to p.id))
        is BizPage.RouteApplications -> Target(ROUTE_APPLICATIONS, mapOf("id" to p.id))
        is BizPage.RouteMembers -> Target(ROUTE_MEMBERS, mapOf("id" to p.id))
        else -> null
    }
}
