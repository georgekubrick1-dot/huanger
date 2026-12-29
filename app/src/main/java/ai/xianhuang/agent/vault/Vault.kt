package ai.xianhuang.agent.vault

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.Log
import ai.xianhuang.agent.core.vault.SecretText
import ai.xianhuang.agent.core.vault.VaultKind
import ai.xianhuang.agent.core.vault.VaultPort
import ai.xianhuang.agent.core.vault.VaultRecipient
import ai.xianhuang.agent.core.vault.VaultSave
import ai.xianhuang.agent.core.vault.VaultSaveRequest
import ai.xianhuang.agent.core.vault.VaultUnlock
import ai.xianhuang.agent.core.vault.VaultUseRequest
import ai.xianhuang.agent.settings.KeystoreKeyCipher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * 密码箱在 App 里的一处(设计见 docs/dev/vault.md):任务经 [port] 出卡片、等用户;对话页的卡片([ai.xianhuang.agent.ui.VaultCard])
 * 收用户在应用内数字键盘上按的字,在这里验证、加解密。进程里只有一份。
 */
class Vault internal constructor(internal val store: VaultStore, private val context: Context?) {
    /** 正在等用户的那张卡片;同一时刻只有一张(两个任务同时要用时后来的等着)。 */
    sealed interface Card {
        val conversationId: String
        /** 这张卡的编号(对话流按它记位置和结局);随机,进程重开后也不会和旧卡撞上。 */
        val id: String
        /**
         * 存一项。[setup]:密码箱还没建,先设 6 位校验码(输两次);[addPin]:0.6.18 以前只用指纹建的箱,验证指纹后补设 6 位校验码;
         * 否则先输对 6 位校验码(或用户另开的指纹,[fingerprint])。[biometric] 这台手机能用强生物识别(可另开指纹)。
         * [prefill] 不为空时是「存进密码箱?」卡片:值是用户在对话里打过的,卡片只露 [VaultKind.mask],写明已发给过模型。
         * [replaces] 同名已有一项时为 true(卡片提示会替换)。
         */
        data class Save(
            override val conversationId: String, val entry: String, val setup: Boolean, val fingerprint: Boolean, val biometric: Boolean,
            val purpose: String? = null, val kind: VaultKind = VaultKind.Digits, val prefill: SecretText? = null,
            val addPin: Boolean = false, val replaces: Boolean = false,
            override val id: String = java.util.UUID.randomUUID().toString(),
        ) : Card
        /**
         * 授权填一项。[recipient] 不为空时是聊天输入框:卡片先列收件人线索请用户核对确认,再验证。[field] 填进的框名。
         * [pinRequired]:有 6 位校验码时为 true(0.6.18 以前只用指纹建的箱为 false)。
         */
        data class Use(
            override val conversationId: String, val entry: String, val app: String?, val reason: String?,
            val fingerprint: Boolean, val pinRequired: Boolean = true, val kind: VaultKind = VaultKind.Digits,
            val recipient: VaultRecipient? = null, val field: String? = null,
            override val id: String = java.util.UUID.randomUUID().toString(),
        ) : Card
    }

    private val _card = MutableStateFlow<Card?>(null)
    val card: StateFlow<Card?> = _card.asStateFlow()
    private var answer: CompletableDeferred<Any>? = null
    private val one = kotlinx.coroutines.sync.Mutex()

    /** 已存几项。读不出时为 0。 */
    fun count(): Int = runCatching { store.names().size }.getOrDefault(0)

    /** 设置里的列表:只有名字和用途,不解密。读不出时为空。 */
    fun listed(): List<VaultStore.Listed> = runCatching { store.listed() }.getOrDefault(emptyList())

    /** 按条删一项(设置里用户二次确认后调):不解密、不动其他项和验证方式;门槛与 [clear] 一样,不另要验证。 */
    fun delete(entry: String): Boolean = runCatching { store.delete(entry) }.getOrDefault(false)

    /** 清空整个密码箱:文件、验证方式、绑定指纹的钥匙。 */
    fun clear() { store.clear(); VaultKeys.deleteBioKey() }

    /** 设置里:另开的指纹验证开着没有。 */
    fun fingerprintOn(): Boolean = runCatching { store.hasPin() && store.fingerprintOn() }.getOrDefault(false)

    /** 设置里关掉指纹验证(之后只用 6 位校验码);不要验证,只会让验证方式变少。 */
    fun disableFingerprint(): Boolean = runCatching { store.disableBiometric().also { if (it) VaultKeys.deleteBioKey() } }.getOrDefault(false)

    private suspend fun <T : Any> ask(card: Card, timeoutMs: Long = CARD_TIMEOUT_MS): T? = one.lock().let {
        try {
            val d = CompletableDeferred<Any>()
            answer = d
            _card.value = card
            @Suppress("UNCHECKED_CAST")
            withTimeoutOrNull(timeoutMs) { d.await() as T }
        } finally {
            answer = null
            _card.value = null
            one.unlock()
        }
    }

    /** 卡片交回结果(界面调);[card] 不是正在等的那张时不算数,返回 false。 */
    internal fun answer(card: Card, result: Any): Boolean {
        if (_card.value !== card) return false
        return answer?.complete(result) == true
    }

