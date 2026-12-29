package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.tool.ArgError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** phone_drag 各点的写法(验证报告 桌面编辑-验证-1219「该修」2:76 次调用 16 次因写法被拒)。 */
class DragArgsTest {
    private fun parse(json: String) = DragArgs.parse(Json.parseToJsonElement(json).jsonObject)
    private fun from(value: String) = parse("""{"from":$value,"to":[1,2]}""").from

    @Test fun acceptsEveryCoordinateSpellingTheModelUsed() {
        val want = DragArgs.Aim.Point(385, 488)
        assertEquals(want, from("[385,488]"))
        assertEquals(want, from("\"385,488\""))
        assertEquals(want, from("\"[385, 488]\""))
        assertEquals(want, from("\"(385，488)\""))
        assertEquals(want, from("{\"x\":385,\"y\":488}"))
        assertEquals(want, from("\"{\\\"x\\\": 385, \\\"y\\\": 488}\""))
        assertEquals(want, from("[\"385\",\"488\"]"))
        assertEquals(want, from("\"x=385, y=488\""))
    }

    @Test fun acceptsElementRefsLikeTap() {
        assertEquals(DragArgs.Aim.Ref("@e87"), from("\"@e87\""))
        assertEquals(DragArgs.Aim.Ref("@e87"), from("\"e87\""))
        assertEquals(DragArgs.Aim.Ref("@e87"), from("{\"ref\":\"@e87\"}"))
        // 看图找到的点不是控件
        assertThrows(ArgError::class.java) { from("\"@v2\"") }
    }

    @Test fun otherTextIsAnElementName() {
        assertEquals(DragArgs.Aim.Named("计算器"), from("\"计算器\""))
        assertEquals(DragArgs.Aim.Named("植物大战僵尸2"), from("\"植物大战僵尸2\""))
        assertEquals(DragArgs.Aim.Named("12306"), from("\"12306\""))
    }

    @Test fun viaTakesPausesAndLooseForms() {
        val p = parse("""{"from":[1,2],"to":"900,500","via":[[10,20],[30,40,1500],"50,60",{"x":70,"y":80,"pauseMs":200},{"ref":"@e5","pauseMs":300}]}""")
        assertEquals(listOf(
            DragArgs.Aim.Point(10, 20), DragArgs.Aim.Point(30, 40, 1500), DragArgs.Aim.Point(50, 60),
            DragArgs.Aim.Point(70, 80, 200), DragArgs.Aim.Ref("@e5", 300),
        ), p.via)
        assertEquals(DragArgs.Aim.Point(900, 500), p.to)
        assertEquals(listOf("from", "via[0]", "via[1]", "via[2]", "via[3]", "via[4]", "to"), p.all.map { it.first })
        assertTrue(!p.onlyPoints)
        // 只有一个途经点时直接写 [x,y];整个写成字符串的数组也认
        assertEquals(listOf(DragArgs.Aim.Point(999, 400, 1200)), parse("""{"from":[1,2],"to":[3,4],"via":[999,400,1200]}""").via)
        assertEquals(listOf(DragArgs.Aim.Point(5, 6), DragArgs.Aim.Point(7, 8)), parse("""{"from":[1,2],"to":[3,4],"via":"[[5,6],[7,8]]"}""").via)
        assertTrue(parse("""{"from":[1,2],"to":[3,4]}""").onlyPoints)
    }

    @Test fun rejectsWhatCannotBeAPoint() {
        for (bad in listOf("[1]", "[1,2,3]", "[1000,5]", "[-1,5]", "[1.5,2]", "\"1000,5\"", "12", "true", "\"\"", "{\"x\":1}", "{\"x\":1,\"y\":2,\"pauseMs\":5}")) {
            assertThrows(bad, ArgError::class.java) { from(bad) }
        }
        assertThrows(ArgError::class.java) { parse("""{"to":[1,2]}""") }
        assertThrows(ArgError::class.java) { parse("""{"from":[1,2],"to":[3,4],"via":[[1,2,9999]]}""") }
        assertThrows(ArgError::class.java) { parse("""{"from":[1,2],"to":[3,4],"via":[[1,2],[1,2],[1,2],[1,2],[1,2],[1,2],[1,2]]}""") }
    }

    @Test fun writesPointsBackAsArrays() {
        assertEquals("[3,4]", DragArgs.json(3, 4).toString())
        assertEquals("[3,4,500]", DragArgs.json(3, 4, 500).toString())
    }

