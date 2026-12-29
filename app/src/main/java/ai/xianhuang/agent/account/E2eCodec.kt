package ai.xianhuang.agent.account

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 云端同步端到端加密 `xh-e2e/1` 的全部密码学(纯 JVM,不碰安卓),逐字节照接口契约
 * (后端仓库 `docs/huanger-sync-e2e.md`,本仓库 ADR 0048)。服务端只做格式校验,从不解密。
 *
 * - K:账号同步钥(32 字节);由 HKDF-SHA256 派生 `K_obj`(整包、清单)、`K_chunk`(内容块的块钥)和公开的 `kid`。
 * - VSK/VPK:密码箱密钥对(P-256),条目 ECIES 封给 VPK;解开要 VSK,VSK 在每台设备上只由那台设备的 6 位数字或指纹包着。
 * - AEAD 一律 AES-256-GCM(12 字节 nonce,输出密文‖16 字节标签),AAD 是 `xh-e2e/1` 与各字段用 `\n` 连接的 UTF-8。
 * 测试向量见 `E2eCodecTest`。
 */
internal object E2eCodec {
    const val V = "xh-e2e/1"
    const val KEY_BYTES = 32
    const val NONCE_BYTES = 12
    const val KID_HEX = 32
    const val BUNDLE_BYTES = 64
    const val WRAPPED_BYTES = 80
    /** 别的客户端留下的 password 包装没带 params 时回写的默认次数(App 自己不再生成 password 包装)。 */
    const val PBKDF2_ITERATIONS = 600_000
    /** 内容块明文上限(8 MiB − 64):加 17 字节后仍不超过块接口的 8 MiB。 */
    const val CHUNK_PLAIN = 8 * 1024 * 1024 - 64
    const val CHUNK_FORMAT: Byte = 0x01
    const val ALG = "A256GCM"
    const val VAULT_ALG = "ecies-p256-hkdf-a256gcm"
    const val CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    const val RECOVERY_CHARS = 24
    const val RECOVERY_BYTES = 15
    private val random = SecureRandom()
    private val ZERO_NONCE = ByteArray(NONCE_BYTES)

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also(random::nextBytes)

    // ---------- 原语 ----------

    fun hmac(key: ByteArray, vararg data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256")); data.forEach(::update); doFinal()
    }

