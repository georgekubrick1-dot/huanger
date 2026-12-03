package ai.xianhuang.agent.ui

import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.takeover.SecurePayProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * 0.6.14:开票时副屏、小窗自己黑了,用户以为闲晃禁止截屏。闲晃不再主动黑屏;第三方 App 自己设了 FLAG_SECURE 时
 * 小窗用文字说清是哪个 App 禁止的。
 */
class NoSelfBlackoutTest {
    @get:Rule val texts = ChineseTexts()

    @Test fun thirdPartySecureWindowOnAgentDisplayIsNamed() {
        val windows = """
              Window #3 Window{1 u0 com.wuba.zhuanzhuan/com.wuba.zhuanzhuan.InvoiceActivity}:
                mDisplayId=12 taskId=40
                  fl=LAYOUT_IN_SCREEN HARDWARE_ACCELERATED
                isVisible=true
              Window #4 Window{2 u0 com.tencent.mm/com.tencent.mm.plugin.wallet_index.ui.OrderHandlerUI}:
                mDisplayId=12 taskId=41
                  fl=LAYOUT_IN_SCREEN SECURE HARDWARE_ACCELERATED
                isVisible=true
              Window #5 Window{3 u0 com.eg.android.AlipayGphone/com.alipay.Pay}:
                mDisplayId=0 taskId=9
                  fl=SECURE
                isVisible=true
        """.trimIndent().lines()
        assertEquals(listOf(SecurePayProbe.SecureWindow(12, "com.tencent.mm")), SecurePayProbe.secureOn(windows, 12))
        // 开票页本身不带 SECURE:不说成哪个 App 禁止截屏
        assertEquals(emptyList<SecurePayProbe.SecureWindow>(), SecurePayProbe.secureOn(windows.take(4), 12))
    }

    @Test fun hintSaysTheOtherAppBlocksScreenshots() {
        val named = PipCopy.secureHint("微信")
        // XIAN-451:黑屏提示只说「App名：拉回主屏帮闲晃操作一下」
        assertEquals("微信：拉回主屏帮闲晃操作一下", named)
        assertFalse(PipCopy.secureHint(null).contains("支付"))
    }

    @Test fun frameNoteOnlyExplainsNeverHides() {
        assertEquals(null, PipCopy.frameNote(null, onMain = false))
        assertTrue(PipCopy.frameNote(null, onMain = true)!!.contains("不是黑屏保护"))
        assertTrue(PipCopy.frameNote("微信", onMain = true)!!.contains("微信：拉回主屏帮闲晃操作一下"))
    }

    // vivo Y37 并行比价:副屏连着全黑、又认不出是哪个 App 禁止截屏时,小窗放「暂时取不到画面」占位,不放黑画面
    @Test fun unexplainedBlackBecomesAPlaceholder() {
        val note = PipCopy.frameNote(null, onMain = false, noPicture = true)!!
        assertTrue(note, note.contains("暂时取不到画面"))
        assertTrue(PipCopy.hidesFrame(noPicture = true, secureApp = null))
        // 认出是哪个 App 禁的:照旧放画面、盖一行字说是它禁的
        assertFalse(PipCopy.hidesFrame(noPicture = true, secureApp = "淘宝"))
        assertTrue(PipCopy.frameNote("淘宝", onMain = false, noPicture = true)!!.contains("淘宝：拉回主屏帮闲晃操作一下"))
        assertFalse(PipCopy.hidesFrame(noPicture = false, secureApp = null))
    }

    // 0.6.14 荣耀 S2:前台模式回到闲晃对话页,小窗里画的是闲晃自己,一层套一层。主屏是闲晃自己时不画,只写一句
    @Test fun foregroundSelfOnMainIsNotMirrored() {
        assertTrue(PipCopy.showsSelf("xianhuang.mobile.dev", "xianhuang.mobile.dev"))
        assertFalse(PipCopy.showsSelf("com.android.settings", "xianhuang.mobile.dev"))
        assertFalse(PipCopy.showsSelf(null, "xianhuang.mobile.dev"))
        val note = PipCopy.frameNote("微信", onMain = false, selfOnMain = true)!!
        assertTrue(note, note.contains("闲晃自己") && note.contains("不重复显示"))
        assertEquals(null, PipCopy.frameNote(null, onMain = false, selfOnMain = false))
    }

    /**
     * 闲晃自己的代码里不再给窗口加 FLAG_SECURE、不注册截屏/录屏回调去遮画面。
     * 唯一例外是密码箱录入/授权卡片(ADR 0047,用户要求防截屏):只在卡片显示期间给对话页窗口加,收起就去掉。
     */
    @Test fun appSourceSetsNoSecureFlagAndNoCaptureCallback() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "src/main/java").isDirectory }
        val offenders = File(root, "src/main/java").walkTopDown().filter { it.extension == "kt" || it.extension == "java" }
            .filter { f -> f.readText().let { t -> Regex("addFlags\\([^)]*FLAG_SECURE|setFlags\\([^)]*FLAG_SECURE|registerScreenCaptureCallback|addScreenRecordingCallback|setRecentsScreenshotEnabled\\(false").containsMatchIn(t) } }
            .map { it.name }.toList()
        assertEquals(listOf("VaultCard.kt"), offenders)
        val card = File(root, "src/main/java/ai/xianhuang/agent/ui/VaultCard.kt").readText()
        assertTrue("密码箱卡片收起时要去掉 FLAG_SECURE", Regex("clearFlags\\([^)]*FLAG_SECURE").containsMatchIn(card))
    }
}
