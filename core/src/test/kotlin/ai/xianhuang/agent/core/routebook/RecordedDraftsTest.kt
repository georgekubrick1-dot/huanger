package ai.xianhuang.agent.core.routebook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 录制草稿落盘:换一个实例(相当于 App 重启)还读得回来,过期、超量、非法编号都不留。 */
class RecordedDraftsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val draft = ShareDraft(
        task = "给张三发微信",
        tree = DraftTree(listOf("com.tencent.mm"), mapOf("com.tencent.mm" to "8.0.50"),
            listOf(DraftStep("tap", kotlinx.serialization.json.JsonObject(emptyMap()), DraftTarget("button", "发送", null, listOf(1, 2, 3, 4), 0),
                DraftScreen("com.tencent.mm", listOf(DraftNode("聊天", "chat"))), DraftScreen(null, emptyList())))),
        preview = listOf(PreviewStep("点击", "点击『发送』")),
        verdict = GoalVerdict(true, "发出去了", "m1", GoalJudge.Stage.Completed),
        source = RecordedRoute.SOURCE, app = "微信",
    )

    @Test fun survivesRestart() {
        val dir = tmp.newFolder()
        RecordedDrafts(dir).put("recorded-abc12345-1", draft)
        val again = RecordedDrafts(dir)
        assertEquals(draft, again.get("recorded-abc12345-1"))
        assertTrue(again.contains("recorded-abc12345-1"))
        again.remove("recorded-abc12345-1")
        assertFalse(RecordedDrafts(dir).contains("recorded-abc12345-1"))
    }

    @Test fun dropsOldAndRejectsBadIds() {
        val dir = tmp.newFolder()
        var t = 0L
        val d = RecordedDrafts(dir) { t }
        d.put("recorded-old", draft)
        dir.listFiles()!!.forEach { it.setLastModified(0) }
        t = (RecordedDrafts.KEEP_DAYS + 1) * 24 * 60 * 60 * 1000
        assertNull(RecordedDrafts(dir) { t }.get("recorded-old"))
        d.put("../evil", draft)
        d.put("route-not-recorded", draft)
        assertNull(d.get("../evil"))
        assertNull(RecordedDrafts(dir).get("route-not-recorded"))
    }

    @Test fun keepsAtMostMax() {
        val dir = tmp.newFolder()
        val d = RecordedDrafts(dir)
        repeat(RecordedDrafts.MAX + 5) { i ->
            d.put("recorded-n$i", draft)
            java.io.File(dir, "recorded-n$i.json").setLastModified(System.currentTimeMillis() - (100 - i) * 1000L)
        }
        d.put("recorded-last", draft)
        assertEquals(RecordedDrafts.MAX, dir.listFiles { f -> f.name.endsWith(".json") }!!.size)
    }
}
