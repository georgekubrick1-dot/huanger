package ai.xianhuang.agent.task

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.6.18.4:用户从桌面点开同一个 App 后接管、点「交回」,旧任务编号挪不动时要按包名重找或在 Huanger 屏上重开。 */
class MoveBackTest {
    private val pkg = "com.autonavi.minimap"

    private class Fake(val movable: Set<Int>, val tasks: List<Pair<Int, Int>>?, val reopenTo: Int = -1, val agentDisplay: Int? = null) {
        val moved = mutableListOf<Int>(); var adopted = -1; var reopened = 0
        fun mb() = MoveBack(
            moveTask = { id -> (id in movable).also { if (it) moved += id } },
            tasksOf = { tasks },
            reopen = { reopened++; reopenTo },
            adopt = { adopted = it },
            agentDisplay = agentDisplay,
        )
    }

    @Test fun oldTaskStillMovesAsBefore() = runBlocking {
        val f = Fake(setOf(12), listOf(12 to 0))
        assertTrue(f.mb().run(12, pkg).ok)
        assertEquals(listOf(12), f.moved); assertEquals(-1, f.adopted); assertEquals(0, f.reopened)
    }

    @Test fun userOpenedFromLauncherMovesTheNewTaskOnMainAndAdoptsIt() = runBlocking {
        val f = Fake(setOf(30), listOf(30 to 0))
        val r = f.mb().run(12, pkg)
        assertTrue(r.steps.toString(), r.ok)
        assertEquals(30, f.adopted); assertEquals(0, f.reopened)
        assertTrue(r.steps.first().contains("task 12 did not move"))
    }

    @Test fun appGoneFromMainIsReopenedOnHuangerScreen() = runBlocking {
        val f = Fake(emptySet(), emptyList(), reopenTo = 41)
        val r = f.mb().run(12, pkg)
        assertTrue(r.ok); assertEquals(41, f.adopted); assertEquals(1, f.reopened)
    }

    @Test fun stillOnMainButStuckNeverOpensASecondCopy() = runBlocking {
        val f = Fake(emptySet(), listOf(30 to 0), reopenTo = 41)
        val r = f.mb().run(12, pkg)
        assertFalse(r.ok); assertEquals(0, f.reopened)
        assertTrue(r.steps.last().contains("not opening a second copy"))
    }

    @Test fun cannotListTasksReportsWhy() = runBlocking {
        val r = Fake(emptySet(), null).mb().run(12, pkg)
        assertFalse(r.ok); assertTrue(r.steps.last().contains("cannot list tasks"))
        // 读不到不等于恢复不了:不交给模型,照旧让用户再试
        assertTrue(r.unknown); assertNull(r.giveUp)
    }

    // 以下三条:移植 Mika #840(目标 App 任务编号变了以后挪不回去,点「继续」还是暂停)
    @Test fun appRestartedOnAgentScreenIsAdoptedWithoutReopening() = runBlocking {
        // App 自己重启过:旧任务 12 没了,新任务 30 已经在晃儿的屏(9 号)上
        val f = Fake(emptySet(), listOf(30 to 9), reopenTo = 41, agentDisplay = 9)
        val r = f.mb().run(12, pkg)
        assertTrue(r.steps.toString(), r.ok)
        assertEquals(30, f.adopted); assertEquals(0, f.reopened); assertTrue(f.moved.isEmpty())
    }

    @Test fun reopenFailureGivesUpWithAReasonForTheModel() = runBlocking {
        val r = Fake(emptySet(), emptyList(), reopenTo = -1).mb().run(12, pkg)
        assertFalse(r.ok)
        assertTrue(r.giveUp.orEmpty().contains(pkg))
    }

    @Test fun stuckOnMainIsRetryableNotGivenUp() = runBlocking {
        // 还在主屏上只是挪不动:可以再点「继续」,不当成恢复不了
        val r = Fake(emptySet(), listOf(30 to 0), reopenTo = 41).mb().run(12, pkg)
        assertFalse(r.ok); assertNull(r.giveUp); assertFalse(r.unknown)
    }
}
