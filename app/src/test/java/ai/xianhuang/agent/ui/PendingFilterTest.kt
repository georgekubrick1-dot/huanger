package ai.xianhuang.agent.ui

import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.routebook.PendingShare
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** 0.6.19.0:「我的路书」状态筛选只有 全部 / 待分享 / 已分享;本机待分享的在「全部」「待分享」里列。 */
class PendingFilterTest {
    @get:Rule val texts = ChineseTexts()

    private val ok = PendingShare("c", "ok", "r", "看天气", 3)
    private val other = PendingShare("c", "rw", "r", "设置护眼模式定时从晚上10点到早上7点", 2)
    private val all = listOf(ok, other)

    @Test fun eachFilterListsItsOwnRows() {
        assertEquals(all, RoutebookCopy.pendingRows(all, MineFilter.All, null))
        assertEquals(all, RoutebookCopy.pendingRows(all, MineFilter.Pending, null))
        assertEquals(emptyList<PendingShare>(), RoutebookCopy.pendingRows(all, MineFilter.Published, null))
        assertEquals(emptyList<PendingShare>(), RoutebookCopy.pendingRows(all, MineFilter.All, "com.android.settings"))
        assertEquals(listOf("All", "Pending", "Published"), MineFilter.entries.map { it.name })
    }
}
