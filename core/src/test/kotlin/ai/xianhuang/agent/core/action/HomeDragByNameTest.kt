package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.uistate.ScreenCover
import ai.xianhuang.agent.core.uistate.SimLauncher
import ai.xianhuang.agent.core.uistate.SimPort
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 桌面上按名字拿、按名字放(ADR 0081 第四轮):东西在别的页时工具自己翻过去拿,落点在别的页时带过去按名字落。
 * 复验3 vivo 归类:模型第一下写的就是「抖音 → 抖音精选」,工具只认当前页,回了「屏上没有」,它才改用坐标乱拖。
 */
class HomeDragByNameTest {
    private val sink = object : RunSink { override fun event(e: ai.xianhuang.agent.core.record.RunEvent) {} }
    private fun executor(port: SimPort) = ActionExecutor(toolDispatcher(port), OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(sink))
    private suspend fun run(e: ActionExecutor, tool: String, args: String) = (e.run(Part.ToolCall("c", tool, args), Origin.Model(1)) as ActionOutcome.Ran).content
    private fun JsonObject.s(k: String) = (this[k] as JsonPrimitive).content

    private fun pages() = mutableListOf(
        mutableMapOf((1 to 1) to "甲", (1 to 2) to "乙", (3 to 3) to "丙"),
        mutableMapOf((1 to 1) to "时钟", (1 to 2) to "丁", (2 to 1) to "戊", (4 to 4) to "己"),
        mutableMapOf((1 to 1) to "庚", (1 to 2) to "辛", (2 to 2) to "壬"),
    )

    @Test fun homeScreenReadsEveryPageOnceAndListsThem() = runTest {
        val port = SimPort(SimLauncher(pages(), page = 2)); val e = executor(port)
        val r = run(e, "phone_home_screen", "{}")
        val listed = r["homePages"]!!.jsonObject
        assertEquals(setOf("p1", "p2", "p3", "dock"), listed.keys)
        assertTrue(listed.s("p3"), "r2c2 壬" in listed.s("p3"))
        assertEquals(2, port.sim.page)
        // 此刻显示哪一页随清单说一句:只是 HOME 落在那儿,不是用户说的「这一页」
        assertTrue(r.s("pageShown"), r.s("pageShown").startsWith("p2, only because") && "这一页" in r.s("pageShown"))
        // 再叫一次不重翻、不再带
        assertNull(run(e, "phone_home_screen", "{}")["homePages"])
    }

    @Test fun anItemOnAnotherPageIsFetchedByName() = runTest {
        val port = SimPort(SimLauncher(pages(), page = 1)); val e = executor(port)
        run(e, "phone_home_screen", "{}")
        val r = run(e, "phone_drag", """{"from":"时钟","to":"r6c1"}""")
        assertEquals(r.toString(), JsonPrimitive(true), r["ok"])
        assertEquals("p2", r.s("wentToPage"))
        assertEquals(2 to (6 to 1), port.sim.where("时钟"))
    }

    /** 没先叫 phone_home_screen 也一样:找不到名字时工具自己逐页读一遍再找;哪页都没有才说没有。 */
    @Test fun pagesAreReadOnDemandAndAMissingNameSaysSo() = runTest {
        val port = SimPort(SimLauncher(pages(), page = 1)); val e = executor(port)
        val r = run(e, "phone_drag", """{"from":{"page":3,"name":"壬"},"to":"empty"}""")
        assertEquals(r.toString(), JsonPrimitive(true), r["ok"])
        assertEquals("p3", r.s("wentToPage"))
        val none = run(e, "phone_drag", """{"from":"不存在","to":"empty"}""")
        assertEquals("element_not_found", none.s("error"))
        assertTrue(none.s("message"), "3 read" in none.s("message"))
    }

    /** 落点是别的页上的东西:页由工具算(模型写错的 toPage 不用),带过去落在它上面;说了文件夹名就核对文件夹。 */
    @Test fun aNamedTargetOnAnotherPageIsCarriedToAndTheFolderIsChecked() = runTest {
        val port = SimPort(SimLauncher(pages(), page = 2)); val e = executor(port)
        run(e, "phone_home_screen", "{}")
        val r = run(e, "phone_drag", """{"from":"时钟","to":"壬","toPage":1,"folder":"测试"}""")
        assertEquals(r.toString(), JsonPrimitive(true), r["ok"])
        assertEquals("文件夹(壬+时钟)", port.sim.pages[2][2 to 2])
        val drop = r["drop"]!!.jsonObject
        assertEquals("「壬」", drop.s("on"))
        // 假桌面的文件夹点不开、改不了名:照实说建成了、名字没改成
        val folder = r["folder"]!!.jsonObject
        assertEquals(JsonPrimitive(true), folder["made"])
        assertEquals("(not renamed)", folder.s("renamedTo"))
        assertTrue(folder.s("note"), "still called" in folder.s("note"))
    }

