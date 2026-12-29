package ai.xianhuang.agent.vault

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 密码箱的加解密(纯 JVM,安卓密钥库那一层在 [VaultKeys]):每个密码箱一把随机的数据钥 K(AES-256),
 * 每一项用 K 做 AES-GCM、条目名字作附加认证数据(换名字解不开);K 本身由验证方式包一层:
 * 6 位数字时用 PBKDF2-HMAC-SHA256 从数字派生的钥匙包,指纹时用绑定了生物识别的密钥库钥匙包。
 * 明文与 K 都是数组,用完调用方清零;这里不生成 String。
 */
internal object VaultCrypto {
    const val PBKDF2_ITERATIONS = 120_000
    private const val KEY_BYTES = 32
    const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also(random::nextBytes)

    fun newDataKey(): ByteArray = randomBytes(KEY_BYTES)

    /** 从 6 位数字派生包 K 的钥匙;[pin] 由调用方清零。 */
    fun pinKey(pin: CharArray, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): SecretKey {
        val spec = PBEKeySpec(pin, salt, iterations, KEY_BYTES * 8)
        try {
            val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            try { return SecretKeySpec(raw.copyOf(), "AES") } finally { raw.fill(0) }
        } finally {
            spec.clearPassword()
        }
    }

    /** 12 字节 IV + 密文(含标签)。 */
    fun seal(key: SecretKey, plain: ByteArray, aad: ByteArray? = null): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, randomBytes(IV_BYTES)))
        aad?.let(c::updateAAD)
        return c.iv + c.doFinal(plain)
    }

    /** 解不开(钥匙不对、被改过)抛 [javax.crypto.AEADBadTagException]。 */
    fun open(key: SecretKey, data: ByteArray, aad: ByteArray? = null): ByteArray {
        require(data.size > IV_BYTES) { "ciphertext too short" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, data, 0, IV_BYTES))
        aad?.let(c::updateAAD)
        return c.doFinal(data, IV_BYTES, data.size - IV_BYTES)
    }

    /** 用 K 做钥匙(不留 K 的副本以外的东西;SecretKeySpec 会复制一份,用完调用方别再用它)。 */
    fun dataKey(k: ByteArray): SecretKey = SecretKeySpec(k, "AES")

    /** 字 → UTF-8 字节,不经 String;中间缓冲清零。 */
    fun utf8(chars: CharArray): ByteArray {
        val enc = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val bb = enc.encode(CharBuffer.wrap(chars))
        val out = ByteArray(bb.remaining()).also { bb.get(it) }
        if (bb.hasArray()) bb.array().fill(0)
        return out
    }

    /** UTF-8 字节 → 字,不经 String;中间缓冲清零。 */
    fun chars(bytes: ByteArray): CharArray {
        val dec = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val cb = dec.decode(ByteBuffer.wrap(bytes))
        val out = CharArray(cb.remaining()).also { cb.get(it) }
        if (cb.hasArray()) cb.array().fill('\u0000')
        return out
    }
}
