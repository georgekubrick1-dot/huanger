package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.knowledge.KnowledgeEntry
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.knowledge.Link
import ai.xianhuang.agent.core.knowledge.Surface
import ai.xianhuang.agent.core.knowledge.UNAVAILABLE_TOOLS_NOTE
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ai.xianhuang.agent.core.assembly.toolDispatcher

private class PkgScreen(private val pkgs: List<String?>) : ScreenPort by FakeScreen() {
    private var i = 0
    override suspend fun snapshot() = ScreenSnapshot("s${i}", pkgs[minOf(i++, pkgs.size - 1)], emptyList(), 1080, 2400)
}

private fun e(name: String, pkg: String, alias: String = name, body: String? = "正文$name") =
    KnowledgeEntry(name, name, Surface.Android, listOf(pkg), emptyList(), listOf(alias), null, "", body)

private fun call(name: String, args: String = "{}") = Part.ToolCall("k$name${args.hashCode()}", name, args)
private fun reply(vararg c: Part.ToolCall) = ai.xianhuang.agent.core.model.ModelReply(c.toList(), ai.xianhuang.agent.core.model.StopReason.ToolUse, null)

/** 参考资料:来源 + 正文。 */
private fun List<Message>.refs() = filter { ContextBuilder.kindOf(it) == ContextKind.AppKnowledge }
    .map { "${ContextBuilder.sourceOf(it)}\n${ContextBuilder.bodyOf(it)}" }

class AgentLoopKnowledgeTest {
    private fun run(task: String, store: KnowledgeStore, screen: ScreenPort, vararg script: Any): List<Message> {
        val model = FakeModel(*script)
        kotlinx.coroutines.runBlocking { AgentLoop(model, toolDispatcher(screen), "B", knowledge = store).run(task) }
        return model.requests.last()
    }

    private val finish = ai.xianhuang.agent.core.testing.answerReply("ok")

    @Test fun injectsOnTaskMatch() {
        val msgs = run("用 alpha 做点事", KnowledgeStore(listOf(e("alpha", "p.a"))), FakeScreen(), finish)
        assertEquals(listOf("alpha · p.a\n$UNAVAILABLE_TOOLS_NOTE\n正文alpha"), msgs.refs())
        assertTrue(msgs.any { m -> (m.parts.first() as? Part.Text)?.text?.contains("trust=\"${Trust.Reference.label}\"") == true })
    }

    @Test fun injectsOnFirstForegroundApp() {
        val store = KnowledgeStore(listOf(e("alpha", "p.a")))
        val msgs = run("随便", store, PkgScreen(listOf("p.a", "p.a")),
            reply(call("phone_observe")), reply(call("phone_list_elements")), finish)
        assertEquals(1, msgs.refs().size)
    }

    /** 使用统计:开局配上的、中途切到前台补的 App 知识各记一条 guide_used(只有条目名);没放进上下文的不记。 */
    @Test fun injectedKnowledgeIsRecordedForUsageStats() {
        val sink = object : ai.xianhuang.agent.core.record.RunSink {
            val events = mutableListOf<ai.xianhuang.agent.core.record.RunEvent>()
            override fun event(e: ai.xianhuang.agent.core.record.RunEvent) { events += e }
        }
        val store = KnowledgeStore(listOf(e("alpha", "p.a"), e("beta", "p.b"), e("gamma", "p.c", body = null)))
        kotlinx.coroutines.runBlocking {
            AgentLoop(FakeModel(reply(call("phone_observe")), reply(call("phone_list_elements")), finish),
                toolDispatcher(PkgScreen(listOf("p.b", "p.c"))), "B", knowledge = store, sink = sink).run("用 alpha 做点事")
        }
        val guides = sink.events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.State>()
            .filter { it.name == ai.xianhuang.agent.core.rules.GuideUse.EVENT }.map { it.detail }
        assertEquals(listOf("opening:app:alpha", "foreground:app:beta"), guides)
    }

    @Test fun neverMoreThanThree() {
        val store = KnowledgeStore((1..5).map { e("app$it", "p.$it") })
        val msgs = run("app1 app2", store, PkgScreen(listOf("p.3", "p.4", "p.5")),
            reply(call("phone_observe")), reply(call("phone_list_elements")), reply(call("phone_observe", """{"x":1}""")), finish)
        assertEquals(3, msgs.refs().size)
    }

