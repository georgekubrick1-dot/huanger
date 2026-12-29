package ai.xianhuang.agent.account

import ai.xianhuang.agent.settings.KeyCipher
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.security.MessageDigest
import javax.crypto.AEADBadTagException

/**
 * 账号同步钥 K 与密码箱私钥 VSK 的密钥包(`/v1/huanger/sync/keys`,契约第 2 节):
 * 服务端只存被 24 位恢复码包起来的 `K‖VSK`(64 字节),解不开。纯 JVM,单测用契约向量。
 *
 * ADR 0048「16:04 修订」:没有同步密码。App 不再生成 [password] 包装(契约 2.3 改为可选);别的客户端建的包里如果带着,
 * 解析时照收、原样保留,但本机不用它解锁。
 */
internal class SyncKeyPackage(
    val kid: String,
    val vpk: ByteArray,
    val recovery: Wrap,
    val updatedAt: Long,
    val password: Wrap? = null,
) {
    /** 一种包法:[kdf] `hkdf-sha256`(恢复码),或别的客户端留下的 `pbkdf2-sha256`/`argon2id`(密码,本机不用)。 */
    class Wrap(val kdf: String, val salt: ByteArray, val nonce: ByteArray, val wrapped: ByteArray, val iterations: Int? = null, val params: JsonObject? = null)

    val vkid: String get() = E2eCodec.vkid(vpk)

    fun json(baseVersion: Long?): JsonObject = buildJsonObject {
        put("v", 1); put("kid", kid)
        put("baseVersion", baseVersion?.let(::JsonPrimitive) ?: JsonNull)
        put("vault", buildJsonObject { put("alg", E2eCodec.VAULT_ALG); put("vkid", vkid); put("publicKey", E2eCodec.b64(vpk)) })
        password?.let { pw -> put("password", buildJsonObject {
            put("kdf", pw.kdf); put("salt", E2eCodec.b64(pw.salt))
            put("params", pw.params ?: buildJsonObject { put("iterations", pw.iterations ?: E2eCodec.PBKDF2_ITERATIONS) })
            put("nonce", E2eCodec.b64(pw.nonce)); put("wrapped", E2eCodec.b64(pw.wrapped))
        }) }
        put("recovery", buildJsonObject {
            put("kdf", recovery.kdf); put("salt", E2eCodec.b64(recovery.salt))
            put("nonce", E2eCodec.b64(recovery.nonce)); put("wrapped", E2eCodec.b64(recovery.wrapped))
        })
        put("updatedAt", updatedAt)
    }

    /** 解开得到的东西:K 与 VSK,用完调用方 [wipe]。 */
    class Unwrapped(val k: ByteArray, val vsk: ByteArray) {
        fun wipe() { k.fill(0); vsk.fill(0) }
    }

    sealed interface Unlock {
        class Ok(val keys: Unwrapped) : Unlock
        /** 恢复码不对。 */
        data object Wrong : Unlock
        /** 包是新算法(argon2id 等),这个版本不认得:提示升级,不算错。 */
        data object Unsupported : Unlock
        /** 解开了但 kid 或 VPK 对不上:包坏了(不是密码错)。 */
        data object Corrupt : Unlock
    }

    /** [code] 是用户原样输入;格式不对的应先由 [E2eCodec.normalizeRecovery] 当场提示,这里按错处理。 */
    fun unlockRecovery(account: String, code: String): Unlock {
        val w = recovery
        if (w.kdf != HKDF) return Unlock.Unsupported
        val norm = E2eCodec.normalizeRecovery(code) ?: return Unlock.Wrong
        val key = E2eCodec.recoveryWrapKey(norm, w.salt)
        try { return open(key, w, account, "recovery") } finally { key.fill(0) }
    }

    private fun open(key: ByteArray, w: Wrap, account: String, method: String): Unlock {
        val bundle = try { E2eCodec.gcmOpen(key, w.nonce, w.wrapped, E2eCodec.keysAad(account, method, kid)) } catch (_: AEADBadTagException) { return Unlock.Wrong }
        if (bundle.size != E2eCodec.BUNDLE_BYTES) { bundle.fill(0); return Unlock.Corrupt }
        val k = bundle.copyOfRange(0, 32); val vsk = bundle.copyOfRange(32, 64); bundle.fill(0)
        if (E2eCodec.kid(k) != kid || !E2eCodec.vaultPairMatches(vsk, vpk)) { k.fill(0); vsk.fill(0); return Unlock.Corrupt }
        return Unlock.Ok(Unwrapped(k, vsk))
    }

    /**
     * 换恢复码:只重包恢复码那一份(新盐、新 nonce),kid、VPK 不变;旧恢复码随即作废。[keys] 必须是这个包的 K 和 VSK。
     * 别的客户端留下的 password 包装一并去掉(App 不再维护它,留着就成了另一把能解开的旧钥匙)。
     */
    fun withRecovery(account: String, keys: Unwrapped, code: String, now: Long): SyncKeyPackage {
        require(E2eCodec.kid(keys.k) == kid && E2eCodec.vaultPairMatches(keys.vsk, vpk)) { "keys do not match package" }
        return SyncKeyPackage(kid, vpk, wrapRecovery(account, kid, keys, code), now)
    }

    companion object {
        const val HKDF = "hkdf-sha256"

        private fun bundle(keys: Unwrapped) = keys.k + keys.vsk

        fun wrapRecovery(account: String, kid: String, keys: Unwrapped, code: String,
                         salt: ByteArray = E2eCodec.randomBytes(16), nonce: ByteArray = E2eCodec.randomBytes(12)): Wrap {
            val norm = requireNotNull(E2eCodec.normalizeRecovery(code)) { "bad recovery code" }
            val key = E2eCodec.recoveryWrapKey(norm, salt)
            val b = bundle(keys)
            try { return Wrap(HKDF, salt, nonce, E2eCodec.gcmSeal(key, nonce, b, E2eCodec.keysAad(account, "recovery", kid))) }
            finally { key.fill(0); b.fill(0) }
        }

        /** 新的 24 位恢复码(显示形式)。 */
        fun newRecoveryCode(): String = E2eCodec.recoveryCode(E2eCodec.randomBytes(E2eCodec.RECOVERY_BYTES))

        /** 首次开启或重置:新 K、新密码箱密钥对、新恢复码。返回 (包, 解开的钥, 恢复码显示形式)。只有恢复码包装。 */
        fun create(account: String, now: Long): Triple<SyncKeyPackage, Unwrapped, String> {
            val k = E2eCodec.randomBytes(32)
            val (vsk, vpk) = E2eCodec.newVaultKeyPair()
            val keys = Unwrapped(k, vsk)
            val code = newRecoveryCode()
            val kid = E2eCodec.kid(k)
            return Triple(SyncKeyPackage(kid, vpk, wrapRecovery(account, kid, keys, code), now), keys, code)
        }

        /** `GET /sync/keys` 的 `keys` 或 `PUT` 的请求体;格式不对抛 [E2eFormat]。 */
        fun parse(o: JsonObject): SyncKeyPackage {
            fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
            fun JsonObject.o(k: String) = this[k] as? JsonObject ?: throw E2eFormat(k)
            fun bytes(v: String?, n: IntRange, what: String) = runCatching { E2eCodec.unb64(v!!) }.getOrNull()?.takeIf { it.size in n } ?: throw E2eFormat(what)
            if ((o["v"] as? JsonPrimitive)?.intOrNull != 1) throw E2eFormat("keys version")
            val kid = o.s("kid")?.takeIf { Regex("^[0-9a-f]{32}$").matches(it) } ?: throw E2eFormat("kid")
            val vault = o.o("vault")
            if (vault.s("alg") != E2eCodec.VAULT_ALG) throw E2eFormat("vault alg")
            val vpk = bytes(vault.s("publicKey"), 65..65, "vault key")
            if (vault.s("vkid") != E2eCodec.vkid(vpk)) throw E2eFormat("vkid")
            val rc = o.o("recovery")
            // password 可选(契约 2.3 修订):没带或 null 都行;带了照收、原样保留
            val pwWrap = (o["password"] as? JsonObject)?.let { pw ->
                val params = pw["params"] as? JsonObject
                Wrap(pw.s("kdf") ?: throw E2eFormat("kdf"), bytes(pw.s("salt"), 16..32, "salt"), bytes(pw.s("nonce"), 12..12, "nonce"),
                    bytes(pw.s("wrapped"), 80..80, "wrapped"), (params?.get("iterations") as? JsonPrimitive)?.intOrNull, params)
            }
            val rcWrap = Wrap(rc.s("kdf") ?: throw E2eFormat("kdf"), bytes(rc.s("salt"), 16..32, "salt"), bytes(rc.s("nonce"), 12..12, "nonce"),
                bytes(rc.s("wrapped"), 80..80, "wrapped"))
            return SyncKeyPackage(kid, vpk, rcWrap, (o["updatedAt"] as? JsonPrimitive)?.longOrNull ?: 0L, pwWrap)
        }
    }
}

