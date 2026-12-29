package ai.xianhuang.agent.core.order

/**
 * 订单结果卡兜底(0.7.0.3,用户 11-19:外卖下单成功后只出了文字列表,没出订单结果卡):
 * - 开局:选中的技能是下单类场景([ORDER_SKILLS])时,order_result_card 和下单类的话一样开局就给全文,不用模型先 load_tools;
 * - 收尾:本任务点过下单或付款、确认卡同意过付款、或用户接手付了款(按事实,不看回答怎么说),却没出过订单结果卡,
 *   收下回答前提醒一次去出卡(0.7.1.2 问题 3)。
 * 纯函数,不调模型。
 */
object OrderCardCheck {
    /** 技能里写了「下单成功后调 order_result_card」的场景技能。 */
    val ORDER_SKILLS = setOf(
        "food-delivery", "grocery", "shop-order", "group-deal", "restaurant-booking", "errand-delivery",
        // 酒旅票务(11-19 追加):订好、出票后同样出订单卡;改签改期只在出了新票时出卡
        "hotel-booking", "flight-ticket", "train-ticket", "tickets-attraction", "show-ticket", "car-rental",
        "flight-change", "train-rebook",
    )

    /** 下单类任务的话(和开局预加载同一张表)。 */
    val ORDER_TASK = Regex("外卖|点餐|叫个饭|点个饭|奶茶|买菜|生鲜|盒马|叮咚|闪送|跑腿|下单|帮我买|团购|订座|取号|订酒店|订机票|火车票|买票|订票|电影票|演出票|门票|租车|改签")

    /**
     * 这次任务里发生过的下单事实(0.7.1.2 问题 3:不再看回答怎么说,只看发生过什么)。
     * [TAP]:晃儿点过下单或付款(占了防重复下单的名额);[APPROVED]:确认卡、付款先问卡上同意了下单或付款;
     * [TAKEOVER_PAID]:用户接手后付了款(交回时屏上看到付款成功,或付款接管里用户说自己办完了)。
     */
    const val TAP = "tap"
    const val APPROVED = "approved"
    const val TAKEOVER_PAID = "takeover_paid"

    /**
     * 收下回答前要不要提醒出卡:[facts] 是本任务发生过的下单事实(见 [TAP] 等),任一项发生、本任务又没出过订单结果卡([cardShown])
     * 就提醒;回答里怎么说不看(「购买成功」「买好了」这类说法表永远列不全)。只提醒一次由调用方管。
     */
    fun shouldNudge(facts: Collection<String>, cardShown: Boolean): Boolean = !cardShown && facts.isNotEmpty()

    /** 选中的技能里有下单类场景:开局就给 order_result_card。 */
    fun preload(skills: Collection<String>): Boolean = skills.any { it in ORDER_SKILLS }
}
