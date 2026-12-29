package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.SubActions
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.ScreenEvent
import ai.xianhuang.agent.core.uistate.SystemCommandResult
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneAutomationToolsTest {
    private fun tree() = ScreenSnapshot("p1", "com.example.app", emptyList(), 1080, 2400, windows = listOf(
        UiWindowTree(1, "application", 0, "会话", "com.example.app", true, true, listOf(
            UiTreeNode("List", listOf(0, 100, 999, 900), resourceId = "id/messages", children = listOf(
                UiTreeNode("TextView", listOf(30, 200, 900, 260), ref = "@e2", text = "午餐 350", resourceId = "id/message"),
                UiTreeNode("EditText", listOf(30, 900, 900, 950), ref = "@e3", text = "123456", secret = true),
            )),
        )),
    ))

    @Test fun queryKeepsParentRelationshipAndHidesSecret() {
        val found = PhoneAutomationEngine.find(tree(), PhoneAutomationEngine.Query(text = "午餐"), 20)
        assertEquals(1, found["total"]!!.jsonPrimitive.content.toInt())
        val item = found["matches"]!!.jsonArray.single().jsonObject
        assertEquals("@e2", item["ref"]!!.jsonPrimitive.content)
        assertTrue(item["parents"]!!.jsonArray.isNotEmpty())
        assertEquals(0, PhoneAutomationEngine.find(tree(), PhoneAutomationEngine.Query(text = "123456"), 20)["total"]!!.jsonPrimitive.content.toInt())
    }

    @Test fun queryReturnsClickableAncestorForTextOnlyChild() {
        val screen = ScreenSnapshot("p1", "com.example.app", emptyList(), 1080, 2400, windows = listOf(
            UiWindowTree(1, "application", 0, null, "com.example.app", true, true, listOf(
                UiTreeNode("Row", listOf(0, 100, 999, 200), ref = "@e1", clickable = true, children = listOf(
                    UiTreeNode("TextView", listOf(30, 110, 600, 180), text = "打开群聊"),
                )),
            )),
        ))
        val item = PhoneAutomationEngine.find(screen, PhoneAutomationEngine.Query(text = "打开群聊"), 10)["matches"]!!.jsonArray.single().jsonObject
        assertEquals("@e1", item["actionRef"]!!.jsonPrimitive.content)
    }

    @Test fun queryDoesNotEncodeImageEvenWhenRunRecordsFrames() = runTest {
        var screenshots = 0
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot = tree()
            override suspend fun screenshotPng(): ByteArray? { screenshots++; return byteArrayOf(1) }
        }
        val result = toolDispatcher(screen, recordFrames = true).executeRead(Part.ToolCall("q", "phone_query", """{"text":"午餐"}"""))
        assertEquals("true", result.content["ok"]!!.jsonPrimitive.content)
        assertEquals(0, screenshots)
    }

    @Test fun collectMergesOverlapAndStopsAfterTwoPagesWithoutNewText() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        val pages = listOf(listOf("甲", "乙"), listOf("乙", "丙"), listOf("丙", "丁"), listOf("丙", "丁"), listOf("丙", "丁"))
        var reads = 0
        var scrolls = 0
        dispatcher.ctx.sub = SubActions { call ->
            if (call.name == "phone_scroll") {
                scrolls++
                ToolExecution(buildJsonObject { put("ok", true) })
            } else {
                val names = pages[reads++].mapIndexed { index, name -> buildJsonObject {
                    put("name", name); put("bounds", JsonArray(listOf(0, 100 + index * 100, 999, 190 + index * 100).map(::JsonPrimitive)))
                } }
                ToolExecution(buildJsonObject {
                    put("ok", true); put("currentApp", "com.example.app"); put("snapshotId", "p$reads")
                    put("elements", JsonArray(names))
                })
            }
        }
        val args = Args(PhoneCollect.def, Json.parseToJsonElement("""{"direction":"down","pages":10}""").jsonObject)
        val result = PhoneCollect.execute(args, dispatcher.ctx).content
        assertEquals("no_new_content", result["stoppedBecause"]!!.jsonPrimitive.content)
        assertEquals(5, reads)
        assertEquals(4, scrolls)
        assertTrue(result["text"]!!.jsonPrimitive.content.contains("甲\n乙\n丙\n丁"))
        assertFalse(result["truncated"]!!.jsonPrimitive.content.toBoolean())
    }

    @Test fun collectRefusesWechatBeforeReadingOrScrolling() = runTest {
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun observedAppInstance() = ai.xianhuang.agent.core.uistate.AppInstance("com.tencent.mm", 0)
        }
        val dispatcher = toolDispatcher(screen)
        var calls = 0
        dispatcher.ctx.sub = SubActions { calls++; error("must not collect WeChat") }
        val result = PhoneCollect.execute(Args(PhoneCollect.def,
            Json.parseToJsonElement("""{"direction":"down","pages":10}""").jsonObject), dispatcher.ctx)
        assertEquals("wechat_bulk_not_allowed", result.content["error"]!!.jsonPrimitive.content)
        assertEquals(0, calls)
    }

    @Test fun structuredWechatExtractionAlsoStopsBeforeReading() = runTest {
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun observedAppInstance() = ai.xianhuang.agent.core.uistate.AppInstance("com.tencent.mm", 0)
            override suspend fun snapshot(): ScreenSnapshot = error("must not bulk-read WeChat")
        }
        for (mode in listOf("text", "list", "form")) {
            val dispatcher = toolDispatcher(screen)
            val result = PhoneExtract.execute(Args(PhoneExtract.def,
                Json.parseToJsonElement("""{"mode":"$mode"}""").jsonObject), dispatcher.ctx)
            assertEquals("wechat_bulk_not_allowed", result.content["error"]!!.jsonPrimitive.content)
        }
    }

    @Test fun collectInterleavesOcrOnlyLinesInVisualOrder() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        dispatcher.ctx.sub = SubActions {
            val elements = listOf("第一条" to 100, "第三条" to 300).map { (name, y) -> buildJsonObject {
                put("name", name)
                put("bounds", JsonArray(listOf(100, y, 900, y + 50).map(::JsonPrimitive)))
            } }
            ToolExecution(buildJsonObject {
                put("ok", true); put("currentApp", "com.example.app"); put("snapshotId", "p1")
                put("elements", JsonArray(elements))
                put("visibleText", JsonArray(listOf(buildJsonObject {
                    put("text", "第二条")
                    put("bounds", JsonArray(listOf(100, 200, 900, 250).map(::JsonPrimitive)))
                })))
            })
        }
        val args = Args(PhoneCollect.def, Json.parseToJsonElement("""{"direction":"down","pages":1}""").jsonObject)
        val result = PhoneCollect.execute(args, dispatcher.ctx).content
        assertTrue(result["text"]!!.jsonPrimitive.content.contains("第一条\n第二条\n第三条"))
    }

    @Test fun collectUsesOcrWhenAccessibilityTextIsUnreadable() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        dispatcher.ctx.sub = SubActions {
            ToolExecution(buildJsonObject {
                put("ok", true); put("currentApp", "com.example.app"); put("snapshotId", "p1")
                put("readable", false); put("imageReason", "empty_elements")
                put("elements", JsonArray(emptyList()))
                put("visibleText", JsonArray(listOf(buildJsonObject {
                    put("text", "群聊消息正文")
                    put("bounds", JsonArray(listOf(100, 200, 900, 250).map(::JsonPrimitive)))
                })))
            })
        }
        val args = Args(PhoneCollect.def, Json.parseToJsonElement("""{"direction":"down","pages":1}""").jsonObject)
        val result = PhoneCollect.execute(args, dispatcher.ctx).content
        assertEquals("true", result["ok"]!!.jsonPrimitive.content)
        assertTrue(result["text"]!!.jsonPrimitive.content.contains("群聊消息正文"))
    }

    @Test fun runResolvesTargetsAgainAndStopsOnAmbiguity() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        val calls = mutableListOf<String>()
        dispatcher.ctx.sub = SubActions { call ->
            calls += call.name
            when (call.name) {
                "phone_query" -> {
                    val target = Json.parseToJsonElement(call.argsJson).jsonObject["text"]!!.jsonPrimitive.content
                    ToolExecution(buildJsonObject {
                        put("ok", true); put("snapshotId", "p${calls.size}")
                        put("matches", JsonArray((if (target == "重复") listOf("@e1", "@e2") else listOf("@e1")).map { ref ->
                            buildJsonObject { put("ref", ref); put("name", target); put("clickable", true) }
                        }))
                    })
                }
                "phone_list_elements" -> ToolExecution(buildJsonObject { put("ok", true); put("snapshotId", "p-final") })
                else -> ToolExecution(buildJsonObject { put("ok", true) })
            }
        }
        val json = """{"commands":[{"op":"tap","targetText":"搜索"},{"op":"tap","targetText":"结果"},{"op":"tap","targetText":"重复"}]}"""
        val result = PhoneRun.execute(Args(PhoneRun.def, Json.parseToJsonElement(json).jsonObject), dispatcher.ctx).content
        assertEquals("phone_run_stopped", result["error"]!!.jsonPrimitive.content)
        assertEquals("ambiguous_target", result["reason"]!!.jsonPrimitive.content)
        assertEquals(2, result["completed"]!!.jsonPrimitive.content.toInt())
        assertEquals(2, calls.count { it == "phone_tap" })
        assertEquals(3, calls.count { it == "phone_query" })
    }

    @Test fun runHidesNestedTypedTextInRecord() {
        val redacted = Redactor.args(Verb.PhoneRun, """{"commands":[{"op":"type","text":"秘密"},{"op":"tap","targetText":"发送"}]}""", true)
        assertFalse(redacted.contains("秘密"))
        assertTrue(redacted.contains("发送"))
    }

    @Test fun findScrollsUntilContentContainsTarget() = runTest {
        var page = 0
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot {
                val row = UiTreeNode("TextView", listOf(20, 200, 900, 300), ref = "@e1", text = if (page >= 2) "目标" else "第$page 页")
                val list = UiTreeNode("List", listOf(0, 100, 999, 900), children = listOf(row))
                return tree().copy(windows = listOf(UiWindowTree(1, "application", 0, null, "com.example.app", true, true, listOf(list))))
            }
        }
        val dispatcher = toolDispatcher(screen)
        dispatcher.ctx.sub = SubActions { call ->
            if (call.name == "phone_scroll") page++
            ToolExecution(buildJsonObject { put("ok", true) })
        }
        val args = Args(PhoneFind.def, Json.parseToJsonElement("""{"text":"目标","direction":"down"}""").jsonObject)
        val result = PhoneFind.execute(args, dispatcher.ctx).content
        assertEquals("true", result["found"]!!.jsonPrimitive.content)
        assertEquals("2", result["scrolls"]!!.jsonPrimitive.content)
        assertEquals("@e1", result["matches"]!!.jsonArray.single().jsonObject["ref"]!!.jsonPrimitive.content)
    }

    @Test fun extractGroupsListRowsAndOmitsSecretValue() = runTest {
        val base = tree()
        val root = base.windows.single().nodes.single()
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot = base.copy(windows = base.windows.map {
                it.copy(nodes = listOf(root.copy(scrollable = true, children = root.children.map { child ->
                    if (child.secret) child.copy(editable = true) else child
                })))
            })
        }
        val dispatcher = toolDispatcher(screen)
        val list = PhoneExtract.execute(Args(PhoneExtract.def, Json.parseToJsonElement("""{"mode":"list"}""").jsonObject), dispatcher.ctx).content
        assertEquals("1", list["count"]!!.jsonPrimitive.content)
        assertTrue(list.toString().contains("午餐 350"))
        assertFalse(list.toString().contains("123456"))
        val form = PhoneExtract.execute(Args(PhoneExtract.def, Json.parseToJsonElement("""{"mode":"form"}""").jsonObject), dispatcher.ctx).content
        assertEquals("true", form["items"]!!.jsonArray.single().jsonObject["secret"]!!.jsonPrimitive.content)
        assertFalse(form.toString().contains("123456"))
    }

    @Test fun waitUsesScreenConditionAndCommandUsesSystemPort() = runTest {
        var condition = ""
        var command = ""
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun waitFor(c: String, value: String?, timeoutMs: Long): Boolean {
                condition = "$c:$value:$timeoutMs"; return true
            }
            override suspend fun systemCommand(c: String): SystemCommandResult {
                command = c; return SystemCommandResult(0, "shell")
            }
        }
        val dispatcher = toolDispatcher(screen)
        val wait = PhoneWait.execute(Args(PhoneWait.def, Json.parseToJsonElement("""{"condition":"appear","value":"完成","timeoutMs":8000}""").jsonObject), dispatcher.ctx)
        assertEquals("true", wait.content["met"]!!.jsonPrimitive.content)
        assertEquals("appear:完成:8000", condition)
        val cmd = PhoneCommand.execute(Args(PhoneCommand.def, Json.parseToJsonElement("""{"command":"pm list packages"}""").jsonObject), dispatcher.ctx)
        assertEquals("pm list packages", command)
        assertTrue(cmd.content["output"]!!.jsonPrimitive.content.contains("shell"))
        assertFalse(Redactor.args(Verb.PhoneCommand, """{"command":"echo private"}""", false).contains("private"))
    }

    @Test fun gestureConvertsTwoFingerPathsToPixels() = runTest {
        var paths: List<List<Pair<Int, Int>>> = emptyList()
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot = tree()
            override suspend fun gesture(p: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult {
                paths = p; return ActionResult.Ok(changed = true)
            }
        }
        val dispatcher = toolDispatcher(screen)
        val args = Args(PhoneGesture.def, Json.parseToJsonElement("""{"paths":[[[400,500],[200,500]],[[600,500],[800,500]]]}""").jsonObject)
        val result = PhoneGesture.execute(args, dispatcher.ctx)
        assertEquals("true", result.content["ok"]!!.jsonPrimitive.content)
        assertEquals(2, paths.size)
        assertTrue(paths[0][0].first < paths[1][0].first)
    }

    /**
     * 0.7.3.8 二轮回归 N11:paths 写成一串点(少了一层)时只有一种读法——一个手指的一条路径(每项都是 [x,y],不可能是两条路径),
     * 照这样画;别的写错的照旧报参数错。
     */
    @Test fun gestureTakesAFlatListOfPointsAsOneFinger() = runTest {
        var paths: List<List<Pair<Int, Int>>> = emptyList()
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot = tree()
            override suspend fun gesture(p: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult {
                paths = p; return ActionResult.Ok(changed = true)
            }
        }
        val dispatcher = toolDispatcher(screen)
        fun args(paths: String) = Args(PhoneGesture.def, Json.parseToJsonElement("""{"paths":$paths}""").jsonObject)
        val r = PhoneGesture.execute(args("[[250,500],[340,620],[740,300]]"), dispatcher.ctx)
        assertEquals("true", r.content["ok"]!!.jsonPrimitive.content)
        assertEquals(1, paths.size)
        assertEquals(3, paths[0].size)
        // 两个点也是一条路径(从一点划到另一点),不是两条各一点的路径
        PhoneGesture.execute(args("[[100,500],[900,500]]"), dispatcher.ctx)
        assertEquals(listOf(2), paths.map { it.size })
        // 该报错的照报:点不是两个数、深浅混着写、只有一个点、空的
        for (bad in listOf("[[1,2,3],[4,5,6]]", "[[[1,2],[3,4]],[5,6]]", "[[1,2]]", "[]", "[[\"a\",2],[3,4]]")) {
            val e = runCatching { PhoneGesture.execute(args(bad), dispatcher.ctx) }.exceptionOrNull()
            assertTrue(bad, e is ai.xianhuang.agent.core.tool.ArgError)
        }
    }

    @Test fun eventWatchReturnsSeveralNotificationsFromOneSubscription() = runTest {
        var requested = ""
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun watchEvents(kind: String, packageName: String?, durationMs: Long, maxEvents: Int): List<ScreenEvent> {
                requested = "$kind:$packageName:$durationMs:$maxEvents"
                return listOf(ScreenEvent("notification", "com.example.app", "第一条"), ScreenEvent("notification", "com.example.app", "第二条"))
            }
        }
        val dispatcher = toolDispatcher(screen)
        val args = Args(PhoneEventTool.def, Json.parseToJsonElement("""{"kind":"notification","mode":"watch","packageName":"com.example.app","timeoutMs":9000,"maxEvents":5}""").jsonObject)
        val result = PhoneEventTool.execute(args, dispatcher.ctx).content
        assertEquals("notification:com.example.app:9000:5", requested)
        assertEquals("2", result["count"]!!.jsonPrimitive.content)
        assertTrue(result.toString().contains("第二条"))
    }

    @Test fun collectRetriesAccessibilityScrollAtContentCenter() = runTest {
        val dispatcher = toolDispatcher(FakeScreen())
        val pages = listOf(listOf("甲", "乙"), listOf("乙", "丙"))
        var reads = 0
        val scrollCalls = mutableListOf<JsonObject>()
        dispatcher.ctx.sub = SubActions { call ->
            if (call.name == "phone_scroll") {
                val args = Json.parseToJsonElement(call.argsJson).jsonObject
                scrollCalls += args
                if ("x" in args) ToolExecution(buildJsonObject { put("ok", true) })
                else ToolExecution(buildJsonObject {
                    put("ok", false); put("error", "action_failed"); put("recoverable", true)
                })
            } else {
                val names = pages[reads++].mapIndexed { index, name -> buildJsonObject {
                    put("name", name)
                    put("center", buildJsonObject { put("x", 500); put("y", 145 + index * 100) })
                    put("size", JsonArray(listOf(999, 90).map(::JsonPrimitive)))
                } }
                ToolExecution(buildJsonObject {
                    put("ok", true); put("currentApp", "com.example.app"); put("snapshotId", "p$reads")
                    put("elements", JsonArray(names))
                })
            }
        }
        val args = Args(PhoneCollect.def, Json.parseToJsonElement(
            """{"direction":"down","pages":2,"fromY":100,"toY":900}"""
        ).jsonObject)
        val result = PhoneCollect.execute(args, dispatcher.ctx).content

        assertEquals("true", result["ok"]!!.jsonPrimitive.content)
        assertEquals("page_limit", result["stoppedBecause"]!!.jsonPrimitive.content)
        assertEquals(2, result["pagesInspected"]!!.jsonPrimitive.content.toInt())
        assertEquals(1, result["scrolls"]!!.jsonPrimitive.content.toInt())
        assertTrue(result["text"]!!.jsonPrimitive.content.contains("甲\n乙\n丙"))
        assertEquals(2, scrollCalls.size)
        assertFalse("x" in scrollCalls.first())
        assertEquals(500, scrollCalls.last()["x"]!!.jsonPrimitive.content.toInt())
        assertEquals(500, scrollCalls.last()["y"]!!.jsonPrimitive.content.toInt())
    }
}
