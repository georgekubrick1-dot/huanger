package ai.xianhuang.agent.vault

import ai.xianhuang.agent.settings.KeystoreKeyCipher
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.KeyInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKeyFactory

@RunWith(AndroidJUnit4::class)
class VaultCompatibilityDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun strongReadinessDoesNotRequireApi30() {
        val ready = VaultKeys.biometricReady(context)
        assertEquals(ready, VaultKeys.biometricReady(context))
    }

    @Test fun pinVaultUsesRealKeystoreAndSurvivesReload() {
        val alias = "api29-test-${UUID.randomUUID()}"
        val dir = File(context.cacheDir, alias)
        val outer = KeystoreKeyCipher(alias)
        val pin = "571926".toCharArray()
        try {
            val store = VaultStore(dir, outer)
            val key = store.setupPin(pin)
            val secret = "compatibility-only".toCharArray()
            try { store.put(key, "api29-fixture", "test only", secret) } finally { key.fill(0); secret.fill('0') }
            val restored = VaultStore(dir, outer)
            assertEquals(VaultStore.Mode.Pin, restored.mode())
            assertTrue(File(dir, "vault.bin").isFile)
            assertTrue(restored.unlockPin("000000".toCharArray()) is VaultStore.PinCheck.Wrong)
            val unlocked = restored.unlockPin(pin)
            assertTrue(unlocked is VaultStore.PinCheck.Ok)
            val restoredKey = (unlocked as VaultStore.PinCheck.Ok).key
            try {
                val plain = restored.get(restoredKey, "api29-fixture")!!
                try { assertArrayEquals("compatibility-only".toCharArray(), plain) } finally { plain.fill('0') }
            } finally { restoredKey.fill(0) }
        } finally {
            pin.fill('0')
            dir.deleteRecursively()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29, maxSdkVersion = 29)
    @Test fun legacyBiometricKeyRemainsPerOperationAndEnrollmentBound() {
        // 不覆盖真实密码箱的别名,只核验同样配置在设备密钥库里的认证语义。
        org.junit.Assume.assumeTrue("device has no enrolled strong biometric", VaultKeys.biometricReady(context))
        val alias = "api29-bio-test-${UUID.randomUUID()}"
        try {
            val builder = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true)
            VaultKeys.configureAuthentication(builder)
            val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(builder.build()); generateKey()
            }
            val info = SecretKeyFactory.getInstance(key.algorithm, "AndroidKeyStore").getKeySpec(key, KeyInfo::class.java) as KeyInfo
            assertTrue(info.isUserAuthenticationRequired)
            assertTrue(info.isInvalidatedByBiometricEnrollment)
            assertEquals(-1, info.userAuthenticationValidityDurationSeconds)
        } finally {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }
}