/** `GET /sync/keys`:账号的加密状态。 */
internal data class SyncKeyState(val state: String, val version: Long, val keys: SyncKeyPackage?) {
    val encrypted: Boolean get() = state == MIGRATING || state == E2E
    companion object {
        const val NONE = "none"
        const val MIGRATING = "migrating"
        const val E2E = "e2e"
        fun parse(o: JsonObject): SyncKeyState = SyncKeyState(
            (o["state"] as? JsonPrimitive)?.contentOrNull ?: NONE,
            (o["version"] as? JsonPrimitive)?.longOrNull ?: 0L,
            (o["keys"] as? JsonObject)?.let(SyncKeyPackage::parse),
        )
    }
}

/**
 * 本机缓存的 K(契约 6.3、ADR「本机缓存」):`no_backup/sync/<账号哈希>.bin`,用密钥库钥匙 `huanger-sync`
 * (不要用户验证,后台同步要用)包着,不进 Auto Backup。里面只有 K 和 kid;VSK 不缓存明文,K 和 VSK 另由二次验证密码解开的
 * 密码箱数据钥包着(`VaultStore.adoptSyncKeys`),换恢复码时用那一份。
 * 还记着每类见过的最大 `updatedAt`(防服务端回滚)。
 */
internal class SyncKeyCache(private val dir: File, private val outer: KeyCipher) {
    private fun file(account: String) = File(dir, name(account) + ".bin")
    private fun seenFile(account: String) = File(dir, name(account) + ".seen")
    private fun name(account: String) = E2eCodec.hex(MessageDigest.getInstance("SHA-256").digest(account.toByteArray()).copyOf(16))

