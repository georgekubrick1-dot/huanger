package ai.xianhuang.agent.vault

import ai.xianhuang.agent.core.vault.VaultKind
import ai.xianhuang.agent.core.vault.VaultLockout
import ai.xianhuang.agent.settings.KeyCipher
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher

/**
 * 密码箱的本机存储(设计见 docs/dev/vault.md)。一个文件 `no_backup/vault/vault.bin`:不在 files 下,不进 Auto Backup
 * (清单里 allowBackup 也是 false)、云端同步、导出对话和上传给开发者都不碰这个目录。整份再用密钥库里的钥匙
 * (`huanger-vault-file`,[outer])包一层,条目名字和错误次数也不以明文落盘。
 *
 * 里面:验证方式、包着的数据钥 K、6 位数字的盐和错误次数、每一项(名字、用途、用 K 加密的密码)。没有任何读出全部明文的入口:
 * 一次只按名字解开一项,解开要 K,K 要用户这一次的验证。列出([listed])和按条删([delete])只碰名字和用途,不用 K、不解密。
 */
class VaultStore internal constructor(
    private val dir: File,
    private val outer: KeyCipher,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    enum class Mode { Pin, Biometric }

    /**
     * [kind] 是 [VaultKind.wire];0.6.19 以前存的没有这一项,都是数字密码。云端那份叫 `type`(`digits`/`text`)+ `category`,
     * 进出时在 `VaultSyncPayload` 映射,本机只认 [kind]。
     * [blob] 是本机数据钥 K 加密的那份;从云端恢复来的条目只有 [sealed](封给密码箱公钥 VPK 的那份,ADR 0048,契约 4.5),[blob] 为空。
     * [updatedAt] 用于多设备按名字后写赢。
     */
    @Serializable
    private data class Entry(
        val name: String, val purpose: String? = null, val blob: String? = null, val kind: String? = null,
        val sealed: String? = null, val updatedAt: Long = 0,
    )

    @Serializable
    private data class Data(
        val mode: String,
        /** 6 位校验码的盐;0.6.18 以前只用指纹建的箱为空。 */
        val salt: String? = null,
        /** 包着的 K:[mode] 为 pin 时是 PBKDF2 钥匙做的 AES-GCM;为 biometric(0.6.18 以前只用指纹建的箱)时是指纹钥匙加密的(IV 在 [iv])。 */
        val wrapped: String,
        val iv: String? = null,
        /** 0.6.19 起:用户另开的指纹验证,指纹钥匙另包一份 K(IV 在 [bioIv]);没开为 null。6 位校验码那份始终在。 */
        val bioWrapped: String? = null,
        val bioIv: String? = null,
        val iterations: Int = VaultCrypto.PBKDF2_ITERATIONS,
        val failures: Int = 0,
        val lastFailureAt: Long = 0,
        val entries: List<Entry> = emptyList(),
        /** 云端同步:用本机 K 包着的密码箱私钥 VSK 和同步钥(只在二次验证后解开),VSK 的公钥、账号;没开同步为空。 */
        val vsk: String? = null,
        val syncKey: String? = null,
        val vpk: String? = null,
        val account: String? = null,
        /** 设置里删掉的条目:名字 → 删除时刻(云端墓碑,保留 180 天)。 */
        val tombs: Map<String, Long> = emptyMap(),
    )

    private val file = File(dir, FILE)
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var cache: Data? = null

    private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)
    private fun unb64(s: String) = Base64.getDecoder().decode(s)

    @Synchronized private fun load(): Data? {
        cache?.let { return it }
        if (!file.isFile) return null
        val plain = outer.decrypt(file.readBytes())
        try {
            return json.decodeFromString(Data.serializer(), plain.toString(Charsets.UTF_8)).also { cache = it }
        } finally { plain.fill(0) }
    }

    @Synchronized private fun store(d: Data) {
        dir.mkdirs()
        val bytes = json.encodeToString(Data.serializer(), d).toByteArray(Charsets.UTF_8)
        val tmp = File(dir, "$FILE.tmp")
        try {
            tmp.writeBytes(outer.encrypt(bytes))
        } finally { bytes.fill(0) }
        if (!tmp.renameTo(file)) { file.delete(); check(tmp.renameTo(file)) { "vault write failed" } }
        cache = d
    }

    /** 文件在却读不出来(密钥库的钥匙没了、文件坏了)时抛异常;没设置过为 null。 */
    fun mode(): Mode? = load()?.let { when (it.mode) { BIO -> Mode.Biometric; PENDING -> null; else -> Mode.Pin } }

    /** 有 6 位校验码(0.6.19 起新建的都有;0.6.18 以前只用指纹建的没有,下次存时补设)。 */
    fun hasPin(): Boolean = load()?.let { it.mode == PIN } == true

    /** 能用指纹验证:0.6.18 以前的指纹箱,或用户另开了指纹。 */
    fun fingerprintOn(): Boolean = load()?.let { it.mode == BIO || it.bioWrapped != null } == true

    fun names(): List<String> = load()?.entries?.map { it.name }.orEmpty()

    /** 名字 → 种类(不解密)。 */
    fun kinds(): Map<String, VaultKind> = load()?.entries?.associate { it.name to (VaultKind.of(it.kind) ?: VaultKind.Digits) }.orEmpty()

    /** 设置里列出的一项:只有名字和用途,没有密文、没有位数。 */
    data class Listed(val name: String, val purpose: String?)

    /** 设置里的列表:只读名字和用途,不碰密文。 */
    fun listed(): List<Listed> = load()?.entries?.map { Listed(it.name, it.purpose) }.orEmpty()

    fun purposeOf(name: String): String? = load()?.entries?.firstOrNull { it.name == name }?.purpose

    // ---------- 设置 ----------

    /** 用 6 位数字建一个新的密码箱(原来的整个丢掉);返回新的 K,调用方用完清零。 */
    fun setupPin(pin: CharArray): ByteArray {
        require(VaultLockout.validPin(pin)) { "pin must be ${VaultLockout.PIN_LENGTH} digits" }
        val k = VaultCrypto.newDataKey()
        val salt = VaultCrypto.randomBytes(VaultCrypto.SALT_BYTES)
        val wrapped = VaultCrypto.seal(VaultCrypto.pinKey(pin, salt), k, AAD_KEY)
        store(keptForSetup().copy(mode = PIN, salt = b64(salt), wrapped = b64(wrapped), iv = null, bioWrapped = null, bioIv = null,
            iterations = VaultCrypto.PBKDF2_ITERATIONS, failures = 0, lastFailureAt = 0))
        return k
    }

    /**
     * 新建时留下什么:只有云端恢复来的条目(还没设二次验证密码,[PENDING])时留下这些封装、公钥和墓碑,设好 6 位码后再用
     * [adoptSyncKeys] 包上 VSK;否则(新建)什么都不留。指纹不在这里:6 位码必有,指纹设好后另开。
     */
    private fun keptForSetup(): Data {
        val d = runCatching { load() }.getOrNull()
        return if (d?.mode == PENDING) Data(PIN, wrapped = "", entries = d.entries.filter { it.sealed != null }.map { it.copy(blob = null) },
            vpk = d.vpk, account = d.account, tombs = d.tombs)
        else Data(PIN, wrapped = "")
    }

    /**
     * 0.6.18 以前只用指纹建的箱补设 6 位校验码:[k] 是这一次指纹验证解开的 K(调用方清零)。原来那份指纹包的 K 挪成「另开的指纹」,
     * 之后和新建的箱一样:6 位校验码必有,指纹可选。
     */
    fun addPin(k: ByteArray, pin: CharArray) {
        require(VaultLockout.validPin(pin)) { "pin must be ${VaultLockout.PIN_LENGTH} digits" }
        val d = load() ?: error("vault not set up")
        val salt = VaultCrypto.randomBytes(VaultCrypto.SALT_BYTES)
        val wrapped = VaultCrypto.seal(VaultCrypto.pinKey(pin, salt), k, AAD_KEY)
        val bio = if (d.mode == BIO) d.wrapped to d.iv else d.bioWrapped to d.bioIv
        store(d.copy(mode = PIN, salt = b64(salt), wrapped = b64(wrapped), iv = null, iterations = VaultCrypto.PBKDF2_ITERATIONS,
            bioWrapped = bio.first, bioIv = bio.second, failures = 0, lastFailureAt = 0))
    }

    /** 另开指纹验证:[encrypt] 是用户验证过指纹之后的加密 Cipher,[k] 是这一次 6 位校验码解开的 K(调用方清零)。 */
    fun enableBiometric(k: ByteArray, encrypt: Cipher) {
        val d = load() ?: error("vault not set up")
        check(d.mode == PIN) { "set a pin first" }
        store(d.copy(bioWrapped = b64(encrypt.doFinal(k)), bioIv = b64(encrypt.iv)))
    }

    /** 关掉指纹验证(不要 K):只去掉指纹那份;0.6.18 以前只用指纹建的箱没有 6 位校验码,不能关(返回 false)。指纹钥匙由调用方另删。 */
    fun disableBiometric(): Boolean {
        val d = load() ?: return false
        if (d.mode != PIN) return false
        if (d.bioWrapped != null) store(d.copy(bioWrapped = null, bioIv = null))
        return true
    }

    // ---------- 解开 K ----------

    sealed interface PinCheck {
        class Ok(val key: ByteArray) : PinCheck
        data class Wrong(val remaining: Int) : PinCheck
        data class Wait(val untilMs: Long) : PinCheck
        data object Locked : PinCheck
    }

    /** 6 位校验码还剩几次就锁定(卡片上提示用);没建箱为 null。 */
    fun pinRemaining(): Int? = load()?.let { VaultLockout.remaining(it.failures) }

    /** 此刻能不能试 6 位数字:能为 null。 */
    fun pinBlocked(): PinCheck? {
        val d = load() ?: return PinCheck.Locked
        return when (val until = VaultLockout.blockedUntil(d.failures, d.lastFailureAt, clock())) {
            null -> null
            Long.MAX_VALUE -> PinCheck.Locked
            else -> PinCheck.Wait(until)
        }
    }

    /** 核对 6 位数字:对了清零错误次数、返回 K;错了记一次。[pin] 由调用方清零。 */
    fun unlockPin(pin: CharArray): PinCheck {
        pinBlocked()?.let { return it }
        val d = load()!!
        check(d.mode == PIN) { "vault is not protected by a pin" }
        if (!VaultLockout.validPin(pin)) return wrong(d)
        return try {
            val k = VaultCrypto.open(VaultCrypto.pinKey(pin, unb64(d.salt!!), d.iterations), unb64(d.wrapped), AAD_KEY)
            if (d.failures != 0) store(d.copy(failures = 0, lastFailureAt = 0))
            PinCheck.Ok(k)
        } catch (_: AEADBadTagException) {
            wrong(d)
        }
    }

    private fun wrong(d: Data): PinCheck {
        val n = d.failures + 1
        store(d.copy(failures = n, lastFailureAt = clock()))
        return if (VaultLockout.locked(n)) PinCheck.Locked else PinCheck.Wrong(VaultLockout.remaining(n))
    }

    /** 指纹解开 K 要的 IV(交给密钥库初始化解密 Cipher)。 */
    fun biometricIv(): ByteArray = load()!!.let { d -> unb64(if (d.mode == BIO) d.iv!! else d.bioIv!!) }

    /** [decrypt] 是用户验证过指纹之后的解密 Cipher;返回 K。 */
    fun unlockBiometric(decrypt: Cipher): ByteArray = load()!!.let { d -> decrypt.doFinal(unb64(if (d.mode == BIO) d.wrapped else d.bioWrapped!!)) }

    // ---------- 条目 ----------

    /** 存一项(同名的替换);[secret] 和 [key] 由调用方清零。返回是不是替换了已有的。不合 [kind] 规矩的不存(抛异常)。 */
    fun put(key: ByteArray, name: String, purpose: String?, secret: CharArray, kind: VaultKind = VaultKind.Digits): Boolean {
        require(kind.valid(secret)) { "value does not fit ${kind.wire}" }
        val d = load() ?: error("vault not set up")
        val plain = VaultCrypto.utf8(secret)
        val blob: ByteArray
        val sealed: String?
        try {
            blob = VaultCrypto.seal(VaultCrypto.dataKey(key), plain, aad(name))
            // 开着云端同步时另封一份给 VPK(只要公钥)
            sealed = if (d.vpk != null && d.account != null) b64(SyncSeal.seal(unb64(d.vpk), d.account, name, plain)) else null
        } finally { plain.fill(0) }
        val replaced = d.entries.any { it.name == name }
        val entry = Entry(name, purpose, b64(blob), kind.wire, sealed, updatedAt = clock())
        store(d.copy(entries = d.entries.filterNot { it.name == name } + entry, tombs = d.tombs - name))
        return replaced
    }

    /** 按名字解开一项;没有为 null。返回的字由调用方清零。 */
    fun get(key: ByteArray, name: String): CharArray? {
        val d = load() ?: return null
        val e = d.entries.firstOrNull { it.name == name } ?: return null
        val plain = if (e.blob != null) VaultCrypto.open(VaultCrypto.dataKey(key), unb64(e.blob), aad(name)) else {
            // 从云端恢复来的一项:用这次验证得到的 K 解开 VSK,再解这一项;还没接上 VSK 的按「没有这一项」处理
            val sealed = e.sealed ?: return null
            val vsk = VaultCrypto.open(VaultCrypto.dataKey(key), unb64(d.vsk ?: return null), AAD_VSK)
            try { SyncSeal.open(vsk, unb64(d.vpk!!), d.account!!, name, unb64(sealed)) } finally { vsk.fill(0) }
        }
        try { return VaultCrypto.chars(plain) } finally { plain.fill(0) }
    }

    // ---------- 云端同步(ADR 0048,16:04 修订) ----------

    /** 本机已接上同步的密码箱公钥(vkid 用)。 */
    fun syncVpk(): ByteArray? = load()?.vpk?.let(::unb64)

    /** 这台手机已用二次验证密码包好了 VSK 和同步钥(能解云端恢复来的条目、能换恢复码)。 */
    fun hasVsk(): Boolean = load()?.let { it.vsk != null && it.syncKey != null } == true

    /** 二次验证之后解开的同步钥 K 和 VSK(换恢复码用);没接上同步为 null。返回的由调用方清零。 */
    fun syncSecrets(k: ByteArray): Pair<ByteArray, ByteArray>? {
        val d = load() ?: return null
        val sk = d.syncKey ?: return null
        val vsk = d.vsk ?: return null
        val dk = VaultCrypto.dataKey(k)
        return VaultCrypto.open(dk, unb64(sk), AAD_SYNC_K) to VaultCrypto.open(dk, unb64(vsk), AAD_VSK)
    }

    /**
     * 接上同步:[k] 是这一次二次验证(或刚设 6 位码)得到的本机数据钥,用它包同步钥 [syncKey] 和 [vsk];本机已有、还没封给 VPK 的条目
     * 解开再封一份。公钥换了(重置)时旧的封装作废、重封。要求已设 6 位码(指纹可选,解开的是同一把 K)。[k]、[syncKey]、[vsk] 由调用方清零。
     */
    @Synchronized fun adoptSyncKeys(k: ByteArray, syncKey: ByteArray, vsk: ByteArray, vpk: ByteArray, account: String) {
        val d = load() ?: error("vault not set up")
        check(d.mode == PIN) { "set a pin first" }
        val vpkB = b64(vpk)
        val sameKey = d.vpk == vpkB && d.account == account
        val entries = d.entries.mapNotNull { e ->
            when {
                e.blob == null -> e.takeIf { sameKey }
                sameKey && e.sealed != null -> e
                else -> {
                    val plain = VaultCrypto.open(VaultCrypto.dataKey(k), unb64(e.blob), aad(e.name))
                    try { e.copy(sealed = b64(SyncSeal.seal(vpk, account, e.name, plain)), updatedAt = if (e.updatedAt == 0L) clock() else e.updatedAt) }
                    finally { plain.fill(0) }
                }
            }
        }
        val dk = VaultCrypto.dataKey(k)
        store(d.copy(entries = entries, vsk = b64(VaultCrypto.seal(dk, vsk, AAD_VSK)), syncKey = b64(VaultCrypto.seal(dk, syncKey, AAD_SYNC_K)),
            vpk = vpkB, account = account, tombs = if (sameKey) d.tombs else emptyMap()))
    }

    /** 一项的同步形状:[kind] 是 [VaultKind.wire](云端 `type`/`category` 的映射在 `VaultSyncPayload`);[sealed] 为 null 表示墓碑。 */
    data class SyncEntry(val name: String, val purpose: String?, val kind: String?, val updatedAt: Long, val sealed: ByteArray?)

    /** 要上传的条目:有封装的项和墓碑。没接上同步为 null。 */
    fun syncEntries(): List<SyncEntry>? {
        val d = load() ?: return null
        if (d.vpk == null) return null
        return d.entries.filter { it.sealed != null }.map { SyncEntry(it.name, it.purpose, it.kind ?: VaultKind.Digits.wire, it.updatedAt, unb64(it.sealed!!)) } +
            d.tombs.filter { (n, _) -> d.entries.none { it.name == n } }.map { (n, at) -> SyncEntry(n, null, null, at, null) }
    }

    /**
     * 合进云端那份(按名字,updatedAt 新的赢,墓碑参与比较;[vpk] 不是本机接上的那把时不合)。本机还没设密码箱时先只存封装
     * ([PENDING],之后设二次验证密码才能用)。返回有没有变。
     */
    @Synchronized fun mergeSync(remote: List<SyncEntry>, vpk: ByteArray, account: String, now: Long): Boolean {
        val d = load() ?: Data(PENDING, wrapped = "")
        val vpkB = b64(vpk)
        if (d.vpk != null && d.vpk != vpkB) return false
        var entries = d.entries
        var tombs = d.tombs
        var changed = false
        for (r in remote) {
            val local = entries.firstOrNull { it.name == r.name }
            val localAt = maxOf(local?.updatedAt ?: Long.MIN_VALUE, tombs[r.name] ?: Long.MIN_VALUE)
            if (r.updatedAt <= localAt) continue
            changed = true
            entries = entries.filterNot { it.name == r.name }
            if (r.sealed == null) tombs = tombs + (r.name to r.updatedAt)
            else { entries = entries + Entry(r.name, r.purpose, null, r.kind, b64(r.sealed), r.updatedAt); tombs = tombs - r.name }
        }
        val kept = tombs.filterValues { now - it < TOMB_KEEP_MS }
        if (kept != tombs) { tombs = kept; changed = true }
        if (!changed && d.vpk == vpkB) return false
        store(d.copy(entries = entries, tombs = tombs, vpk = vpkB, account = account))
        return true
    }

    /** 重置或别的设备换了同步钥:本机的同步封装全部作废(从云端恢复来的条目解不开了,一并去掉)。 */
    @Synchronized fun dropSync() {
        val d = load() ?: return
        if (d.mode == PENDING) { clear(); return }
        store(d.copy(entries = d.entries.filter { it.blob != null }.map { it.copy(sealed = null) }, vsk = null, syncKey = null, vpk = null, account = null, tombs = emptyMap()))
    }

    /**
     * 删一项(设置里按条删,不看内容):只按名字去掉那一项,不要 K、不解密;其他项、验证方式和错误次数原样留着。
     * 返回是不是真删了一项。
     */
    @Synchronized fun delete(name: String): Boolean {
        val d = load() ?: return false
        if (d.entries.none { it.name == name }) return false
        store(d.copy(entries = d.entries.filterNot { it.name == name }, tombs = if (d.vpk != null) d.tombs + (name to clock()) else d.tombs))
        return true
    }

    /** 清空整个密码箱(连验证方式一起);指纹钥匙由调用方另删。 */
    @Synchronized fun clear() {
        cache = null
        File(dir, "$FILE.tmp").delete()
        file.delete()
    }

    private fun aad(name: String) = "entry:$name".toByteArray(Charsets.UTF_8)

    companion object {
        const val DIR = "vault"
        const val FILE = "vault.bin"
        private const val PIN = "pin"
        private const val BIO = "biometric"
        private val AAD_KEY = "vault-key".toByteArray(Charsets.UTF_8)
        private val AAD_VSK = "vault-vsk".toByteArray(Charsets.UTF_8)
        private val AAD_SYNC_K = "vault-sync-k".toByteArray(Charsets.UTF_8)
        /** 只有云端恢复来的条目、还没设二次验证密码:mode() 当作没设置。 */
        internal const val PENDING = "pending"
        const val TOMB_KEEP_MS = 180L * 86_400_000L
    }
}
