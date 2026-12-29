package ai.xianhuang.agent.core.lushu

import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.Route
import ai.xianhuang.agent.core.replay.RouteStep
import ai.xianhuang.agent.core.replay.Selector
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 路书 v3:原始控件树上传体(Pii 预遮盖)、预览、界面步数。样例都是「办成过、记下来的路线 + 那次的原话」。 */
class LushuTest {
    private fun step(tool: String, args: String, target: Selector? = null, before: Anchors = Anchors(null, emptyList()), after: Anchors = Anchors(null, emptyList())) =
        RouteStep(tool, args, target, before, after)

    private fun route(template: String, slots: Int, packages: List<String>, vararg steps: RouteStep) =
        Route("r", template, slots, packages, emptyMap(), steps.toList(), lastUsedMs = 0)

    // ---------- 火车票 ----------
    private val rail = "com.MobileTicket"
    private val settings = "com.android.settings"
    private val railHome = Anchors(rail, listOf("车票预订", "北京", "G1234次", "明天出发", "查询"))
    private val trainGoal = "在12306查北京到上海的火车票"
    private val train = route("在12306查{1}到{2}的火车票", 2, listOf(rail),
        step("phone_launch_app", """{"package":"$rail"}""", after = railHome),
        step("phone_tap", """{"ref":"@e3","snapshotId":"s1"}""", Selector("button", "出发地", "$rail:id/from", listOf(0, 200, 400, 260), 0, true), railHome, Anchors(rail, listOf("选择出发地"))),
        step("phone_type_text", """{"ref":"@e9","snapshotId":"s2","text":"{1}"}""", Selector("edit", "", "$rail:id/search", listOf(0, 100, 999, 160), 0), Anchors(rail, listOf("选择出发地")), Anchors(rail, listOf("北京南", "北京西"))),
        step("phone_tap", """{"target":"北京","x":120,"y":300}""", Selector("text", "{1}", null, listOf(0, 280, 300, 330), 0), Anchors(rail, listOf("北京南")), railHome),
        step("phone_tap", """{"ref":"@e4","snapshotId":"s4"}""", Selector("button", "到达地", "$rail:id/to", listOf(500, 200, 999, 260), 0, true), railHome),
        step("phone_type_text", """{"element":"搜索城市","text":"上海"}""", Selector("edit", "搜索城市", null, listOf(0, 100, 999, 160), 0)),
        step("phone_tap", """{"ref":"@e7","snapshotId":"s6"}""", Selector("button", "查询", "$rail:id/query", listOf(0, 600, 999, 680), 0, true), railHome, Anchors(rail, listOf("上海虹桥", "二等座", "¥553"))),
    )

