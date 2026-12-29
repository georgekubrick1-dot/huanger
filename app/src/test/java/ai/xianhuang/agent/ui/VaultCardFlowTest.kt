package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.vault.SecretText
import ai.xianhuang.agent.core.vault.VaultKind
import ai.xianhuang.agent.vault.Vault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 密码箱卡片的走法(ADR 0047):没建箱先设 6 位校验码;建好后每次存都先验证;「存进密码箱?」先确认;证件号键盘多一个 X。 */
class VaultCardFlowTest {
    private fun save(setup: Boolean = false, kind: VaultKind = VaultKind.Digits, prefill: SecretText? = null, addPin: Boolean = false) =
        Vault.Card.Save("c", "身份证", setup = setup, fingerprint = false, biometric = true, kind = kind, prefill = prefill, addPin = addPin)

    @Test fun firstSaveSetsTheCodeEvenWithFingerprintHardware() {
        assertEquals(SaveStep.Secret, VaultCardFlow.first(save(setup = true)))
        // 指纹可用也不能只用指纹建箱:录完一定先设 6 位校验码
        assertEquals(SaveStep.NewPin, VaultCardFlow.afterSecret(save(setup = true)))
        assertEquals(SaveStep.Verify, VaultCardFlow.afterSecret(save()))
        assertEquals(SaveStep.AddPin, VaultCardFlow.afterSecret(save(addPin = true)))
    }

    @Test fun kindsDecideRepeatAndKeys() {
        assertEquals(SaveStep.Repeat, VaultCardFlow.afterFirstEntry(save(kind = VaultKind.Password)))
        assertEquals(SaveStep.Verify, VaultCardFlow.afterFirstEntry(save(kind = VaultKind.IdNumber)))
        assertEquals("0123456789X", VaultCardFlow.keys(VaultKind.IdNumber))
        assertFalse('X' in VaultCardFlow.keys(VaultKind.CardNumber))
        assertEquals("•••• •••• •••• 1111", VaultCardFlow.shown(VaultKind.CardNumber, "4111111111111111".toCharArray()))
        assertFalse(VaultCardFlow.shown(VaultKind.Password, "Hunter2".toCharArray()).contains("H"))
    }

    @Test fun offerCardStartsWithConfirmation() {
        assertEquals(SaveStep.Confirm, VaultCardFlow.first(save(kind = VaultKind.IdNumber, prefill = SecretText("11010519491231002X".toCharArray()))))
        assertEquals(9, VaultCardFlow.remainingLine(9)); assertEquals(null, VaultCardFlow.remainingLine(10))
    }

    @Test fun textEntryUsesPasswordInputWithoutLearningAndCardIsSecure() {
        val src = File("src/main/java/ai/xianhuang/agent/ui/VaultCard.kt").readText()
        assertTrue(src.contains("TYPE_TEXT_VARIATION_PASSWORD"))
        assertTrue(src.contains("IME_FLAG_NO_PERSONALIZED_LEARNING"))
        assertTrue(src.contains("FLAG_SECURE"))
        // 6 位校验码的设置流程可被云端同步复用
        assertTrue(src.contains("internal fun VaultPinSetup("))
    }
}
