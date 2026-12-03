package ai.xianhuang.agent.settings

import ai.xianhuang.agent.account.HuangerError
import ai.xianhuang.agent.core.screentrace.ScreenTraceStore
import ai.xianhuang.agent.core.screentrace.TraceScrub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 屏图原料上传的发送逻辑(0.7.2.2,契约-下发与上报.md 第 8 节):服务端没打开、不是 Wi-Fi 时一个请求都不发、连本机文件都不读;
 * 打开后先问缺哪些、只传缺的,问过传过的不重来;传之前按最严一档再去一遍隐私,编号按那份正文重算;一次任务结束最多 4 个请求;
 * 后端说不记、额度用完当天不再传,没有这个接口就停到下次收到开关。包名、运行编号是为测试编的。
 */
class ScreenTraceUploaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val pkg = "com.example.shop"

    /** 一屏的界面树:[n] 个按钮,第一个按钮上的字是 [word]。 */
    private fun tree(seed: Int, word: String = "搜索", n: Int = 1) = """{"package":"$pkg","width":1080,"height":2400,"elements":[""" +
        (0 until n).joinToString(",") { i -> """{"ref":"@e$i","role":"Button","bounds":[0,${seed + i},100,${seed + i + 40}],"clickable":true,"name":"${if (i == 0) word else ""}"}""" } +
        """],"windows":[]}"""

    private inner class Rig(var on: Boolean = true, var wifi: Boolean = true, maxLog: Long = 2L * 1024 * 1024) {
        val dir: File = tmp.newFolder()
        val state = File(tmp.newFolder(), ScreenTraceUploader.STATE_FILE)
        val store = ScreenTraceStore(dir, maxLogBytes = maxLog)
        var storeAsked = 0
        var day = "2026-11-22"
        val posted = mutableListOf<Pair<String, JsonObject>>()
        /** 后端缺哪些:null = 问到的全缺。 */
        var missing: ((List<String>) -> List<String>)? = null
        var reply: (String, JsonObject) -> JsonObject? = { path, body ->
            if (path.endsWith("/have")) {
                val ids = body["ids"]!!.jsonArray.map { it.jsonPrimitive.content }
                buildJsonObject { put("recorded", true); put("missing", JsonArray((missing?.invoke(ids) ?: ids).map(::JsonPrimitive))) }
            } else buildJsonObject {
                put("recorded", true); put("stored", body["items"]!!.jsonArray.size); put("fresh", body["items"]!!.jsonArray.size)
                put("edges", body["edges"]!!.jsonArray.size); put("rejected", JsonArray(emptyList()))
            }
        }
        fun uploader() = ScreenTraceUploader(
            CoroutineScope(Dispatchers.Unconfined), enabled = { on }, unmetered = { wifi }, store = { storeAsked++; store }, stateFile = state,
            brand = { "vivo" }, model = { "V2357A" }, sdk = { 34 },
            post = { path, body -> posted += path to body; reply(path, body) }, today = { day },
        )
        val uploader = uploader()

        /** 存一份骨架并登记一次读屏;[strict] 为 false 时落盘的是默认档(留着按钮上的字)。 */
        fun screen(n: Int, run: String = "run-a", raw: String = tree(n), strict: Boolean = true, flags: List<String> = emptyList()): String {
            val kept = TraceScrub(controlTexts = !strict).scrub(Json.parseToJsonElement(raw).jsonObject) as TraceScrub.Result.Kept
            val id = store.put(pkg, "8.1.0", "vivo", 34, kept.tree.toString())!!
            store.meta(buildJsonObject {
                put("id", id); put("package", pkg); put("versionName", "8.1.0"); put("versionCode", 810L)
                put("brand", "vivo"); put("sdk", 34); put("run", run); put("seq", n); put("atMs", 1000L * n)
                flags.forEach { put(it, true) }
            })
            return id
        }

        /** 一行动作;[x] 落在 args 里(后端认的键),测试用它认行。 */
        fun act(from: Int, to: Int?, run: String = "run-a", x: Int = from) = store.edge(buildJsonObject {
            put("kind", "act"); put("run", run); put("step", x); put("tool", "phone_tap"); put("source", "model"); put("call", "c$x")
            put("fromSeq", from); to?.let { put("toSeq", it) }; put("afterSeq", from); put("changed", true)
            put("args", buildJsonObject { put("x", x); put("ref", "@e1") })
        })

        fun paths() = posted.map { it.first.substringAfterLast('/') }
        fun batches() = posted.filter { it.first.endsWith("/batch") }.map { it.second }
        fun asked() = posted.filter { it.first.endsWith("/have") }.flatMap { p -> p.second["ids"]!!.jsonArray.map { it.jsonPrimitive.content } }
        fun send() = runBlocking { uploader.send() }
        fun xs() = batches().flatMap { it.edges() }.map { it["args"]!!.jsonObject["x"]!!.jsonPrimitive.int }
    }

    private fun JsonObject.items() = this["items"]!!.jsonArray.map { it.jsonObject }
    private fun JsonObject.edges() = this["edges"]!!.jsonArray.map { it.jsonObject }
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content

    @Test fun switchOffSendsNothingAndDoesNotEvenReadTheStore() {
        val r = Rig(on = false)
        r.screen(1); r.act(1, null)
        repeat(5) { assertFalse(r.uploader.taskEnded()) }
        assertEquals(0, r.send())
        assertTrue("关着时一个请求都不发", r.posted.isEmpty())
        assertEquals("关着时不读本机的库", 0, r.storeAsked)
        assertFalse("也不写记号文件", r.state.exists())
    }

    @Test fun meteredNetworkSendsNothing() {
        val r = Rig(wifi = false)
        r.screen(1); r.act(1, null)
        assertFalse(r.uploader.taskEnded())
        assertEquals(0, r.send())
        assertTrue("不是 Wi-Fi 一个请求都不发", r.posted.isEmpty())
        assertEquals(0, r.storeAsked)
        // 连上 Wi-Fi 之后的那次任务结束才传
        r.wifi = true
        assertTrue(r.uploader.taskEnded())
        assertEquals(listOf("have", "batch"), r.paths())
    }

    @Test fun asksFirstThenUploadsOnlyWhatTheServerLacks() {
        val r = Rig()
        val a = r.screen(1); val b = r.screen(2); val c = r.screen(3, flags = listOf("personalPage", "forbiddenPage"))
        r.missing = { ids -> ids.filter { it != b } }
        assertTrue(r.uploader.taskEnded())
        assertEquals(listOf("have", "batch"), r.paths())
        assertEquals(setOf("ids"), r.posted[0].second.keys)
        assertEquals(setOf(a, b, c), r.asked().toSet())
        val batch = r.batches().single()
        assertEquals("vivo", batch.str("brand")); assertEquals("V2357A", batch.str("model")); assertEquals("34", batch.str("sdk"))
        assertEquals(setOf("brand", "model", "sdk", "items", "edges"), batch.keys)
        assertEquals(setOf(a, c), batch.items().map { it.str("id") }.toSet())
        for (it in batch.items()) {
            assertTrue(it.keys.toString(), (it.keys - setOf("id", "package", "versionName", "versionCode", "body", "personalPage", "forbiddenPage")).isEmpty())
            assertEquals(pkg, it.str("package")); assertEquals("8.1.0", it.str("versionName")); assertEquals("810", it.str("versionCode"))
            assertTrue("正文是字符串原文,不是嵌套对象", it["body"]!!.jsonPrimitive.isString)
            assertEquals("本机落盘的已经是最严一档:原样传", File(r.dir, it.str("id") + ".json").readText(), it.str("body"))
            assertEquals("编号最后一段是这段原文的摘要", ScreenTraceStore.sha12(it.str("body")!!), it.str("id")!!.substringAfterLast('/'))
        }
        // 本机登记里有的页面记号带上,没有的不写
        val plain = batch.items().first { it.str("id") == a }; val marked = batch.items().first { it.str("id") == c }
        assertNull(plain["personalPage"]); assertNull(plain["forbiddenPage"])
        assertEquals("true", marked.str("personalPage")); assertEquals("true", marked.str("forbiddenPage"))
    }

    @Test fun defaultTierSkeletonIsScrubbedAgainAndReNumberedBeforeUpload() {
        val r = Rig()
        // 默认档落盘:按钮上的「悦享会员」不在内置界面词里,但会留下
        val local = r.screen(1, raw = tree(1, word = "悦享会员"), strict = false)
        val other = r.screen(2)
        assertTrue("悦享会员" in File(r.dir, "$local.json").readText())
        r.act(1, 2)
        assertEquals(2, r.send())
        val item = r.batches().single().items().first { it.str("id") != other }
        val sent = item.str("body")!!
        assertFalse("上传的正文里没有词表外的字", "悦享会员" in sent)
        // 上传的正文里的字只有空串、遮盖符和内置界面词
        val names = Json.parseToJsonElement(sent).jsonObject["elements"]!!.jsonArray.map { it.jsonObject.str("name")!! }
        assertTrue(names.toString(), names.all { it.isEmpty() || it == TraceScrub.MASK || it in TraceScrub.LEXICON })
        // 编号:前四段和本机一样,最后一段按上传的正文重算
        val up = item.str("id")!!
        assertNotEquals(local, up)
        assertEquals(local.substringBeforeLast('/'), up.substringBeforeLast('/'))
        assertEquals(ScreenTraceStore.sha12(sent), up.substringAfterLast('/'))
        assertTrue("问后端用的也是上传编号", up in r.asked() && local !in r.asked())
        // 边里用的也是上传编号;本机落盘的那份不变;记号文件里记着本机编号对上传编号
        assertEquals(up, r.batches().single().edges().single().str("from"))
        assertTrue("悦享会员" in File(r.dir, "$local.json").readText())
        val state = Json.parseToJsonElement(r.state.readText()).jsonObject["sent"]!!.jsonObject
        assertEquals(up, state.str(local))
        assertEquals("编号一样的记成空串", "", state.str(other))
        r.posted.clear()
        assertEquals(0, r.send())
    }

    @Test fun whatWasUploadedIsNotUploadedOrAskedAgain() {
        val r = Rig()
        r.screen(1); r.screen(2); r.act(1, 2)
        assertEquals(2, r.send())
        r.posted.clear()
        // 没有新东西:一个请求都不发
        assertEquals(0, r.send())
        assertTrue(r.posted.isEmpty())
        // 重启(新建一个上传器,记号文件还在)也一样
        assertEquals(0, runBlocking { r.uploader().send() })
        // 又见到一屏新的:只问、只传这一屏;再见到老的那一屏不算新
        r.screen(1); val d = r.screen(4)
        assertEquals(2, r.send())
        assertEquals(listOf(d), r.asked())
        assertEquals(listOf(d), r.batches().single().items().map { it.str("id") })
        assertTrue(r.batches().single().edges().isEmpty())
    }

    @Test fun recordedFalseStopsForTheRestOfTheDay() {
        val r = Rig()
        r.screen(1)
        val normal = r.reply
        r.reply = { path, body -> if (path.endsWith("/batch")) buildJsonObject { put("recorded", false) } else normal(path, body) }
        assertTrue(r.uploader.taskEnded())
        assertEquals(listOf("have", "batch"), r.paths())
        r.reply = normal
        r.screen(2)
        // 当天不再传:再收到开关、重启都一样
        r.uploader.resume()
        repeat(3) { assertFalse(r.uploader.taskEnded()) }
        assertEquals(0, r.send())
        assertEquals(0, runBlocking { r.uploader().send() })
        assertEquals(2, r.posted.size)
        // 第二天接着传;没记上的那一份还会再传
        r.day = "2026-11-23"
        assertTrue(r.uploader.taskEnded())
        assertEquals(2, r.batches().last().items().size)
    }

    @Test fun recordedFalseOnTheFirstQuestionStopsBeforeAnyUpload() {
        val r = Rig()
        r.screen(1); r.act(1, null)
        r.reply = { _, _ -> buildJsonObject { put("recorded", false); put("missing", JsonArray(emptyList())) } }
        assertEquals(1, r.send())
        assertEquals(listOf("have"), r.paths())
        assertFalse(r.uploader.taskEnded())
    }

    @Test fun rejectedForQuotaIsRetriedTomorrowAndOtherRejectsNeverAgain() {
        val r = Rig()
        val a = r.screen(1); val b = r.screen(2); val c = r.screen(3)
        val normal = r.reply
        r.reply = { path, body ->
            if (path.endsWith("/have")) normal(path, body) else buildJsonObject {
                put("recorded", true); put("stored", 1); put("fresh", 1); put("edges", 0)
                put("rejected", JsonArray(listOf(
                    buildJsonObject { put("id", b); put("reason", "limit") }, buildJsonObject { put("id", c); put("reason", "text") })))
            }
        }
        assertEquals(2, r.send())
        assertFalse("今天的额度用完:当天不再传", r.uploader.taskEnded())
        r.reply = normal
        r.posted.clear()
        r.day = "2026-11-23"
        assertEquals(2, r.send())
        assertEquals("只有因额度退回的那一份再问再传;收下的、因内容退回的都不再来", listOf(b), r.asked())
        assertEquals(listOf(b), r.batches().single().items().map { it.str("id") })
        assertTrue(a !in r.asked() && c !in r.asked())
    }

    @Test fun missingEndpointStopsAndOtherFailuresAreSilent() {
        val r = Rig()
        r.screen(1)
        r.reply = { _, _ -> throw HuangerError(404, "not found") }
        assertEquals(1, r.send())
        assertFalse("没有这个接口:停", r.uploader.taskEnded())
        r.uploader.resume()
        // 断网、限流:静默,这一轮到此为止,下次任务结束照常再试
        r.reply = { _, _ -> throw java.io.IOException("offline") }
        assertEquals(1, r.send())
        r.reply = { _, _ -> throw HuangerError(429, "slow down") }
        assertEquals(1, r.send())
        assertTrue(r.uploader.taskEnded())
        assertFalse("没传成的不记成传过", r.state.exists())
    }

    @Test fun notSignedInSendsNothingAndRemembersNothing() {
        val r = Rig()
        r.screen(1)
        r.reply = { _, _ -> null }
        assertEquals(0, r.send())
        assertFalse(r.state.exists())
    }

    @Test fun atMostFourRequestsPerTaskAndTheRestWaitsForTheNextOne() {
        val r = Rig()
        repeat(230) { r.screen(it + 1) }
        assertEquals(4, r.send())
        assertEquals(listOf("have", "batch", "batch", "batch"), r.paths())
        assertEquals(ScreenTraceUploader.MAX_HAVE, r.asked().size)
        assertTrue(r.batches().all { it.items().size == ScreenTraceUploader.MAX_ITEMS })
        val first = r.batches().flatMap { b -> b.items().map { it.str("id") } }
        assertEquals(150, first.toSet().size)
        // 下一次任务结束接着传剩下的,不重复
        r.posted.clear()
        assertEquals(3, r.send())
        val second = r.batches().flatMap { b -> b.items().map { it.str("id") } }
        assertEquals(80, second.toSet().size)
        assertTrue(first.intersect(second.toSet()).isEmpty())
        r.posted.clear()
        assertEquals(0, r.send())
    }

    @Test fun oversizedSkeletonIsNeverUploadedOrAsked() {
        val r = Rig()
        val big = r.screen(1, raw = tree(1, n = 1200))
        assertTrue(File(r.dir, "$big.json").length() > ScreenTraceUploader.MAX_ITEM_BYTES)
        val ok = r.screen(2)
        assertEquals(2, r.send())
        assertEquals(listOf(ok), r.asked())
        assertEquals(listOf(ok), r.batches().single().items().map { it.str("id") })
        // 太大的那份以后也不再看
        r.posted.clear()
        assertEquals(0, r.send())
    }

    @Test fun batchStaysUnderTheSizeLimit() {
        val r = Rig()
        repeat(30) { r.screen(it + 1, raw = tree(it * 2000, n = 700)) }
        r.send()
        assertTrue(r.batches().size >= 2)
        for (b in r.batches()) {
            assertTrue("请求体(转义后)不超过 1 MB", b.toString().toByteArray().size <= 1024 * 1024)
            for (it in b.items()) assertTrue(it.str("body")!!.toByteArray().size <= ScreenTraceUploader.MAX_ITEM_BYTES)
        }
        assertEquals(30, (r.batches() + run { r.posted.clear(); r.send(); r.batches() }).flatMap { it.items() }.map { it.str("id") }.toSet().size)
    }

    @Test fun edgesCarrySkeletonIdsAndOnlyTheKeysTheServerTakes() {
        val r = Rig()
        val a = r.screen(1, run = "run-secret-1"); val b = r.screen(2, run = "run-secret-1"); val c = r.screen(3, run = "run-secret-1")
        r.act(1, 2, run = "run-secret-1")
        // 动作期间没读屏:动作后的那一屏是之后读到的下一屏
        r.store.edge(buildJsonObject {
            put("kind", "act"); put("run", "run-secret-1"); put("step", 7); put("tool", "phone_tap"); put("source", "flow")
            put("fromSeq", 2); put("afterSeq", 2); put("changed", true)
        })
        // 点的是哪个控件:自己没有前后屏,按同一个动作的 act 行补上
        r.store.edge(buildJsonObject {
            put("kind", "target"); put("run", "run-secret-1"); put("step", 7); put("tool", "phone_tap"); put("effective", true)
            put("role", "Button"); put("id", "btn_search"); put("page", "shop.home"); put("toPage", "shop.result")
        })
        // 前后屏都对不上骨架的(别的运行、登记已经丢了):不传
        r.act(1, 2, run = "run-gone")
        r.store.edge(buildJsonObject { put("kind", "target"); put("run", "run-gone"); put("step", 9); put("tool", "phone_tap"); put("role", "Button") })
        // 打开 App 的动作没有动作前那一屏,照传
        r.store.edge(buildJsonObject {
            put("kind", "act"); put("run", "run-secret-1"); put("step", 8); put("tool", "phone_launch_app"); put("source", "model")
            put("afterSeq", 3); put("launch", pkg)
        })
        assertEquals(2, r.send())
        val edges = r.batches().single().edges()
        assertEquals(4, edges.size)
        assertEquals(a, edges[0].str("from")); assertEquals(b, edges[0].str("to"))
        assertEquals(b, edges[1].str("from")); assertEquals(c, edges[1].str("to"))
        assertEquals("target", edges[2].str("kind")); assertEquals("btn_search", edges[2].str("id"))
        assertEquals(b, edges[2].str("from")); assertEquals(c, edges[2].str("to"))
        assertEquals(pkg, edges[3].str("launch")); assertNull(edges[3]["from"])
        val allowed = setOf("kind", "from", "to", "tool", "changed", "effective", "launch", "args", "role", "id", "bounds", "ordinal", "unique", "page", "control", "toPage")
        for (e in edges) assertTrue(e.keys.toString(), allowed.containsAll(e.keys))
        assertFalse("运行编号不出本机", "run-secret" in r.posted.toString())
    }

    /** 早先落盘的动作日志,args 里 ref / direction / key 还没把过关:离开本机前再核一遍,不合的只去掉这一个键。 */
    @Test fun oldEdgeArgsLoseWordsThatAreNotIdentifiersBeforeLeaving() {
        val r = Rig()
        r.screen(1); r.screen(2)
        fun old(step: Int, tool: String, args: JsonObject) = r.store.edge(buildJsonObject {
            put("kind", "act"); put("run", "run-a"); put("step", step); put("tool", tool); put("source", "model"); put("call", "c$step")
            put("fromSeq", 1); put("toSeq", 2); put("afterSeq", 1); put("changed", true); put("args", args)
        })
        old(1, "phone_tap", buildJsonObject { put("x", 1); put("ref", "立即支付按钮") })
        old(2, "phone_tap", buildJsonObject { put("x", 2); put("ref", "@e13800001234") })
        old(3, "phone_scroll", buildJsonObject { put("x", 3); put("direction", "向下"); put("amount", 3) })
        old(4, "phone_press_key", buildJsonObject { put("x", 4); put("key", "enter now"); put("long", true) })
        old(5, "phone_tap", buildJsonObject { put("x", 5); put("ref", "@e12") })
        old(6, "phone_scroll", buildJsonObject { put("x", 6); put("direction", "down") })
        old(7, "phone_press_key", buildJsonObject { put("x", 7); put("key", "enter") })
        r.send()
        val args = r.batches().single().edges().map { it["args"]!!.jsonObject }
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7), r.xs())
        assertEquals(listOf(setOf("x"), setOf("x"), setOf("x", "amount"), setOf("x", "long"), setOf("x", "ref"), setOf("x", "direction"), setOf("x", "key")), args.map { it.keys })
        assertEquals("@e12", args[4].str("ref")); assertEquals("down", args[5].str("direction")); assertEquals("enter", args[6].str("key"))
        val sent = r.posted.toString()
        for (s in listOf("立即支付", "13800001234", "向下", "enter now")) assertFalse("带出了: $s", s in sent)
    }

    @Test fun edgesAreSentIncrementallyAndAtMostTwoHundredAPacket() {
        val r = Rig()
        r.screen(1); r.screen(2); val c = r.screen(3)
        r.act(1, 2)
        assertEquals(2, r.send())
        assertEquals(listOf(1), r.xs())
        r.posted.clear()
        r.act(2, 3)
        // 没有新骨架:不问,只发一包新增的那一行
        assertEquals(1, r.send())
        assertEquals(listOf("batch"), r.paths())
        val b = r.batches().single()
        assertTrue(b.items().isEmpty())
        assertEquals(c, b.edges().single().str("to"))
        r.posted.clear()
        assertEquals(0, r.send())
        // 攒了很多行:一包最多 200 行,一次任务结束最多 4 包,剩下的下次接着传,不重不漏
        repeat(900) { r.act(1, 2, x = 1000 + it) }
        assertEquals(4, r.send())
        assertTrue(r.batches().all { it.edges().size == ScreenTraceUploader.MAX_EDGES })
        assertEquals(1, r.send())
        assertEquals((1000 until 1900).toList(), r.xs())
    }

    @Test fun edgeLogCutInHalfResumesAfterTheLastLineSent() {
        // 日志超量丢掉前一半、之后又长回来(比上次还长):光看长度认不出来,靠记着的最后一行接上,不漏、不重、不从半行读起
        val r = Rig(maxLog = 4096)
        r.screen(1); r.screen(2)
        repeat(20) { r.act(1, 2, x = it) }
        r.send()
        assertEquals((0 until 20).toList(), r.xs())
        r.posted.clear()
        var n = 20
        val before = File(r.dir, ScreenTraceStore.EDGES).readLines().size
        while (File(r.dir, ScreenTraceStore.EDGES).readLines().size >= before) r.act(1, 2, x = n++)
        repeat(5) { r.act(1, 2, x = n++) }
        val kept = File(r.dir, ScreenTraceStore.EDGES).readLines()
        assertTrue("上次传到的那一行还在", kept.any { "\"c19\"" in it })
        assertTrue("前一半已经丢了", kept.none { "\"c0\"" in it })
        r.send()
        assertEquals((20 until n).toList(), r.xs())
        r.posted.clear()
        assertEquals(0, r.send())
    }

    @Test fun edgeLogWhoseSentPartWasDroppedStartsOverWithoutLosingNewLines() {
        val r = Rig(maxLog = 4096)
        r.screen(1); r.screen(2)
        repeat(10) { r.act(1, 2, x = it) }
        r.send()
        assertEquals(10, r.xs().size)
        r.posted.clear()
        // 上次传到的那一行也被丢掉了:从头来,现在日志里有的一行不漏
        repeat(60) { r.act(1, 2, x = 100 + it) }
        val kept = File(r.dir, ScreenTraceStore.EDGES).readLines()
        assertTrue(kept.size < 60 && kept.none { "\"c9\"" in it })
        r.send()
        assertEquals(kept.size, r.xs().size)
        assertEquals(159, r.xs().last())
        r.posted.clear()
        assertEquals(0, r.send())
    }
}
