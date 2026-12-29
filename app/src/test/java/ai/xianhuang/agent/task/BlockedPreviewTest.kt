package ai.xianhuang.agent.task

import ai.xianhuang.agent.capsule.CapsuleCards
import ai.xianhuang.agent.capsule.CapsuleKind
import ai.xianhuang.agent.capsule.CapsuleRun
import ai.xianhuang.agent.capsule.CardContent
import ai.xianhuang.agent.core.access.AppAccessPolicy
import ai.xianhuang.agent.core.access.AppAccessState
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.ui.PipCopy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * 0.6.14(用户 01:28 拍板):去掉闲晃主动的黑屏后,用户禁用的 App 正好开在副屏上时,小窗和胶囊小画面会照实显示它的画面。
 * 改成:不送真画面,放一块占位写「这是你禁用的「X」」;截屏照常、不加 FLAG_SECURE、不恢复「支付保护」那类文案。
 */
class BlockedPreviewTest {
    @get:Rule val texts = ChineseTexts()

    private class Policy(var state: AppAccessState) : AppAccessPolicy { override fun current() = state }

    @Test fun blockedForegroundIsRecognised() {
        val s = AppAccessState(blocked = setOf("com.bank"))
        assertEquals("com.bank", BlockedPreview.blockedIn(s, listOf("com.android.launcher", "com.bank")))
        assertNull(BlockedPreview.blockedIn(s, listOf("com.tencent.mm")))
        // 认不出归属的不下「被禁用」的结论;应用访问不可用时也不(那时工具全停,预览照旧)
        assertNull(BlockedPreview.blockedIn(s, listOf(null, "")))
        assertNull(BlockedPreview.blockedIn(s.copy(available = false), listOf("com.bank")))
    }

    @Test fun emptyBlocklistNeverProbesWindows() = runTest {
        val p = BlockedPreview(AppAccessPolicy.ALLOW, packages = { error("empty blocklist must not query windows") })
        assertNull(p.blockedPackage())
    }

    @Test fun probeFailureShowsTheFrameAsBefore() = runTest {
        val p = BlockedPreview(Policy(AppAccessState(blocked = setOf("com.bank"))), packages = { throw IllegalStateException("a11y gone") })
        assertNull(p.blockedPackage())
    }

    @Test fun resultReusedWhileWindowsUnchangedAndRecheckedOnChange() = runTest {
        var probes = 0
        var foreground = "com.bank"
        var token = 1L
        var now = 0L
        val policy = Policy(AppAccessState(blocked = setOf("com.bank"), revision = 1))
        val p = BlockedPreview(policy, packages = { probes++; listOf(foreground) }, windowToken = { token }, clock = { now })
        assertEquals("com.bank", p.blockedPackage())
        assertEquals("com.bank", p.blockedPackage())
        assertEquals(1, probes)
        // 窗口变了:重问,换到别的 App 时马上放回真画面
        foreground = "com.tencent.mm"; token = 2
        assertNull(p.blockedPackage())
        assertEquals(2, probes)
        // 窗口没变但用户刚禁用了这个 App(名单版本变了):重问,静止的页面也马上换成占位
        policy.state = AppAccessState(blocked = setOf("com.bank", "com.tencent.mm"), revision = 2)
        assertEquals("com.tencent.mm", p.blockedPackage())
        assertEquals(3, probes)
        // 超过沿用时限也重问
        now += BlockedPreview.TTL_MS + 1
        p.blockedPackage()
        assertEquals(4, probes)
        // 又允许了:不再问窗口,直接照实显示
        policy.state = AppAccessState(revision = 3)
        assertNull(p.blockedPackage())
        assertEquals(4, probes)
    }

    @Test fun placeholderSaysWhichAppYouDisabled() {
        assertEquals("这是你禁用的「招商银行」", PipCopy.blockedHint("招商银行"))
        val note = PipCopy.frameNote(secureApp = null, onMain = false, blockedApp = "招商银行")!!
        assertEquals("这是你禁用的「招商银行」", note)
        // 不说成「支付保护」「截不到画面」那类
        assertFalse(note, note.contains("支付") || note.contains("截"))
        // 别的 App 自己禁止截屏时仍说是它禁的;没有被禁用的 App 时照实显示(没有说明)
        assertTrue(PipCopy.frameNote("微信", onMain = false, blockedApp = null)!!.contains("微信：拉回主屏帮闲晃操作一下"))
        assertNull(PipCopy.frameNote(null, onMain = false, blockedApp = null))
    }

    @Test fun capsuleMiniScreenBecomesPlaceholder() {
        val working = CardContent.Working(emptyList())
        val run = CapsuleRun("a", "c", TaskState.Running(1, "打开"), blockedApp = "招商银行")
        assertTrue(CapsuleCards.screenPlaceholder(run, working))
        assertEquals("这是你禁用的「招商银行」", CapsuleCards.screenPlaceholderNote(run))
        assertFalse(CapsuleCards.screenPlaceholder(run.copy(blockedApp = null), working))
        assertFalse(CapsuleCards.screenPlaceholder(run, CardContent.Result(CapsuleKind.Done)))
        // 前台模式的占位照旧
        assertTrue(CapsuleCards.screenPlaceholderNote(run.copy(blockedApp = null, foregroundPhone = true)).contains("主屏"))
    }

    /** 每种界面语言都有这句,且带 App 名的占位符。 */
    @Test fun everyLanguageHasTheBlockedText() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "src/main/res").isDirectory }
        val dirs = File(root, "src/main/res").listFiles()!!.filter { File(it, "strings_chat.xml").isFile }
        assertEquals(10, dirs.size)
        dirs.forEach { d ->
            val line = File(d, "strings_chat.xml").readLines().firstOrNull { "name=\"pip_blocked_app\"" in it }
            assertTrue("${d.name} 缺 pip_blocked_app", line != null && "%1\$s" in line)
        }
    }

    /**
     * 0.6.14 RC0 荣耀 X60 GT:禁用京东 → 小窗占位 → 卡片上选「开启权限」→ 小窗一直空白,副屏上其实有画面。
     * 占位撤掉的那一下要按最后一帧重出一张预览(静止的页面不再来新帧),只在这一下,不是每帧都重出。
     */
    @Test fun releaseFromPlaceholderAsksForAFreshFrameOnce() {
        val r = BlockedPreview.Release()
        assertFalse(r.next(null))
        assertFalse(r.next("com.jingdong.app.mall"))
        assertFalse(r.next("com.jingdong.app.mall"))
        assertTrue(r.next(null))
        assertFalse(r.next(null))
        // 换成另一个禁用的 App 不算撤掉
        assertFalse(r.next("com.bank"))
        assertFalse(r.next("com.jingdong.app.mall"))
        assertTrue(r.next(null))
    }
}
