package ai.xianhuang.agent.vault

import android.content.Context
import androidx.biometric.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * 密码箱在安卓密钥库里的两把钥匙:包整个文件的 [FILE_ALIAS](不要验证,只防文件被拷走),
 * 指纹模式下包数据钥的 [BIO_ALIAS](每次用都要系统强生物识别验证;手机上新加或删掉指纹后系统作废它)。
 * 用平台 CryptoObject 逐次授权;AndroidX 只负责兼容旧系统的强生物识别能力判断。
 */
internal object VaultKeys {
    const val FILE_ALIAS = "huanger-vault-file"
    const val BIO_ALIAS = "huanger-vault-bio"
    private const val GCM = "AES/GCM/NoPadding"

    /** 这台手机能用强生物识别(有硬件、录过指纹或面容)。 */
    fun biometricReady(context: Context): Boolean =
        BiometricManager.from(context)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun newBioKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(
            KeyGenParameterSpec.Builder(BIO_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .apply { configureAuthentication(this) }
                .setInvalidatedByBiometricEnrollment(true)
                .build(),
        )
        generateKey()
    }

    internal fun configureAuthentication(builder: KeyGenParameterSpec.Builder) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            // API 29 的 -1 表示每次 CryptoObject 操作都需生物识别,不允许凭据有效期复用。
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
    }

    /** 首次设置:新建绑定指纹的钥匙,给出要交给 BiometricPrompt 的加密 Cipher。 */
    fun setupCipher(): Cipher {
        deleteBioKey()
        return Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, newBioKey()) }
    }

    /** 解开数据钥用的解密 Cipher;钥匙被系统作废(指纹变了)时抛 [KeyPermanentlyInvalidatedException],没有钥匙时为 null。 */
    fun unlockCipher(iv: ByteArray): Cipher? {
        val key = keyStore().getKey(BIO_ALIAS, null) as? SecretKey ?: return null
        return Cipher.getInstance(GCM).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)) }
    }

    fun deleteBioKey() { runCatching { keyStore().deleteEntry(BIO_ALIAS) } }

    sealed interface Bio {
        class Ok(val cipher: Cipher) : Bio
        data object Cancelled : Bio
        data class Error(val code: Int) : Bio
    }

    /** 弹系统的指纹框;用户取消或出错不抛,按结果返回。要在主线程调。 */
    suspend fun authenticate(context: Context, title: String, subtitle: String, negative: String, cipher: Cipher): Bio =
        suspendCancellableCoroutine { cont ->
            val cancel = CancellationSignal()
            cont.invokeOnCancellation { cancel.cancel() }
            val prompt = BiometricPrompt.Builder(context)
                .setTitle(title).setSubtitle(subtitle)
                .setNegativeButton(negative, context.mainExecutor) { _, _ -> if (cont.isActive) cont.resume(Bio.Cancelled) }
                .apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG)
                    }
                    setConfirmationRequired(true)
                }
                .build()
            prompt.authenticate(BiometricPrompt.CryptoObject(cipher), cancel, context.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val c = result.cryptoObject?.cipher
                    if (cont.isActive) cont.resume(if (c != null) Bio.Ok(c) else Bio.Error(-1))
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (!cont.isActive) return
                    val cancelled = errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                    cont.resume(if (cancelled) Bio.Cancelled else Bio.Error(errorCode))
                }
            })
        }
}
