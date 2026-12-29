package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.E2eSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 云端同步钥匙流程的走法与文案(ADR 0048「16:04 修订」):只有二次验证密码 + 恢复码,没有同步密码。 */
class SyncKeyFlowTest {
    @Test fun firstSteps() {
        assertEquals(SyncStep.SetPin, SyncKeyFlow.first(SyncKeyMode.Setup, hasPin = false))
        assertEquals(SyncStep.VerifyPin, SyncKeyFlow.first(SyncKeyMode.Setup, hasPin = true))
        assertEquals(SyncStep.EnterCode, SyncKeyFlow.first(SyncKeyMode.Unlock, hasPin = true))
        assertEquals(SyncStep.EnterCode, SyncKeyFlow.first(SyncKeyMode.Unlock, hasPin = false, legacyFingerprint = true))
        assertEquals(SyncStep.VerifyPin, SyncKeyFlow.first(SyncKeyMode.Rotate, hasPin = true))
        assertEquals(SyncStep.LegacyFingerprint, SyncKeyFlow.first(SyncKeyMode.Setup, hasPin = false, legacyFingerprint = true))
        assertEquals(SyncStep.ResetSetPin, SyncKeyFlow.pinStep(reset = true, hasPin = false, legacyFingerprint = false))
        assertEquals(SyncStep.VerifyPin, SyncKeyFlow.pinStep(reset = false, hasPin = true, legacyFingerprint = false))
        // 设、验二次验证密码的几步用密码箱卡片的按钮;配对等待页用对话框自己的按钮
        assertTrue(SyncKeyFlow.CARD_STEPS.containsAll(listOf(SyncStep.SetPin, SyncStep.VerifyPin)))
        assertFalse(SyncKeyFlow.CARD_STEPS.contains(SyncStep.HandoffWait))
        assertEquals("新码", SyncKeyFlow.codeOf(SyncKeyMode.Rotate, "开通码", "新码"))
        assertEquals("开通码", SyncKeyFlow.codeOf(SyncKeyMode.Setup, "开通码", null))
    }

    @Test fun settingsRowOffersRegenerateWhenReady() {
        assertEquals(SyncKeyMode.Rotate, RecordCloudCopy.keyRow(E2eSync.State.Ready("k", false))!!.third)
        assertEquals("重新生成恢复码", RecordCloudCopy.keyRow(E2eSync.State.Ready("k", false))!!.first)
        assertEquals(SyncKeyMode.Setup, RecordCloudCopy.keyRow(E2eSync.State.NeedsSetup)!!.third)
        assertEquals(SyncKeyMode.Unlock, RecordCloudCopy.keyRow(E2eSync.State.NeedsUnlock())!!.third)
        assertTrue(RecordCloudCopy.keyRow(E2eSync.State.NeedsUnlock())!!.second.contains("用旧手机授权"))
        assertNull(RecordCloudCopy.keyRow(E2eSync.State.Unavailable))
    }

    @Test fun copySaysNobodyCanDecryptAndNoSyncPassword() {
        val all = listOf(SyncKeyCopy.KEEP_IT, RecordCloudCopy.CONSENT, RecordCloudCopy.SUBTITLE).joinToString("\n")
        assertTrue(all.contains("服务器和开发者都无法解密"))
        assertTrue(SyncKeyCopy.KEEP_IT.contains("恢复码丢了又没有已登录的旧手机"))
        assertTrue(SyncKeyCopy.HANDOFF_WAIT.contains("5 分钟内有效"))
        assertTrue(SyncKeyCopy.HANDOFF_APPROVE_NOTE.contains("服务器只转发一次密文"))
        // 两套界面合一:同步密码不再出现,设 6 位码复用密码箱卡片
        val src = File("src/main/java/ai/xianhuang/agent/ui/SyncKeyDialogs.kt").readText() + File("src/main/java/ai/xianhuang/agent/ui/RecordCloudRows.kt").readText()
        assertFalse(Regex("\"[^\"]*同步密码[^\"]*\"").containsMatchIn(src))
        assertTrue(src.contains("VaultPinSetup("))
        assertTrue(src.contains("用旧手机授权"))
    }
}
