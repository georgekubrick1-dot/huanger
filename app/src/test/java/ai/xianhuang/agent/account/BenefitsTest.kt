package ai.xianhuang.agent.account

import ai.xianhuang.agent.ui.perkRows
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BenefitsTest {
    private fun me(benefits: String) = Json.parseToJsonElement(
        """{"points":{"daily":500,"usedToday":0,"remaining":500},"membership":null,"benefits":$benefits}""",
    ) as JsonObject

    private val defaults = """{
        "member":{"parallelTasks":3,"cloudBackup":true,"conversationSync":true,"earlyAccess":true,"memberGroup":true,
                  "monthlyPoints":20000,"dailyPoints":500,"onlineDevices":3,"routebookCapTimes":2},
        "free":{"parallelTasks":1,"cloudBackup":false,"conversationSync":false,"earlyAccess":false,"memberGroup":false,
                "monthlyPoints":0,"dailyPoints":500,"onlineDevices":1,"routebookCapTimes":1}}"""

    @Test fun `解析 benefits 两档`() {
        val b = parsePoints(me(defaults))!!.benefits!!
        assertEquals(3, b.member.parallelTasks)
        assertEquals(20000, b.member.monthlyPoints)
        assertEquals(1, b.free.onlineDevices)
        assertEquals(false, b.free.conversationSync)
    }

    @Test fun `老后端没给 benefits 时为 null，界面用内置文案`() {
        val p = parsePoints(Json.parseToJsonElement("""{"points":{"daily":500,"usedToday":0,"remaining":500}}""") as JsonObject)!!
        assertNull(p.benefits)
        assertEquals("最多同时启动 3 块「后台屏」跑任务", perkRows(null).first().first)
    }

    @Test fun `默认配置列出会员独有的各项，数字来自配置`() {
        val rows = perkRows(parsePoints(me(defaults))!!.benefits)
        assertEquals(
            listOf(
                "最多同时启动 3 块「后台屏」跑任务" to "普通用户 1 块",
                "同时 3 台手机登录在线" to "普通用户 1 台，新手机登录会让旧的下线",
                "记忆和技能自动云端备份" to "普通用户只存在本机",
                "30 天内对话云端同步，换手机也能接着看" to "普通用户只存在本机",
                "抢先体验内测功能" to null,
                "会员群" to null,
            ),
            rows,
        )
    }

    @Test fun `运营改配置后：两档相同的不列，普通用户也有的写明`() {
        val changed = defaults
            .replace("\"free\":{\"parallelTasks\":1", "\"free\":{\"parallelTasks\":3")
            .replace("\"free\":{\"parallelTasks\":3,\"cloudBackup\":false,\"conversationSync\":false",
                "\"free\":{\"parallelTasks\":3,\"cloudBackup\":false,\"conversationSync\":true")
            .replace("\"memberGroup\":true,\n                  \"monthlyPoints\":20000", "\"memberGroup\":false,\n                  \"monthlyPoints\":30000")
        val b = parsePoints(me(changed))!!.benefits!!
        val rows = perkRows(b)
        assertEquals(30000, b.member.monthlyPoints)
        assertEquals(null, rows.firstOrNull { it.first.contains("后台屏") })
        assertEquals("普通用户也有", rows.first { it.first.contains("对话云端同步") }.second)
        assertEquals(null, rows.firstOrNull { it.first == "高级会员群" })
    }
}
