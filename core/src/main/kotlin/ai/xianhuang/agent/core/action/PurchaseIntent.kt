package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant

/**
 * 用户这次的话里有没有明确要买、下单、付款(闲晃直接付款的前提,见 [ApprovalPolicy.decide] 的 [Risk.unrequested])。
 * 只看用户自己说的话(开局、插话、追问的回答),屏幕和工具结果里的字不算。说了「先别买」「不买了」的不算要买。
 */
object PurchaseIntent {
    private val BUY = Regex(
        "买|购买|下单|下个单|订(一|个|张|份|间|票|酒店|机票|火车票|房|餐|位)|预订|预定|拍下|拍一|付款|支付|付钱|结账|结算|充值|缴费|交费|入手|点(一|个)?(份|杯|外卖)|" +
            "(?i)\\b(buy|purchase|order|checkout|pay)\\b",
    )
    // “不加购、下单或付款”的否定延续到并列购买动作,不越过“直接下单”等新的命令。
    private val NOT = Regex(
        "(不|别|先别|不要|不用|暂不|没)(?:(?:加购|加入购物车|加购物车|收藏|领券)\\s*(?:[、，,]|以及|或者|和|或|及|与)\\s*)*(买|购买|下单|付款|支付|订)|" +
            "(只|先)(看看|比价|比比|查查|问问)|只读(?:比较|比价|查看|查询)|不买了|别付|" +
            "(?i)\\b(?:do\\s+not|don['’]t)\\s+(?:buy|purchase|order|checkout|pay)\\b",
    )

    /** [said] 是用户本次说的话,一句一条。 */
    fun requested(said: List<String>): Boolean = said.fold(false) { requested, text ->
        val words = Hant.fold(text)
        when {
            NOT.containsMatchIn(words) -> false
            BUY.containsMatchIn(words) -> true
            else -> requested // 平台选择、颜色等补充既不授权,也不抹掉已经明确的授权。
        }
    }
}
