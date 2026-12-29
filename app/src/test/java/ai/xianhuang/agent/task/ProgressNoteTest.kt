package ai.xianhuang.agent.task

import ai.xianhuang.agent.core.agent.RunProgress
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.i18n.ChineseTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/**
 * 进度通知正文不露工具的内部名(0.7.3.5 红米回归 R10:通知上写着「第 2 步:phone_tap」「第 6 步:do_steps」)。
 * 模型这一步没随调用写话时 [TaskState.Running.note] 是工具名,通知上换成步骤列表那套说法。
 */
class ProgressNoteTest {
    @get:Rule val texts = ChineseTexts()

    private fun body(state: TaskState) = TaskService.describe(state).second

    @Test fun toolNameBecomesTheStepWording() {
        // 报告里的两条:点按、一次做几步之后等模型的那一下(工具名留在 note 里,tool 已经空了)
        assertEquals("第 2 步：点击按钮", body(TaskState.Running(2, "phone_tap", "phone_tap")))
        assertEquals("第 6 步：操作手机 · 连续几步", body(TaskState.Running(6, "do_steps")))
        assertEquals("第 3 步：看屏幕", body(TaskState.Running(3, "phone_observe", "phone_observe")))
    }

    @Test fun unknownInternalNamesNeverShow() {
        // 没登记的业务工具、外接工具、以后新加的工具:写泛称,不写内部名
        for (name in listOf("biz_brand_new", "mcp_server_do_thing", "some_new_tool")) {
            val text = body(TaskState.Running(4, name, name))
            assertFalse(text, name in text)
            assertFalse(text, text.endsWith("：") || text.endsWith(":"))
        }
        assertEquals("第 4 步：调用工具", body(TaskState.Running(4, "some_new_tool")))
    }

    @Test fun modelWordsStayAsWritten() {
        assertEquals("第 5 步：打开设置找到蓝牙", body(TaskState.Running(5, "打开设置找到蓝牙", "phone_tap")))
        // 英文的一句话不是内部名
        assertEquals("第 5 步：Opening settings", body(TaskState.Running(5, "Opening settings", "phone_tap")))
        // 还没开始的那一句、没有话也没有工具时照旧
        assertEquals("正在准备", body(TaskState.Running(0, "正在准备")))
        assertEquals("第 7 步", body(TaskState.Running(7, "")))
    }

    @Test fun batchProgressStillWins() {
        assertEquals("一次执行 7 步", body(TaskState.Running(6, "do_steps", "do_steps", RunProgress.Batch(7))))
    }
}
