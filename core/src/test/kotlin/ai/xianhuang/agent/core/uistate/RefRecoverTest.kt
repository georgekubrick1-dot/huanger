package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.gate.classify
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.7 C4(R3-2):模型拿最新一屏的编号点,动作前后又读了一次屏,没名字的图标、同名的一排拿了新编号,以前一律 ref_expired。
 * 现在按模型那一屏严格就地找回;页面动了、挪了位置、换了大小、前后文变了、找到不止一个,照旧过期。
 */
class RefRecoverTest {
    private var port = 0
    private data class E(val name: String, val b: List<Int>, val role: String = "android.widget.ImageView", val pkg: String = "com.x")

    private fun shot(vararg els: E, pkg: String = "com.x"): ScreenSnapshot {
        port++
        return ScreenSnapshot("port$port", pkg, els.mapIndexed { i, e ->
            UiElement("@e${i + 1}", e.role, e.name, (e.b[0] + e.b[2]) / 2 * 1080 / 999, (e.b[1] + e.b[3]) / 2 * 2400 / 999, e.b, null, true, false, false)
        }, 1080, 2400)
    }

    private val title = E("订单详情", listOf(300, 40, 700, 80), role = "android.widget.TextView")
    private val back = E("返回", listOf(0, 40, 100, 80))
    private val shop = E("某某小店", listOf(40, 120, 600, 160), role = "android.widget.TextView")
    private val icon = E("", listOf(900, 120, 960, 160))
    private val total = E("合计 ¥12.00", listOf(40, 900, 600, 960), role = "android.widget.TextView")

    @Test fun anUnnamedIconOnAStillPageIsRecovered() {
        val st = RefStabilizer("p")
        val seen = st.next(shot(title, back, shop, icon, total))
        val ref = seen.elements[3].ref
        // 动作前后又读了一屏:没名字的图标拿了新编号
        val again = st.next(shot(title, back, shop, icon, total))
        assertNotEquals(ref, again.elements[3].ref)
        val r = st.resolve(ref, seen.snapshotId) as Resolved.Current
        assertTrue(r.recovered && r.relocated)
        assertEquals(again.toPort[again.elements[3].ref], r.portRef)
        assertEquals(again.port.snapshotId, r.portSnapshotId)
    }

    @Test fun anythingChangedStaysExpired() {
        fun expired(vararg now: E, pkg: String = "com.x") {
            val st = RefStabilizer("p")
            val seen = st.next(shot(title, back, shop, icon, total))
            st.next(shot(*now, pkg = pkg))
            assertEquals(Resolved.Stale, st.resolve(seen.elements[3].ref, seen.snapshotId))
        }
        // 挪了位置
        expired(title, back, shop, icon.copy(b = listOf(900, 200, 960, 240)), total)
        // 换了大小
        expired(title, back, shop, icon.copy(b = listOf(840, 120, 960, 160)), total)
        // 前一个有名字的元素换了(同一位置已经是别的东西)
        expired(title, back, E("另一家店", listOf(40, 120, 600, 160), role = "android.widget.TextView"), icon, total)
        // 页面整体动了(滚动)
        expired(title.copy(b = listOf(300, 340, 700, 380)), back.copy(b = listOf(0, 340, 100, 380)), shop, icon, total.copy(b = listOf(40, 600, 600, 660)))
        // 换了 App
        expired(title, back, shop, icon, total, pkg = "com.y")
        // 角色不同
        expired(title, back, shop, icon.copy(role = "android.widget.Button"), total)
        // 同一处有两个
        expired(title, back, shop, icon, icon, total)
    }

    @Test fun aRefThatNeverExistedStaysExpired() {
        val st = RefStabilizer("p")
        val seen = st.next(shot(title, back, shop, icon, total))
        st.next(shot(title, back, shop, icon, total))
        assertEquals(Resolved.Stale, st.resolve("@e999", seen.snapshotId))
    }

    /** 每次读屏端口编号从 @e1 起;一排同名的「删除」永远拿新编号。 */
    private class Rows : ScreenPort by FakeScreen() {
        var reads = 0
        val taps = mutableListOf<String>()
        private fun row(i: Int, who: String) = listOf(
            UiElement("", "android.widget.TextView", who, 300, 300 + 200 * i, listOf(40, 100 + 80 * i, 600, 140 + 80 * i), null, false, false, false),
            UiElement("", "android.widget.Button", "删除", 980, 300 + 200 * i, listOf(840, 100 + 80 * i, 960, 140 + 80 * i), null, true, false, false))
        private fun build(): ScreenSnapshot {
            val els = listOf(UiElement("", "android.widget.TextView", "我的地址", 540, 100, listOf(300, 20, 700, 60), null, false, false, false),
                UiElement("", "android.widget.ImageView", "返回", 50, 100, listOf(0, 20, 100, 60), null, true, false, false)) +
                row(0, "张某某") + row(1, "李某某")
            return ScreenSnapshot("port${++reads}", "com.x", els.mapIndexed { i, e -> e.copy(ref = "@e${i + 1}") }, 1080, 2400)
        }
        override suspend fun snapshot(): ScreenSnapshot = build()
        override suspend fun peek(): ScreenSnapshot = build()
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += "$ref $snapshotId"; return ActionResult.Ok() }
    }

    /** 必拦不退:就地找回的「删除」,执行入口照模型那一屏判,仍是删除;真正点下去的是最新一屏里同一行的那个。 */
    @Test fun aRecoveredDeleteIsStillJudgedAsDelete() = runTest {
        val port = Rows()
        val d = toolDispatcher(port, stableRefs = true)
        val first = d.execute(Part.ToolCall("o1", "phone_observe", "{}")).content
        val sid = Json.parseToJsonElement(first["snapshotId"].toString()).toString().trim('"')
        val seen = d.interfaces.snapshotFor(d.declared("phone_tap"), Json.parseToJsonElement("""{"snapshotId":"$sid"}""").jsonObject)!!
        val del = seen.elements.filter { it.name == "删除" }[1]
        d.execute(Part.ToolCall("o2", "phone_observe", "{}"))
        val args = Json.parseToJsonElement("""{"ref":"${del.ref}","snapshotId":"$sid"}""").jsonObject
        val aimed = d.interfaces.actionTarget(d.declared("phone_tap"), args).aimed!!
        assertEquals(sid, aimed.snapshotId)
        assertEquals("删除", aimed.elements.single { it.ref == del.ref }.name)
        assertEquals(IrrevAction.delete, IrreversibleDetector.classify("phone_tap", args, aimed, d.interfaces.peek())?.action)
        // 不经守卫直接看翻译:落到最新一屏第二行的删除(端口编号 @e6)
        val r = d.interfaces.sessions.values.single().stabilizer!!.resolve(del.ref, sid) as Resolved.Current
        assertTrue(r.recovered)
        assertEquals("@e6", r.portRef)
    }
}
