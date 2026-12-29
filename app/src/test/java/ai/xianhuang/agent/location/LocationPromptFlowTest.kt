package ai.xianhuang.agent.location

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.ResFileTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * 0.7.3.5 真机回归 R7(红米):发现页第一次打开,系统的定位授权框直接弹出来,App 没先说为什么要位置。
 * 授权页先说一句用途,用户点「继续」才弹系统框;点「不用」这次按没给算,不弹系统框。
 */
class LocationPromptFlowTest {
    private class Memory(override var blocked: Boolean = false, override var pageDeclines: Int = 0) : LocationPromptMemory

    private class Screen : LocationPromptFlow.Screen {
        val did = mutableListOf<String>()
        override fun explain(purpose: LocationPurpose) { did += "explain $purpose" }
        override fun askSystem() { did += "system" }
        override fun close() { did += "close" }
    }

    private class Case(purpose: LocationPurpose, val memory: Memory = Memory(), asking: Boolean = false) {
        val screen = Screen()
        val answers = mutableListOf<PermissionAnswer>()
        val flow = LocationPromptFlow(purpose, memory, screen, asking) { answers += it }
    }

    @Test fun textFollowsThePurpose() {
        assertEquals(R.string.location_ask_places, LocationRationale.text(LocationPurpose.Places))
        assertEquals(R.string.location_ask_task, LocationRationale.text(LocationPurpose.Task))
        assertEquals(R.string.location_ask_general, LocationRationale.text(LocationPurpose.General))
        val zh = ResFileTexts.chinese
        // 发现页、店铺页:定城市、按远近排;晃儿任务:交代的事要位置;都说了不给也行
        val places = zh.string(R.string.location_ask_places, emptyArray())
        assertTrue(places, "城市" in places && "店和机位" in places && "不给也能" in places)
        val task = zh.string(R.string.location_ask_task, emptyArray())
        assertTrue(task, "你交给晃儿的事" in task && "不给也行" in task)
        val general = zh.string(R.string.location_ask_general, emptyArray())
        assertTrue(general, "这一步要用你现在的位置" in general && "不给也能" in general)
        assertEquals("继续", zh.string(R.string.location_ask_continue, emptyArray()))
        assertEquals("不用", zh.string(R.string.location_ask_decline, emptyArray()))
    }

    /** 十种界面语言都有这几句;三种用途的说法各不相同。 */
    @Test fun everyLanguageHasTheRationale() {
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt", "values-ru", "values-in")
        val keys = listOf("location_ask_title", "location_ask_places", "location_ask_task", "location_ask_general", "location_ask_continue", "location_ask_decline")
        for (f in folders) {
            val s = ResFileTexts(f, Locale.ROOT).strings
            val shown = keys.map { k -> s[k]?.takeIf(String::isNotBlank) ?: error("$f 缺 $k") }
            assertEquals(f, keys.size, shown.toSet().size)
        }
        // 没把英文原样抄到别的语言里
        val english = ResFileTexts("values", Locale.ROOT).strings
        for (f in folders.drop(1)) {
            val s = ResFileTexts(f, Locale.ROOT).strings
            for (k in keys) assertTrue("$f 的 $k 还是英文", s[k] != english[k])
        }
    }

    @Test fun explainsFirstAndAsksTheSystemOnlyAfterContinue() {
        val c = Case(LocationPurpose.Places)
        c.flow.start(granted = false, systemWouldExplain = false)
        assertEquals(listOf("explain Places"), c.screen.did)
        assertFalse(c.flow.asking)
        assertTrue(c.answers.isEmpty())
        c.flow.proceed()
        assertEquals(listOf("explain Places", "system"), c.screen.did)
        assertTrue(c.flow.asking)
        // 点两下「继续」只弹一次
        c.flow.proceed()
        assertEquals(2, c.screen.did.size)
        c.flow.systemAnswered(PermissionAnswer.Granted)
        assertEquals(listOf(PermissionAnswer.Granted), c.answers)
        assertEquals("close", c.screen.did.last())
    }

    /** 「不用」= 这次没给(Denied),不发起系统请求。 */
    @Test fun declineIsDeniedWithoutTheSystemPrompt() {
        for (purpose in LocationPurpose.values()) {
            val c = Case(purpose)
            c.flow.start(granted = false, systemWouldExplain = false)
            c.flow.decline()
            assertEquals(listOf(PermissionAnswer.Denied), c.answers)
            assertEquals(listOf("explain $purpose", "close"), c.screen.did)
            assertFalse("system" in c.screen.did)
            assertFalse(c.flow.asking)
        }
    }

    @Test fun alreadyGrantedAnswersAtOnce() {
        val c = Case(LocationPurpose.Task)
        c.flow.start(granted = true, systemWouldExplain = false)
        assertEquals(listOf(PermissionAnswer.Granted), c.answers)
        assertEquals(listOf("close"), c.screen.did)
    }

    /** 拒绝过且系统不会再弹框:和原来一样直接问系统(立刻得到 Blocked),不多弹一个说了也没用的说明框。 */
    @Test fun blockedSkipsTheRationaleAsBefore() {
        val c = Case(LocationPurpose.Task, Memory(blocked = true))
        c.flow.start(granted = false, systemWouldExplain = false)
        assertEquals(listOf("system"), c.screen.did)
        c.flow.systemAnswered(PermissionAnswer.Blocked, instant = true)
        assertEquals(listOf(PermissionAnswer.Blocked), c.answers)
        assertTrue(c.memory.blocked)
        // 记着 Blocked、但系统说还会再弹框(用户在设置里改回了「每次询问」):照常先说明
        val again = Case(LocationPurpose.Task, Memory(blocked = true))
        again.flow.start(granted = false, systemWouldExplain = true)
        assertEquals(listOf("explain Task"), again.screen.did)
    }

