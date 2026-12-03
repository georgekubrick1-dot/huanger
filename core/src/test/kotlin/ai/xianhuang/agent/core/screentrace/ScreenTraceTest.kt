package ai.xianhuang.agent.core.screentrace

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.ScreenTraceSink
import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.Selector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 屏图原料记录器:去隐私、不记的包和页、限量、关着时不写盘、边。包名、资源名、人名、号码、地址都是为测试编的。
 */
class ScreenTraceTest {
    @get:Rule val tmp = TemporaryFolder()

    private val pkg = "com.example.shop"
    private val phone = "13912345678"
    private val person = "王小明"
    private val address = "珞喻路129号保利花园3栋2单元501"
    private val orderNo = "E20261122ABCD7788"
    private val amount = "128.50"
    private val typed = "黄焖鸡米饭"
    private val nick = "晴天小猪"
    private val secrets = listOf(phone, person, address, "保利花园", orderNo, amount, "128", typed, nick, "海底捞", "周杰伦演唱会", "139")

    private fun n(role: String, text: String? = null, id: String? = null, bounds: String = "0,0,100,100", extra: String = "", desc: String? = null, kids: String = "") =
        """{"role":"$role","bounds":[$bounds]${text?.let { ""","text":"$it"""" } ?: ""}${desc?.let { ""","desc":"$it"""" } ?: ""}${id?.let { ""","id":"$it"""" } ?: ""}$extra${if (kids.isEmpty()) "" else ""","children":[$kids]"""}}"""

    private fun el(ref: String, role: String, name: String, bounds: String, id: String? = null, extra: String = "") =
        """{"ref":"$ref","role":"$role","name":"$name","bounds":[$bounds]${id?.let { ""","id":"$it"""" } ?: ""}$extra}"""

    /** 一页商城首页:标题栏、搜索框(里面有用户打的字)、一个带昵称的问候、商品列表(价格、店名)、底栏。 */
    private fun shopTree(packageName: String = pkg, snapshotId: String = "p-1", more: String = "", moreEls: String = "") = """
        {"seq":7,"atMs":1795269863496,"snapshotId":"$snapshotId","package":"$packageName","width":1080,"height":2400,"secretKey":"x",
         "elements":[
           ${el("@e1", "EditText", typed, "40,100,900,180", "$pkg:id/search_input", ""","editable":true,"clickable":true""")},
           ${el("@e2", "Button", "搜索", "900,100,1040,180", "$pkg:id/btn_search", ""","clickable":true""")},
           ${el("@e3", "TextView", "你好，$nick", "40,200,600,260")},
           ${el("@e4", "RecyclerView", "", "0,300,1080,2200", "$pkg:id/list", ""","scrollable":true""")},
           ${el("@e5", "TextView", "海底捞", "40,320,600,380", null, ""","clickable":true""")},
           ${el("@e6", "Button", "领券", "800,320,1000,380", null, ""","clickable":true""")},
           ${el("@e7", "TextView", "¥$amount", "40,400,300,460")},
           ${el("@e8", "Button", "去结算", "800,2220,1040,2300", "$pkg:id/checkout", ""","clickable":true""")},
           ${el("@e9", "TextView", "$person $phone", "40,2220,700,2300", "$pkg:id/tv_receiver_name")},
           ${el("@e10", "Button", "鄂A12B34", "40,2310,300,2380")},
           ${el("@e11", "ActionBar${'$'}Tab", "首页", "0,2300,270,2400", null, ""","clickable":true""")},
           ${el("@e12", "TextView", typed, "100,1600,300,1700", null, ""","clickable":true""")}$moreEls
         ],
         "windows":[
           {"id":1,"type":"application","layer":0,"package":"$packageName","active":true,"focused":true,"title":"$person 的购物车","nodes":[
             ${n("FrameLayout", kids = listOf(
                n("EditText", typed, "$pkg:id/search_input", "40,100,900,180", ""","editable":true,"hint":"周杰伦演唱会""""),
                n("Button", "搜索", "$pkg:id/btn_search", "900,100,1040,180", ""","clickable":true"""),
                n("TextView", "你好，$nick", null, "40,200,600,260"),
                n("TextView", "订单号 $orderNo", null, "40,260,900,300"),
                n("RecyclerView", null, "$pkg:id/list", "0,300,1080,2200", ""","scrollable":true""", kids = listOf(
                    n("TextView", "海底捞", null, "40,320,600,380", ""","clickable":true"""),
                    n("Button", "领券", null, "800,320,1000,380", ""","clickable":true"""),
                    n("TextView", "¥$amount", null, "40,400,300,460"),
                    n("TextView", "送至 $address", null, "40,470,1000,530"),
                ).joinToString(",")),
                n("Button", "去结算", "$pkg:id/checkout", "800,2220,1040,2300", ""","clickable":true"""),
                n("TextView", "$person $phone", "$pkg:id/tv_receiver_name", "40,2220,700,2300"),
                n("Button", "鄂A12B34", null, "40,2310,300,2380"),
                n("Button", "联系 $person", null, "310,2310,600,2380", desc = "拨打 $phone"),
                n("ActionBar${'$'}Tab", "首页", null, "0,2300,270,2400", ""","clickable":true,"selected":true"""),
             ).joinToString(","))}$more
           ]},
           {"id":2,"type":"inputMethod","layer":1,"package":"com.example.keyboard","active":false,"focused":false,"nodes":[
             ${n("TextView", typed, null, "0,1500,1080,2100")}
           ]}
         ]}
    """.trimIndent()

