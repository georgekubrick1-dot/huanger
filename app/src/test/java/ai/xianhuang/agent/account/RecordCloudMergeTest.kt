package ai.xianhuang.agent.account

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordCloudMergeTest {
    private fun turns(vararg t: Pair<String, String>) =
        Json.parseToJsonElement(t.joinToString(",", "[", "]") { (u, s) -> """{"userText":"$u","outcome":"","status":"$s"}""" }).jsonArray

    @Test fun takesRemoteWhenLocalMissing() = assertTrue(RecordCloud.shouldReplaceLocal(emptyList(), turns("a" to "succeeded")))

    @Test fun takesRemoteThatExtendsLocal() =
        assertTrue(RecordCloud.shouldReplaceLocal(turns("a" to "succeeded"), turns("a" to "succeeded", "b" to "succeeded")))

    @Test fun takesRemoteWhereInProgressPlaceholderEnded() =
        assertTrue(RecordCloud.shouldReplaceLocal(turns("a" to "interrupted"), turns("a" to "succeeded")))

    @Test fun keepsLocalThatDiverged() =
        assertFalse(RecordCloud.shouldReplaceLocal(turns("a" to "succeeded", "x" to "succeeded"), turns("a" to "succeeded", "b" to "succeeded")))

    @Test fun keepsLocalWhenRemoteShorterOrSameOrEmpty() {
        assertFalse(RecordCloud.shouldReplaceLocal(turns("a" to "succeeded", "b" to "succeeded"), turns("a" to "succeeded")))
        assertFalse(RecordCloud.shouldReplaceLocal(turns("a" to "succeeded"), turns("a" to "succeeded")))
        assertFalse(RecordCloud.shouldReplaceLocal(turns("a" to "succeeded"), emptyList()))
    }

    /** 别的设备转存的旧副本里这一轮还在那边跑,本机已经有结局:不拿旧样子盖掉。 */
    @Test fun keepsLocalOutcomeOverRemoteElsewherePlaceholder() =
        assertFalse(RecordCloud.shouldReplaceLocal(turns("a" to "succeeded"), turns("a" to "elsewhere", "b" to "succeeded")))

    /** 那台设备同步上来最终结局:换掉「在另一台设备上」。 */
    @Test fun takesRemoteOutcomeOverLocalElsewhere() =
        assertTrue(RecordCloud.shouldReplaceLocal(turns("a" to "elsewhere"), turns("a" to "succeeded")))
}
