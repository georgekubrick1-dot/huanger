package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.tool.placeOf
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.ToolSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import ai.xianhuang.agent.core.testing.BATCHABLE
import ai.xianhuang.agent.core.testing.verb
import ai.xianhuang.agent.core.testing.SANDBOX_TOOLS

private class NamedModel(override val name: String, toolCalls: Boolean = true, vision: Boolean = false) : ChatModel {
    override val capabilities = Capabilities(toolCalls = toolCalls, vision = vision, contextTokens = 64_000, reasoning = false)
    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply = error("not called")
}

class ModelRouterTest {
    private val main = NamedModel("main")
    private val light = NamedModel("light")
    private fun clean(step: Int) = StepContext(step, lastOk = true, lastHadGuard = false, lastChanged = true, lastWasRecovery = false, sameAppAsLast = true)

    @Test fun firstStepUsesMain() {
        assertSame(main, ModelRouter(main, light).pick(clean(1)))
    }

    @Test fun lightAfterCleanStep() {
        val r = ModelRouter(main, light)
        assertSame(light, r.pick(clean(2)))
        assertSame(light, r.pick(clean(3)))
        // 读屏一类不报画面变化,不算没变
        assertSame(light, r.pick(clean(4).copy(lastChanged = null)))
    }

    @Test fun eachConditionKeepsMain() {
        val r = ModelRouter(main, light)
        assertSame(main, r.pick(clean(5).copy(lastWasRecovery = true)))
        assertSame(main, r.pick(clean(5).copy(sameAppAsLast = false)))
        // 不看图的轻量模型收不了截图
        assertSame(main, r.pick(clean(5).copy(hasImages = true)))
        val seeing = NamedModel("seeing", vision = true)
        assertSame(seeing, ModelRouter(main, seeing).pick(clean(5).copy(hasImages = true)))
    }

    @Test fun troubleForcesMainForTwoSteps() {
        for (trouble in listOf(clean(3).copy(lastOk = false), clean(3).copy(lastHadGuard = true), clean(3).copy(lastChanged = false))) {
            val r = ModelRouter(main, light)
            assertSame(main, r.pick(trouble))
            assertSame(main, r.pick(clean(4)))
            assertSame(light, r.pick(clean(5)))
        }
        val r = ModelRouter(main, light)
        r.noteTrouble()
        assertSame(main, r.pick(clean(6)))
        assertSame(main, r.pick(clean(7)))
        assertSame(light, r.pick(clean(8)))
    }

    /**
     * 2026-11-22 1 档对照:轻量模型看不到屏,phone_observe / phone_list_elements 来回调(119 次轻量调用里 111 次是读屏),
     * 读屏不报画面变没变,以前不算出状况,一直留在轻量模型。
     */
    @Test fun lightReadingTheSameScreenAgainGoesBackToMain() {
        val r = ModelRouter(main, light)
        val t = StepTrack()
        fun read(byLight: Boolean, hash: Long?) {
            t.asked(byLight)
            t.after(verb("phone_observe"), ok = true, guard = false, changed = null, recovery = false, app = "com.x", read = true, screenHash = hash)
        }
        read(false, 1L); read(false, 1L)
        // 主模型自己连着读两次不算(它看得到屏);轻量模型接手
        assertSame(light, r.pick(t.context(3, hasImages = false)))
        read(true, 1L)
        // 轻量模型又读了一遍同一屏:接下来两步回主模型
        assertSame(main, r.pick(t.context(4, hasImages = false)))
        t.asked(false)
        t.after(verb("phone_tap"), ok = true, guard = false, changed = true, recovery = false, app = "com.x")
        assertSame(main, r.pick(t.context(5, hasImages = false)))
        assertSame(light, r.pick(t.context(6, hasImages = false)))
    }

