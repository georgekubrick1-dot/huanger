package ai.xianhuang.agent.routebook

import ai.xianhuang.agent.core.routebook.RecordingBrief
import ai.xianhuang.agent.skills.PersonalSkillFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordedSkillOptionTest {
    @get:Rule val tmp = TemporaryFolder()

    private val brief = RecordingBrief("美团外卖", "com.sankuai.meituan.takeoutnew", "点一份午饭", "到了收银台", listOf("提交订单前"), stopsAsked = true)

    @Test fun defaultOffAndTickingDraftsAPendingSkillUntoggleWithdrawsIt() {
        val files = PersonalSkillFiles(tmp.root)
        val o = RecordedSkillOption({ files }, { 1L })
        // 没录过的、没说停下确认的地方的:不给这个选项
        assertFalse(o.offered("recorded-x"))
        o.remember("recorded-x", brief.copy(stops = emptyList()), "abcdef01")
        assertFalse(o.offered("recorded-x"))

        o.remember("recorded-r1", brief, "abcdef01")
        assertTrue(o.offered("recorded-r1"))
        // 默认不勾:什么都没写
        assertFalse(o.isSaved("recorded-r1"))
        assertTrue(files.drafts().isEmpty())

        assertTrue(o.set("recorded-r1", true))
        val drafts = files.drafts()
        assertEquals(1, drafts.size)
        assertTrue("提交订单前" in drafts.values.single().markdown)
        // 再勾一次不重复起草
        assertTrue(o.set("recorded-r1", true))
        assertEquals(1, files.drafts().size)
        // 取消勾选:撤回草稿
        assertFalse(o.set("recorded-r1", false))
        assertTrue(files.drafts().isEmpty())
    }
}