    /** 本机有没有这个账号的 K;读不出(密钥库钥匙没了)当作没有。返回 K(调用方用完清零)和 kid。 */
    fun load(account: String): Pair<ByteArray, String>? {
        val f = file(account).takeIf { it.isFile } ?: return null
        val plain = runCatching { outer.decrypt(f.readBytes()) }.getOrNull() ?: return null
        try {
            if (plain.size != 32 + 32) return null
            val k = plain.copyOfRange(0, 32)
            val kid = String(plain, 32, 32, Charsets.US_ASCII)
            if (E2eCodec.kid(k) != kid) { k.fill(0); return null }
            return k to kid
        } finally { plain.fill(0) }
    }

    fun kid(account: String): String? = load(account)?.let { (k, kid) -> k.fill(0); kid }

    fun save(account: String, k: ByteArray) {
        dir.mkdirs()
        val plain = k + E2eCodec.kid(k).toByteArray(Charsets.US_ASCII)
        val tmp = File(dir, name(account) + ".tmp")
        try { tmp.writeBytes(outer.encrypt(plain)) } finally { plain.fill(0) }
        if (!tmp.renameTo(file(account))) { file(account).delete(); check(tmp.renameTo(file(account))) { "sync key write failed" } }
    }

    /** 别的设备重置了(409 key_changed)或用户退出同步:丢掉本机的 K 和见过的时间。 */
    fun forget(account: String) { file(account).delete(); seenFile(account).delete() }

    /** 每类见过的最大 updatedAt:比它旧的云端包不覆盖本机(服务端能回滚到旧密文)。 */
    fun seen(account: String, kind: String): Long = seenMap(account)[kind] ?: 0L

    fun markSeen(account: String, kind: String, at: Long) {
        val m = seenMap(account).toMutableMap()
        if ((m[kind] ?: 0L) >= at) return
        m[kind] = at
        dir.mkdirs()
        seenFile(account).writeText(m.entries.joinToString("\n") { "${it.key}=${it.value}" })
    }

    private fun seenMap(account: String): Map<String, Long> = runCatching {
        seenFile(account).takeIf { it.isFile }?.readLines()?.mapNotNull { l ->
            val i = l.indexOf('='); if (i <= 0) null else l.substring(0, i) to (l.substring(i + 1).toLongOrNull() ?: return@mapNotNull null)
        }?.toMap()
    }.getOrNull().orEmpty()

    companion object {
        const val DIR = "sync"
        const val ALIAS = "huanger-sync"
    }
}

/** 本机解析一个 JSON 元素为对象,失败抛 [E2eFormat]。 */
internal fun JsonElement.objOrFormat(what: String): JsonObject = runCatching { jsonObject }.getOrNull() ?: throw E2eFormat(what)
