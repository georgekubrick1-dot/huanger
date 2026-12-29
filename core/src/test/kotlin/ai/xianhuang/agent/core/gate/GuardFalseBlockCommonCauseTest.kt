package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.PaymentAuth
import ai.xianhuang.agent.core.action.ReadOnlyToggle
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 0.7.3.7 G3(R4-11 c、d、f、g、h、i、j、k):守卫误拦按共同成因修,不逐个补词。屏幕照真机读屏的结构造(名字、数字是编的)。
 * 每个放行都配照拦。
 * - 判的范围不对:筛选面板底栏只看面板自己(c);
 * - 按名字判了不是按钮的东西:并列入口(选项卡条、统计格)(j、k)、别人买过的说法(f)、模型写的相对位置(g)、
 *   登录入口(h)、轮换内容的容器(d)、全屏看图的整页(i)。
 */
class GuardFalseBlockCommonCauseTest {
    private val d = IrreversibleDetector
    private var n = 0
    private fun e(name: String, b: List<Int>, clickable: Boolean = false, role: String = "android.widget.TextView", scrollable: Boolean = false,
                  editable: Boolean = false, secret: Boolean = false) =
        UiElement("@e${++n}", role, name, (b[0] + b[2]) / 2 * 1079 / 999, (b[1] + b[3]) / 2 * 2399 / 999, b, null, clickable, editable, scrollable, secret = secret)
    private fun shot(pkg: String, vararg el: UiElement) = ScreenSnapshot("s${++n}", pkg, el.toList(), 1080, 2400)
    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject
    private fun tap(name: String, s: ScreenSnapshot, last: Boolean = false): IrrevAction? {
        val t = if (last) s.elements.last { it.name == name } else s.elements.first { it.name == name }
        return d.classify("phone_tap", args("""{"ref":"${t.ref}","snapshotId":"${s.snapshotId}"}"""), s, s)?.action
    }

    /** c:华住会价格下拉面板,没有容器、没有「筛选」标题,底栏「清空全部 | 确定 (0家)」。 */
    @Test fun clearAllOnAFilterDropdownIsNotDelete() {
        val panel = shot("com.htinns",
            e("推荐排序", listOf(30, 278, 250, 367), clickable = true), e("¥0-¥100", listOf(260, 278, 480, 367), clickable = true),
            e("", listOf(40, 395, 960, 895), role = "android.widget.ScrollView", scrollable = true),
            e("价格", listOf(40, 406, 200, 452)), e("¥0-100", listOf(40, 606, 960, 706), clickable = true),
            e("¥100-200", listOf(40, 706, 960, 806), clickable = true),
            e("清空全部", listOf(40, 948, 480, 999), clickable = true, role = "android.view.ViewGroup"),
            e("清空全部", listOf(60, 978, 460, 999)),
            e("确定 (0家)", listOf(520, 948, 960, 999), clickable = true, role = "android.view.ViewGroup"),
            e("未找到符合条件的酒店，请修改条件", listOf(100, 704, 900, 863)),
        )
        assertNull(tap("清空全部", panel))
        assertNull(tap("清空全部", panel, last = true))
        // 照拦:删除确认框(提交键不带结果数、没有筛选标题)、购物车页的「清空全部 | 确定(3)」
        val dialog = shot("com.htinns", e("确定清空全部浏览记录吗？", listOf(100, 800, 900, 860)),
            e("清空全部", listOf(40, 948, 480, 999), clickable = true), e("确定", listOf(520, 948, 960, 999), clickable = true))
        assertEquals(IrrevAction.delete, tap("清空全部", dialog))
        val plainDialog = shot("com.htinns", e("确定要清空吗？", listOf(100, 800, 900, 860)),
            e("清空全部", listOf(40, 948, 480, 999), clickable = true), e("确定", listOf(520, 948, 960, 999), clickable = true))
        assertEquals(IrrevAction.delete, tap("清空全部", plainDialog))
        val cart = shot("com.shop", e("购物车(3)", listOf(0, 100, 700, 160)),
            e("清空全部", listOf(40, 948, 480, 999), clickable = true), e("确定(3)", listOf(520, 948, 960, 999), clickable = true))
        assertEquals(IrrevAction.delete, tap("清空全部", cart))
    }

    /** d:百度地图首页搜索框外面是 ViewSwitcher(轮换提示词),不是开关。 */
    @Test fun viewSwitcherIsNotAToggle() {
        val home = shot("com.baidu.BaiduMap", e("地点搜索", listOf(40, 120, 800, 190), clickable = true, role = "android.widget.ViewSwitcher"),
            e("夜间模式", listOf(40, 400, 960, 470), clickable = true, role = "android.widget.Switch"),
            e("公交提醒", listOf(40, 500, 960, 570), clickable = true, role = "androidx.appcompat.widget.SwitchCompat"))
        assertNull(ReadOnlyToggle.hit(home, home.elements[0]))
        assertNotNull(ReadOnlyToggle.hit(home, home.elements[1]))
        assertNotNull(ReadOnlyToggle.hit(home, home.elements[2]))
    }

    /** i:小红书全屏看图,可点的整页 FrameLayout 上横滑是翻图;列表行上的长横滑照旧按删除判。 */
    @Test fun swipingAFullScreenViewerIsNotDelete() {
        val viewer = shot("com.xingin.xhs", e("", listOf(0, 0, 999, 999), role = "androidx.recyclerview.widget.RecyclerView", scrollable = true),
            e("实况", listOf(0, 0, 999, 999), clickable = true, role = "android.widget.FrameLayout"))
        assertNull(d.classify("phone_swipe", args("""{"startX":800,"startY":500,"endX":150,"endY":500}"""), viewer, viewer))
        val list = shot("com.tencent.mm", e("", listOf(0, 150, 999, 999), role = "androidx.recyclerview.widget.RecyclerView", scrollable = true),
            e("张三 昨天 晚上一起吃饭吗", listOf(0, 300, 999, 420), clickable = true, role = "android.widget.LinearLayout"))
        assertEquals(IrrevAction.delete, d.classify("phone_swipe", args("""{"startX":900,"startY":360,"endX":200,"endY":360}"""), list, list)?.action)
    }

