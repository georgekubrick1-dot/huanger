package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.action.PaySwitches
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 付款保护两个开关的存储与迁移(0.7.1.2 取代「自主模式」)。 */
class ApprovalStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file() = tmp.root.resolve("a.json")

    @Test fun noFileMeansBothOn() {
        assertEquals(PaySwitches(placeOrder = true, advanceToPay = true), ApprovalStore(file()).pay.value)
        assertFalse(file().exists())
    }

    @Test fun unreadableFileFallsBackToBothOn() {
        val f = file().apply { writeText("{not json") }
        assertEquals(PaySwitches.DEFAULT, ApprovalStore(f).pay.value)
    }

    @Test fun legacyAutonomousOnMigratesToBothOn() {
        // 曾主动打开过自主模式的用户:两个开关都开;旧的审批档位、长期授权、autonomous 字段都不再写
        val f = file().apply {
            writeText("""{"mode":"AUTO","autonomous":true,"grants":[{"action":"send","app":"com.chat","target":"张三"}]}""")
        }
        assertEquals(PaySwitches(true, true), ApprovalStore(f).pay.value)
        val saved = Json.parseToJsonElement(f.readText()) as JsonObject
        assertEquals(setOf(ApprovalStore.PLACE_ORDER, ApprovalStore.ADVANCE_TO_PAY), saved.keys)
    }

    @Test fun legacyAutonomousOffAlsoGetsTheNewDefault() {
        val f = file().apply { writeText("""{"autonomous":false}""") }
        assertEquals(PaySwitches(true, true), ApprovalStore(f).pay.value)
        assertFalse("autonomous" in f.readText())
        assertEquals(PaySwitches(true, true), ApprovalStore(f).pay.value)
    }

    @Test fun migrateIsPureAndKeepsNewFormat() {
        fun o(s: String) = Json.parseToJsonElement(s) as JsonObject
        assertEquals(PaySwitches.DEFAULT, ApprovalStore.migrate(null))
        assertEquals(PaySwitches.DEFAULT, ApprovalStore.migrate(o("""{"autonomous":true}""")))
        assertEquals(PaySwitches.DEFAULT, ApprovalStore.migrate(o("""{"autonomous":false}""")))
        assertEquals(PaySwitches(false, true), ApprovalStore.migrate(o("""{"placeOrder":false,"advanceToPay":true}""")))
        assertEquals(PaySwitches(true, false), ApprovalStore.migrate(o("""{"placeOrder":true,"advanceToPay":false,"autonomous":true}""")))
    }

    @Test fun switchesSurviveARestart() {
        val f = file()
        val c = ApprovalControl(ApprovalStore(f))
        c.setPlaceOrder(false)
        assertEquals(PaySwitches(false, true), ApprovalStore(f).pay.value)
        c.setAdvanceToPay(false)
        assertEquals(PaySwitches(false, false), ApprovalStore(f).pay.value)
        assertFalse(tmp.root.resolve("a.json.tmp").exists())
        c.setPlaceOrder(true)
        assertEquals(PaySwitches(true, false), ApprovalStore(f).pay.value)
    }

    @Test fun everyRunHasAGateAndReadsTheSwitchesLive() {
        val c = ApprovalControl(ApprovalStore(file()))
        val run = c.start()
        val remote = c.start(alwaysAsk = true)
        // 自主模式已删除:每个任务都有确认关卡,永远不是「自主」
        assertFalse(run.autonomous())
        assertFalse(run.startedAutonomous)
        assertNotNull(run.gate())
        assertNotNull(remote.gate())
        assertTrue(run.paySwitches().placeOrder)
        // 中途改开关,正在跑的任务(含远程发起的)下一步起照新的开关拦
        c.setPlaceOrder(false)
        assertFalse(run.paySwitches().placeOrder)
        assertFalse(remote.paySwitches().placeOrder)
        c.setAdvanceToPay(false)
        assertEquals(PaySwitches(false, false), run.paySwitches())
    }
}
