package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement

/**
 * 路书认页面用的眼睛(0.7.1.2)。
 *
 * 核心(录制、回放)只经这个接口认页、认控件、抄读法区,不直接碰能力包里的页面卡片;
 * 实现在 `cap/phone/pagerule/RoutePages`(按核对过的卡片认),由 [ai.xianhuang.agent.core.tool.ToolConfig.routePages] 装进来。
 */
fun interface RoutePageLens {
    /** 认这一屏;认不出、没接卡片为 null。 */
    fun match(s: ScreenSnapshot?): RoutePage?
}

/** 认出来的一页。 */
interface RoutePage {
    /** 卡片 id(写进 [RouteStep.page] / [RouteStep.toPage] / [ReadSpec.page])。 */
    val id: String
    /** 禁区页(付款、拨号、发消息……):路书一下都不点。 */
    val forbidden: Boolean
    /** 卡片内容区选择器的源码(读法没写 region 时的出处);没写为 null。 */
    val contentSource: String?
    /** [el] 是这一页的哪一个关键控件;不是为 null。 */
    fun controlOf(el: UiElement?): RouteControl?
    /**
     * 卡片 [control] 此刻对应的元素;这一页不是 [page]、控件不在这页、解析不唯一时为 null。
     * [control] 为 [FIRST_OF_LIST] 时给这页「取第一项」列表(规则流 pick first)的第一项。
     */
    fun element(page: String?, control: String?): UiElement?
    /** 卡片的名字(交还时告诉模型现在在哪一页);没有就是 id。 */
    val name: String get() = id
    /**
     * 从这一页能去哪:卡片上写了去向、此刻就在屏上的控件(禁点的、提交类、不可逆类不列)。
     * 只在回放交还的说明里用(开关 SpeedFlags.replayBrief),不据此点任何东西。
     */
    val exits: List<RouteExit> get() = emptyList()
    /** 按 [region](选择器源码)抄字;没写 region 时退回卡片内容区,再退回规则流在这页的 read。 */
    fun read(region: String?, s: ScreenSnapshot): List<String>

    companion object {
        /** 老路书没记控件名的点列表那一步:按「这页取第一项的列表」找。 */
        const val FIRST_OF_LIST = "#first_of_list"
    }
}

/** 卡片上的一个关键控件。[risk] 取卡片的 wire 值(reversible / commit / irreversible)。 */
data class RouteControl(val name: String, val deny: Boolean, val risk: String) {
    /** 路书不该自己点:禁点名单、提交类、不可逆类。 */
    val unsafe: Boolean get() = deny || risk != "reversible"
}

/** 页面卡片上一条写明去向的控件:[label] 控件的说明,[to] 去向(卡片写的页面类型或卡片 id)。 */
data class RouteExit(val label: String, val to: String)