    private fun json(s: String) = Json.parseToJsonElement(s) as JsonObject

    private fun texts(o: Any?, into: MutableList<String> = mutableListOf()): List<String> {
        when (o) {
            is JsonObject -> o.forEach { (k, v) -> if (k in setOf("text", "desc", "hint", "name", "title") && v is JsonPrimitive) into += v.content else texts(v, into) }
            is JsonArray -> o.forEach { texts(it, into) }
        }
        return into
    }

    private fun device(versions: Map<String, TraceApp> = mapOf(pkg to TraceApp("8.1.0", 810L))) = TraceDevice("vivo", "V2357A", 34) { versions[it] }

    private fun recorder(dir: File, on: Boolean = true, store: ScreenTraceStore = ScreenTraceStore(dir),
        forbidden: (ai.xianhuang.agent.core.uistate.ScreenSnapshot) -> Boolean = { false }) =
        ScreenTraceRecorder(store, device(), { on }, forbidden, today = { "2026-11-22" })

    private fun allBytes(dir: File): String = if (!dir.exists()) "" else dir.walkTopDown().filter { it.isFile }.joinToString("\n") { it.path + "\n" + it.readText() }

    @Test fun scrubRemovesEveryPersonalString() {
        val r = TraceScrub().scrub(json(shopTree())) as TraceScrub.Result.Kept
        val out = r.tree.toString()
        for (s in secrets) assertFalse("leaked: $s in $out", s in out)
        // 数字一个都不留在文字里(结构里的坐标、窗口编号不算)
        assertTrue(texts(r.tree).toString(), texts(r.tree).none { t -> t.any(Char::isDigit) })
        // 留下的只有界面固定用词;其余是遮盖符,而且不留长度
        assertEquals(setOf("搜索", "去结算", "首页", TraceScrub.MASK), texts(r.tree).filter { it.isNotEmpty() }.toSet())
        assertTrue(r.masked > 0 && r.kept > 0)
    }

    @Test fun scrubKeepsStructureAndDropsUnknownKeys() {
        val r = TraceScrub().scrub(json(shopTree())) as TraceScrub.Result.Kept
        // 和农场快照库同一种格式:时间、会话标识、不认识的键都不在
        assertEquals(setOf("package", "width", "height", "elements", "windows"), r.tree.keys)
        val wins = r.tree["windows"] as JsonArray
        // 输入法的窗口整个不要
        assertEquals(1, wins.size)
        val root = ((wins[0] as JsonObject)["nodes"] as JsonArray)[0] as JsonObject
        val kids = root["children"] as JsonArray
        assertEquals(10, kids.size)
        assertEquals(TraceScrub.MASK, ((kids[8] as JsonObject)["text"] as JsonPrimitive).content)
        val input = kids[0] as JsonObject
        assertEquals("EditText", (input["role"] as JsonPrimitive).content)
        assertEquals("$pkg:id/search_input", (input["id"] as JsonPrimitive).content)
        assertEquals(JsonPrimitive(true), input["editable"])
        assertEquals(listOf(40, 100, 900, 180), (input["bounds"] as JsonArray).map { (it as JsonPrimitive).content.toInt() })
        val list = kids[4] as JsonObject
        assertEquals(4, (list["children"] as JsonArray).size)
        // 可操作元素:落在输入法窗口范围里的那个(候选词)不要,其余一个不少
        val els = (r.tree["elements"] as JsonArray).map { ((it as JsonObject)["ref"] as JsonPrimitive).content }
        assertEquals((1..11).map { "@e$it" }, els)
    }

    @Test fun listContentIsNeverKeptEvenWhenItLooksLikeAButton() {
        val r = TraceScrub().scrub(json(shopTree())) as TraceScrub.Result.Kept
        // 列表里的「领券」是内置界面词、还是按钮,照样不留
        assertFalse("领券" in r.tree.toString())
    }

    @Test fun personalPageKeepsOnlyBuiltInWords() {
        val more = "," + n("Button", "悦享会员", null, "0,0,10,10") + "," + n("TextView", "我的订单", null, "0,0,10,10")
        val r = TraceScrub().scrub(json(shopTree(more = more))) as TraceScrub.Result.Kept
        assertTrue(r.personalPage)
        assertFalse("悦享会员" in r.tree.toString())
        assertTrue("我的订单" in r.tree.toString())
        // 同样的按钮在普通页上能留
        val plain = TraceScrub().scrub(json(shopTree(more = "," + n("Button", "悦享会员", null, "0,0,10,10")))) as TraceScrub.Result.Kept
        assertFalse(plain.personalPage)
        assertTrue("悦享会员" in plain.tree.toString())
        // 最严的一档:只留内置界面词
        val strict = TraceScrub(controlTexts = false).scrub(json(shopTree(more = "," + n("Button", "悦享会员", null, "0,0,10,10")))) as TraceScrub.Result.Kept
        assertFalse("悦享会员" in strict.tree.toString())
        assertTrue("搜索" in strict.tree.toString())
    }

    /** 已知的漏网可能,写成测试免得以后有人以为不会发生:整段就是一个名字的按钮,默认档分不出来;最严一档不留。 */
    @Test fun bareNameOnAButtonIsOnlyCaughtInStrictMode() {
        val t = shopTree(more = "," + n("Button", person, null, "0,0,10,10"))
        assertTrue(person in (TraceScrub().scrub(json(t)) as TraceScrub.Result.Kept).tree.toString())
        assertFalse(person in (TraceScrub(controlTexts = false).scrub(json(t)) as TraceScrub.Result.Kept).tree.toString())
        // 挂在昵称类资源名上的、在列表里的,默认档就删
        val byId = shopTree(more = "," + n("Button", person, "$pkg:id/btn_user_nick", "0,0,10,10"))
        assertFalse(person in (TraceScrub().scrub(json(byId)) as TraceScrub.Result.Kept).tree.toString())
    }