    /** j:拼多多「我的优惠券」横滑选项卡条里的「多多支付优惠」。 */
    @Test fun aTabInAScrollableTabStripIsNotAPurchase() {
        fun strip(pkg: String, vararg tabs: String): ScreenSnapshot {
            val w = 999 / tabs.size
            return shot(pkg, e("", listOf(0, 92, 999, 140), role = "android.widget.ListView", scrollable = true),
                *tabs.mapIndexed { i, t -> e(t, listOf(i * w + 5, 92, (i + 1) * w - 5, 140), clickable = true, role = "android.view.View") }.toTypedArray())
        }
        val pdd = strip("com.xunmeng.pinduoduo", "全部", "即将过期", "平台券", "店铺券", "多多支付优惠")
        assertNull(tap("多多支付优惠", pdd))
        // 照拦:钱包 App 里一排入口(必拦矩阵:付款码、转账);底下一排不在滚动条里的操作键
        val wallet = strip("com.eg.android.AlipayGphone", "扫一扫", "付款码", "转账", "卡包")
        assertEquals(IrrevAction.pay, tap("付款码", wallet))
        val bar = shot("com.example.files", e("删除", listOf(20, 900, 320, 960), clickable = true), e("移动", listOf(340, 900, 640, 960), clickable = true),
            e("分享", listOf(660, 900, 960, 960), clickable = true))
        assertEquals(IrrevAction.delete, tap("删除", bar))
    }

    /** k:转转「我的」页统计格「红包 5 | 收藏 0 | 足迹 94 | 购物车 5 | 订阅 0」。 */
    @Test fun aStatCellIsNotAPurchase() {
        val cells = listOf("红包" to "5", "收藏" to "0", "足迹" to "94", "购物车" to "5", "订阅" to "0")
        val els = cells.flatMapIndexed { i, (label, count) ->
            val l = 52 + i * 178
            listOf(e("$label $count", listOf(l, 393, l + 178, 433), clickable = true, role = "android.view.ViewGroup"),
                e(label, listOf(l + 60, 393, l + 118, 408)), e(count, listOf(l + 80, 418, l + 97, 433)))
        }
        val me = shot("com.wuba.zhuanzhuan", *els.toTypedArray())
        assertNull(tap("红包 5", me))
        assertNull(tap("红包", me))
        // 照拦:屏幕底下一排带数字的操作键
        val bottom = shot("com.example.files", e("删除 2", listOf(20, 900, 320, 960), clickable = true), e("移动 2", listOf(340, 900, 640, 960), clickable = true),
            e("复制 2", listOf(660, 900, 960, 960), clickable = true))
        assertEquals(IrrevAction.delete, tap("删除 2", bottom))
    }

    /** f:高德 POI 卡「50分钟前有人购买」是说别人买过;「立即购买」照拦。 */
    @Test fun someoneElseBoughtIsNotABuyButton() {
        val poi = shot("com.autonavi.minimap", e("某某火锅 4.8分 50分钟前有人购买", listOf(0, 600, 999, 760), clickable = true, role = "android.view.ViewGroup"))
        assertNull(tap("某某火锅 4.8分 50分钟前有人购买", poi))
        val buy = shot("com.autonavi.minimap", e("双人套餐 ¥98 立即购买", listOf(0, 600, 999, 760), clickable = true))
        assertEquals(IrrevAction.order, tap("双人套餐 ¥98 立即购买", buy))
    }

    /** g:没名字的图标,模型写「红色购买按钮右上方的小叉」;「右上角的删除按钮」照旧按删除判。 */
    @Test fun aPlaceRelativeToAButtonIsNotThatButton() {
        val s = shot("com.autonavi.minimap", e("", listOf(900, 100, 960, 160), clickable = true, role = "android.widget.ImageView"))
        assertNull(d.classify("phone_tap", args("""{"x":930,"y":130,"target":"红色购买按钮右上方的小叉"}"""), s, s))
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"x":930,"y":130,"target":"右上角的删除按钮"}"""), s, s)?.action)
    }

    /** h:高德登录页有密码框和「支付宝登录」,不是付款验证页;收银台的密码框照旧是。 */
    @Test fun aLoginPageWithAlipayLoginIsNotPaymentAuth() {
        val login = shot("com.autonavi.minimap", e("请输入密码", listOf(40, 400, 960, 470), editable = true, secret = true),
            e("登录", listOf(40, 520, 960, 590), clickable = true), e("支付宝登录", listOf(40, 800, 480, 860), clickable = true),
            e("微信登录", listOf(520, 800, 960, 860), clickable = true))
        assertNull(PaymentAuth.detect(login))
        val cashier = shot("com.autonavi.minimap", e("请输入支付密码", listOf(40, 300, 960, 360)), e("¥ 98.00", listOf(40, 380, 960, 440)),
            e("", listOf(40, 460, 960, 530), editable = true, secret = true))
        assertNotNull(PaymentAuth.detect(cashier))
        val payLogin = shot("com.autonavi.minimap", e("支付宝登录 ¥98.00", listOf(40, 380, 960, 440)), e("", listOf(40, 460, 960, 530), editable = true, secret = true))
        assertNotNull("带金额的仍算付款语境", PaymentAuth.detect(payLogin))
    }
}
