package ai.xianhuang.agent.core.biz

/**
 * 全站等级的唯一写法「L3」(0.6.18 起;不再写 Lv.3 / LV3 / LV.3)。会员中心、勋章详情、勋章卡、路书页、个人主页、
 * 分享图、升级弹窗与通知里拼等级的地方都调它;RN 那边是 `levelLabel()`(rn/src/biz/membership.ts),写法相同。
 */
object LevelLabel {
    fun of(level: Int): String = "L${level.coerceAtLeast(0)}"

    private val LEGACY = Regex("""\bL[Vv]\.?\s?(\d+)""")

    /** 后端或旧数据里的「LV3」「Lv.3」「Lv 3」规范成「L3」;别的文字(如「顶级·2」)原样返回。 */
    fun normalize(text: String): String = LEGACY.replace(text) { of(it.groupValues[1].toInt()) }
}