    @Test fun excludedPackagesAreSkippedButChatAndPayAreKept() {
        for (p in listOf("cmb.pb", "com.example.bank.app", "com.android.mms", "com.android.contacts",
            "com.android.systemui", "com.sohu.inputmethod.sogou", "xianhuang.mobile")) {
            assertTrue(p, TracePackages.excluded(p))
            assertEquals(p, "package", (TraceScrub().scrub(json(shopTree(packageName = p))) as TraceScrub.Result.Skipped).reason)
        }
        assertTrue(TracePackages.excluded(null)); assertTrue(TracePackages.excluded(" "))
        // 聊天和支付、钱包照常记(用户 2026-11-22 定)
        for (p in listOf(pkg, "com.sankuai.meituan", "com.taobao.taobao", "com.autonavi.minimap", "com.sina.weibo",
            "com.tencent.mm", "com.tencent.mobileqq", "com.eg.android.AlipayGphone", "com.unionpay", "com.example.wallet")) assertFalse(p, TracePackages.excluded(p))
        // 付款、输密码、验证码页也记,按个人页处理:只留内置界面词
        for (word in listOf("请输入支付密码", "确认付款", "输入短信验证码")) {
            val t = shopTree(more = "," + n("TextView", word, null, "0,0,10,10") + "," + n("Button", "悦享会员", null, "0,0,10,10"))
            val r = TraceScrub().scrub(json(t)) as TraceScrub.Result.Kept
            assertTrue(word, r.personalPage)
            assertFalse(word, "悦享会员" in r.tree.toString())
            assertFalse(word, word in r.tree.toString())
        }
    }

    @Test fun recorderWritesSkeletonWithDeviceFactsInFarmLayout() {
        val dir = File(tmp.root, "screen-trace")
        val run = recorder(dir).forRun("run-a")
        run.screen(7, shopTree())
        val files = dir.walkTopDown().filter { it.isFile && it.extension == "json" }.toList()
        assertEquals(1, files.size)
        val rel = files.single().relativeTo(dir).invariantSeparatorsPath
        assertTrue(rel, Regex("^com\\.example\\.shop/8\\.1\\.0/vivo/sdk34/[0-9a-f]{12}\\.json$").matches(rel))
        val meta = json(File(dir, "meta.jsonl").readLines().single())
        assertEquals(rel.removeSuffix(".json"), (meta["id"] as JsonPrimitive).content)
        assertEquals(mapOf("format" to "tree", "package" to pkg, "brand" to "vivo", "model" to "V2357A", "versionName" to "8.1.0", "date" to "2026-11-22", "run" to "run-a"),
            listOf("format", "package", "brand", "model", "versionName", "date", "run").associateWith { (meta[it] as JsonPrimitive).content })
        assertEquals("34", (meta["sdk"] as JsonPrimitive).content); assertEquals("810", (meta["versionCode"] as JsonPrimitive).content)
        assertEquals("7", (meta["seq"] as JsonPrimitive).content)
        val all = allBytes(dir)
        // 短数字会和坐标、摘要撞上,落盘的只查成段的
        for (s in secrets.filter { it.length > 3 || !it.all(Char::isDigit) }) assertFalse("leaked on disk: $s", s in all)
        // 读屏编号(会话标识)不落盘
        assertFalse("p-1" in all)
        // 同一屏再读一次:不多存一份,只多一行记录
        run.screen(8, shopTree(snapshotId = "p-2"))
        assertEquals(1, dir.walkTopDown().count { it.isFile && it.extension == "json" })
        assertEquals(2, File(dir, "meta.jsonl").readLines().size)
    }

    @Test fun unknownVersionIsLeftUnknown() {
        val dir = File(tmp.root, "t")
        ScreenTraceRecorder(ScreenTraceStore(dir), TraceDevice("oppo", null, null) { null }, { true }).forRun("r").screen(1, shopTree())
        val f = dir.walkTopDown().single { it.isFile && it.extension == "json" }
        assertTrue(f.path, "/ver-unknown/oppo/sdk-unknown/" in f.invariantSeparatorsPath)
        val meta = File(dir, "meta.jsonl").readText()
        assertTrue(meta, "\"versionCode\":null" in meta && "\"versionName\":null" in meta && "\"sdk\":null" in meta)
    }

    @Test fun offWritesNothingAtAll() {
        val dir = File(tmp.root, "off")
        val rec = recorder(dir, on = false)
        val run = rec.forRun("run-off")
        run.screen(1, shopTree())
        run.event(reply(1, "phone_tap", """{"x":1,"y":2}""")); run.event(result(1, "phone_tap", 9_999_999_999_999, 10, "c1")); run.event(target(1, "c1"))
        assertFalse("关着时连目录都不建", dir.exists())
        ScreenTraceSink.NONE.screen(1, shopTree())
        assertFalse(dir.exists())
    }

