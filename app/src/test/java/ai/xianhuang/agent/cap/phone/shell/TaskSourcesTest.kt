package ai.xianhuang.agent.cap.phone.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskSourcesTest {
    // dumpsys activity activities 的一段(安卓 14 的格式,删去无关行)
    private val dump = """
        ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)
        Display #0 (activities from top to bottom):
          * Task{8f1c2a #40 type=standard A=com.alibaba.android.rimet U=0 visible=true}
            mCallingPackage=com.miui.home
            * Hist  #1: ActivityRecord{1a2b3c u0 com.alibaba.android.rimet/.biz.LaunchHomeActivity t40}
              packageName=com.alibaba.android.rimet processName=com.alibaba.android.rimet
              launchedFromUid=10012 launchedFromPackage=com.alibaba.android.rimet launchedFromFeature=null userId=0
              launchFailed=false launchCount=1 lastLaunchTime=-1h2m3s4ms
            * Hist  #0: ActivityRecord{4d5e6f u0 com.alibaba.android.rimet/.SplashActivity t40}
              launchedFromUid=10020 launchedFromPackage=com.miui.home launchedFromFeature=null userId=0
              launchFailed=false launchCount=0 lastLaunchTime=-1h2m5s0ms
          * Task{77aa #41 type=standard A=com.tencent.mm U=0}
            * Hist  #0: ActivityRecord{999 u0 com.tencent.mm/.ui.tools.ShareImgUI t41 f}}
              launchedFromUid=10088 launchedFromPackage=com.game launchedFromFeature=null userId=0
              launchFailed=false launchCount=0 lastLaunchTime=-850ms
          * Task{88 #42 type=standard}
            * Hist  #0: ActivityRecord{abc u0 com.x/.Main t42}
              launchedFromUid=0 launchedFromPackage=null userId=0
              launchFailed=false launchCount=0 lastLaunchTime=0
    """.trimIndent()

    @Test fun readsEachPageOfTheTaskTopFirst() {
        val pages = TaskSources.parse(dump, 40)
        assertEquals(listOf("com.alibaba.android.rimet", "com.miui.home"), pages.map { it.launchedFrom })
        assertEquals(listOf(3_723_004L, 3_725_000L), pages.map { it.agoMs })
    }

    @Test fun recentLaunchAndMissingValues() {
        assertEquals(listOf(TaskSources.Page("com.game", 850)), TaskSources.parse(dump, 41))
        assertEquals(listOf(TaskSources.Page(null, null)), TaskSources.parse(dump, 42))
        assertTrue(TaskSources.parse(dump, 99).isEmpty())
    }

    @Test fun durations() {
        assertEquals(5_123L, TaskSources.duration("-5s123ms"))
        assertEquals(90_061_001L, TaskSources.duration("-1d1h1m1s1ms"))
        assertNull(TaskSources.duration("0"))
        assertNull(TaskSources.duration("soon"))
    }
}
