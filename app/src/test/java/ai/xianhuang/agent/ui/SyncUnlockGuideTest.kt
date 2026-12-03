package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.E2eSync
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 登录已加密账号后主动引导输入恢复码或用旧手机授权(0.7.0.3)。 */
class SyncUnlockGuideTest {
    @Test fun promptsOnlyWhenEncryptedAccountHasNoKeyOnThisPhone() {
        val locked = E2eSync.State.NeedsUnlock()
        assertTrue(SyncUnlockGuide.shouldPrompt(locked, cloudEnabled = true, member = true, alreadyPrompted = false))
        assertTrue(SyncUnlockGuide.shouldPrompt(E2eSync.State.NeedsUnlock(keyChanged = true), true, true, false))
        assertFalse("这次登录已经提示过", SyncUnlockGuide.shouldPrompt(locked, true, true, true))
        assertFalse("没开云端同步不打扰", SyncUnlockGuide.shouldPrompt(locked, false, true, false))
        assertFalse("不是会员不打扰", SyncUnlockGuide.shouldPrompt(locked, true, false, false))
        for (s in listOf(E2eSync.State.Ready("k", false), E2eSync.State.NeedsSetup, E2eSync.State.Unknown, E2eSync.State.Unavailable))
            assertFalse(s.toString(), SyncUnlockGuide.shouldPrompt(s, true, true, false))
    }

    @Test fun eachAccountOnlyOncePerLoginAndLogoutResets() {
        SyncUnlockGuide.reset()
        assertFalse(SyncUnlockGuide.seen("acct-1"))
        SyncUnlockGuide.markSeen("acct-1")
        assertTrue(SyncUnlockGuide.seen("acct-1"))
        assertFalse(SyncUnlockGuide.seen("acct-2"))
        SyncUnlockGuide.reset()
        assertFalse(SyncUnlockGuide.seen("acct-1"))
    }

    @Test fun chatPageMountsThePromptAndItOpensTheUnlockDialog() {
        val main = File("src/main/java/ai/xianhuang/agent/ui/MainActivity.kt").readText()
        assertTrue(main.contains("SyncUnlockPrompt()"))
        val prompt = File("src/main/java/ai/xianhuang/agent/ui/SyncUnlockPrompt.kt").readText()
        assertTrue(prompt.contains("SyncKeyDialogs(onDismiss = { show = false }, mode = SyncKeyMode.Unlock)"))
    }
}