    @Test fun excludedPackagesLeaveNoBytesButForbiddenPagesAreKeptAndMarked() {
        val dir = File(tmp.root, "skip")
        val run = recorder(dir, forbidden = { s -> s.snapshotId == "p-3" }).forRun("r")
        run.screen(1, shopTree(packageName = "com.android.mms"))
        run.screen(2, shopTree(packageName = "cmb.pb"))
        run.screen(4, "不是 JSON")
        assertFalse(dir.exists())
        // 安全闸认出的禁区页(付款页、确认页)照记,登记里带记号
        run.screen(3, shopTree(snapshotId = "p-3"))
        val meta = dir.walkTopDown().first { it.isFile && it.name.startsWith("meta") }.readText()
        assertTrue(meta, "\"forbiddenPage\":true" in meta)
    }

    @Test fun storeIsCappedByCountAndSizeOldestFirst() {
        val dir = File(tmp.root, "cap")
        val store = ScreenTraceStore(dir, maxBytes = 10_000, maxFiles = 3)
        val ids = (1..5).map { store.put(pkg, "1.0", "vivo", 34, "body-$it")!! }
        assertEquals(3, store.stats().files)
        assertEquals(ids.takeLast(3).map { File(dir, "$it.json").path }.toSet(), dir.walkTopDown().filter { it.isFile }.map { it.path }.toSet())
        // 再见到的算「刚见过」,不会先被删
        store.put(pkg, "1.0", "vivo", 34, "body-3")
        store.put(pkg, "1.0", "vivo", 34, "body-6")
        assertTrue(File(dir, "${ids[2]}.json").isFile); assertFalse(File(dir, "${ids[3]}.json").exists())
        // 按总大小封顶
        val small = ScreenTraceStore(File(tmp.root, "cap2"), maxBytes = 250, maxFiles = 100)
        repeat(10) { small.put(pkg, "1.0", "vivo", 34, "x".repeat(100) + it) }
        assertTrue(small.stats().bytes <= 250); assertEquals(2, small.stats().files)
        assertEquals(small.stats().bytes, File(tmp.root, "cap2").walkTopDown().filter { it.isFile }.sumOf { it.length() })
        // 单份就超限的不存
        assertNull(small.put(pkg, "1.0", "vivo", 34, "y".repeat(500)))
        // 重新打开:按磁盘上现有的接着算
        val again = ScreenTraceStore(dir, maxBytes = 10_000, maxFiles = 3)
        again.put(pkg, "1.0", "vivo", 34, "body-7")
        assertEquals(3, again.stats().files)
        // 清数据
        again.clear()
        assertFalse(dir.exists()); assertEquals(0, again.stats().files)
    }

    @Test fun logsAreCappedToo() {
        val dir = File(tmp.root, "log")
        val store = ScreenTraceStore(dir, maxLogBytes = 2_000)
        repeat(200) { store.meta(json("""{"n":$it,"pad":"${"x".repeat(40)}"}""")) }
        val f = File(dir, "meta.jsonl")
        assertTrue(f.length().toString(), f.length() <= 2_100)
        assertTrue(f.readLines().last().contains("\"n\":199"))
    }

    private fun reply(step: Int, tool: String, args: String) = RunEvent.ModelReply(0L, step, "", tool, args, null, null, null)
    private fun result(step: Int, tool: String, endMs: Long, durationMs: Long, call: String, source: String = "model", changed: Boolean? = true) =
        RunEvent.ToolResult(endMs, step, tool, """{"ok":true,"screen":{"name":"$person"}}""", changed, null, durationMs = durationMs, source = source, callId = call)
    private fun target(step: Int, call: String) = RunEvent.ActionTarget(
        1L, step, "phone_tap", """{"reason":"给$person 下单","ref":"@e8"}""",
        Selector("Button", "去结算", "$pkg:id/checkout", listOf(800, 2220, 1040, 2300), 0, true),
        Anchors(pkg, listOf("搜索")), Anchors(pkg, listOf("首页")), true, callId = call, page = "shop.home", control = "checkout", toPage = "shop.cart")
    private fun at(tree: String, ms: Long) = tree.replace("\"atMs\":1795269863496", "\"atMs\":$ms")
    private fun edges(dir: File) = File(dir, "edges.jsonl").takeIf { it.isFile }?.readLines().orEmpty().map(::json)
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.content

    @Test fun edgeRecordsStructureOnly() {
        val dir = File(tmp.root, "edge")
        val run = recorder(dir).forRun("run-e")
        // 打开 App:没有动作前的屏
        run.event(reply(1, "phone_launch_app", """{"package":"$pkg","reason":"帮$person 看看"}"""))
        run.screen(1, at(shopTree(snapshotId = "p-1"), 1_500))
        run.event(result(1, "phone_launch_app", 2_000, 1_000, "c1", changed = null))
        // 按编号点:动作前是参数里那一屏,动作期间读到的那一屏是动作后
        run.event(reply(2, "phone_tap", """{"ref":"@e8","snapshotId":"p-1","reason":"给$person 下单","target":"$nick 的头像"}"""))
        run.screen(2, at(shopTree(snapshotId = "p-2"), 3_500))
        run.event(result(2, "phone_tap", 4_000, 1_000, "c2"))
        run.event(target(2, "c2"))
        // 输入:打的字不记;动作期间没读屏,动作后的屏离线按 afterSeq 找下一份
        run.event(reply(3, "phone_type_text", """{"text":"$typed","pressEnter":true,"x":500,"y":140}"""))
        run.event(result(3, "phone_type_text", 6_000, 1_000, "c3"))
        run.screen(3, at(shopTree(snapshotId = "p-3"), 6_500))
        // 只读的工具不算动作
        run.event(reply(4, "phone_observe", "{}")); run.event(result(4, "phone_observe", 7_000, 100, "c4", changed = null))
        // 别的事件、不是手机上的工具:不理
        run.event(RunEvent.State(1L, "x", person)); run.event(result(5, "web_click", 8_000, 100, "c5"))
        val lines = edges(dir)
        assertEquals(listOf("act", "act", "target", "act"), lines.map { it.str("kind") })
        val (launch, tap, tgt, type) = lines
        assertEquals(pkg, launch.str("launch")); assertNull(launch["fromSeq"]); assertEquals("1", launch.str("toSeq"))
        assertEquals("1", tap.str("fromSeq")); assertEquals("2", tap.str("toSeq")); assertEquals("@e8", (tap["args"] as JsonObject).str("ref"))
        assertEquals(setOf("ref"), (tap["args"] as JsonObject).keys)
        assertEquals(tap.str("call"), tgt.str("call"))
        assertEquals(setOf("kind", "run", "step", "tool", "effective", "call", "role", "id", "bounds", "ordinal", "unique", "page", "control", "toPage"), tgt.keys)
        assertEquals("2", type.str("fromSeq")); assertNull(type["toSeq"]); assertEquals("2", type.str("afterSeq"))
        assertEquals(setOf("x", "y", "pressEnter"), (type["args"] as JsonObject).keys)
        val text = File(dir, "edges.jsonl").readText()
        for (s in secrets.filter { it.length > 3 || !it.all(Char::isDigit) } + listOf("reason", "去结算", "p-1", "c2", "头像")) assertFalse("leaked in edge: $s", s in text)
    }

