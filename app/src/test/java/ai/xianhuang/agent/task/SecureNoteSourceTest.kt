package ai.xianhuang.agent.task

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.6.14 RC3(vivo Y37):任务先在副屏用淘宝(禁止截屏,小窗盖了说明),之后改成京东网页,
 * 小窗已是网页画面,上面还压着淘宝的旧说明。来源切到网页就撤说明,切回副屏按此刻的黑帧重认。
 */
class SecureNoteSourceTest {
    @Test fun onlyProbesWhilePreviewIsTheBlackSecondScreen() {
        assertTrue(SecureNoteSource.probes(black = true, previewOnWeb = false))
        assertFalse(SecureNoteSource.probes(black = true, previewOnWeb = true))
        assertFalse(SecureNoteSource.probes(black = false, previewOnWeb = false))
        assertFalse(SecureNoteSource.probes(black = false, previewOnWeb = true))
    }

    @Test fun switchingToWebClearsTheNoteAndSwitchingBackRechecks() = runTest(UnconfinedTestDispatcher()) {
        val black = MutableStateFlow(true)
        val web = MutableStateFlow(false)
        val seen = mutableListOf<Boolean>()
        val job = launch { SecureNoteSource.requests(black, web).toList(seen) }
        // 淘宝黑帧:去认 → 改到网页:副屏还黑着(帧不再来),说明照样撤掉
        web.value = true
        // 切回副屏、副屏仍黑:重认
        web.value = false
        // 副屏出了正常画面:撤;此时再切网页、回来都不再认
        black.value = false
        web.value = true
        web.value = false
        assertEquals(listOf(true, false, true, false), seen)
        job.cancel()
    }
}
