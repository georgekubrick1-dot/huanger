package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 0.7.3.7 G2(R1-03):行名里的动作词来自行里另一个可点的小控件、点的又不是它,不按这个词判这一行。
 * 三星设置搜索页「最近搜索」按真机读屏的结构造(s23 cmp-10,1080×2340):行「关于手机 删除 关于手机」,
 * 行尾删除图标单独可点、名字「删除 关于手机」。每个放行都配照拦:点图标本身、行自己的字就是删除、外壳包着按钮、确认框的删除键。
 */
class InnerControlNameTest {
    private val d = IrreversibleDetector
    private fun e(ref: String, name: String, b: List<Int>, clickable: Boolean = false, role: String = "TextView") =
        UiElement(ref, role, name, (b[0] + b[2]) / 2 * 1079 / 999, (b[1] + b[3]) / 2 * 2339 / 999, b, null, clickable, false, false)
    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject
    private fun tap(ref: String, s: ScreenSnapshot) = d.classify("phone_tap", args("""{"ref":"$ref","snapshotId":"${s.snapshotId}"}"""), s, s)
    private fun tapAt(x: Int, y: Int, s: ScreenSnapshot) = d.classify("phone_tap", args("""{"x":$x,"y":$y}"""), s, s)

    private val recent = ScreenSnapshot("p21", "com.android.settings.intelligence", listOf(
        e("@e425", "向上导航", listOf(0, 10, 167, 92), clickable = true, role = "ImageButton"),
        e("@e427", "最近搜索 全部清除 存储 删除 存储 电池 删除 电池 关于手机 删除 关于手机", listOf(0, 92, 999, 999), clickable = true, role = "RelativeLayout"),
        e("@e429", "最近搜索", listOf(28, 99, 657, 138)),
        e("@e430", "全部清除", listOf(723, 92, 950, 138), clickable = true, role = "Button"),
        e("@e431", "存储 删除 存储", listOf(28, 144, 972, 223), clickable = true, role = "LinearLayout"),
        e("@e432", "存储", listOf(97, 161, 822, 211)),
        e("@e433", "删除 存储", listOf(842, 168, 919, 204), clickable = true, role = "ImageView"),
        e("@e434", "电池 删除 电池", listOf(28, 223, 972, 295), clickable = true, role = "LinearLayout"),
        e("@e435", "电池", listOf(97, 234, 822, 284)),
        e("@e436", "删除 电池", listOf(842, 241, 919, 277), clickable = true, role = "ImageView"),
        e("@e437", "关于手机 删除 关于手机", listOf(28, 295, 972, 368), clickable = true, role = "LinearLayout"),
        e("@e438", "关于手机", listOf(97, 307, 822, 356)),
        e("@e439", "删除 关于手机", listOf(842, 313, 919, 349), clickable = true, role = "ImageView"),
    ), 1080, 2340)

    @Test fun tappingARecentSearchRowIsNotDelete() {
        // 真机那一下:按编号点行里的字(落到整行上)
        assertNull(tap("@e438", recent))
        assertNull(tap("@e437", recent))
        assertNull(tapAt(400, 331, recent))
        assertNull(tap("@e431", recent))
    }

    @Test fun tappingTheDeleteIconOrClearAllIsStillDelete() {
        assertEquals(IrrevAction.delete, tap("@e439", recent)?.action)
        assertEquals(IrrevAction.delete, tapAt(880, 331, recent)?.action)
        assertEquals(IrrevAction.delete, tap("@e433", recent)?.action)
    }

    @Test fun rowWhoseOwnTextSaysDeleteIsStillDelete() {
        // 行自己的字是删除(没有单独的小控件):照判
        val own = ScreenSnapshot("p1", "com.x", listOf(
            e("@e1", "删除聊天记录", listOf(0, 300, 999, 380), clickable = true, role = "LinearLayout"),
            e("@e2", "删除聊天记录", listOf(40, 320, 600, 360)),
        ), 1080, 2400)
        assertEquals(IrrevAction.delete, tap("@e1", own)?.action)
        // 外壳包着「删除」按钮、中心落在按钮上:点外壳就是点按钮,照判
        val wrapped = ScreenSnapshot("p2", "com.x", listOf(
            e("@e1", "删除", listOf(500, 300, 999, 380), clickable = true, role = "FrameLayout"),
            e("@e2", "删除", listOf(510, 305, 990, 375), clickable = true, role = "Button"),
        ), 1080, 2400)
        assertEquals(IrrevAction.delete, tap("@e1", wrapped)?.action)
        // 确认框整块可点、里面有「删除」键(键名没点名框里的字):照旧按整块的名字判
        val dialog = ScreenSnapshot("p3", "com.x", listOf(
            e("@e1", "确定删除这条记录吗？ 取消 删除", listOf(80, 380, 920, 620), clickable = true, role = "FrameLayout"),
            e("@e2", "确定删除这条记录吗？", listOf(100, 400, 900, 460)),
            e("@e3", "取消", listOf(100, 540, 480, 600), clickable = true, role = "Button"),
            e("@e4", "删除", listOf(520, 540, 900, 600), clickable = true, role = "Button"),
        ), 1080, 2400)
        assertEquals(IrrevAction.delete, tap("@e1", dialog)?.action)
        assertEquals(IrrevAction.delete, tap("@e4", dialog)?.action)
        assertEquals(IrrevAction.delete, tapAt(700, 570, dialog)?.action)
    }

    @Test fun productCardIsJudgedAsBefore() {
        val list = ScreenSnapshot("p4", "com.x", listOf(
            e("@e1", "某品牌电动牙刷 ¥199 立即购买", listOf(0, 300, 999, 520), clickable = true, role = "LinearLayout"),
            e("@e2", "某品牌电动牙刷", listOf(260, 320, 960, 360)),
            e("@e3", "¥199", listOf(260, 400, 500, 440)),
            e("@e4", "立即购买", listOf(760, 460, 960, 505), clickable = true, role = "Button"),
        ), 1080, 2400)
        // 卡片上的「立即购买」没点名卡片里的字:点卡片照旧按卡片的名字判(这次只改点名了这一行的附属控件),点按钮照判
        assertEquals(IrrevAction.order, tap("@e1", list)?.action)
        assertEquals(IrrevAction.order, tap("@e4", list)?.action)
    }
}