    /** 动作参数里 ref / direction / key 是模型填的:填了屏上的字、带长数字、带空格的,只去掉这一个键,这一行照留。 */
    @Test fun edgeArgsDropWordsThatAreNotIdentifiers() {
        val dir = File(tmp.root, "edge-args")
        val run = recorder(dir).forRun("run-args")
        run.event(reply(1, "phone_launch_app", """{"package":"$pkg"}"""))
        run.screen(1, at(shopTree(snapshotId = "p-1"), 1_500))
        run.event(result(1, "phone_launch_app", 2_000, 1_000, "c1", changed = null))
        val calls = listOf(
            "phone_tap" to """{"ref":"立即支付按钮","x":10,"y":20}""",
            "phone_tap" to """{"ref":"@e13800001234","x":11,"y":21}""",
            "phone_scroll" to """{"direction":"向下","amount":3}""",
            "phone_press_key" to """{"key":"enter now","long":true}""",
            "phone_tap" to """{"ref":"@e12"}""",
            "phone_scroll" to """{"direction":"down","amount":2}""",
            "phone_press_key" to """{"key":"enter"}""",
        )
        calls.forEachIndexed { i, (tool, args) ->
            run.event(reply(i + 2, tool, args)); run.event(result(i + 2, tool, 3_000L + i * 1_000, 500, "k$i"))
        }
        val lines = edges(dir)
        assertEquals(List(calls.size + 1) { "act" }, lines.map { it.str("kind") })
        val args = lines.drop(1).map { it["args"] as JsonObject }
        assertEquals(listOf(setOf("x", "y"), setOf("x", "y"), setOf("amount"), setOf("long"), setOf("ref"), setOf("direction", "amount"), setOf("key")), args.map { it.keys })
        assertEquals("@e12", args[4].str("ref")); assertEquals("down", args[5].str("direction")); assertEquals("enter", args[6].str("key"))
        val text = File(dir, "edges.jsonl").readText()
        for (s in listOf("立即支付", "13800001234", "向下", "enter now")) assertFalse("leaked in edge args: $s", s in text)
    }

    @Test fun argWordsFollowTheServerShapes() {
        fun ok(k: String, v: String) = TraceScrub.argOk(k, JsonPrimitive(v))
        assertTrue(ok("ref", "@e12")); assertTrue(ok("ref", "e8#2")); assertTrue(ok("direction", "down")); assertTrue(ok("key", "enter")); assertTrue(ok("key", "volume_up"))
        assertFalse(ok("ref", "立即支付按钮")); assertFalse(ok("ref", "@e13800001234")); assertFalse(ok("ref", "")); assertFalse(ok("ref", "@e 1"))
        assertFalse(ok("direction", "向下")); assertFalse(ok("direction", "down-left")); assertFalse(ok("direction", "d".repeat(25)))
        assertFalse(ok("key", "enter now")); assertFalse(ok("key", "k1234567")); assertFalse(ok("key", ""))
        // 这三个键不是字符串的不留;别的键不归这里管
        assertFalse(TraceScrub.argOk("ref", JsonPrimitive(12))); assertFalse(TraceScrub.argOk("key", JsonPrimitive(true)))
        assertTrue(TraceScrub.argOk("x", JsonPrimitive(12))); assertTrue(TraceScrub.argOk("pressEnter", JsonPrimitive(true)))
        val kept = TraceScrub.safeArgs(buildJsonObject { put("x", 1); put("ref", "去结算"); put("direction", "up"); put("key", "a b") }) as JsonObject
        assertEquals(listOf("x", "direction"), kept.keys.toList())
    }

