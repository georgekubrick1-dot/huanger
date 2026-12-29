package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agent.FailKind
import ai.xianhuang.agent.core.agent.TaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 进程被杀后出的「…：运行中断，可在对话里重新发起」通知,用户在那段对话里「从断点继续」办成之后还一直留在通知栏
 * (0.7.3.5 荣耀回归 F-11:06:17 出、06:19 续跑办成、06:46 还在)。这条提示按对话挂标签,用户重新发起的一轮交出回答后撤掉。
 */
class InterruptedNoticeDropTest {
    @Test fun droppedOnlyAfterARunTheUserStartedHandsOverItsAnswer() {
        assertTrue(TaskService.staleInterruptedNotice(TaskState.Succeeded("七个页面都看过了"), byUser = true))
        // 又没办成、用户停下:提示说的「可重新发起」还成立,留着
        assertFalse(TaskService.staleInterruptedNotice(TaskState.Failed("又中断了", FailKind.Interrupted), byUser = true))
        assertFalse(TaskService.staleInterruptedNotice(TaskState.Cancelled, byUser = true))
        // 定时任务在同一段对话里跑完:不是用户重新发起的,不撤
        assertFalse(TaskService.staleInterruptedNotice(TaskState.Succeeded("到点提醒发了"), byUser = false))
    }

    @Test fun onlyTheInterruptedNoticeCarriesTheConversationTag() {
        assertTrue(RunRecovery.isInterruptedNotice(RunRecovery.interruptedNotice("run-1")))
        assertFalse(RunRecovery.isInterruptedNotice(RunRecovery.uncertainNotice("result-1")))
        assertFalse(RunRecovery.isInterruptedNotice(RunRecovery.failedNotice("result-1")))
        assertEquals(TaskService.interruptedTag("c1"), TaskService.interruptedTag("c1"))
        assertNotEquals(TaskService.interruptedTag("c1"), TaskService.interruptedTag("c2"))
    }

    /** 发的时候挂标签、结果送出后按标签撤:两头都在,而且不碰 onTaskRemoved 里撤进度通知的那段。 */
    @Test fun noticeIsTaggedWhenPostedAndDroppedWhereTheResultIsDelivered() {
        val p = "src/main/java/ai/xianhuang/agent/task/TaskService.kt"
        val src = (File(p).takeIf { it.exists() } ?: File("app/$p")).readText()
        assertTrue(src.contains("nm.notify(if (RunRecovery.isInterruptedNotice(delivery.id)) interruptedTag(delivery.threadId) else null, nextResultId(),"))
        val start = src.indexOf("private suspend fun notifyResult(")
        assertTrue(start >= 0)
        val body = src.substring(start, src.indexOf("\n    }\n", start))
        assertTrue(body.contains("if (staleInterruptedNotice(end, run.provenance.origin.byUser)) dropInterruptedNotices(this, run.conversationId)"))
    }
}