    /** 上传体:lushu-v3、原始树(槽值填回、格式类敏感信息遮住)、键与服务端 draftBody 一致。 */
    @Test fun trainTicketDraftBodyIsRawTree() = runTest {
        val d = (LushuSharer(null).draft(train, trainGoal) as LushuSharer.DraftResult.Ok).draft
        // 这次填过的地名换成 ▢(契约 v1 填空;服务端按 ▢ 认,卡片上变成〈槽〉+ asks)
        assertEquals("在12306查▢到▢的火车票", d.task)
        val body = Json.parseToJsonElement(LushuDraft.encode(d.body("abc-123"))).jsonObject
        // 0.7.2 起一律带 outcome、trigger(契约 §2.1);0.7.2.12 起不再带失败点(只有开路人)
        assertEquals(setOf("consent", "task", "session", "goal", "tree", "outcome", "trigger"), body.keys)
        assertEquals("failed", body["outcome"]!!.jsonPrimitive.content)
        assertEquals("now", body["trigger"]!!.jsonObject["kind"]!!.jsonPrimitive.content)
        assertEquals(LushuRules.CONSENT, body["consent"]!!.jsonPrimitive.content)
        assertEquals("lushu-v3", LushuRules.CONSENT)
        assertEquals("lushu-v4", LushuRules.CONSENT_V4)
        assertEquals("lushu-v5", LushuRules.CONSENT_V5)
        assertFalse("session" in Json.parseToJsonElement(LushuDraft.encode(d.body())).jsonObject)
        val tree = body["tree"]!!.jsonObject
        assertEquals(setOf("packages", "appVersions", "steps"), tree.keys)
        val steps = tree["steps"]!!.jsonArray
        assertEquals(train.steps.size, steps.size)
        // 一次读屏内的编号不上传
        assertFalse("snapshotId" in body.toString()); assertFalse("@e3" in body.toString())
        // 槽换回这次的值(服务端按键名整段遮盖)
        assertEquals("北京", steps[2].jsonObject["args"]!!.jsonObject["text"]!!.jsonPrimitive.content)
        val typed = steps[2].jsonObject["target"]!!.jsonObject
        assertTrue(typed["editable"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("北京", typed["value"]!!.jsonPrimitive.content)
        // 点的控件不是输入框:不带 value
        assertFalse("value" in steps[1].jsonObject["target"]!!.jsonObject)
        assertEquals("出发地", steps[1].jsonObject["target"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        // 屏上文字照原样带上(服务端去隐私),标成 other
        val node = steps[0].jsonObject["after"]!!.jsonObject["nodes"]!!.jsonArray[0].jsonObject
        assertEquals("车票预订", node["text"]!!.jsonPrimitive.content); assertEquals("other", node["kind"]!!.jsonPrimitive.content)
        // 可空键照写 null
        assertEquals(JsonNull, steps[0].jsonObject["target"])
        assertEquals(PreviewStep("输入", "输入▢"), d.preview[2])
        assertEquals(PreviewStep("点击", "点击『出发地』"), d.preview[1])
    }

    /** 格式类敏感信息(手机号等)上传前先遮住:原话、参数、屏上文字都过 Pii。 */
    @Test fun phoneNumbersAreMaskedBeforeUpload() = runTest {
        val d = (LushuSharer(null).draft(taxi("建国路88号院"), taxiGoal) as LushuSharer.DraftResult.Ok).draft
        val body = LushuDraft.encode(d.body())
        assertFalse(body, "13812345678" in body)
        assertTrue(d.task.contains("▢") || "13812345678" !in d.task)
    }

    /** 聊天类 App 的屏上文字标成 chat(服务端整段遮盖)。 */
    @Test fun chatAppNodesAreMarkedChat() = runTest {
        val tree = LushuDraft.tree(moments, momentsGoal)!!
        assertTrue(tree.steps.flatMap { it.before.nodes + it.after.nodes }.all { it.kind == "chat" })
    }

    @Test fun settingsRoutePreview() = runTest {
        val d = (LushuSharer(null).draft(dnd, "把手机调成勿扰模式") as LushuSharer.DraftResult.Ok).draft
        assertEquals(listOf("滚动", "点击", "点击", "返回"), d.preview.drop(1).map { it.action })
        assertEquals("向下滚动", d.preview[1].label)
        assertEquals("页面可见『勿扰模式』，点击屏幕右上区域的开关（未记录具体外观）", d.preview[3].label)
        assertFalse(d.publishable)
    }

    @Test fun unnamedTapDescribesRegionNotAppearance() {
        val empty = emptyList<String>()
        for (bounds in listOf(emptyList(), listOf(-1, 0, 300, 300), listOf(200, 0, 100, 100), listOf(0, 0, 999, 999))) {
            assertEquals("点击图标（未记录具体位置和外观）", LushuDraft.unnamedTap("ImageButton", bounds, null, empty, empty))
        }
        assertEquals("页面可见『闹钟』，点击屏幕右上区域的图标（未记录具体外观）；操作后出现『取消』",
            LushuDraft.unnamedTap("android.widget.ImageButton", listOf(800, 0, 999, 180), null, listOf("闹钟"), listOf("取消")))
        val again = LushuDraft.unnamedTap("button", listOf(800, 0, 999, 180), null, listOf("设置", "取消"), listOf("取消", "更多设置"))
        assertTrue(again, "操作后出现『更多设置』" in again)
    }

    /** 任何 App 都能生成路书:不再有不分享的 App 名单。 */
    @Test fun anyAppCanBeShared() = runTest {
        val pay = dnd.copy(packages = listOf("com.eg.android.AlipayGphone"))
        assertTrue(LushuSharer(null).draft(pay, "把手机调成勿扰模式") is LushuSharer.DraftResult.Ok)
    }

    @Test fun offlineBlocks() = runTest {
        val sharer = LushuSharer(null)
        assertEquals(ShareRejectCode.Disabled, sharer.offlineBlock(dnd.copy(disabled = true), "把手机调成勿扰模式")?.code)
        // 0.7.3.9 起不设步数门槛:界面上没有实际操作(只打开、打开后滚动一下)才拦;再点一下就是路书
        assertEquals(ShareRejectCode.NoUiStep, sharer.offlineBlock(dnd.copy(steps = dnd.steps.take(1)), "把手机调成勿扰模式")?.code)
        assertEquals(ShareRejectCode.NoUiStep, sharer.offlineBlock(dnd.copy(steps = dnd.steps.take(2)), "把手机调成勿扰模式")?.code)
        assertNull(sharer.offlineBlock(dnd.copy(steps = dnd.steps.take(3)), "把手机调成勿扰模式"))
        assertEquals(ShareRejectCode.NoApp, sharer.offlineBlock(dnd.copy(packages = listOf("com android"), steps = dnd.steps.map {
            it.copy(before = Anchors(null, it.before.texts), after = Anchors(null, it.after.texts)) }), "把手机调成勿扰模式")?.code)
        assertNull(sharer.offlineBlock(dnd, "把手机调成勿扰模式"))
        // 停用的先于「没有界面操作」
        assertEquals(ShareRejectCode.Disabled, sharer.offlineBlock(dnd.copy(disabled = true, steps = dnd.steps.take(1)), "把手机调成勿扰模式")?.code)
    }

    // ---------- 界面步数(UiSteps):路书只记界面上怎么走 ----------
    private fun tap(name: String) = step("phone_tap", "{}", Selector("button", name, null, listOf(0, 0, 100, 100), 0), Anchors(settings, emptyList()))
    private val launch = step("phone_launch_app", """{"package":"$settings"}""", after = Anchors(settings, listOf("设置")))

    /** 0.7.3.9 起不设步数门槛:打开 App 再点一下(界面上一步实际操作)就能做成草稿;只打开 App、没有界面操作的不是路书。 */
    @Test fun oneUiStepIsALushuLaunchAloneIsNot() = runTest {
        val one = route("把手机调成勿扰模式", 0, listOf(settings), launch, tap("勿扰模式"))
        assertEquals(1, UiSteps.count(one.steps))
        assertTrue(UiSteps.hasUiStep(one))
        val ok = LushuSharer(null).draft(one, "把手机调成勿扰模式") as LushuSharer.DraftResult.Ok
        // 没有运行材料不问模型,按没达成:草稿照做,发不发由方向核对(调用方)决定
        assertFalse(ok.verdict.achieved)
        assertFalse(ok.publishable)
        val alone = route("把手机调成勿扰模式", 0, listOf(settings), launch)
        assertEquals(0, UiSteps.count(alone.steps))
        val rej = LushuSharer(null).draft(alone, "把手机调成勿扰模式") as LushuSharer.DraftResult.Rejected
        assertEquals(ShareRejectCode.NoUiStep, rej.code)
        assertEquals(ShareBlock.NoUiStep, rej.block)
        assertEquals(LushuSharer.NO_UI_STEP, rej.reason)
        val link = step("phone_open_link", """{"uri":"package:$settings"}""")
        assertEquals(2, UiSteps.count(listOf(link, tap("勿扰模式"), tap("开启"))))
        assertFalse(UiSteps.hasUiStep(listOf(link)))
    }

    @Test fun trailingLookBackDoesNotCount() {
        val back = step("phone_back", "{}")
        val scroll = step("phone_scroll", """{"direction":"down"}""")
        val swipe = step("phone_swipe", """{"direction":"left"}""")
        val homeKey = step("phone_press_key", """{"key":"KEYCODE_BACK"}""")
        // 末尾回看:点了两下,之后返回、滚动、滑动、按返回键、又打开 App 看一眼,都不算
        val tail = listOf(launch, tap("勿扰模式"), tap("开启"), back, scroll, swipe, homeKey, launch)
        assertEquals(8, tail.size)
        assertEquals(2, UiSteps.count(tail))
        // 中间的导航是做法的一部分(翻到那一项才点得到),算
        assertEquals(4, UiSteps.count(listOf(launch, tap("设置"), scroll, back, tap("开启"), back)))
        // 回车这类按键会提交,算改变状态的动作
        assertEquals(3, UiSteps.count(listOf(launch, tap("搜索"), step("phone_type_text", """{"text":"x"}"""), step("phone_press_key", """{"key":"KEYCODE_ENTER"}"""))))
        // 拨滚轮、清空也算
        assertEquals(2, UiSteps.count(listOf(step("phone_set_wheel", """{"value":"7"}"""), step("phone_clear_text", "{}"), back)))
        // 原有的勿扰路线:滚动在点击之前算,末尾的返回不算
        assertEquals(3, UiSteps.count(dnd.steps))
    }

    @Test fun slotValuesFromTemplate() {
        assertEquals(listOf("北京", "上海"), PrivacyRules.slotValues("在12306查{1}到{2}的火车票", "在12306查北京到上海的火车票", 2))
        assertEquals(listOf("上海", "北京"), PrivacyRules.slotValues("{2}出发去{1}", "北京 出发去上海", 2))
        assertNull(PrivacyRules.slotValues("在12306查{1}到{2}的火车票", "在携程查北京到上海的火车票", 2))
        assertNull(PrivacyRules.slotValues("写{1}", "写", 1))
        assertEquals(emptyList<String>(), PrivacyRules.slotValues("调成勿扰", "调成 勿扰", 0))
    }

    // ---------- 打车:原话里有地址、手机号、时间、人名 ----------
    private val didi = "com.sdu.didi.psnger"
    private fun taxi(typed: String) = route("明早8点打车去{1},到了打{2}找王女士", 2, listOf(didi),
        step("phone_launch_app", """{"package":"$didi"}""", after = Anchors(didi, listOf("快车", "您要去哪儿"))),
        step("phone_tap", "{}", Selector("edit", "您要去哪儿", null, listOf(0, 500, 999, 560), 0), Anchors(didi, listOf("快车"))),
        step("phone_type_text", """{"text":"$typed"}""", Selector("edit", "", null, listOf(0, 80, 999, 140), 0), after = Anchors(didi, listOf("建国路88号院", "王女士", "13812345678", "8:00"))),
        step("phone_tap", "{}", Selector("button", "确认呼叫", "$didi:id/call", listOf(0, 900, 999, 999), 0), Anchors(didi, listOf("预估 32 元", "确认呼叫"))),
    )
    private val taxiGoal = "明早8点打车去建国路88号院,到了打13812345678找王女士"

    // ---------- 设置类(无槽) ----------
    private val dnd = route("把手机调成勿扰模式", 0, listOf(settings),
        step("phone_launch_app", """{"package":"$settings"}""", after = Anchors(settings, listOf("设置", "声音和振动"))),
        step("phone_scroll", """{"direction":"down","amount":3}""", before = Anchors(settings, listOf("设置"))),
        step("phone_tap", "{}", Selector("text", "勿扰模式", null, listOf(0, 400, 999, 460), 0, true), Anchors(settings, listOf("设置"))),
        step("phone_tap", "{}", Selector("switch", "", "android:id/switch_widget", listOf(850, 200, 950, 260), 0, true), Anchors(settings, listOf("勿扰模式"))),
        step("phone_back", "{}"),
    )

    // ---------- 微信:标签泛化与从严脱敏 ----------
    private val wx = "com.tencent.mm"
    private val momentsGoal = "看下张三今天有没有发朋友圈，给他点个赞"
    private val moments = route(momentsGoal, 0, listOf(wx),
        step("phone_launch_app", """{"package":"$wx"}""", after = Anchors(wx, listOf("微信", "张三", "家族群", "晚上吃什么"))),
        step("phone_tap", """{"ref":"@e1"}""", Selector("text", "发现", "$wx:id/tab", listOf(0, 0, 1, 1), 2, true), Anchors(wx, listOf("微信")), Anchors(wx, listOf("朋友圈", "扫一扫"))),
        step("phone_tap", """{"ref":"@e2"}""", Selector("text", "朋友圈", null, listOf(0, 0, 1, 1), 0, true), Anchors(wx, listOf("朋友圈")), Anchors(wx, listOf("张三", "今天天气真好", "评论"))),
        step("phone_tap", """{"element":"张三的头像"}""", Selector("image", "张三", null, listOf(0, 0, 1, 1), 0, true), Anchors(wx, listOf("张三")), Anchors(wx, listOf("相册", "周末去爬山"))),
        step("phone_tap", """{"ref":"@e5"}""", Selector("button", "评论", null, listOf(0, 0, 1, 1), 0), Anchors(wx, listOf("周末去爬山")), Anchors(wx, listOf("赞", "评论"))),
        step("phone_tap", """{"ref":"@e6"}""", Selector("button", "赞", null, listOf(0, 0, 1, 1), 0), Anchors(wx, listOf("赞")), Anchors(wx, listOf("张三，小美"))),
    )

}
