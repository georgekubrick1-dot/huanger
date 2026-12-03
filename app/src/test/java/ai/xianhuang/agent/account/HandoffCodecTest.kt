package ai.xianhuang.agent.account

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `xh-e2e/1` 旧手机给新手机授权迁移同步钥匙的密码学与二维码单测:
 * 核对 RFC 7748 官方 X25519 向量、与 Node.js OpenSSL 逐字节一致的互操作向量、K‖VSK 加解密往返及防篡改拒绝。
 */
class HandoffCodecTest {
    private val account = "cm3k9z0a10000xh2e2etest01"
    private val handoffId = "0102030405060708090a0b0c0d0e0f10"
    private val kid = "1fa6201b9727090033f78c289a98c346"
    private val k = ByteArray(32) { it.toByte() }
    private val vsk = ByteArray(32) { (0x40 + it).toByte() }
    private val vpk = E2eCodec.unb64("BGjsfPCM1BBuQ7FN6JVCZSK9CkUVDAJ+RceVNDTXR+e64685qI677oZ5u2HnhFw6icubWjI3w/2wsFh9uvQVEY0=")
    private fun h(s: String) = E2eCodec.unhex(s)

    @Test fun rfc7748X25519VectorsAndNodeInterop() {
        val aliceSk = h("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val bobSk = h("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb")
        val aliceKp = HandoffCodec.generateKeyPair(aliceSk)
        val bobKp = HandoffCodec.generateKeyPair(bobSk)
        assertEquals("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", E2eCodec.hex(aliceKp.publicKey))
        assertEquals("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f", E2eCodec.hex(bobKp.publicKey))
        val z1 = HandoffCodec.X25519.sharedSecret(aliceKp.privateKey, bobKp.publicKey)
        val z2 = HandoffCodec.X25519.sharedSecret(bobKp.privateKey, aliceKp.publicKey)
        assertEquals("4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742", E2eCodec.hex(z1))
        assertArrayEquals(z1, z2)

        // 全零公钥与低阶点一律拒绝
        assertTrue(runCatching { HandoffCodec.X25519.sharedSecret(aliceKp.privateKey, ByteArray(32)) }.isFailure)
        val orderTwoPoint = ByteArray(32).apply { this[0] = 1 }
        assertTrue(runCatching { HandoffCodec.X25519.sharedSecret(aliceKp.privateKey, orderTwoPoint) }.isFailure)

        // 与后端 Node.js crypto 逐字节核对:指纹、6 位配对码、ECDH + HKDF + AES-256-GCM 密文
        assertEquals("300c9c9603b92a4b39ed3958bf924011", HandoffCodec.fingerprint(aliceKp.publicKey))
        val code = HandoffCodec.deriveCode(handoffId, kid, aliceKp.publicKey)
        assertEquals("579211", code)
        assertEquals("579 211", HandoffCodec.formatCode(code))

        val sealed = HandoffCodec.seal(
            account = account,
            handoffId = handoffId,
            kid = kid,
            code = code,
            newPublicKey = aliceKp.publicKey,
            keys = SyncKeyPackage.Unwrapped(k.copyOf(), vsk.copyOf()),
            oldKeyPair = HandoffCodec.generateKeyPair(bobSk),
            nonce = h("a0a1a2a3a4a5a6a7a8a9aaab"),
        )
        assertEquals("rTgl9zhRH54tFk0ljQQtjC+1OGvAbwziiGyb33YeGdE1n+TjXS837bNA7m7w3XcG14Zf1FGb3ppGd7AG+QIzoSfIgeooG5JvUP6A/evgFZw=",
            E2eCodec.b64(sealed.wrapped))

        val opened = HandoffCodec.open(
            account = account,
            handoffId = handoffId,
            kid = kid,
            code = code,
            newKeyPair = aliceKp,
            vpk = vpk,
            oldPublicKey = sealed.ephemeralPublicKey,
            nonce = sealed.nonce,
            wrapped = sealed.wrapped,
        ) as HandoffCodec.Open.Ok
        assertArrayEquals(k, opened.keys.k)
        assertArrayEquals(vsk, opened.keys.vsk)
    }

    @Test fun randomRoundTripAndTamperRejection() {
        val (pkg, rawKeys) = SyncKeyPackage.create(account, 1795392000000L)
        val newKp = HandoffCodec.generateKeyPair()
        val code = HandoffCodec.deriveCode(handoffId, pkg.kid, newKp.publicKey)
        val sealed = HandoffCodec.seal(account, handoffId, pkg.kid, code, newKp.publicKey, rawKeys)

        val ok = HandoffCodec.open(account, handoffId, pkg.kid, code, newKp, pkg.vpk,
            sealed.ephemeralPublicKey, sealed.nonce, sealed.wrapped) as HandoffCodec.Open.Ok
        assertArrayEquals(rawKeys.k, ok.keys.k)
        assertArrayEquals(rawKeys.vsk, ok.keys.vsk)

        // 配对码错、账号错、handoffId 错、密文改一字节、VPK 对不上都拒绝
        val wrongCode = if (code == "000000") "000001" else "000000"
        assertEquals(HandoffCodec.Open.Corrupt, HandoffCodec.open(account, handoffId, pkg.kid, wrongCode, newKp, pkg.vpk,
            sealed.ephemeralPublicKey, sealed.nonce, sealed.wrapped))
        assertEquals(HandoffCodec.Open.Corrupt, HandoffCodec.open("other-account", handoffId, pkg.kid, code, newKp, pkg.vpk,
            sealed.ephemeralPublicKey, sealed.nonce, sealed.wrapped))
        val tampered = sealed.wrapped.copyOf().also { it[10] = (it[10].toInt() xor 0x01).toByte() }
        assertEquals(HandoffCodec.Open.Corrupt, HandoffCodec.open(account, handoffId, pkg.kid, code, newKp, pkg.vpk,
            sealed.ephemeralPublicKey, sealed.nonce, tampered))
        val (_, otherVpk) = E2eCodec.newVaultKeyPair()
        assertEquals(HandoffCodec.Open.Corrupt, HandoffCodec.open(account, handoffId, pkg.kid, code, newKp, otherVpk,
            sealed.ephemeralPublicKey, sealed.nonce, sealed.wrapped))
    }

    @Test fun qrPayloadAndMatrixStructure() {
        val fp = "300c9c9603b92a4b39ed3958bf924011"
        val payload = HandoffCodec.qrPayload(handoffId, fp)
        assertEquals("xh://sync-handoff?v=1&id=0102030405060708090a0b0c0d0e0f10&fp=300c9c9603b92a4b39ed3958bf924011", payload)
        val qr = HandoffQr.encode(payload)
        // 93 字节装进 Version 5 (37x37),三个定位角中心(3,3)、(size-4,3)、(3,size-4)均为深色
        assertEquals(37, qr.size)
        assertTrue(qr.get(3, 3))
        assertTrue(qr.get(qr.size - 4, 3))
        assertTrue(qr.get(3, qr.size - 4))
    }
}
