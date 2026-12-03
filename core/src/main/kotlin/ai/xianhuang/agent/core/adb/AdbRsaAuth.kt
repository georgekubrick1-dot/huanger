package ai.xianhuang.agent.core.adb

import javax.crypto.Cipher

/**
 * 老式 adb RSA 认证的签名:adbd 用 RSA_verify(NID_sha1, token, …) 核对,也就是把 20 字节令牌当作 SHA-1 摘要,
 * 包上 SHA-1 的 DigestInfo 前缀后做 PKCS#1 v1.5 私钥运算。
 */
object AdbRsaAuth {
    private val SHA1_DIGEST_INFO = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
    )

    fun sign(identity: AdbIdentity, token: ByteArray): ByteArray {
        val c = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        c.init(Cipher.ENCRYPT_MODE, identity.keyPair.private)
        return c.doFinal(SHA1_DIGEST_INFO + token)
    }
}