    /** 读不到页码的桌面(荣耀)写绝对页码:逐页读全过就按数出来的页认。 */
    @Test fun absolutePageNumbersWorkOnUnnumberedLaunchersOnceSurveyed() = runTest {
        val port = SimPort(SimLauncher(pages(), page = 2, numbered = false)); val e = executor(port)
        run(e, "phone_home_screen", "{}")
        val r = run(e, "phone_drag", """{"from":"时钟","toPage":"\"3\""}""")
        assertEquals(r.toString(), JsonPrimitive(true), r["ok"])
        assertEquals(3, port.sim.where("时钟")!!.first)
        // 已经在那一页还写 toPage:当成同页
        port.sim.page = 3
        val same = run(e, "phone_drag", """{"from":"庚","to":"r6c4","toPage":3}""")
        assertEquals(same.toString(), JsonPrimitive(true), same["ok"])
        assertEquals(3 to (6 to 4), port.sim.where("庚"))
    }

    /** 文件夹开着时写它所在的那一页的页码(荣耀 m4b-honor-desk n6:文件夹在第 2 页,写 toPage 2 被拒,模型改写 previous,带去了第 1 页):当成同页。 */
    @Test fun thePageUnderAnOpenFolderIsThePageItWasOpenedOn() = runTest {
        val port = SimPort(SimLauncher(pages(), page = 2, numbered = false)); val e = executor(port)
        run(e, "phone_home_screen", "{}"); run(e, "phone_observe", "{}")
        port.sim.folder = mutableMapOf("提示" to (400 to 460), "钱包" to (600 to 460))
        val r = run(e, "phone_drag", """{"from":"提示","to":"r6c4","toPage":2}""")
        assertEquals(r.toString(), JsonPrimitive(true), r["ok"])
        assertEquals(2 to (6 to 4), port.sim.where("提示"))
    }

    private fun withFolder() = mutableListOf(mutableMapOf((1 to 1) to "闹钟", (2 to 2) to "大众点评", (1 to 4) to "时尚购物", (3 to 1) to "快手"), mutableMapOf((1 to 1) to "时钟"))

    /**
     * 放进已有的文件夹没进去(图标弹回原处):同一次调用里照此刻读到的位置再放,模型不用换着参数一遍遍试
     * (0.7.3.20 13r d07:携程旅行 → 临时测试,模型自己试了 7 次)。最多放三回,还不行照实说没进去。
     */
    @Test fun aDropAFolderDidNotTakeIsMadeAgainInTheSameCall() = runTest {
        for ((refuses, tries) in listOf(0 to 1, 1 to 2, 2 to 3)) {
            val port = SimPort(SimLauncher(withFolder(), folders = setOf("时尚购物"), refuses = refuses)); val e = executor(port)
            run(e, "phone_home_screen", "{}")
            val r = run(e, "phone_drag", """{"from":"大众点评","folder":"时尚购物"}""")
            assertEquals(r.toString(), "文件夹(时尚购物+大众点评)", port.sim.pages[0][1 to 4])
            assertEquals(tries, port.drags)
            assertEquals(if (tries > 1) JsonPrimitive(tries) else null, r["drop"]!!.jsonObject["tries"])
        }
        val port = SimPort(SimLauncher(withFolder(), folders = setOf("时尚购物"), refuses = 9)); val e = executor(port)
        run(e, "phone_home_screen", "{}")
        val r = run(e, "phone_drag", """{"from":"大众点评","folder":"时尚购物"}""")
        assertEquals(3, port.drags)
        assertEquals(1 to (2 to 2), port.sim.where("大众点评"))
        assertEquals(JsonPrimitive(false), r["folder"]!!.jsonObject["made"])
    }

    /** 要拿的图标中间压着别家的悬浮球(13r 复验4「计算器」,6 次都按在球上):换它露着的地方按,拿得起来。 */
    @Test fun anItemUnderAFloatingBallIsPressedWhereItShows() = runTest {
        val port = SimPort(SimLauncher(pages(), page = 2)); val e = executor(port)
        // 「己」在 r4c4:750–1000 × 400–510;球盖住右边一大半
        port.covers = listOf(ScreenCover.Cover(833, 420, 988, 489, "xianhuang.mobile"))
        run(e, "phone_home_screen", "{}")
        val r = run(e, "phone_drag", """{"from":"己","to":"r6c1"}""")
        assertEquals(r.toString(), "「己」", r.s("pressedOn"))
        assertEquals(2 to (6 to 1), port.sim.where("己"))
        // 整个盖住了:照旧如实说按在球上
        val full = SimPort(SimLauncher(pages(), page = 2)); val e2 = executor(full)
        full.covers = listOf(ScreenCover.Cover(740, 390, 999, 520, "xianhuang.mobile"))
        run(e2, "phone_home_screen", "{}")
        assertTrue("floating window" in run(e2, "phone_drag", """{"from":"己","to":"r6c1"}""").s("pressedOn"))
    }
}