    @Test fun stubsAreNotInjected() {
        val store = KnowledgeStore(listOf(e("alpha", "p.a", body = null)))
        val msgs = run("用 alpha", store, PkgScreen(listOf("p.a")), reply(call("phone_observe")), finish)
        assertEquals(0, msgs.refs().size)
    }

    @Test fun taskMatchedEntryNotInjectedAgainOnForeground() {
        val msgs = run("用 alpha", KnowledgeStore(listOf(e("alpha", "p.a"))), PkgScreen(listOf("p.a")), reply(call("phone_observe")), finish)
        assertEquals(1, msgs.refs().size)
    }

    @Test fun taskMatchUsesInstalledAppNames() {
        val store = KnowledgeStore(listOf(e("brand", "p.shop", alias = "某牌")))
        val model = FakeModel(finish)
        kotlinx.coroutines.runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen()), "B", knowledge = store, installedApps = { listOf("p.fun" to "乐园") }).run("打开某牌乐园")
        }
        assertEquals(0, model.requests.last().refs().size)
    }

    @Test fun knowledgeSurvivesCompression() {
        val store = KnowledgeStore(listOf(e("alpha", "p.a")))
        val model = FakeModel(reply(call("phone_observe")), *(1..15).map { reply(call("wait", """{"seconds":${it / 10.0}}""")) }.toTypedArray(), finish, contextTokens = 100)
        kotlinx.coroutines.runBlocking { AgentLoop(model, toolDispatcher(PkgScreen(listOf("p.a"))), "B", knowledge = store).run("随便") }
        val last = model.requests.last()
        assertEquals(1, last.refs().size)
        assertTrue(last.any { m -> m.plainText().startsWith(ContextCompressor.HEADER) })
    }

    @Test fun linksInjectedOnlyWithDeepLinks() {
        val store = KnowledgeStore(listOf(e("alpha", "p.a").copy(links = listOf(Link("扫一扫", "someapp://scan")))))
        fun refs(flags: SpeedFlags): List<String> {
            val model = FakeModel(finish)
            kotlinx.coroutines.runBlocking {
                AgentLoop(model, toolDispatcher(FakeScreen(), deepLinks = flags.deepLinks), "B", knowledge = store, flags = flags).run("用 alpha 扫码")
            }
            return model.requests.last().refs()
        }
        assertTrue(refs(SpeedFlags(deepLinks = true)).single().contains("扫一扫: someapp://scan"))
        assertTrue(refs(SpeedFlags.OFF).single().let { "someapp://" !in it })
    }

    @Test fun injectedLinksBecomeOpenable() {
        val store = KnowledgeStore(listOf(e("alpha", "p.a").copy(links = listOf(Link("扫一扫", "someapp://scan")))))
        val tools = toolDispatcher(FakeScreen(), deepLinks = true)
        val model = FakeModel(reply(call("phone_open_link", """{"uri":"someapp://scan"}""")), reply(call("phone_open_link", """{"uri":"someapp://other"}""")), finish)
        kotlinx.coroutines.runBlocking { AgentLoop(model, tools, "B", knowledge = store, flags = SpeedFlags(deepLinks = true)).run("用 alpha 扫码") }
        val results = model.requests.last().flatMap { it.parts }.filterIsInstance<Part.ToolResult>().map { it.content }
        // 列出的那条交给了端口(假端口不支持),没列出的被拒
        assertTrue(results.toString(), results.any { "\"unsupported\"" in it })
        assertTrue(results.toString(), results.any { "reference notes" in it })
    }

    // 1116 B5 实测:比价时各屏子任务没拿到 App 知识,不知道有搜索直达链接,一步步手动搜
    @Test fun comparisonChildGetsOnlyItsOwnAppKnowledgeAndSearchLink() {
        val tb = e("taobao", "com.taobao.taobao", "淘宝").copy(links = listOf(Link("搜索结果页", "taobao://s.taobao.com/search?q={keyword}", "com.taobao.taobao")))
        val pdd = e("pinduoduo", "com.xunmeng.pinduoduo", "拼多多").copy(links = listOf(Link("搜索结果页", "pinduoduo://com.xunmeng.pinduoduo/search_result.html?search_key={keyword}", "com.xunmeng.pinduoduo")))
        val full = KnowledgeStore(listOf(tb, pdd))
        val child = full.forApp("com.taobao.taobao")!!
        assertEquals(null, full.forApp("com.no.such"))
        // 子任务的目标里写的是包名、问题里同时提到两家:也只给淘宝那一份
        val task = "App: com.taobao.taobao. Task: 淘宝和拼多多的维达纸巾哪家便宜"
        val model = FakeModel(
            reply(call("phone_open_link", """{"uri":"taobao://s.taobao.com/search?q={keyword}","package":"com.taobao.taobao","keyword":"维达纸巾"}""")),
            reply(call("phone_open_link", """{"uri":"pinduoduo://com.xunmeng.pinduoduo/search_result.html?search_key={keyword}","package":"com.xunmeng.pinduoduo","keyword":"维达纸巾"}""")),
            finish)
        kotlinx.coroutines.runBlocking { AgentLoop(model, toolDispatcher(FakeScreen()), "B", knowledge = child).run(task) }
        val refs = model.requests.first().refs()
        assertEquals(refs.toString(), 1, refs.size)
        assertTrue(refs.single(), refs.single().contains("taobao://s.taobao.com/search?q={keyword}"))
        assertTrue("pinduoduo://" !in refs.single())
        val results = model.requests.last().flatMap { it.parts }.filterIsInstance<Part.ToolResult>().map { it.content }
        // 淘宝的搜索链接放行(交给了端口,假端口不支持);拼多多的不在名单里,被拒
        assertTrue(results.toString(), "reference notes" !in results[0])
        assertTrue(results.toString(), "reference notes" in results[1])
    }

    // G5 11-24 vivo s4-dy-1/2/12:提示路书叫用 snssdk1128 搜索直达,随包抖音知识没登记,4 次都 invalid_link 白耗 35 秒
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bundledDouyinSearchLinkIsOpenable() {
        val all = KnowledgeStore(KnowledgeStore.loadBundled())
        val dy = all.forApp("com.ss.android.ugc.aweme")!!
        val uri = "snssdk1128://search?keyword={keyword}"
        assertTrue(dy.toString(), KnowledgeStore.loadBundled().single { "com.ss.android.ugc.aweme" in it.packages }.links
            .any { it.uri == uri && it.packageName == "com.ss.android.ugc.aweme" && it.template })
        val model = FakeModel(
            reply(call("phone_open_link", """{"uri":"$uri","package":"com.ss.android.ugc.aweme","keyword":"武汉探店"}""")),
            finish)
        kotlinx.coroutines.runBlocking { AgentLoop(model, toolDispatcher(FakeScreen()), "B", knowledge = dy).run("App: com.ss.android.ugc.aweme. Task: 抖音上搜武汉探店，点赞最多的那个视频推荐的是哪家店") }
        val results = model.requests.last().flatMap { it.parts }.filterIsInstance<Part.ToolResult>().map { it.content }
        assertTrue(results.toString(), "reference notes" !in results[0] && "invalid_link" !in results[0])
    }

    @Test fun kl2InjectsKnowledgeOnLaunchAppAndRecordsAssistGiven() {
        val sink = object : ai.xianhuang.agent.core.record.RunSink {
            val events = mutableListOf<ai.xianhuang.agent.core.record.RunEvent>()
            override fun event(e: ai.xianhuang.agent.core.record.RunEvent) { events += e }
        }
        val store = KnowledgeStore(listOf(e("bilibili", "tv.danmaku.bili", "B站")))
        val model = FakeModel(
            reply(call("phone_launch_app", """{"package":"tv.danmaku.bili"}""")),
            finish,
        )
        kotlinx.coroutines.runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen()), "B", knowledge = store, sink = sink).run("打开软件看看")
        }
        assertEquals(1, model.requests.last().refs().size)
        assertTrue(model.requests.last().refs().single().contains("正文bilibili"))
        val given = sink.events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.State>()
            .filter { it.name == ai.xianhuang.agent.core.assist.AssistTools.GIVEN }
        assertTrue("assist_given should record foreground knowledge injection: $given",
            given.any { it.detail.startsWith("knowledge bilibili ") && "source=foreground" in it.detail })
    }
}
