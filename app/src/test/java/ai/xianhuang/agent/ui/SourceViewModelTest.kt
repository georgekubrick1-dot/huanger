package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.verify.AnswerSource
import ai.xianhuang.agent.record.RunStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SourceViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val store by lazy { RunStore(tmp.root.resolve("files"), { null }, 30, { 1L }) { it } }

    @Test fun mapsSavedSourceToObservedTextAndScreenshot() {
        val run = store.open("看页面")
        run.event(RunEvent.Observed(1, 2, "页面上显示余额 10 元", id = 7, title = "余额"))
        run.media(3, byteArrayOf(1, 2, 3))
        run.event(RunEvent.Sources(2, listOf(AnswerSource(7, "read", "com.example.bank", "余额", 2, listOf(3)))))
        run.close()
        val vm = SourceViewModel(store, run.runId, null) { "银行" }
        val item = vm.load().entries.single()
        assertEquals("银行", item.place)
        assertEquals("页面上显示余额 10 元", item.text)
        assertEquals(listOf(3), item.screenshots)
        assertTrue(vm.screen(3)?.isFile == true)
    }

    @Test fun oneReadPageStepShowsOneCard() {
        // 0.6.14 S8:读网页一次记了正文和「网址、标题」两条观察,来源页同一步出现两张卡片
        val run = store.open("查发布日期")
        run.event(RunEvent.Observed(1, 4, "网页正文(https://www.apple.com/…,从第 0 字起)\nIntroducing AirPods Pro 3", id = 7, source = "web",
            title = "Introducing AirPods Pro 3"))
        run.event(RunEvent.Observed(1, 4, "web_read_page:网址 https://www.apple.com/…,网页标题「Introducing AirPods Pro 3」", id = 8, kind = "fact", source = "web"))
        run.event(RunEvent.Observed(1, 5, "另一步的事实", id = 9, kind = "fact", source = "web"))
        run.event(RunEvent.Sources(2, listOf(
            AnswerSource(7, "read", "https://www.apple.com/newsroom", "Introducing AirPods Pro 3", 4, source = "web"),
            AnswerSource(8, "fact", null, null, 4, source = "web"),
            AnswerSource(9, "fact", null, null, 5, source = "web"),
        )))
        run.close()
        val entries = SourceViewModel(store, run.runId, null).load().entries
        assertEquals(listOf(4 to "www.apple.com", 5 to null), entries.map { it.step to it.place })
    }

    @Test fun oldAnswerKeepsLegacyTextWhenThereIsNoRun() {
        val page = SourceViewModel(store, null, "原始依据").load()
        assertEquals("原始依据", page.legacyText)
        assertEquals(emptyList<SourceEntry>(), page.entries)
        assertNull(SourceViewModel(store, null, null).screen(1))
    }
}
