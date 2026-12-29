package ai.xianhuang.agent.account

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 云端同步的端到端加密钥匙与加密整包(契约第 2–4、6、7 节)。不碰界面:界面看 [state] 决定出「开通(展示恢复码)」还是「输入恢复码」页。
 * ADR 0048「16:04 修订」:服务端只存恢复码包装,本机解锁用 6 位二次验证密码(在密码箱里,见 `VaultStore.adoptSyncKeys`)。
 *
 * - 本机有 K(缓存在 [cache])且 kid 与服务端一致 → [State.Ready],各类同步照常;
 * - 服务端 `none` → [State.NeedsSetup](开着同步、是会员时出设置页);
 * - 服务端有包而本机没有 K → [State.NeedsUnlock]:解开前不拉、不推、不覆盖云端任何东西;
 * - 后端没上(`/sync/keys` 404)→ [State.Unavailable],1 小时内不再探测,照旧明文(契约第 12 节)。
 */
class E2eSync internal constructor(
    private val http: () -> OkHttpClient,
    private val url: (String) -> String,
    private val userAgent: String,
    private val cache: SyncKeyCache,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    sealed interface State {
        data object Unknown : State
        data object Unavailable : State
        data object NeedsSetup : State
        data class NeedsUnlock(val keyChanged: Boolean = false) : State
        data class Ready(val kid: String, val migrating: Boolean) : State
    }

    private val _state = MutableStateFlow<State>(State.Unknown)
    val state: StateFlow<State> = _state.asStateFlow()
    @Volatile private var unavailableAt = 0L
    @Volatile private var remote: SyncKeyState? = null
    private val json = Json { ignoreUnknownKeys = true }

    /** 后端开着、账号有密钥包、本机有对得上的 K:可以加密同步。 */
    internal fun keys(account: String): E2eCodec.Keys? {
        val s = _state.value as? State.Ready ?: return null
        val (k, kid) = cache.load(account) ?: return null
        try { return if (kid == s.kid) E2eCodec.Keys(k) else null } finally { k.fill(0) }
    }

    /** 和服务端对一次密钥包状态;[timeoutMs] 大于 0 时限制整次请求耗时;网络失败抛出。 */
    fun refresh(account: String, timeoutMs: Long = 0L): State {
        if (_state.value == State.Unavailable && clock() - unavailableAt < PROBE_MS) return State.Unavailable
        val r = call(Request.Builder().url(url("/sync/keys")).header("User-Agent", userAgent).get().build(), allow404 = true, timeoutMs = timeoutMs)
        if (r == null) { unavailableAt = clock(); return set(State.Unavailable) }
        val s = SyncKeyState.parse(r)
        remote = s
        val next = when {
            s.keys == null || s.state == SyncKeyState.NONE -> { cache.forget(account); State.NeedsSetup }
            cache.kid(account) == s.keys.kid -> State.Ready(s.keys.kid, s.state == SyncKeyState.MIGRATING)
            else -> { if (cache.kid(account) != null) cache.forget(account); State.NeedsUnlock() }
        }
        return set(next)
    }

    private fun set(s: State): State { _state.value = s; return s }

    /** 首次开启(或 [reset]):生成 K、密码箱密钥对、恢复码;不上传。用户确认保存好恢复码后调 [commitSetup]。 */
    internal fun prepare(account: String): Triple<SyncKeyPackage, SyncKeyPackage.Unwrapped, String> =
        SyncKeyPackage.create(account, clock())

    internal sealed interface Commit {
        class Ok(val keys: SyncKeyPackage.Unwrapped) : Commit
        /** 另一台设备抢先建了密钥包:改走输入恢复码。 */
        data object Conflict : Commit
    }

    /** `PUT /sync/keys {baseVersion: null}`:建立。成功后 K 存本机。 */
    internal fun commitSetup(account: String, pkg: SyncKeyPackage, keys: SyncKeyPackage.Unwrapped): Commit {
        val body = pkg.json(null)
        val r = put("/sync/keys", body)
        if (r is HttpFail && r.code == "version_conflict") { refresh(account); return Commit.Conflict }
        (r as? HttpFail)?.throwIt()
        cache.save(account, keys.k)
        remote = SyncKeyState(((r as? JsonObject)?.get("state") as? JsonPrimitive)?.contentOrNull ?: SyncKeyState.E2E, ((r as? JsonObject)?.get("version") as? JsonPrimitive)?.longOrNull ?: 1L, pkg)
        set(State.Ready(pkg.kid, (r as? JsonObject)?.get("state")?.let { (it as? JsonPrimitive)?.contentOrNull } == SyncKeyState.MIGRATING))
        return Commit.Ok(keys)
    }

    /** 新设备或重装:用恢复码解开,返回解开的钥;本机还不存 K(见 [acceptUnlocked])。 */
    internal fun unlock(account: String, code: String): SyncKeyPackage.Unlock {
        val pkg = (remote ?: fetch().also { remote = it }).keys ?: return SyncKeyPackage.Unlock.Corrupt
        return pkg.unlockRecovery(account, code)
    }

    /**
     * 恢复码解开、并已用二次验证密码在本机包好之后:K 存本机、开始同步。分两步是为了用户在设二次验证密码那一步取消时,
     * 这台手机仍然不同步、也不覆盖云端。
     */
    internal fun acceptUnlocked(account: String, keys: SyncKeyPackage.Unwrapped) {
        val pkg = remote?.keys
        require(pkg != null && pkg.kid == E2eCodec.kid(keys.k)) { "keys do not match package" }
        cache.save(account, keys.k)
        set(State.Ready(pkg.kid, remote?.state == SyncKeyState.MIGRATING))
    }

    internal sealed interface Rotate {
        data object Ok : Rotate
        /** 服务端的密钥包已不是这把 K(别的设备重置过):本机 K 已丢掉,要输入恢复码。 */
        data object KeyChanged : Rotate
        /** 版本冲突重试后仍冲突。 */
        data object Conflict : Rotate
    }

    /**
     * 重新生成恢复码:[keys] 是这台手机用二次验证密码解开的 K 和 VSK,[code] 是新恢复码。只重包 recovery 那一份,
     * `PUT /sync/keys` 带 `baseVersion`(kid、vault 不变)覆盖服务端,旧恢复码随即作废。版本冲突时重新取一次再来。
     */
    internal fun rotateRecovery(account: String, keys: SyncKeyPackage.Unwrapped, code: String): Rotate {
        repeat(2) {
            val s = remote ?: fetch()
            val pkg = s.keys
            if (pkg == null || pkg.kid != E2eCodec.kid(keys.k)) { keyChanged(account); return Rotate.KeyChanged }
            val next = pkg.withRecovery(account, keys, code, clock())
            val r = put("/sync/keys", next.json(s.version))
            if (r is HttpFail && r.code == "version_conflict") { remote = null; return@repeat }
            if (r is HttpFail && r.code == "key_changed") { keyChanged(account); return Rotate.KeyChanged }
            (r as? HttpFail)?.throwIt()
            val version = ((r as? JsonObject)?.get("version") as? JsonPrimitive)?.longOrNull ?: (s.version + 1)
            remote = s.copy(version = version, keys = next)
            return Rotate.Ok
        }
        return Rotate.Conflict
    }

    private fun fetch(): SyncKeyState = SyncKeyState.parse(call(Request.Builder().url(url("/sync/keys")).get().build(), false)!!)

    /** 重置(契约第 7 节):新 K、新密钥对、删掉云端全部旧密文。返回新钥和恢复码;调用方随后用新 K 推一遍本机内容。 */
    internal fun reset(account: String, pkg: SyncKeyPackage, keys: SyncKeyPackage.Unwrapped): Boolean {
        val s = remote ?: fetch()
        val body = buildJsonObject {
            put("confirm", "delete-cloud-data")
            put("baseVersion", if (s.version > 0) JsonPrimitive(s.version) else kotlinx.serialization.json.JsonNull)
            put("keys", JsonObject(pkg.json(null) - "baseVersion"))
        }
        val r = post("/sync/reset", body)
        if (r is HttpFail && r.code == "version_conflict") { remote = null; return false }
        (r as? HttpFail)?.throwIt()
        cache.forget(account)
        cache.save(account, keys.k)
        remote = SyncKeyState(SyncKeyState.E2E, s.version + 1, pkg)
        set(State.Ready(pkg.kid, false))
        return true
    }

    /** 账号密钥包里的密码箱公钥(新设备接上密码箱时用;remote 尚未拉取时自动补拉一次)。 */
    fun vaultPublicKey(@Suppress("UNUSED_PARAMETER") account: String): ByteArray? =
        (remote ?: runCatching { fetch().also { remote = it } }.getOrNull())?.keys?.vpk?.copyOf()

    // ---------- 旧手机给新手机授权 /sync/handoff ----------

    internal class HandoffSession(
        val id: String,
        val kid: String,
        val code: String,
        val fingerprint: String,
        val expiresAt: Long,
        val keyPair: HandoffCodec.KeyPair,
    ) {
        val qrPayload: String get() = HandoffCodec.qrPayload(id, fingerprint)
        fun wipe() = keyPair.wipe()
    }

    data class PendingHandoff(
        val id: String,
        val kid: String,
        val publicKey: String,
        val fingerprint: String,
        val code: String,
        val deviceName: String?,
        val createdAt: Long,
        val expiresAt: Long,
    )

    internal sealed interface HandoffPoll {
        data class Pending(val expiresAt: Long) : HandoffPoll
        class Approved(val keys: SyncKeyPackage.Unwrapped) : HandoffPoll
        data object Expired : HandoffPoll
        data object Used : HandoffPoll
        /** 旧手机点了「取消」拒绝了这次请求。 */
        data object Rejected : HandoffPoll
        data object Corrupt : HandoffPoll
    }

    internal sealed interface HandoffApprove {
        data object Ok : HandoffApprove
        data object Expired : HandoffApprove
        data object Used : HandoffApprove
        data object KeyChanged : HandoffApprove
    }

    /** 新设备生成临时 X25519 密钥对并发起配对请求(`POST /sync/handoff`),并本地验算服务端返回的 6 位配对码与指纹。 */
    internal fun startHandoff(deviceName: String? = null): HandoffSession {
        if (remote == null) remote = fetch()
        val kp = HandoffCodec.generateKeyPair()
        val body = buildJsonObject {
            put("publicKey", E2eCodec.b64(kp.publicKey))
            deviceName?.trim()?.takeIf { it.isNotEmpty() }?.let { put("deviceName", it.take(64)) }
        }
        val r = post("/sync/handoff", body)
        if (r is HttpFail) { kp.wipe(); r.throwIt() }
        val o = r as JsonObject
        val id = (o["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val kid = (o["kid"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val code = (o["code"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val fp = (o["fingerprint"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val expiresAt = (o["expiresAt"] as? JsonPrimitive)?.longOrNull ?: 0L
        val expectedFp = runCatching { HandoffCodec.fingerprint(kp.publicKey) }.getOrNull()
        val expectedCode = runCatching { HandoffCodec.deriveCode(id, kid, kp.publicKey) }.getOrNull()
        if (expectedFp != fp || expectedCode != code || expiresAt <= 0L) {
            kp.wipe()
            throw E2eFormat("handoff response mismatch")
        }
        return HandoffSession(id, kid, code, fp, expiresAt, kp)
    }

    /** 新设备轮询配对结果(`POST /sync/handoff {id}`):拿到密文后当场 ECDH 解开并校验 `(kid, vpk)`。 */
    internal fun pollHandoff(account: String, session: HandoffSession): HandoffPoll {
        val r = post("/sync/handoff", buildJsonObject { put("id", session.id) })
        if (r is HttpFail) {
            return when (r.code) {
                "handoff_expired" -> HandoffPoll.Expired
                "handoff_used" -> HandoffPoll.Used
                "key_changed" -> { keyChanged(account); HandoffPoll.Expired }
                else -> r.throwIt()
            }
        }
        val o = r as JsonObject
        val status = (o["status"] as? JsonPrimitive)?.contentOrNull
        if (status == "pending") {
            val exp = (o["expiresAt"] as? JsonPrimitive)?.longOrNull ?: session.expiresAt
            return HandoffPoll.Pending(exp)
        }
        if (status == "rejected") return HandoffPoll.Rejected
        if (status != "approved") return HandoffPoll.Corrupt
        val pkg = (remote ?: fetch().also { remote = it }).keys ?: return HandoffPoll.Corrupt
        if (pkg.kid != session.kid) return HandoffPoll.Expired
        val epkOld = runCatching { E2eCodec.unb64((o["ephemeralPublicKey"] as? JsonPrimitive)?.contentOrNull!!) }.getOrNull() ?: return HandoffPoll.Corrupt
        val nonce = runCatching { E2eCodec.unb64((o["nonce"] as? JsonPrimitive)?.contentOrNull!!) }.getOrNull() ?: return HandoffPoll.Corrupt
        val wrapped = runCatching { E2eCodec.unb64((o["wrapped"] as? JsonPrimitive)?.contentOrNull!!) }.getOrNull() ?: return HandoffPoll.Corrupt
        return when (val opened = HandoffCodec.open(account, session.id, session.kid, session.code, session.keyPair, pkg.vpk, epkOld, nonce, wrapped)) {
            is HandoffCodec.Open.Ok -> HandoffPoll.Approved(opened.keys)
            HandoffCodec.Open.Corrupt -> HandoffPoll.Corrupt
        }
    }

    /** 旧设备查询当前账号待授权的新手机配对请求(`GET /sync/handoff/pending`);并本地验算公钥指纹与 6 位配对码。 */
    fun pendingHandoff(): PendingHandoff? {
        if (_state.value !is State.Ready) return null
        val o = call(Request.Builder().url(url("/sync/handoff/pending")).header("User-Agent", userAgent).get().build(), allow404 = true) ?: return null
        val p = o["pending"] as? JsonObject ?: return null
        val id = (p["id"] as? JsonPrimitive)?.contentOrNull ?: return null
        val kid = (p["kid"] as? JsonPrimitive)?.contentOrNull ?: return null
        val pubB64 = (p["publicKey"] as? JsonPrimitive)?.contentOrNull ?: return null
        val fp = (p["fingerprint"] as? JsonPrimitive)?.contentOrNull ?: return null
        val code = (p["code"] as? JsonPrimitive)?.contentOrNull ?: return null
        val pubRaw = runCatching { E2eCodec.unb64(pubB64) }.getOrNull()?.takeIf { it.size == HandoffCodec.PUB_BYTES && it.any { b -> b != 0.toByte() } } ?: return null
        if (runCatching { HandoffCodec.fingerprint(pubRaw) }.getOrNull() != fp) return null
        if (runCatching { HandoffCodec.deriveCode(id, kid, pubRaw) }.getOrNull() != code) return null
        val createdAt = (p["createdAt"] as? JsonPrimitive)?.longOrNull ?: 0L
        val expiresAt = (p["expiresAt"] as? JsonPrimitive)?.longOrNull ?: return null
        if (expiresAt <= clock()) return null
        val deviceName = (p["deviceName"] as? JsonPrimitive)?.takeUnless { it is kotlinx.serialization.json.JsonNull }?.contentOrNull?.takeIf { it.isNotBlank() }
        return PendingHandoff(id, kid, pubB64, fp, code, deviceName, createdAt, expiresAt)
    }

    /** 旧设备核对配对码并解开 K‖VSK 后,用新设备公钥做 X25519 ECDH 加密上传(`POST /sync/handoff/:id/approve`)。 */
    internal fun approveHandoff(account: String, pending: PendingHandoff, keys: SyncKeyPackage.Unwrapped): HandoffApprove {
        val ready = _state.value as? State.Ready ?: return HandoffApprove.KeyChanged
        if (ready.kid != pending.kid || E2eCodec.kid(keys.k) != pending.kid) return HandoffApprove.KeyChanged
        val newPub = runCatching { E2eCodec.unb64(pending.publicKey) }.getOrNull() ?: return HandoffApprove.Expired
        if (HandoffCodec.deriveCode(pending.id, pending.kid, newPub) != pending.code) return HandoffApprove.Expired
        val sealed = HandoffCodec.seal(account, pending.id, pending.kid, pending.code, newPub, keys)
        val body = buildJsonObject {
            put("kid", pending.kid)
            put("ephemeralPublicKey", E2eCodec.b64(sealed.ephemeralPublicKey))
            put("nonce", E2eCodec.b64(sealed.nonce))
            put("wrapped", E2eCodec.b64(sealed.wrapped))
        }
        val r = post("/sync/handoff/${pending.id}/approve", body)
        if (r is HttpFail) {
            return when (r.code) {
                "handoff_expired" -> HandoffApprove.Expired
                "handoff_used" -> HandoffApprove.Used
                "key_changed" -> { keyChanged(account); HandoffApprove.KeyChanged }
                else -> r.throwIt()
            }
        }
        return HandoffApprove.Ok
    }

    /**
     * 旧设备核对时点了「取消」:告诉服务端拒绝这次请求(`POST /sync/handoff/:id/reject`),新手机马上看到「对方已拒绝」。
     * 请求已过期、已处理,或服务端还没有这个接口(404)都当作没什么可拒的;网络失败返回 false,调用方照样关弹窗(请求 5 分钟后自己过期)。
     */
    fun rejectHandoff(pending: PendingHandoff): Boolean = runCatching {
        when (val r = post("/sync/handoff/${pending.id}/reject", buildJsonObject {})) {
            is HttpFail -> r.status in setOf(404, 409, 410)
            else -> true
        }
    }.getOrDefault(false)

    /** 别的设备重置过(409 key_changed):丢掉本机 K,出「输入恢复码」页。 */
    fun keyChanged(account: String) {
        cache.forget(account); remote = null
        set(State.NeedsUnlock(keyChanged = true))
    }

    /** 迁移全部推完:请服务端删明文(幂等)。 */
    fun finishMigration(account: String) {
        val s = _state.value as? State.Ready ?: return
        if (!s.migrating) return
        val r = post("/sync/migration/finish", buildJsonObject { put("kid", s.kid) })
        if (r is HttpFail) { if (r.code == "key_changed") keyChanged(account); return }
        set(s.copy(migrating = false))
    }

    // ---------- 加密整包 /sync/:kind ----------

    /** 一类的云端状态:明文(迁移中/老数据)、密文、没有。 */
    sealed interface Blob {
        data object Empty : Blob
        class Plain(val body: JsonObject) : Blob
        class Sealed(val updatedAt: Long, val inner: JsonObject) : Blob
        /** 比本机见过的旧(服务端回滚)或解不开:不覆盖本机。 */
        data object Stale : Blob
    }

    internal fun getBlob(account: String, keys: E2eCodec.Keys, kind: String): Blob {
        val o = call(Request.Builder().url(url("/sync/$kind")).header("User-Agent", userAgent).get().build(), allow404 = true) ?: return Blob.Empty
        val encObj = o["enc"] as? JsonObject
        if (encObj == null) return if ((o["plain"] as? JsonPrimitive)?.contentOrNull == "true" || o["items"] != null && (o["items"] as? kotlinx.serialization.json.JsonArray)?.isNotEmpty() == true) Blob.Plain(o) else Blob.Empty
        val at = (o["updatedAt"] as? JsonPrimitive)?.longOrNull ?: return Blob.Stale
        val enc = runCatching { E2eCodec.Enc.parse(encObj) }.getOrNull() ?: return Blob.Stale
        if (enc.kid != keys.kid) { keyChanged(account); throw E2eKeyMismatch(enc.kid) }
        if (at < cache.seen(account, kind)) { Log.w(TAG, "$kind older than seen; ignored"); return Blob.Stale }
        val plain = runCatching { E2eCodec.openObject(keys, enc, E2eCodec.blobAad(account, kind, keys.kid, at)) }.getOrNull() ?: return Blob.Stale
        val inner = runCatching { json.parseToJsonElement(String(plain, Charsets.UTF_8)).jsonObject }.getOrNull() ?: return Blob.Stale
        if ((inner["v"] as? JsonPrimitive)?.contentOrNull != "1") return Blob.Stale
        if ((inner["updatedAt"] as? JsonPrimitive)?.longOrNull != at) return Blob.Stale
        cache.markSeen(account, kind, at)
        return Blob.Sealed(at, inner)
    }

    /** 加密上传一类;[inner] 不含 v/updatedAt(这里补上)。被更新的版本挡住返回 false(调用方 GET、合并、再 PUT)。 */
    internal fun putBlob(account: String, keys: E2eCodec.Keys, kind: String, inner: JsonObject): Boolean {
        val at = maxOf(clock(), cache.seen(account, kind) + 1)
        val full = JsonObject(mapOf("v" to JsonPrimitive(1), "updatedAt" to JsonPrimitive(at)) + (inner - "v" - "updatedAt"))
        val enc = E2eCodec.sealObject(keys, full.toString().toByteArray(Charsets.UTF_8), E2eCodec.blobAad(account, kind, keys.kid, at))
        val r = put("/sync/$kind", buildJsonObject { put("updatedAt", at); put("enc", enc.json()) })
        if (r is HttpFail) {
            when (r.code) {
                "key_changed" -> { keyChanged(account); throw E2eKeyMismatch("") }
                "e2e_not_ready" -> { set(State.NeedsSetup); throw E2eNotReady() }
            }
            r.throwIt()
        }
        val stored = ((r as JsonObject)["stored"] as? JsonPrimitive)?.contentOrNull != "false"
        if (stored) cache.markSeen(account, kind, at)
        return stored
    }

    fun deleteBlob(kind: String) { call(Request.Builder().url(url("/sync/$kind")).delete().build(), allow404 = true) }

    // ---------- HTTP ----------

    private class HttpFail(val status: Int, val code: String?) {
        fun throwIt(): Nothing = when {
            status == 403 && code == "member_required" -> throw RecordCloud.MemberRequired()
            else -> error("HTTP $status${code?.let { " $it" }.orEmpty()}")
        }
    }

    private fun put(path: String, body: JsonObject): Any = send(Request.Builder().url(url(path)).put(body.toString().toRequestBody(JSON)).build())
    private fun post(path: String, body: JsonObject): Any = send(Request.Builder().url(url(path)).post(body.toString().toRequestBody(JSON)).build())

    private fun send(req: Request, timeoutMs: Long = 0L): Any {
        val c = http().newCall(req.newBuilder().header("User-Agent", userAgent).build())
        if (timeoutMs > 0L) c.timeout().timeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        return c.execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (r.code == 401) error("signed out")
            if (!r.isSuccessful) {
                val code = runCatching { ((json.parseToJsonElement(text).jsonObject["error"] as? JsonObject)?.get("code") as? JsonPrimitive)?.contentOrNull }.getOrNull()
                return HttpFail(r.code, code)
            }
            runCatching { json.parseToJsonElement(text.ifEmpty { "{}" }).jsonObject }.getOrDefault(JsonObject(emptyMap()))
        }
    }

    private fun call(req: Request, allow404: Boolean, timeoutMs: Long = 0L): JsonObject? = when (val r = send(req, timeoutMs)) {
        is HttpFail -> if (allow404 && r.status == 404) null else r.throwIt()
        else -> r as JsonObject
    }

    companion object {
        const val PROBE_MS = 3_600_000L
        private const val TAG = "HuangerE2e"
        private val JSON = "application/json; charset=utf-8".toMediaType()
        val KINDS = listOf("memory", "skills", "task_memory", "ask_first", "vault")
    }
}
