package ai.xianhuang.agent.core.shell

import org.junit.Assert.assertEquals
import org.junit.Test

/** 同时开着别的包的闲晃无障碍服务(开发包、旧包名过渡版)时认得出来。 */
class AccessibilityOtherBuildsTest {
    private val cls = "ai.xianhuang.agent.a11y.HuangerAccessibilityService"
    private val me = "xianhuang.mobile/$cls"

    @Test fun findsDevAndLegacyBuilds() {
        val raw = "xianhuang.mobile.dev/$cls:$me:ai.xianhuang.agent/.a11y.HuangerAccessibilityService"
        assertEquals(listOf("xianhuang.mobile.dev", "ai.xianhuang.agent"), AccessibilityList.otherBuilds(raw, me))
    }

    @Test fun ignoresSelfAndOtherServices() {
        val raw = "$me:com.google.android.marvin.talkback/.TalkBackService:com.other/$cls.Other"
        assertEquals(emptyList<String>(), AccessibilityList.otherBuilds(raw, me))
        assertEquals(emptyList<String>(), AccessibilityList.otherBuilds(null, me))
        assertEquals(emptyList<String>(), AccessibilityList.otherBuilds("null", me))
    }

    @Test fun shortFormEntriesAreExpanded() {
        // 系统列表里也可能写成 包名/.相对类名
        val meShort = "ai.xianhuang.agent/.a11y.HuangerAccessibilityService"
        val raw = "$meShort:ai.xianhuang.agent.dev/ai.xianhuang.agent.a11y.HuangerAccessibilityService"
        assertEquals(listOf("ai.xianhuang.agent.dev"), AccessibilityList.otherBuilds(raw, meShort))
    }
}