    /** RFC 5869 HKDF-SHA256;salt 为 null 时等于 32 个 0 字节。 */
    fun hkdf(ikm: ByteArray, info: String, length: Int = 32, salt: ByteArray? = null): ByteArray {
        require(length in 1..255 * 32)
        val prk = hmac(salt ?: ByteArray(32), ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var pos = 0
        var i = 1
        while (pos < length) {
            t = hmac(prk, t, info.toByteArray(Charsets.UTF_8), byteArrayOf(i.toByte()))
            val n = minOf(t.size, length - pos)
            System.arraycopy(t, 0, out, pos, n)
            pos += n; i++
        }
        prk.fill(0)
        return out
    }

    fun sha256(data: ByteArray, off: Int = 0, len: Int = data.size): ByteArray =
        MessageDigest.getInstance("SHA-256").run { update(data, off, len); digest() }

    fun hex(b: ByteArray) = buildString(b.size * 2) { b.forEach { append("%02x".format(it.toInt() and 0xff)) } }
    fun unhex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
    fun unb64(s: String): ByteArray = Base64.getDecoder().decode(s)

    /** AAD:`xh-e2e/1` + 各字段,单个 `\n` 连接,末尾没有换行。字段里不许有 `\n`。 */
    fun aad(vararg fields: String): ByteArray {
        require(fields.none { '\n' in it }) { "aad field contains newline" }
        return (listOf(V) + fields).joinToString("\n").toByteArray(Charsets.UTF_8)
    }

    fun gcmSeal(key: ByteArray, nonce: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray {
        require(key.size == KEY_BYTES && nonce.size == NONCE_BYTES)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        return c.doFinal(plain)
    }

    /** 解不开抛 [javax.crypto.AEADBadTagException]。 */
    fun gcmOpen(key: ByteArray, nonce: ByteArray, ct: ByteArray, aad: ByteArray): ByteArray {
        require(key.size == KEY_BYTES && nonce.size == NONCE_BYTES && ct.size >= 16)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        return c.doFinal(ct)
    }

    // ---------- 子钥 ----------

    class Keys(k: ByteArray) {
        init { require(k.size == KEY_BYTES) }
        val obj: ByteArray = hkdf(k, "$V object")
        val chunk: ByteArray = hkdf(k, "$V chunk")
        val kid: String = hex(hkdf(k, "$V kid", 16))
        fun wipe() { obj.fill(0); chunk.fill(0) }
    }

    fun kid(k: ByteArray): String = hex(hkdf(k, "$V kid", 16))

    // ---------- enc 对象 ----------

    data class Enc(val kid: String, val nonce: ByteArray, val ct: ByteArray) {
        fun json(): JsonObject = buildJsonObject {
            put("v", 1); put("alg", ALG); put("kid", kid); put("nonce", b64(nonce)); put("ct", b64(ct))
        }
        companion object {
            private val KID = Regex("^[0-9a-f]{32}$")
            /** 不认得的版本、算法或格式抛 [E2eFormat]。 */
            fun parse(o: JsonObject): Enc {
                fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
                if ((o["v"] as? JsonPrimitive)?.intOrNull != 1) throw E2eFormat("enc version")
                if (s("alg") != ALG) throw E2eFormat("enc alg")
                val kid = s("kid")?.takeIf(KID::matches) ?: throw E2eFormat("enc kid")
                val nonce = runCatching { unb64(s("nonce")!!) }.getOrNull()?.takeIf { it.size == NONCE_BYTES } ?: throw E2eFormat("enc nonce")
                val ct = runCatching { unb64(s("ct")!!) }.getOrNull()?.takeIf { it.size >= 17 } ?: throw E2eFormat("enc ct")
                return Enc(kid, nonce, ct)
            }
        }
        override fun equals(other: Any?) = other is Enc && kid == other.kid && nonce.contentEquals(other.nonce) && ct.contentEquals(other.ct)
        override fun hashCode() = kid.hashCode()
    }

    fun blobAad(account: String, kind: String, kid: String, updatedAt: Long) = aad(account, kind, kind, kid, updatedAt.toString())
    fun manifestAad(account: String, backupId: String, kid: String, writtenAt: Long) = aad(account, "manifest", backupId, kid, writtenAt.toString())
    fun chunkAad(account: String) = aad(account, "chunk")

    fun sealObject(keys: Keys, plain: ByteArray, aad: ByteArray, nonce: ByteArray = randomBytes(NONCE_BYTES)): Enc =
        Enc(keys.kid, nonce, gcmSeal(keys.obj, nonce, plain, aad))

    /** kid 不是当前这把 K 抛 [E2eKeyMismatch];内容被改、挪了地方抛 AEADBadTagException。 */
    fun openObject(keys: Keys, enc: Enc, aad: ByteArray): ByteArray {
        if (enc.kid != keys.kid) throw E2eKeyMismatch(enc.kid)
        return gcmOpen(keys.obj, enc.nonce, enc.ct, aad)
    }

    // ---------- 内容块 ----------

    /** 一块:[id] = hex(SHA-256(block)),[key] 是块钥(写进加密清单),[block] 上传的字节。 */
    class Chunk(val id: String, val key: ByteArray, val block: ByteArray, val plainLen: Int)

    fun sealChunk(keys: Keys, account: String, plain: ByteArray, off: Int = 0, len: Int = plain.size - off): Chunk {
        require(len in 1..CHUNK_PLAIN)
        val p = if (off == 0 && len == plain.size) plain else plain.copyOfRange(off, off + len)
        val ck = hmac(keys.chunk, p)
        val block = byteArrayOf(CHUNK_FORMAT) + gcmSeal(ck, ZERO_NONCE, p, chunkAad(account))
        return Chunk(hex(sha256(block)), ck, block, len)
    }

    /** 下载的块:核 SHA-256 = [id]、解开、再核 HMAC(K_chunk, 明文) = [key];任何一步不对抛 [E2eFormat] 或 AEADBadTagException。 */
    fun openChunk(keys: Keys, account: String, id: String, key: ByteArray, block: ByteArray): ByteArray {
        if (hex(sha256(block)) != id) throw E2eFormat("chunk hash")
        if (block.isEmpty() || block[0] != CHUNK_FORMAT) throw E2eFormat("chunk format")
        val plain = gcmOpen(key, ZERO_NONCE, block.copyOfRange(1, block.size), chunkAad(account))
        if (!MessageDigest.isEqual(hmac(keys.chunk, plain), key)) throw E2eFormat("chunk key")
        return plain
    }

    // ---------- 密钥包 ----------

    fun recoveryWrapKey(normalizedCode: String, salt: ByteArray): ByteArray =
        hkdf(normalizedCode.toByteArray(Charsets.US_ASCII), "$V recovery-wrap", 32, salt)

    fun keysAad(account: String, method: String, kid: String) = aad(account, "keys", method, kid)

    // ---------- 恢复码 ----------

    /** 15 字节 → 24 个 Crockford Base32 字符(高位在前),显示成 `XXXX-XXXX-…`。 */
    fun recoveryCode(bytes: ByteArray): String {
        require(bytes.size == RECOVERY_BYTES)
        val n = BigInteger(1, bytes)
        val chars = (0 until RECOVERY_CHARS).map { i -> CROCKFORD[n.shiftRight((RECOVERY_CHARS - 1 - i) * 5).toInt() and 31] }
        return chars.chunked(4).joinToString("-") { it.joinToString("") }
    }

    /** 用户输入的恢复码规范化:NFKC → 大写 → 去 `-` 和空白 → O→0、I/L→1;不是正好 24 个合法字符为 null。 */
    fun normalizeRecovery(input: String): String? {
        val s = Normalizer.normalize(input, Normalizer.Form.NFKC).uppercase()
            .filterNot { it == '-' || it.isWhitespace() }
            .map { when (it) { 'O' -> '0'; 'I', 'L' -> '1'; else -> it } }.joinToString("")
        return s.takeIf { it.length == RECOVERY_CHARS && it.all { c -> c in CROCKFORD } }
    }

    // ---------- P-256 与密码箱条目 ----------

    private val p256: ECParameterSpec by lazy {
        AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java)
    }

    private fun unsigned32(n: BigInteger): ByteArray {
        val b = n.toByteArray()
        return when {
            b.size == 32 -> b
            b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
            else -> ByteArray(32 - b.size) + b
        }
    }

    fun publicKey(raw: ByteArray): ECPublicKey {
        require(raw.size == 65 && raw[0] == 0x04.toByte()) { "bad public key" }
        val point = ECPoint(BigInteger(1, raw.copyOfRange(1, 33)), BigInteger(1, raw.copyOfRange(33, 65)))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, p256)) as ECPublicKey
    }

    fun privateKey(scalar: ByteArray): ECPrivateKey {
        require(scalar.size == 32)
        return KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, scalar), p256)) as ECPrivateKey
    }

    fun encodePublic(k: ECPublicKey): ByteArray = byteArrayOf(4) + unsigned32(k.w.affineX) + unsigned32(k.w.affineY)

    /** 新的密码箱密钥对:(VSK 32 字节大端标量, VPK 65 字节未压缩点)。 */
    fun newVaultKeyPair(): Pair<ByteArray, ByteArray> {
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()
        return unsigned32((kp.private as ECPrivateKey).s) to encodePublic(kp.public as ECPublicKey)
    }

    fun vkid(vpk: ByteArray): String = hex(sha256(vpk).copyOf(16))

    fun ecdh(scalar: ByteArray, peer: ByteArray): ByteArray = KeyAgreement.getInstance("ECDH").run {
        init(privateKey(scalar)); doPhase(publicKey(peer), true); generateSecret()
    }

    /** VSK·G 是不是 VPK:取一把临时钥,两边 ECDH 相同即是(JCA 没有直接的标量乘法)。 */
    fun vaultPairMatches(vsk: ByteArray, vpk: ByteArray): Boolean = runCatching {
        val (e, epk) = newVaultKeyPair()
        try { MessageDigest.isEqual(ecdh(vsk, epk), ecdh(e, vpk)) } finally { e.fill(0) }
    }.getOrDefault(false)

    fun vaultEntryAad(account: String, name: String, vkid: String) = aad(account, "vault-entry", name, vkid)

    /** 把一项密码箱明文封给 VPK:`EPK(65) ‖ nonce(12) ‖ 密文‖标签`。[secret] 由调用方清零。 */
    fun sealVaultEntry(vpk: ByteArray, account: String, name: String, secret: ByteArray): ByteArray {
        val (e, epk) = newVaultKeyPair()
        try { return sealVaultEntryWith(e, epk, randomBytes(NONCE_BYTES), vpk, account, name, secret) } finally { e.fill(0) }
    }

    internal fun sealVaultEntryWith(e: ByteArray, epk: ByteArray, nonce: ByteArray, vpk: ByteArray, account: String, name: String, secret: ByteArray): ByteArray {
        val z = ecdh(e, vpk)
        val ek = hkdf(z, "$V vault-entry", 32, epk)
        try {
            return epk + nonce + gcmSeal(ek, nonce, secret, vaultEntryAad(account, name, vkid(vpk)))
        } finally { z.fill(0); ek.fill(0) }
    }

    /** 用 VSK 解开一项;返回的明文由调用方清零。 */
    fun openVaultEntry(vsk: ByteArray, vpk: ByteArray, account: String, name: String, sealed: ByteArray): ByteArray {
        if (sealed.size < 65 + NONCE_BYTES + 16) throw E2eFormat("sealed too short")
        val epk = sealed.copyOfRange(0, 65)
        val nonce = sealed.copyOfRange(65, 65 + NONCE_BYTES)
        val z = ecdh(vsk, epk)
        val ek = hkdf(z, "$V vault-entry", 32, epk)
        try {
            return gcmOpen(ek, nonce, sealed.copyOfRange(65 + NONCE_BYTES, sealed.size), vaultEntryAad(account, name, vkid(vpk)))
        } finally { z.fill(0); ek.fill(0) }
    }
}

/** 格式不对(版本、长度、哈希):当坏包丢掉,不是「密码错」。 */
internal class E2eFormat(what: String) : IllegalStateException("e2e format: $what")
/** 密文用的不是本机这把 K(别的设备重置过):[kid] 是密文上的。 */
internal class E2eKeyMismatch(val kid: String) : IllegalStateException("e2e key changed")
