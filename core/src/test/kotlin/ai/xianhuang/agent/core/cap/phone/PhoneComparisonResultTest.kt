package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.child.*
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.run.*
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** XH2-013:内存不够少开的目标、要用户登录验证的目标、挪回父屏的目标,在结果里如实写出来。 */
class PhoneComparisonResultTest {
    private val parent = RunSpec(RunId("parent"), "比价", "conversation")
    private val call = """{"targets":[{"package":"com.jingdong.app.mall","question":"p"},{"package":"com.taobao.taobao","question":"p"},{"package":"com.xunmeng.pinduoduo","question":"p"}]}"""

    @Test fun lowMemoryTargetIsNotRunAndNotCalledCompared() = runTest {
        val host = PhoneComparisonHost { _, r -> listOf(
            PhoneComparisonResult(r[0].packageName, 10, ChildResult(RunId("a"), ChildPhase.Completed, "到手价 1599")),
            PhoneComparisonResult(r[1].packageName, 11, ChildResult(RunId("b"), ChildPhase.Completed, "到手价 1588"), keptOnParent = true),
            PhoneComparisonResult(r[2].packageName, -1, ChildResult(RunId("not-run"), ChildPhase.Interrupted, ""), notRun = "low_memory"),
        ) }
        val out = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host).execute(Part.ToolCall("c", "phone_parallel_compare", call)).content
        assertEquals("false", out["ok"]!!.jsonPrimitive.content)
        assertEquals("true", out["parallel"]!!.jsonPrimitive.content)
        val rows = out["results"]!!.jsonArray.map { it.jsonObject }
        assertEquals("not_run", rows[2]["status"]!!.jsonPrimitive.content)
        assertEquals("low_memory", rows[2]["reason"]!!.jsonPrimitive.content)
        assertNull(rows[2]["displayId"])
        assertEquals("true", rows[1]["keptOnParent"]!!.jsonPrimitive.content)
        assertNotNull(out["note"])
    }

    @Test fun loginOrVerificationIsReportedForTheUser() = runTest {
        val host = PhoneComparisonHost { _, r -> listOf(
            PhoneComparisonResult(r[0].packageName, 10, ChildResult(RunId("a"), ChildPhase.Completed, "Limitation: 淘宝要求先登录才能看到手价")),
            PhoneComparisonResult(r[1].packageName, 11, ChildResult(RunId("b"), ChildPhase.Completed, "页面出现滑块安全验证,没有继续")),
            PhoneComparisonResult(r[2].packageName, 12, ChildResult(RunId("c"), ChildPhase.Completed, "到手价 1520,含运费")),
        ) }
        val out = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host).execute(Part.ToolCall("c", "phone_parallel_compare", call)).content
        val rows = out["results"]!!.jsonArray.map { it.jsonObject }
        assertEquals("login", rows[0]["needsUser"]!!.jsonPrimitive.content)
        assertEquals("verification", rows[1]["needsUser"]!!.jsonPrimitive.content)
        assertNull(rows[2]["needsUser"])
        assertNotNull(out["needsUserNote"])
    }

    @Test fun onlyOneRealScreenIsNotParallel() = runTest {
        val host = PhoneComparisonHost { _, r -> listOf(
            PhoneComparisonResult(r[0].packageName, 10, ChildResult(RunId("a"), ChildPhase.Completed, "1599")),
            PhoneComparisonResult(r[1].packageName, -1, ChildResult(RunId("x"), ChildPhase.Interrupted, ""), notRun = "low_memory"),
        ) }
        val two = """{"targets":[{"package":"com.jingdong.app.mall","question":"p"},{"package":"com.taobao.taobao","question":"p"}]}"""
        val out = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host).execute(Part.ToolCall("c", "phone_parallel_compare", two)).content
        assertEquals("false", out["parallel"]!!.jsonPrimitive.content)
    }

    /** 「就用XX」:挪回父屏的结果带上做法——打开、确认是商品页、停住报价再问,没说买不进规格面板。没挪回的不带。 */
    @Test fun keptOnParentCarriesTheChoiceNote() = runTest {
        val kept = PhoneComparisonHost { _, r -> listOf(
            PhoneComparisonResult(r[0].packageName, 10, ChildResult(RunId("a"), ChildPhase.Completed, "到手价 16.9")),
            PhoneComparisonResult(r[1].packageName, 11, ChildResult(RunId("b"), ChildPhase.Completed, "到手价 17.5"), keptOnParent = true),
        ) }
        val two = """{"targets":[{"package":"com.taobao.taobao","question":"p"},{"package":"com.xunmeng.pinduoduo","question":"p"}]}"""
        val note = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = kept).execute(Part.ToolCall("c", "phone_parallel_compare", two)).content["choiceNote"]!!.jsonPrimitive.content
        listOf("phone_observe", "已打开", "spec panel", "买", "下单").forEach { assertTrue(it, note.contains(it)) }
        val none = PhoneComparisonHost { _, r -> r.mapIndexed { i, q -> PhoneComparisonResult(q.packageName, 10 + i, ChildResult(RunId("x$i"), ChildPhase.Completed, "1")) } }
        assertNull(toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = none).execute(Part.ToolCall("c", "phone_parallel_compare", two)).content["choiceNote"])
    }

    /** 新一轮「就用拼多多」加载的是下单技能(词里有「拼多多」),比价技能未必在:两边都写着没说买就停在商品页。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun skillsSayJustUseStopsAtTheProductPage() {
        for (name in listOf("shop-order", "price-compare")) {
            val text = java.io.File("src/main/resources/skills/$name/SKILL.md").readText()
            listOf("就用XX", "phone_observe", "商品页", "规格面板", "已打开").forEach { assertTrue("$name: $it", text.contains(it)) }
        }
    }

    /** 真机 a4:拼多多那块屏模型服务报错结束,却标成「已完成」。出错结束要标 failed(窗口「这家没比完」),不是 completed。 */
    @Test fun childThatEndedWithAnErrorIsNotFinished() = runTest {
        val err = ChildResult(RunId("a"), ChildPhase.Completed, "模型返回了无法解析的内容: HTTP 400 http read buffer full", failed = ai.xianhuang.agent.core.agent.FailKind.Model)
        val bad = PhoneComparisonResult.of("com.xunmeng.pinduoduo", 10, RunId("a"), err)
        assertEquals(PhoneComparisonResult.FAILED, bad.notRun)
        assertFalse(bad.finished)
        val timedOut = PhoneComparisonResult.of("com.taobao.taobao", 11, RunId("b"), null)
        assertEquals(PhoneComparisonResult.TIMED_OUT, timedOut.notRun)
        assertFalse(timedOut.finished)
        val cancelled = PhoneComparisonResult.of("com.taobao.taobao", 11, RunId("b"), ChildResult(RunId("b"), ChildPhase.Interrupted, "interrupted"))
        assertFalse(cancelled.finished)
        val good = PhoneComparisonResult.of("com.taobao.taobao", 11, RunId("b"), ChildResult(RunId("b"), ChildPhase.Completed, "到手价 ¥27"))
        assertTrue(good.finished)

        val host = PhoneComparisonHost { _, _ -> listOf(bad, good) }
        val two = """{"targets":[{"package":"com.xunmeng.pinduoduo","question":"p"},{"package":"com.taobao.taobao","question":"p"}]}"""
        val out = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host).execute(Part.ToolCall("c", "phone_parallel_compare", two)).content
        assertEquals("false", out["ok"]!!.jsonPrimitive.content)
        assertEquals("true", out["parallel"]!!.jsonPrimitive.content)
        val rows = out["results"]!!.jsonArray.map { it.jsonObject }
        assertEquals("failed", rows[0]["status"]!!.jsonPrimitive.content)
        assertTrue(rows[0]["result"]!!.jsonPrimitive.content.contains("HTTP 400"))
        assertEquals("completed", rows[1]["status"]!!.jsonPrimitive.content)
        assertNotNull(out["note"])
    }

    /** 子 Run 以 Failed 结束时 ChildAgentRunner 把它记成 failed。 */
    @Test fun runnerMarksFailedChild() = runTest {
        val spec = RunSpec(RunId("kid"), "比价", "conversation", provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), parent = RunId("parent"))
        val failing = ai.xianhuang.agent.core.agent.FakeModel(ai.xianhuang.agent.core.model.ModelError.QuotaExceeded())
        val r = ChildAgentRunner(create = { s -> ai.xianhuang.agent.core.agent.AgentLoop(failing, toolDispatcher(FakeScreen(), web = ai.xianhuang.agent.core.cap.web.FakeWebPort(), runSpec = s), "BASE", confirmations = null) }, store = MemoryChildRunStore())
            .spawn(spec, "text")
        assertNotNull(r.failed)
        assertFalse(PhoneComparisonResult.of("x", 1, spec.id, r).finished)
    }

    /** 真机 b1:用户点名了拼多多和淘宝,模型还问「就比这两家?要不要加第三家」。技能里不能再有「至少 3 个平台」,要写明不问。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun namedPlatformsAreEnoughWithoutAsking() {
        val text = java.io.File("src/main/resources/skills/price-compare/SKILL.md").readText()
        assertFalse(text.contains("至少 3 个平台"))
        listOf("只比这几家", "不要问用户").forEach { assertTrue(it, text.contains(it)) }
    }

    @Test fun ordinaryPriceTextIsNotABlock() {
        assertNull(ComparisonBlock.of("京东自营 到手价 1599 元,已含优惠券,运费 0"))
        assertNull(ComparisonBlock.of("评价 2 万+,店铺授权旗舰店"))
    }

    /** 真机上的误判:页面推广写着「立即登录」、子任务猜「可能要登录」,都不是被登录挡住。 */
    @Test fun loginPromoOrGuessIsNotABlock() {
        assertNull(ComparisonBlock.of("底部有「登录最高得5元红包 / 立即登录」提示——当前账号未登录。因为不能输入,搜索结果页打不开"))
        assertNull(ComparisonBlock.of("界面始终无法读取(可能停在启动页/某个弹窗/需要登录的页面)"))
        assertNull(ComparisonBlock.of("若搜索结果里显示券后价,可能需要登录才能看到完整价格"))
        assertNull(ComparisonBlock.of("不用登录也能看价,到手价 9.9"))
        assertEquals("login", ComparisonBlock.of("点开搜索后弹出登录页,必须登录才能继续"))
        assertEquals("login", ComparisonBlock.of("停在京东的登录页,没有继续"))
        assertEquals("verification", ComparisonBlock.of("要输入短信验证码"))
    }

    /** 真机上淘宝:停在登录页,页面上有「获取短信验证码」按钮,该算要登录。 */
    @Test fun loginPageWithSmsButtonIsLogin() {
        assertEquals("login", ComparisonBlock.of("我点搜索栏后被强制跳到手机号登录页（「请输入手机号码」＋「获取短信验证码」按钮），当前屏幕停在淘宝的手机号登录页"))
        // 真机上京东:登录弹窗里也有验证码
        assertEquals("login", ComparisonBlock.of("当前屏幕停在京东的手机号验证码登录弹窗。若要比价京东，需要在手机上完成京东账号登录（手机号+验证码或账号密码）"))
    }
}