    /** 第三轮:格子、空位、目标页,和复验里被拒的三种写法。 */
    @Test fun cellsEmptyAndPages() {
        val p = parse("""{"from":"时钟","to":"r3c2","toPage":3}""")
        assertEquals(DragArgs.Aim.Cell(3, 2), p.to)
        assertEquals(DragArgs.Page.Absolute(3), p.toPage)
        assertEquals(DragArgs.Aim.Cell(6, 1), parse("""{"from":[1,2],"to":"R6C1"}""").to)
        assertEquals(DragArgs.Aim.Empty, parse("""{"from":[1,2],"to":"empty"}""").to)
        // 给了目标页没写落点:那一页的第一个空格
        assertEquals(DragArgs.Aim.Empty, parse("""{"from":[1,2],"toPage":"next"}""").to)
        assertEquals(DragArgs.Page.Relative(1), parse("""{"from":[1,2],"toPage":"next"}""").toPage)
        assertEquals(DragArgs.Page.Relative(-1), parse("""{"from":[1,2],"toPage":"previous"}""").toPage)
        assertEquals(DragArgs.Page.Relative(2), parse("""{"from":[1,2],"toPage":"+2"}""").toPage)
        assertEquals(DragArgs.Page.Relative(-1), parse("""{"from":[1,2],"toPage":"-1"}""").toPage)
        assertEquals(DragArgs.Page.Absolute(2), parse("""{"from":[1,2],"toPage":"p2"}""").toPage)
        assertEquals(DragArgs.Page.Absolute(4), parse("""{"from":[1,2],"toPage":"4"}""").toPage)
        assertThrows(ArgError::class.java) { parse("""{"from":[1,2],"toPage":"last"}""") }
        assertThrows(ArgError::class.java) { parse("""{"from":[1,2],"toPage":0}""") }
        assertEquals(DragArgs.Aim.Cell(2, 2), parse("""{"from":[1,2],"to":{"row":2,"col":2}}""").to)
        // 目标页写在 to 里面
        val nested = parse("""{"from":[1,2],"to":{"page":3,"x":386,"y":230}}""")
        assertEquals(DragArgs.Page.Absolute(3), nested.toPage)
        assertEquals(DragArgs.Aim.Point(386, 230), nested.to)
        assertEquals(DragArgs.Aim.Empty, parse("""{"from":[1,2],"to":{"page":"next"}}""").to)
        // 没有目标页也没有落点:不知道放哪
        assertThrows(ArgError::class.java) { parse("""{"from":[1,2]}""") }
    }

    @Test fun acceptsTheThreeSpellingsRejectedInTheField() {
        // via 里只写停留:在上一个点原地停
        assertEquals(listOf(DragArgs.Aim.Stay(400)), parse("""{"from":[1,2],"to":[3,4],"via":[{"pauseMs":400}]}""").via)
        // 顶层 fromX/fromY/toX/toY
        val flat = parse("""{"fromX":153,"fromY":245,"toX":847,"toY":245}""")
        assertEquals(DragArgs.Aim.Point(153, 245), flat.from)
        assertEquals(DragArgs.Aim.Point(847, 245), flat.to)
        // 名字包在对象里
        val named = parse("""{"from":{"element":"手机管家"},"to":"r6c3"}""")
        assertEquals(parse("""{"from":"手机管家","to":"r6c3"}""").from, named.from)
    }

    // ---------- 第四轮:item / folder、复验3 里被拒的写法 ----------

    @Test fun itemAndFolderAreRead() {
        val p = parse("""{"from":[154,119],"item":"提示","to":"S 换机助手","folder":"测试"}""")
        assertEquals("提示", p.item); assertEquals("测试", p.folder)
        assertEquals(DragArgs.Aim.Named("S 换机助手"), p.to)
        // 名字写在 from 对象里的也算说了拿的是什么
        assertEquals("抖音", parse("""{"from":{"x":614,"y":128,"name":"抖音"},"to":"empty"}""").item)
        // 只说放进哪个文件夹:落点就是那个文件夹
        assertEquals(DragArgs.Aim.Named("影音娱乐"), parse("""{"from":"抖音","folder":"影音娱乐"}""").to)
    }

    /** from / to 里带着页和名字(复验3 vivo_c7 第一下):按名字,页由工具找。 */
    @Test fun pageInsideFromIsDroppedAndNameWinsOverCoordinatesInTo() {
        val p = parse("""{"from":{"page":4,"name":"抖音"},"to":{"page":4,"name":"抖音精选"}}""")
        assertEquals(DragArgs.Aim.Named("抖音"), p.from)
        assertEquals(DragArgs.Aim.Named("抖音精选"), p.to)
        assertEquals(DragArgs.Aim.Named("京东"), parse("""{"from":"抖音","to":{"x":61,"y":116,"name":"京东"}}""").to)
    }

    @Test fun toPageWithExtraQuotesIsRead() {
        assertEquals(DragArgs.Page.Relative(1), DragArgs.page(JsonPrimitive("\"next\"")))
        assertEquals(DragArgs.Page.Absolute(3), DragArgs.page(JsonPrimitive("\"3\"")))
    }

    /** 没写落点(想拿拖动当翻页):说清翻页用什么。 */
    @Test fun missingToSaysPageTurnsAreSwipes() {
        val e = runCatching { parse("""{"from":[500,500]}""") }.exceptionOrNull() as ArgError
        assertTrue(e.message, "phone_swipe" in e.message!!)
    }
}
