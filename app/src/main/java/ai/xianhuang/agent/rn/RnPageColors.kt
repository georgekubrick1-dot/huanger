package ai.xianhuang.agent.rn

import ai.xianhuang.agent.ui.biz.XhColors
import androidx.compose.ui.graphics.Color

/**
 * RN 首帧之前的业务背景,不是对话页 HuangerTheme 的背景。
 * PageLight/PageDark 对应 rn/vendor/xianhuang/tokens.ts 的 semantic.color.background.page;
 * PlanLight/PlanDark 是发现、安排、晃友三个 Tab 共用窗影图(home_window_light/dark)的底部实色
 * (rn/src/theme/pageBackground.ts 的 tabPageColor,0.6.18.4 三页统一一张图)。
 * rnRoot.test.tsx 将这些值与 RN 正本/页面语义逐项比较,令牌更新不能只改一边。
 */
object RnPageColors {
    val PageLight = XhColors.Page
    val PageDark = Color(0xFF292929)
    val PlanLight = Color(0xFFFCF8F3)
    val PlanDark = Color(0xFF121212)

    private val TAB_PAGES = setOf("XhDiscover", "XhPlan", "XhFriends")

    /** 三个 Tab 页过渡底 = 共用窗影图底部实色,切页时不闪别的底;「我的」深色取它的实底;其余跟 semantic。 */
    fun background(name: String?, dark: Boolean): Color = when {
        name in TAB_PAGES -> if (dark) PlanDark else PlanLight
        dark && name == "XhMe" -> Color(0xFF232323)
        dark -> PageDark
        else -> PageLight
    }
}