    /** 任务一侧的端口:卡片挂在 [conversationId] 那个对话里;[waiting] 在等用户时为 true(任务据此显示「等你处理」)。 */
    fun port(conversationId: String, appLabel: (String) -> String?, waiting: (Boolean) -> Unit): VaultPort = object : VaultPort {
        override suspend fun entries(): List<String> = withContext(Dispatchers.IO) { runCatching { store.names() }.getOrDefault(emptyList()) }

        override suspend fun kinds(): Map<String, VaultKind> = withContext(Dispatchers.IO) { runCatching { store.kinds() }.getOrDefault(emptyMap()) }

        override suspend fun appLabel(packageName: String): String? = appLabel(packageName)

        override suspend fun save(request: VaultSaveRequest): VaultSave {
            val mode = try { withContext(Dispatchers.IO) { store.mode() } } catch (e: Exception) {
                Log.w(TAG, "vault unreadable", e); return VaultSave.Unavailable("unreadable")
            }
            val bio = context?.let(VaultKeys::biometricReady) == true
            val (fp, hasPin, replaces) = withContext(Dispatchers.IO) { Triple(store.fingerprintOn(), store.hasPin(), request.entry in store.names()) }
            // 预填的值不合这一种的规矩(截错了):不出卡片
            val given = request.prefill
            if (given != null && !given.withChars(request.kind::valid)) return VaultSave.Unavailable("bad_value")
            // 卡片自己留一份预填(任务那一侧返回后就清零自己那份);卡片收起时清零
            val prefill = given?.withChars { SecretText(it.copyOf()) }
            waiting(true)
            try {
                return ask<VaultSave>(Card.Save(conversationId, request.entry, setup = mode == null, fingerprint = fp && mode != null, biometric = bio,
                    purpose = request.purpose, kind = request.kind, prefill = prefill, addPin = mode != null && !hasPin, replaces = replaces)) ?: VaultSave.TimedOut
            } finally { prefill?.wipe(); waiting(false) }
        }

        override suspend fun unlock(request: VaultUseRequest): VaultUnlock {
            val mode = try { withContext(Dispatchers.IO) { store.mode() } } catch (e: Exception) {
                Log.w(TAG, "vault unreadable", e); return VaultUnlock.Unavailable("unreadable")
            } ?: return VaultUnlock.Missing
            if (request.entry !in entries()) return VaultUnlock.Missing
            val fp = withContext(Dispatchers.IO) { store.fingerprintOn() } && (context == null || VaultKeys.biometricReady(context))
            if (mode == VaultStore.Mode.Pin) {
                when (val b = withContext(Dispatchers.IO) { store.pinBlocked() }) {
                    // 6 位校验码锁定或冷却中:另开了指纹的仍可用指纹
                    VaultStore.PinCheck.Locked -> if (!fp) return VaultUnlock.Locked(null)
                    is VaultStore.PinCheck.Wait -> if (!fp) return VaultUnlock.Locked(b.untilMs)
                    else -> Unit
                }
            } else if (!fp) return VaultUnlock.Unavailable("no_biometric")
            val kind = withContext(Dispatchers.IO) { store.kinds()[request.entry] } ?: VaultKind.Digits
            waiting(true)
            try {
                return ask<VaultUnlock>(Card.Use(conversationId, request.entry, request.app ?: request.packageName, request.reason,
                    fingerprint = fp, pinRequired = mode == VaultStore.Mode.Pin, kind = kind, recipient = request.recipient, field = request.field)) ?: VaultUnlock.Declined
            } finally { waiting(false) }
        }
    }

    // ---------- 卡片上用户按完之后(界面在后台线程调) ----------

    /** 存:[k] 是这一次验证(或首次设置)得到的数据钥,用完清零;[secret] 用完清零。 */
    internal fun saveWith(k: ByteArray, entry: String, purpose: String?, secret: CharArray, kind: VaultKind = VaultKind.Digits): VaultSave = try {
        VaultSave.Saved(store.put(k, entry, purpose, secret, kind))
    } catch (e: Exception) {
        Log.w(TAG, "vault save failed", e); VaultSave.Unavailable("unreadable")
    } finally { k.fill(0); secret.fill('\u0000') }

    /** 填:用数据钥解开那一项,交出明文(拿到的一方用完清零)。 */
    internal fun openWith(k: ByteArray, entry: String): VaultUnlock = try {
        store.get(k, entry)?.let { VaultUnlock.Granted(SecretText(it)) } ?: VaultUnlock.Missing
    } catch (e: Exception) {
        Log.w(TAG, "vault open failed", e); VaultUnlock.Unavailable("unreadable")
    } finally { k.fill(0) }

    /** 指纹模式下解开数据钥要的 Cipher;钥匙被系统作废时为 null 并报 key_invalidated。 */
    internal fun bioUnlockCipher(): Result<javax.crypto.Cipher> = try {
        VaultKeys.unlockCipher(store.biometricIv())?.let { Result.success(it) } ?: Result.failure(IllegalStateException("no key"))
    } catch (e: KeyPermanentlyInvalidatedException) { Result.failure(e) } catch (e: Exception) { Result.failure(e) }

    companion object {
        private const val TAG = "HuangerVault"
        /** 卡片最多等 5 分钟,到时按没授权。 */
        const val CARD_TIMEOUT_MS = 5 * 60_000L

        @Volatile private var instance: Vault? = null

        fun get(context: Context): Vault = instance ?: synchronized(this) {
            instance ?: Vault(
                VaultStore(File(context.applicationContext.noBackupFilesDir, VaultStore.DIR), KeystoreKeyCipher(VaultKeys.FILE_ALIAS)),
                context.applicationContext,
            ).also { instance = it }
        }
    }
}