    @Test fun edgeIsDroppedWhenTheScreenBeforeWasNotRecorded() {
        val dir = File(tmp.root, "edge2")
        val run = recorder(dir).forRun("r")
        // 打开不记的包
        run.event(reply(1, "phone_launch_app", """{"package":"com.android.mms"}""")); run.event(result(1, "phone_launch_app", 1_000, 500, "c1"))
        // 在不记的包里的动作
        run.screen(1, at(shopTree(packageName = "com.android.mms", snapshotId = "sms"), 1_500))
        run.event(reply(2, "phone_tap", """{"x":1,"y":2}""")); run.event(result(2, "phone_tap", 2_500, 500, "c2"))
        // 还没读过屏
        val fresh = recorder(dir).forRun("r2")
        fresh.event(reply(1, "phone_tap", """{"x":1,"y":2}""")); fresh.event(result(1, "phone_tap", 1_000, 500, "c9"))
        // 受保护的屏、不记的包:不写目标
        run.event(target(3, "c3").copy(protected = true))
        run.event(target(3, "c3").copy(after = Anchors("com.android.mms", emptyList())))
        assertFalse(File(dir, "edges.jsonl").exists())
        // 从记了的屏点到不记的屏:只写「到了不记的屏」,不写是哪一屏
        run.screen(3, at(shopTree(snapshotId = "ok"), 5_000))
        run.event(reply(4, "phone_tap", """{"ref":"@e8","snapshotId":"ok"}"""))
        run.screen(4, at(shopTree(packageName = "com.android.mms", snapshotId = "sms2"), 5_800))
        run.event(result(4, "phone_tap", 6_000, 500, "c4"))
        val e = edges(dir).single()
        assertEquals("3", e.str("fromSeq")); assertNull(e["toSeq"]); assertEquals("true", e.str("toSkipped"))
        // 禁点控件、禁区页上的目标照写(去支付的动作要收)
        run.event(target(5, "c5").copy(deny = true, forbidden = true))
        assertEquals(1, edges(dir).count { it.str("kind") == "target" })
    }

    @Test fun protectedScreensAreNotRecorded() {
        val dir = File(tmp.root, "prot")
        recorder(dir).forRun("r").screen(1, shopTree().replace("\"seq\":7,", "\"seq\":7,\"protected\":true,"))
        assertFalse(dir.exists())
    }

    @Test fun sinkWrapperPassesEventsThroughAndFeedsTheTrace() {
        val dir = File(tmp.root, "wrap")
        val got = ArrayList<RunEvent>()
        val inner = object : ai.xianhuang.agent.core.record.RunSink { override fun event(e: RunEvent) { got += e } }
        assertTrue(inner.withScreenTrace(null) === inner); assertTrue(inner.withScreenTrace(ScreenTraceSink.NONE) === inner)
        val run = recorder(dir).forRun("r")
        val sink = inner.withScreenTrace(run)
        run.screen(1, at(shopTree(snapshotId = "p-1"), 500))
        sink.event(reply(1, "phone_tap", """{"ref":"@e2","snapshotId":"p-1"}""")); sink.event(result(1, "phone_tap", 2_000, 500, "c1"))
        assertEquals(2, got.size); assertEquals(1, edges(dir).size)
    }

    @Test fun workCanBeMovedOffTheCallingThread() {
        val dir = File(tmp.root, "bg")
        val queue = ArrayList<() -> Unit>()
        val rec = ScreenTraceRecorder(ScreenTraceStore(dir), device(), { true }, execute = { queue += it })
        rec.forRun("r").screen(1, shopTree())
        assertFalse(dir.exists())
        queue.forEach { it() }
        assertTrue(File(dir, "meta.jsonl").isFile)
        rec.clear()
        assertFalse(dir.exists())
    }

    @Test fun recorderItselfIsASinkThatSplitsRunsWhenSeqDoesNotContinue() {
        val dir = File(tmp.root, "auto")
        val rec: ScreenTraceSink = recorder(dir)
        rec.screen(1, shopTree(snapshotId = "a")); rec.screen(2, shopTree(snapshotId = "b"))
        rec.screen(1, shopTree(snapshotId = "c")) // 另一次任务
        rec.screen(3, shopTree(snapshotId = "d")) // 并行任务插进来:不接着,另起一段
        val runs = File(dir, "meta.jsonl").readLines().map { (json(it)["run"] as JsonPrimitive).content }
        assertEquals(runs[0], runs[1])
        assertEquals(3, runs.toSet().size)
        val off = File(tmp.root, "auto-off")
        (recorder(off, on = false) as ScreenTraceSink).screen(1, shopTree())
        assertFalse(off.exists())
    }

    /** 给宿主取用的只读方法:列编号、读一份、读登记、按偏移增量读动作日志;都不改库里的东西。 */
    @Test fun readOnlyAccessorsListReadAndTailTheLogs() {
        val dir = tmp.newFolder()
        val store = ScreenTraceStore(dir, maxLogBytes = 2_000)
        assertTrue(store.ids().isEmpty())
        assertEquals(0, store.edgeLines(0, 10).next)
        assertTrue(store.metaLines().isEmpty())
        assertFalse("只读方法不建目录、不写文件", dir.walkTopDown().any { it.isFile })
        val a = store.put("com.example.shop", "8.1.0", "vivo", 34, """{"n":1}""")!!
        val b = store.put("com.example.shop", "8.1.0", "vivo", 34, """{"n":2}""")!!
        store.put("com.example.shop", "8.1.0", "vivo", 34, """{"n":1}""")
        assertEquals("最近见过的在前", listOf(a, b), store.ids())
        assertEquals("""{"n":2}""", store.read(b))
        assertNull(store.read("com.example.shop/8.1.0/vivo/sdk34/000000000000"))
        assertNull("不是库里的编号读不到别处的文件", store.read("../outside"))
        // 重新打开(只看磁盘)也列得出来
        assertEquals(setOf(a, b), ScreenTraceStore(dir).ids().toSet())
        store.meta(buildJsonObject { put("id", a); put("seq", 1) })
        assertEquals(1, store.metaLines().size)

        fun edge(n: Int) = store.edge(buildJsonObject { put("kind", "act"); put("n", n); put("字", "界面") })
        edge(1); edge(2); edge(3)
        val first = store.edgeLines(0, 2)
        assertEquals(2, first.lines.size)
        assertFalse(first.rewound)
        val rest = store.edgeLines(first.next, 10)
        assertEquals(1, rest.lines.size)
        assertTrue("\"n\":3" in rest.lines.single())
        assertEquals(File(dir, ScreenTraceStore.EDGES).length(), rest.next)
        assertTrue(store.edgeLines(rest.next, 10).lines.isEmpty())
        edge(4)
        assertEquals(1, store.edgeLines(rest.next, 10).lines.size)
        // 日志超量丢掉前一半后,旧偏移比文件长:从头读,并说明是从头读的
        val far = File(dir, ScreenTraceStore.EDGES).length()
        repeat(80) { edge(100 + it) }
        assertTrue(File(dir, ScreenTraceStore.EDGES).length() < far + 80 * 30)
        val back = store.edgeLines(1_000_000, 500)
        assertTrue(back.rewound)
        assertEquals(File(dir, ScreenTraceStore.EDGES).readLines(), back.lines)
    }

