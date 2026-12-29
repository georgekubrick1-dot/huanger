package ai.xianhuang.agent.lushu

import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.Route
import ai.xianhuang.agent.core.replay.RouteStep
import ai.xianhuang.agent.core.replay.Selector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 自动发布的授权范围(0.7.3.9,lushu-v5):不是分享门槛,只决定没同意 v5 的账号哪些路书能不问就发。 */
class LushuAutoScopeTest {
    private val pkg = "com.example.app"
    private fun tap(i: Int) = RouteStep("phone_tap", "{}", Selector("button", "按钮$i", null, listOf(0, 0, 100, 100), 0), Anchors(pkg, emptyList()), Anchors(pkg, emptyList()))
    private fun back() = RouteStep("phone_back", "{}", null, Anchors(pkg, emptyList()), Anchors(pkg, emptyList()))
    private fun route(steps: List<RouteStep>) = Route("r", "查车票", 0, listOf(pkg), emptyMap(), steps, lastUsedMs = 0)
    private fun taps(n: Int) = route(List(n) { tap(it) })

    @Test fun oldConsentCoversWhatOldAutoShareWouldHaveSent() {
        // 1–5 步:旧版自动发布不会发(界面步数不够,或整条不到 6 步)
        for (n in 1..5) assertFalse("$n", LushuAutoScope.coveredByOldConsent(taps(n)))
        // 6 步以上:旧版照发
        assertTrue(LushuAutoScope.coveredByOldConsent(taps(6)))
        // 整条 6 步但界面上只有 2 步实际操作(最后的回看不算):旧版不发
        assertFalse(LushuAutoScope.coveredByOldConsent(route(List(2) { tap(it) } + List(4) { back() })))
        assertTrue(LushuAutoScope.coveredByOldConsent(route(List(3) { tap(it) } + List(3) { back() })))
    }

    @Test fun reconsentSwitchIsOffUnlessServerSaysTrue() {
        assertEquals("lushuReconsent", LushuAutoScope.SWITCH)
        assertFalse(LushuAutoScope.switchOn(emptyMap()))
        assertFalse(LushuAutoScope.switchOn(mapOf(LushuAutoScope.SWITCH to false)))
        // 0.7.3.7 的短上传开关不再起作用(老 App 还认它,不复用)
        assertFalse(LushuAutoScope.switchOn(mapOf("lushuShortUpload" to true)))
        assertTrue(LushuAutoScope.switchOn(mapOf(LushuAutoScope.SWITCH to true)))
    }

    @Test fun notCoveredIsARecordableReasonCode() {
        assertEquals(LushuAutoScope.NOT_COVERED, UploadReceipt.code(LushuAutoScope.NOT_COVERED))
    }
}
