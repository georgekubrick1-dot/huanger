package ai.xianhuang.agent.record

import ai.xianhuang.agent.core.agent.Conversation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 同一账号多台手机(0.6.14 补测 C 组「问题 3」):别的设备拉下来的对话和运行记录不能在本机显示成进行中、
 * 不能被当成本机在跑的任务、不能触发本机执行。
 */
class RemoteRunsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun turn(s: String, i: Int = 0) = Json.parseToJsonElement(s).jsonArray[i].jsonObject
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content

    @Test fun aTurnStillRunningOnTheOtherPhoneLandsAsElsewhereWithoutRunKey() {
        val remote = """[{"userText":"查天气","outcome":"晴","status":"succeeded","runId":"20261111-200000-aaaaaa","runKey":"k0"},
            {"userText":"看电池","outcome":"${RecordArchiveReader.LIVE_OUTCOME}","status":"interrupted","runId":"20261111-202700-bbbbbb","runKey":"k1","liveOn":"HONOR X60 GT"}]"""
        val out = RecordArchiveReader.localize(remote, "Xiaomi Redmi 13C")
        val done = turn(out, 0)
        assertEquals("succeeded", done.str("status"))
        assertEquals("已结束的轮原样", "k0", done.str("runKey"))
        val live = turn(out, 1)
        assertEquals(Conversation.ELSEWHERE, live.str("status"))
        assertEquals("按那一轮自己记的设备", "HONOR X60 GT", live.str("elsewhere"))
        assertNull("不带运行账本编号:本机的善后、收尾认不成自己的", live["runKey"])
        assertNull(live["liveOn"])
        assertEquals("20261111-202700-bbbbbb", live.str("runId"))
    }

    @Test fun oldArchivesAndRunningPlaceholdersUseTheManifestDevice() {
        val old = """[{"userText":"录路书","outcome":"${RecordArchiveReader.LIVE_OUTCOME}","status":"interrupted","runKey":"k"}]"""
        assertEquals("Xiaomi Redmi 13C", turn(RecordArchiveReader.localize(old, "Xiaomi Redmi 13C")).str("elsewhere"))
        val running = """[{"userText":"取快递","outcome":"","status":"running","runKey":"k"}]"""
        val t = turn(RecordArchiveReader.localize(running, null))
        assertEquals(Conversation.ELSEWHERE, t.str("status"))
        assertEquals("不知道是哪台", "", t.str("elsewhere"))
        // 本机自己中断的(不是原设备在跑的那句)照旧是中断
        val mine = """[{"userText":"x","outcome":"任务中断了","status":"interrupted"}]"""
        assertEquals("interrupted", turn(RecordArchiveReader.localize(mine, "A")).str("status"))
    }

    @Test fun manifestDeviceIsRead() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("manifest.json")); z.write("""{"schema":1,"conversationId":"c1","title":"t","device":"HONOR X60 GT"}""".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("conversation.json")); z.write("""[{"userText":"a","outcome":"b","status":"succeeded"}]""".toByteArray()); z.closeEntry()
        }
        assertEquals("HONOR X60 GT", RecordArchiveReader.read(out.toByteArray().inputStream()).device)
    }

    @Test fun pulledRunsAreMarkedAndOwnRunsAreNeverTouched() {
        val files = tmp.newFolder()
        // 本机自己的运行
        val mine = java.io.File(files, "runs/20261111-200000-mine00").apply { mkdirs() }
        java.io.File(mine, "events.jsonl").writeText("local")
        assertFalse(RemoteRuns.write(files, "runs/20261111-200000-mine00/events.jsonl", "remote".toByteArray(), "B"))
        assertEquals("local", java.io.File(mine, "events.jsonl").readText())
        assertNull(RemoteRuns.origin(files, "20261111-200000-mine00"))

        // 别的设备的:只有 task_started 时拉下来,标上来源
        val id = "20261111-202700-other0"
        assertTrue(RemoteRuns.write(files, "runs/$id/events.jsonl", "started".toByteArray(), "HONOR X60 GT"))
        assertEquals("HONOR X60 GT", RemoteRuns.origin(files, id))
        // 原设备同步上来最终状态:换成新的
        assertTrue(RemoteRuns.write(files, "runs/$id/events.jsonl", "started\nended".toByteArray(), "HONOR X60 GT"))
        assertEquals("started\nended", java.io.File(files, "runs/$id/events.jsonl").readText())
        assertFalse("没变不写", RemoteRuns.write(files, "runs/$id/events.jsonl", "started\nended".toByteArray(), "HONOR X60 GT"))
        assertFalse("不是 runs/ 下的不归这里", RemoteRuns.write(files, "native-traces/$id/root.pb", "x".toByteArray(), "A"))
        // 0.7.3.10:大对话拉取时内容在临时文件里,规则一样(没变不写、变了换、本机自己的不动)
        val source = tmp.newFile().also { it.writeText("started\nended") }
        assertFalse("没变不写", RemoteRuns.write(files, "runs/$id/events.jsonl", source, "HONOR X60 GT"))
        source.writeText("started\nended\nmore")
        assertTrue(RemoteRuns.write(files, "runs/$id/events.jsonl", source, "HONOR X60 GT"))
        assertEquals("started\nended\nmore", java.io.File(files, "runs/$id/events.jsonl").readText())
        assertTrue(RemoteRuns.write(files, "runs/$id/screens/1.jpg", source, "HONOR X60 GT"))
        assertTrue(source.exists())
        assertFalse(RemoteRuns.write(files, "runs/20261111-200000-mine00/events.jsonl", source, "B"))
        assertFalse(RemoteRuns.write(files, "native-traces/$id/root.pb", source, "A"))
        assertNull(RemoteRuns.origin(files, "../etc"))
    }

    /** 落到本机后:不在「进行中」的轮里、对话列表标着设备,界面是「在另一台设备上」,不是进行中。 */
    @Test fun storedElsewhereTurnIsNotRunningAndShowsTheDevice() {
        val store = ai.xianhuang.agent.chat.ConversationStore(tmp.newFolder())
        val remote = """[{"userText":"看电池","outcome":"${RecordArchiveReader.LIVE_OUTCOME}","status":"interrupted","runKey":"k1","liveOn":"HONOR X60 GT"}]"""
        assertTrue(store.importRaw("c1", RecordArchiveReader.localize(remote, null), "电池", 1L))
        val t = store.turns("c1").single()
        assertFalse(t.running)
        assertEquals("HONOR X60 GT", t.elsewhere)
        assertNull(t.runKey)
        assertEquals("HONOR X60 GT", store.list().single().elsewhere)
        val ex = ai.xianhuang.agent.ui.ChatViewModel.fromTurn(t)
        assertEquals(ai.xianhuang.agent.ui.ExchangeStatus.Elsewhere("HONOR X60 GT"), ex.status)
        // 运行善后只认本机账本里的 runKey:这一轮没有,本机的善后、收尾都碰不到它
        assertFalse(store.dropRunning("c1", "k1"))
        assertTrue(store.turns("c1", includeRunning = true).none { it.running })
    }
}