    /** 数据离开本机之前的那一遍:默认档落盘的骨架过完只剩内置界面词;已经是最严一档的过完一字不差(编号不变)。 */
    /**
     * 资源名(`id`)带出内容:网页容器里的节点,资源名是页面自己起的 DOM id。原值取自 0.7.2.2 Redmi Note 13R 支付宝
     * 11-22 被服务端按 text 拒掉的 10 份骨架(账单页、卡包页、一个互动页);服务端的规则是 trace-check 的 RESOURCE_ID、LONG_DIGITS。
     * 不合的只去掉这个 `id`,节点和它的 role、位置照留;落盘那一档和上传前的最严一档都一样。
     */
    @Test fun resourceIdsThatCarryContentAreDroppedAndTheNodeIsKept() {
        val leaked = listOf("2026112122001447281451577879", "11月", "card-81000202506131107582447", "arSDKContainer1795304016092", "interactive1789715451067")
        val fine = listOf("com.eg.android.AlipayGphone:id/tab_description", "android:id/content", "h5_pc_container", "item-12", "tab_3")
        val nodes = (leaked + fine).mapIndexed { i, id -> n("android.view.View", id = id, bounds = "0,${i * 40},100,${i * 40 + 40}") }.joinToString(",")
        val els = (leaked + fine).mapIndexed { i, id -> el("@e${i + 1}", "android.view.View", "", "0,${i * 40},100,${i * 40 + 40}", id = id) }.joinToString(",")
        val raw = json("""{"package":"com.eg.android.AlipayGphone","width":1080,"height":2400,"elements":[$els],
            "windows":[{"id":7,"type":"application","package":"com.eg.android.AlipayGphone","nodes":[${n("android.webkit.WebView", kids = nodes)}]}]}""")
        for (scrub in listOf(TraceScrub(), TraceScrub(controlTexts = false))) {
            val out = (scrub.scrub(raw) as TraceScrub.Result.Kept).tree
            val text = out.toString()
            for (id in leaked) assertFalse("$id 不该出现在骨架里", id in text)
            for (id in fine) assertTrue("$id 是正常的资源名,照留", "\"id\":\"$id\"" in text)
            val kids = ((out["windows"] as JsonArray)[0] as JsonObject).let { ((it["nodes"] as JsonArray)[0] as JsonObject)["children"] as JsonArray }
            assertEquals("节点一个不少", leaked.size + fine.size, kids.size)
            assertEquals("元素一个不少", leaked.size + fine.size, (out["elements"] as JsonArray).size)
            assertEquals("窗口自己的编号(整数)不受影响", 7, (((out["windows"] as JsonArray)[0] as JsonObject)["id"] as JsonPrimitive).content.toInt())
            // 离开本机前再过一遍:结果不变,里面没有一个不合服务端写法的 id / role / ref
            val sent = TraceScrub.strictBody(text)!!
            for (id in leaked) assertFalse(id in sent)
            val idents = Regex(""""(id|role|ref)":"([^"]*)"""").findAll(sent).map { it.groupValues[1] to it.groupValues[2] }.toList()
            assertTrue(idents.toString(), idents.isNotEmpty() && idents.all { (k, v) -> serverAccepts(k, v) })
        }
        // 早先落盘、还带着这些 id 的旧骨架:上传前那一遍也会去掉
        val old = """{"package":"com.eg.android.AlipayGphone","elements":[],"windows":[{"id":1,"type":"application","package":"com.eg.android.AlipayGphone",
            "nodes":[{"role":"android.view.View","bounds":[0,0,10,10],"id":"2026112122001447281451577879"},{"role":"android.view.View","bounds":[0,0,10,10],"id":"11月"}]}]}"""
        val resent = TraceScrub.strictBody(old)!!
        assertFalse("2026112122001447281451577879" in resent); assertFalse("11月" in resent)
    }

    /** role、ref 同一类口子:写法不像标识符、或带长数字的不留(服务端 ROLE、REF);不凭这样的 role 把字当成控件上的字留下。 */
    @Test fun roleAndRefThatDoNotLookLikeIdentifiersAreDropped() {
        val raw = json("""{"package":"com.example.shop","width":1080,"height":2400,
            "elements":[{"ref":"@e1","role":"按钮Button","bounds":[0,0,100,40],"name":"悦享会员","clickable":true},
                        {"ref":"订单13800001234","role":"Button","bounds":[0,50,100,90],"name":"搜索","clickable":true}],
            "windows":[{"id":1,"type":"application","package":"com.example.shop","nodes":[
                {"role":"张三的Button","bounds":[0,0,100,40],"text":"悦享会员","ref":"@e1"},
                {"role":"Button20261121220014","bounds":[0,50,100,90],"text":"搜索","ref":"@e2"}]}]}""")
        val out = (TraceScrub().scrub(raw) as TraceScrub.Result.Kept).tree.toString()
        for (bad in listOf("按钮Button", "张三的Button", "Button20261121220014", "订单13800001234", "13800001234")) assertFalse(bad, bad in out)
        assertFalse("role 不可信时,不把上面的字当控件文字留下", "悦享会员" in out)
        assertTrue(""""ref":"@e1"""" in out && """"role":"Button"""" in out && "搜索" in out)
        assertEquals(null, TraceScrub.safeRef("")); assertEquals("@e12", TraceScrub.safeRef("@e12"))
        assertEquals("android.widget.Button", TraceScrub.safeRole("android.widget.Button")); assertEquals("", TraceScrub.safeResourceId(""))
    }

    /** 服务端 trace-check 对这三个字段的写法(RESOURCE_ID / ROLE / REF,再加不带 7 位以上连着的数字)。 */
    private fun serverAccepts(key: String, v: String): Boolean {
        val shape = when (key) {
            "id" -> Regex("^[A-Za-z0-9_.:/$@+-]{0,200}$")
            "role" -> Regex("^[A-Za-z0-9_.$ -]{0,120}$")
            else -> Regex("^@?[A-Za-z0-9_.:#-]{1,40}$")
        }
        return shape.matches(v) && !Regex("\\d{7,}").containsMatchIn(v)
    }

    @Test fun strictBodyDropsControlTextsAndLeavesStrictSkeletonsUntouched() {
        val raw = Json.parseToJsonElement("""{"package":"com.example.shop","width":1080,"height":2400,
            "elements":[{"ref":"@e1","role":"Button","bounds":[0,0,100,40],"clickable":true,"name":"悦享会员"},
                        {"ref":"@e2","role":"Button","bounds":[0,50,100,90],"clickable":true,"name":"搜索"}],
            "windows":[{"id":1,"type":"application","package":"com.example.shop","title":"商城",
                "nodes":[{"role":"FrameLayout","bounds":[0,0,1080,2400],"children":[
                    {"role":"Button","bounds":[0,0,100,40],"text":"悦享会员","clickable":true},
                    {"role":"Button","bounds":[0,50,100,90],"text":"搜索","clickable":true}]}]}]}""") as JsonObject
        val loose = (TraceScrub().scrub(raw) as TraceScrub.Result.Kept).tree.toString()
        val strict = (TraceScrub(controlTexts = false).scrub(raw) as TraceScrub.Result.Kept).tree.toString()
        assertTrue("默认档会留下按钮上的短文字", "悦享会员" in loose)
        val out = TraceScrub.strictBody(loose)!!
        assertFalse("悦享会员" in out)
        assertTrue("内置界面词照留", "搜索" in out)
        assertEquals("和一开始就按最严一档去隐私的结果一样", strict, out)
        assertEquals("已经是最严一档的:一字不差", strict, TraceScrub.strictBody(strict))
        // 里面的字只有空串、遮盖符、内置界面词
        val texts = Regex(""""(?:name|text|desc|hint|title)":"([^"]*)"""").findAll(out).map { it.groupValues[1] }.toList()
        assertTrue(texts.toString(), texts.isNotEmpty() && texts.all { it.isEmpty() || it == TraceScrub.MASK || it in TraceScrub.LEXICON })
        // 不是骨架、不该记的包:不给
        assertNull(TraceScrub.strictBody("not json"))
        assertNull(TraceScrub.strictBody("""{"n":1}"""))
        assertNull(TraceScrub.strictBody("""{"package":"com.android.systemui","elements":[],"windows":[]}"""))
        // 编号:换了正文只有最后一段变
        val id = ScreenTraceStore.idOf("com.example.shop", "8.1.0", "vivo", 34, loose)
        assertEquals("com.example.shop/8.1.0/vivo/sdk34/" + ScreenTraceStore.sha12(loose), id)
        assertEquals("com.example.shop/8.1.0/vivo/sdk34/" + ScreenTraceStore.sha12(out), ScreenTraceStore.reId(id, out))
        assertEquals(id, ScreenTraceStore.reId(id, loose))
    }

    /** 这个包只写本机文件:源码里不许出现任何网络相关的类。 */
    @Test fun packageHasNoNetworkCode() {
        val src = File("src/main/kotlin/ai/xianhuang/agent/core/screentrace").takeIf { it.isDirectory } ?: File("core/src/main/kotlin/ai/xianhuang/agent/core/screentrace")
        val files = src.listFiles { f -> f.extension == "kt" }.orEmpty()
        assertTrue(files.size >= 4)
        val banned = Regex("java\\.net|okhttp|HttpURLConnection|Socket|ktor|retrofit|URL\\(|upload", RegexOption.IGNORE_CASE)
        for (f in files) f.readLines().filterNot { it.trim().startsWith("*") || it.trim().startsWith("//") || it.trim().startsWith("/**") }
            .forEach { assertFalse("${f.name}: $it", banned.containsMatchIn(it)) }
    }
}