    @Test fun lightReadAfterAnActionOrOfANewScreenStaysLight() {
        val t = StepTrack()
        t.asked(false); t.after(verb("phone_observe"), ok = true, guard = false, changed = null, recovery = false, app = "com.x", read = true, screenHash = 1L)
        // 动作之后读一次屏:正常
        t.asked(true); t.after(verb("phone_tap"), ok = true, guard = false, changed = true, recovery = false, app = "com.x")
        t.asked(true); t.after(verb("phone_observe"), ok = true, guard = false, changed = null, recovery = false, app = "com.x", read = true, screenHash = 2L)
        assertSame(light, ModelRouter(main, light).pick(t.context(4, hasImages = false)))
        // 屏自己变了(加载完了)再读一次:不算原地读
        t.asked(true); t.after(verb("phone_list_elements"), ok = true, guard = false, changed = null, recovery = false, app = "com.x", read = true, screenHash = 3L)
        assertSame(light, ModelRouter(main, light).pick(t.context(5, hasImages = false)))
        // 认不出屏变没变(结果里没有元素)按没变算
        t.asked(true); t.after(verb("phone_observe"), ok = true, guard = false, changed = null, recovery = false, app = "com.x", read = true, screenHash = null)
        assertSame(main, ModelRouter(main, light).pick(t.context(6, hasImages = false)))
    }

    /** 轻量模型窗口 30000:触发点 16875(ContextLimits),固定前缀约 2.6 万就已经超了。 */
    @Test fun windowMustHoldTheFixedPrefixAndTheLatestScreen() {
        assertEquals(16_875, ContextLimits.of(30_000).trigger)
        org.junit.Assert.assertFalse(ModelRouter.fits(30_000, fixed = 26_000, latest = 3_000))
        org.junit.Assert.assertFalse(ModelRouter.fits(30_000, fixed = 15_000, latest = 3_000))
        assertTrue(ModelRouter.fits(30_000, fixed = 12_000, latest = 3_000))
        assertTrue(ModelRouter.fits(128_000, fixed = 26_000, latest = 12_000))
    }

    @Test fun disabledRouterAlwaysMain() {
        val r = ModelRouter(main, light)
        r.disable()
        assertSame(main, r.pick(clean(5)))
        org.junit.Assert.assertFalse(r.active)
    }

    @Test fun markRecoveryMakesNextStepRecovery() {
        val t = StepTrack()
        t.after(verb("phone_observe"), ok = true, guard = false, changed = null, recovery = false, app = "com.x")
        t.after(verb("phone_observe"), ok = true, guard = false, changed = null, recovery = false, app = "com.x")
        assertSame(light, ModelRouter(main, light).pick(t.context(3, hasImages = false)))
        t.markRecovery()
        assertSame(main, ModelRouter(main, light).pick(t.context(3, hasImages = false)))
    }

    @Test fun noToolCapableLightMeansMain() {
        val r = ModelRouter(main, NamedModel("plain", toolCalls = false))
        assertSame(main, r.pick(clean(2)))
        assertSame(main, ModelRouter(main, null).pick(clean(2)))
    }

    @Test fun sandboxToolsAreMainOnlyAndNotBatchable() {
        assertTrue(SANDBOX_TOOLS.all { ModelRouter.mainOnly(it, verb(it)) })
        assertTrue(SANDBOX_TOOLS.none { it in BATCHABLE })
    }
}

/** 「在哪」分手机 App 与网站:换到网页、打开网址都算换了地方。 */
class PlaceTrackingTest {
    @Test fun placeOfSeparatesAppsAndSites() {
        fun o(s: String) = kotlinx.serialization.json.Json.parseToJsonElement(s) as kotlinx.serialization.json.JsonObject
        org.junit.Assert.assertEquals(Place.app("com.x"), placeOf(o("""{"currentApp":"com.x"}""")))
        org.junit.Assert.assertEquals(Place.site("a.com"), placeOf(o("""{"currentSite":"a.com"}""")))
        org.junit.Assert.assertEquals(Place.site("a.com"), placeOf(o("""{"ok":true,"screen":{"currentSite":"a.com"}}""")))
        org.junit.Assert.assertNull(placeOf(o("""{"ok":true}""")))
    }

    @Test fun navigatingIsASwitch() {
        val t = StepTrack()
        t.after(verb("phone_tap"), true, false, true, false, "网站 a.com")
        t.after(verb("phone_tap"), true, false, true, false, "网站 a.com")
        org.junit.Assert.assertTrue(t.context(3, false).sameAppAsLast)
        t.after(verb("web_navigate"), true, false, true, false, "网站 a.com")
        org.junit.Assert.assertFalse(t.context(4, false).sameAppAsLast)
    }
}
