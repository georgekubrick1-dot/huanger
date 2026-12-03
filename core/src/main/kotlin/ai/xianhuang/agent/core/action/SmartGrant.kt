package ai.xianhuang.agent.core.action

/**
 * 允许晃儿智能授权(0.7.2.2,安全中心 › 应用权限,默认开):系统运行时授权框弹出时,按发起授权的 App 的场景
 * 只放行最小必要的那一项,别的照旧先问(ADR 0030 的先问卡),不点允许。
 *
 * 场景表是固定的,不交给模型判:地图导航、打车出行、共享单车、外卖点餐、天气类 App 只放行位置。
 * 只在这几种都成立时放行([allows]):
 * - 这一下落在 App 发起的系统运行时授权框上([AskFirst.Hit.dialog]);系统设置里的权限页、shell 授权、认不出按钮的盲点都不算;
 * - 点的档位是「本次」「使用期间」,或只写了「允许」的那一档;明写「始终允许」的不放行(最小化);
 * - 认得出是哪个 App,且这个 App 的场景需要这一类权限。
 * 付款、不可逆、发验证码、登录、隐私信息这些先问与它无关,一律照旧。
 */
object SmartGrant {
    /** 一类场景:App 名或包名里含 [words] 之一,就只需要 [permissions] 这几类权限(键同 [ai.xianhuang.agent.core.uistate.PermissionDialogs.Kind.key])。 */
    data class Scene(val key: String, val permissions: Set<String>, val words: List<String>)

    val SCENES: List<Scene> = listOf(
        Scene("map", setOf("location"), listOf("地图", "导航", "高德", "北斗", "amap", "autonavi", "baidumap", "com.tencent.map", "sogou.map",
            "google.android.apps.maps", "petalmaps", "maps")),
        Scene("ride", setOf("location"), listOf("打车", "叫车", "出行", "滴滴", "花小猪", "曹操", "嘀嗒", "如祺", "享道", "首汽", "高铁管家", "约车", "顺风车",
            "sdu.didi", "didiglobal", "huaxiaozhu", "caocao", "t3go", "dida", "ruqi")),
        Scene("bike", setOf("location"), listOf("单车", "哈啰", "青桔", "骑行", "hellobike", "qingju")),
        Scene("food", setOf("location"), listOf("外卖", "点餐", "美团", "饿了么", "大众点评", "肯德基", "麦当劳", "必胜客", "瑞幸", "星巴克", "喜茶", "奈雪",
            "蜜雪", "库迪", "霸王茶姬", "茶百道", "古茗", "沪上阿姨", "塔斯汀", "华莱士", "汉堡王", "德克士", "海底捞", "达美乐",
            "sankuai.meituan", "me.ele", "dianping", "kfc", "mcdonalds", "luckincoffee", "starbucks", "heytea", "yum.pizzahut")),
        Scene("weather", setOf("location"), listOf("天气", "weather")),
    )

    /** [app](授权框里读出的 App 名,或包名)属于的场景;认不出为 null。 */
    fun sceneOf(app: String?): Scene? {
        val a = app?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return SCENES.firstOrNull { s -> s.words.any { w -> a.contains(w, ignoreCase = true) } }
    }

    /** 这个 App 以后可以由晃儿智能授予的权限类别(给应用授权列表看);认不出场景为空。 */
    fun permissionsFor(app: String?): Set<String> = sceneOf(app)?.permissions.orEmpty()

    /** 这一下的授权由智能授权放行(总开关另查)。 */
    fun allows(hit: AskFirst.Hit): Boolean {
        if (hit.kind != AskFirst.Kind.Permission || !hit.dialog || hit.explicitAlways) return false
        val scope = hit.scope ?: return false
        if (scope == AskFirst.GrantScope.Deny) return false
        return hit.subject in permissionsFor(hit.app)
    }
}