    @Test fun systemAnswersAreRemembered() {
        val blocked = Case(LocationPurpose.Task)
        blocked.flow.start(granted = false, systemWouldExplain = false)
        blocked.flow.proceed()
        blocked.flow.systemAnswered(PermissionAnswer.Blocked, instant = true)
        assertTrue(blocked.memory.blocked)
        // 框弹出来了、被用户关掉(系统也可能报成不再解释):不记成「不会再弹框」,下回照常先说明;页面要的算一次不用
        val dismissed = Case(LocationPurpose.Places, Memory(blocked = true))
        dismissed.flow.start(granted = false, systemWouldExplain = true)
        dismissed.flow.proceed()
        dismissed.flow.systemAnswered(PermissionAnswer.Blocked, instant = false)
        assertEquals(listOf(PermissionAnswer.Blocked), dismissed.answers)
        assertFalse(dismissed.memory.blocked)
        assertEquals(1, dismissed.memory.pageDeclines)
        val granted = Case(LocationPurpose.Places, Memory(blocked = true, pageDeclines = 1))
        granted.flow.start(granted = false, systemWouldExplain = true)
        granted.flow.proceed()
        granted.flow.systemAnswered(PermissionAnswer.Granted)
        assertFalse(granted.memory.blocked)
        assertEquals(0, granted.memory.pageDeclines)
    }

    /**
     * 页面自己要位置(没人交代、一打开就问):说过两次不用就不再主动问,免得每次打开发现页都弹;
     * 用户交给晃儿的事要位置时每次都问。
     */
    @Test fun pagesStopAskingAfterTwoDeclines() {
        val memory = Memory()
        assertFalse(LocationRationale.quiet(LocationPurpose.Places, memory))
        // 第一次:说明框上点「不用」
        Case(LocationPurpose.Places, memory).run { flow.start(false, false); flow.decline() }
        assertEquals(1, memory.pageDeclines)
        assertFalse(LocationRationale.quiet(LocationPurpose.Places, memory))
        // 第二次:点了「继续」,在系统框上拒绝
        Case(LocationPurpose.Places, memory).run { flow.start(false, false); flow.proceed(); flow.systemAnswered(PermissionAnswer.Denied) }
        assertEquals(2, memory.pageDeclines)
        assertTrue(LocationRationale.quiet(LocationPurpose.Places, memory))
        assertFalse(LocationRationale.quiet(LocationPurpose.Task, memory))
        assertFalse(LocationRationale.quiet(LocationPurpose.General, memory))
        // 任务、投稿里说不用不记这个数
        for (purpose in listOf(LocationPurpose.Task, LocationPurpose.General)) {
            val other = Case(purpose)
            other.flow.start(granted = false, systemWouldExplain = false)
            other.flow.decline()
            assertEquals(0, other.memory.pageDeclines)
        }
        // 系统框被打断(没有结果)按这次没给算,但不算用户说了不用
        val interrupted = Case(LocationPurpose.Places, Memory())
        interrupted.flow.start(false, false)
        interrupted.flow.proceed()
        interrupted.flow.systemAnswered(PermissionAnswer.Denied, interrupted = true)
        assertEquals(listOf(PermissionAnswer.Denied), interrupted.answers)
        assertEquals(0, interrupted.memory.pageDeclines)
    }

    /** 等的那一次请求超时了:说明框随页面关掉,不再交回答、不算用户说了不用;系统框弹着时等它的结果。 */
    @Test fun timeoutClosesTheRationaleButNotTheSystemPrompt() {
        val explaining = Case(LocationPurpose.Places)
        explaining.flow.start(granted = false, systemWouldExplain = false)
        explaining.flow.settledElsewhere()
        assertEquals(listOf("explain Places", "close"), explaining.screen.did)
        assertTrue(explaining.answers.isEmpty())
        assertEquals(0, explaining.memory.pageDeclines)
        val asking = Case(LocationPurpose.Places)
        asking.flow.start(granted = false, systemWouldExplain = false)
        asking.flow.proceed()
        asking.flow.settledElsewhere()
        assertEquals(listOf("explain Places", "system"), asking.screen.did)
        // 超时后用户才在系统框上答:照样交回(请求器那边没有在等的,只撤通知)并关页
        asking.flow.systemAnswered(PermissionAnswer.Granted)
        assertEquals(listOf(PermissionAnswer.Granted), asking.answers)
        assertEquals("close", asking.screen.did.last())
    }

    /** 页面重建(转屏)时系统框已经弹出去:不再说明、不再问一遍,等它的结果;这时点「不用」「继续」都不起作用。 */
    @Test fun recreatedWhileTheSystemPromptIsUpWaitsForIt() {
        val c = Case(LocationPurpose.Task, asking = true)
        assertTrue(c.flow.asking)
        c.flow.decline()
        c.flow.proceed()
        assertTrue(c.screen.did.isEmpty())
        assertTrue(c.answers.isEmpty())
        c.flow.systemAnswered(PermissionAnswer.Denied)
        assertEquals(listOf(PermissionAnswer.Denied), c.answers)
    }
}
