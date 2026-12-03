package ai.xianhuang.agent.account

import ai.xianhuang.agent.core.vault.VaultKind
import ai.xianhuang.agent.settings.AesGcmKeyCipher
import ai.xianhuang.agent.vault.VaultStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

/**
 * 云端同步钥匙的完整流程(ADR 0048「16:04 修订」),对着一个只存密钥包的假服务端:
 * 开通只上传恢复码包装;新设备用恢复码解开、用二次验证密码包本机钥匙;重新生成恢复码覆盖服务端、旧恢复码作废。
 */
class SyncKeyActionsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val account = "acct-test-1"
    private val pin = "246813".toCharArray()
    private val server = MockWebServer()
    /** 假服务端:只存密钥包和版本号,按契约 2.3 处理 baseVersion。 */
    private var keys: JsonObject? = null
    private var version = 0L
    private val puts = mutableListOf<JsonObject>()

    private data class HandoffRow(
        val id: String,
        val kid: String,
        val publicKey: String,
        val fingerprint: String,
        val code: String,
        val deviceName: String?,
        val createdAt: Long,
        var expiresAt: Long,
        var status: String = "pending", // pending | approved | used | rejected
        var ephemeralPublicKey: String? = null,
        var nonce: String? = null,
        var wrapped: String? = null,
    )
    private val handoffs = LinkedHashMap<String, HandoffRow>()
    private var latestPendingId: String? = null
    private var nowMs: Long = 1_732_000_000_000L
    private var rejectSupported = true

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = synchronized(this@SyncKeyActionsTest) {
                val path = request.path.orEmpty()
                val approveMatch = Regex("""/sync/handoff/([0-9a-f]{32})/approve$""").find(path)
                val rejectMatch = Regex("""/sync/handoff/([0-9a-f]{32})/reject$""").find(path)
                when {
                    path.endsWith("/sync/keys") && request.method == "GET" -> json(buildJsonObject {
                        put("state", if (keys == null) "none" else "e2e"); put("version", version); keys?.let { put("keys", it) }
                    })
                    path.endsWith("/sync/keys") && request.method == "PUT" -> {
                        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                        puts += body
                        val base = (body["baseVersion"] as? JsonPrimitive)?.content?.toLongOrNull()
                        if ((keys == null && base != null) || (keys != null && base != version)) MockResponse().setResponseCode(409)
                            .setBody("""{"error":{"code":"version_conflict"}}""")
                        else { keys = JsonObject(body - "baseVersion"); version++; json(buildJsonObject { put("ok", true); put("version", version); put("state", "e2e") }) }
                    }
                    path.endsWith("/sync/handoff") && request.method == "POST" -> {
                        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                        val pollId = (body["id"] as? JsonPrimitive)?.content
                        val curKid = (keys?.get("kid") as? JsonPrimitive)?.content
                        if (curKid == null) {
                            MockResponse().setResponseCode(409).setBody("""{"error":{"code":"e2e_not_ready"}}""")
                        } else if (pollId != null) {
                            val row = handoffs[pollId]
                            when {
                                row == null || row.expiresAt <= nowMs -> MockResponse().setResponseCode(410).setBody("""{"error":{"code":"handoff_expired"}}""")
                                row.kid != curKid -> MockResponse().setResponseCode(409).setBody("""{"error":{"code":"key_changed"}}""")
                                row.status == "used" -> MockResponse().setResponseCode(409).setBody("""{"error":{"code":"handoff_used"}}""")
                                row.status == "rejected" -> json(buildJsonObject { put("status", "rejected"); put("id", row.id) })
                                row.status == "pending" -> json(buildJsonObject {
                                    put("status", "pending"); put("id", row.id); put("kid", row.kid); put("expiresAt", row.expiresAt)
                                })
                                else -> {
                                    row.status = "used"
                                    if (latestPendingId == row.id) latestPendingId = null
                                    json(buildJsonObject {
                                        put("status", "approved"); put("id", row.id); put("kid", row.kid)
                                        put("ephemeralPublicKey", row.ephemeralPublicKey!!)
                                        put("nonce", row.nonce!!)
                                        put("wrapped", row.wrapped!!)
                                    })
                                }
                            }
                        } else {
                            val pubB64 = (body["publicKey"] as JsonPrimitive).content
                            val pubRaw = E2eCodec.unb64(pubB64)
                            val id = "%032x".format(handoffs.size + 1)
                            val fp = HandoffCodec.fingerprint(pubRaw)
                            val code = HandoffCodec.deriveCode(id, curKid, pubRaw)
                            val dev = (body["deviceName"] as? JsonPrimitive)?.content
                            val row = HandoffRow(id, curKid, pubB64, fp, code, dev, nowMs, nowMs + 300_000L)
                            handoffs[id] = row
                            latestPendingId = id
                            json(buildJsonObject {
                                put("id", id); put("kid", curKid); put("code", code); put("fingerprint", fp); put("expiresAt", row.expiresAt)
                            })
                        }
                    }
                    path.endsWith("/sync/handoff/pending") && request.method == "GET" -> {
                        val curKid = (keys?.get("kid") as? JsonPrimitive)?.content
                        val row = latestPendingId?.let { handoffs[it] }
                            ?.takeIf { it.status == "pending" && it.expiresAt > nowMs && it.kid == curKid }
                        json(buildJsonObject {
                            if (row == null) put("pending", kotlinx.serialization.json.JsonNull)
                            else put("pending", buildJsonObject {
                                put("id", row.id); put("kid", row.kid); put("publicKey", row.publicKey)
                                put("fingerprint", row.fingerprint); put("code", row.code)
                                row.deviceName?.let { put("deviceName", it) }
                                put("createdAt", row.createdAt); put("expiresAt", row.expiresAt)
                            })
                        })
                    }
                    rejectMatch != null && request.method == "POST" -> {
                        val row = handoffs[rejectMatch.groupValues[1]]
                        when {
                            !rejectSupported -> MockResponse().setResponseCode(404)
                            row == null || row.expiresAt <= nowMs -> MockResponse().setResponseCode(404).setBody("""{"error":{"code":"handoff_expired"}}""")
                            row.status != "pending" -> MockResponse().setResponseCode(409).setBody("""{"error":{"code":"handoff_used"}}""")
                            else -> {
                                row.status = "rejected"
                                if (latestPendingId == row.id) latestPendingId = null
                                json(buildJsonObject { put("ok", true) })
                            }
                        }
                    }
                    approveMatch != null && request.method == "POST" -> {
                        val id = approveMatch.groupValues[1]
                        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                        val curKid = (keys?.get("kid") as? JsonPrimitive)?.content
                        val row = handoffs[id]
                        val reqKid = (body["kid"] as? JsonPrimitive)?.content
                        when {
                            row == null || row.expiresAt <= nowMs -> MockResponse().setResponseCode(410).setBody("""{"error":{"code":"handoff_expired"}}""")
                            curKid == null || row.kid != curKid || reqKid != curKid -> MockResponse().setResponseCode(409).setBody("""{"error":{"code":"key_changed"}}""")
                            row.status != "pending" -> MockResponse().setResponseCode(409).setBody("""{"error":{"code":"handoff_used"}}""")
                            else -> {
                                row.status = "approved"
                                row.ephemeralPublicKey = (body["ephemeralPublicKey"] as JsonPrimitive).content
                                row.nonce = (body["nonce"] as JsonPrimitive).content
                                row.wrapped = (body["wrapped"] as JsonPrimitive).content
                                if (latestPendingId == id) latestPendingId = null
                                json(buildJsonObject { put("ok", true) })
                            }
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After fun stop() { server.shutdown() }

    private fun json(o: JsonObject) = MockResponse().setBody(o.toString()).setHeader("Content-Type", "application/json")

    private val outer = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    /** 一台「手机」:自己的密码箱文件、自己的 K 缓存、自己的 E2eSync。 */
    private inner class Phone(name: String) {
        val store = VaultStore(File(tmp.root, "$name/vault"), AesGcmKeyCipher { outer })
        val cache = SyncKeyCache(File(tmp.root, "$name/sync"), AesGcmKeyCipher { outer })
        val e2e = E2eSync({ OkHttpClient() }, { server.url("/v1/huanger$it").toString() }, "test", cache, clock = { nowMs })
        val actions = SyncKeyActions(e2e, store)
        fun localKey(): ByteArray = (store.unlockPin(pin.copyOf()) as VaultStore.PinCheck.Ok).key
    }

    @Test fun setupUploadsOnlyRecoveryWrapAndUnlocksOnANewPhone() {
        val a = Phone("a")
        assertEquals(E2eSync.State.NeedsSetup, a.e2e.refresh(account))
        // 开通:先设二次验证密码,再生成恢复码、确认后建包
        val k = a.store.setupPin(pin.copyOf())
        a.store.put(k, "支付宝支付密码", null, "975318".toCharArray())
        val prepared = a.actions.prepare(account)
        val code = prepared.third
        assertTrue(a.actions.commitSetup(account, k, prepared) is E2eSync.Commit.Ok)
        assertFalse("PUT /sync/keys 不带 password", puts.single().containsKey("password"))
        assertTrue(puts.single().containsKey("recovery"))
        assertTrue(a.store.hasVsk())
        assertTrue(a.e2e.state.value is E2eSync.State.Ready)

        // 新手机(或清数据重装):本机没有 K,要输恢复码
        val b = Phone("b")
        assertEquals(E2eSync.State.NeedsUnlock(), b.e2e.refresh(account))
        assertEquals(SyncKeyPackage.Unlock.Wrong, b.actions.unlock(account, SyncKeyPackage.newRecoveryCode()))
        // 云端的密码箱条目先合进来(只有封给 VPK 的那份),还不能用
        b.store.mergeSync(a.store.syncEntries()!!.map { VaultStore.SyncEntry(it.name, it.purpose, it.kind, it.updatedAt, it.sealed) }, a.store.syncVpk()!!, account, 10)
        assertNull(b.store.mode())
        val u = b.actions.unlock(account, code) as SyncKeyPackage.Unlock.Ok
        // 解开了但还没包本机钥匙:不同步
        assertTrue(b.e2e.state.value is E2eSync.State.NeedsUnlock)
        assertNull(b.cache.kid(account))
        val bk = b.store.setupPin(pin.copyOf())
        assertTrue(b.actions.finishUnlock(account, bk, u.keys))
        assertTrue(b.e2e.state.value is E2eSync.State.Ready)
        assertArrayEquals("975318".toCharArray(), b.store.get(b.localKey(), "支付宝支付密码"))
        assertEquals("恢复不改服务端", 1, puts.size)
    }

    @Test fun regeneratingRecoveryCodeOverwritesServerAndVoidsOldCode() {
        val a = Phone("a")
        a.e2e.refresh(account)
        val k = a.store.setupPin(pin.copyOf())
        val prepared = a.actions.prepare(account)
        val oldCode = prepared.third
        a.actions.commitSetup(account, k, prepared)
        val kidBefore = (keys!!["kid"] as JsonPrimitive).content

        // 设置里「重新生成恢复码」:先输对二次验证密码
        val newCode = a.actions.newRecoveryCode()
        assertEquals(SyncKeyActions.Rotate.Ok, a.actions.rotateRecovery(account, a.localKey(), newCode))
        val put = puts.last()
        assertEquals("带上一版的 baseVersion", "1", (put["baseVersion"] as JsonPrimitive).content)
        assertFalse(put.containsKey("password"))
        assertEquals(kidBefore, (put["kid"] as JsonPrimitive).content)
        assertEquals(2L, version)

        val b = Phone("b")
        b.e2e.refresh(account)
        assertEquals("旧恢复码作废", SyncKeyPackage.Unlock.Wrong, b.actions.unlock(account, oldCode))
        assertTrue(b.actions.unlock(account, newCode) is SyncKeyPackage.Unlock.Ok)
        // A 自己照常同步
        assertTrue(a.e2e.state.value is E2eSync.State.Ready)
    }

    @Test fun regeneratingNeedsTheLocalWrapAndRetriesOnConflict() {
        val a = Phone("a")
        a.e2e.refresh(account)
        val k = a.store.setupPin(pin.copyOf())
        a.actions.commitSetup(account, k, a.actions.prepare(account))
        // 别的设备刚换过一次(版本变了,本机缓存的版本旧了):重新取一次再来
        version += 1
        assertEquals(SyncKeyActions.Rotate.Ok, a.actions.rotateRecovery(account, a.localKey(), a.actions.newRecoveryCode()))
        assertEquals(3L, version)
        // 本机没有二次验证密码包着的同步钥(比如清空过密码箱后重设):换不了
        val c = Phone("c")
        c.e2e.refresh(account)
        val ck = c.store.setupPin(pin.copyOf())
        assertEquals(SyncKeyActions.Rotate.NoLocalCopy, c.actions.rotateRecovery(account, ck, c.actions.newRecoveryCode()))
    }

    @Test fun wrongPinDoesNotOpenTheSyncKey() {
        val a = Phone("a")
        a.e2e.refresh(account)
        val k = a.store.setupPin(pin.copyOf())
        a.actions.commitSetup(account, k, a.actions.prepare(account))
        assertTrue(a.store.unlockPin("000000".toCharArray()) is VaultStore.PinCheck.Wrong)
        assertEquals(1, puts.size)
    }

    @Test fun oldPhoneAuthorizesNewPhoneViaEcdhOneTimeAndExpiresAfter5Min() {
        val oldPhone = Phone("old")
        oldPhone.e2e.refresh(account)
        val ok = oldPhone.store.setupPin(pin.copyOf())
        oldPhone.store.put(ok, "招商银行登录密码", null, "cmb-889900".toCharArray(), kind = VaultKind.Password)
        assertTrue(oldPhone.actions.commitSetup(account, ok, oldPhone.actions.prepare(account)) is E2eSync.Commit.Ok)
        assertNull(oldPhone.e2e.pendingHandoff())

        // 新手机在「输入恢复码」页点「用旧手机授权」:生成临时 X25519 密钥对并发起配对
        val newPhone = Phone("new")
        assertEquals(E2eSync.State.NeedsUnlock(), newPhone.e2e.refresh(account))
        newPhone.store.mergeSync(
            oldPhone.store.syncEntries()!!.map { VaultStore.SyncEntry(it.name, it.purpose, it.kind, it.updatedAt, it.sealed) },
            oldPhone.store.syncVpk()!!,
            account,
            10,
        )
        val session = newPhone.actions.startHandoff("Xiaomi 15")
        assertEquals(6, session.code.length)
        assertTrue(session.qrPayload.startsWith("xh://sync-handoff?v=1&id=${session.id}&fp=${session.fingerprint}"))
        assertTrue(newPhone.actions.pollHandoff(account, session) is E2eSync.HandoffPoll.Pending)

        // 旧手机在安全中心看到待授权请求,核对 6 位配对码一致后输入本机二次验证密码加密上传 K‖VSK
        val pending = oldPhone.e2e.pendingHandoff()!!
        assertEquals(session.id, pending.id)
        assertEquals(session.code, pending.code)
        assertEquals(session.fingerprint, pending.fingerprint)
        assertEquals("Xiaomi 15", pending.deviceName)
        assertEquals(SyncKeyActions.HandoffApprove.Ok, oldPhone.actions.approveHandoff(account, oldPhone.localKey(), pending))
        assertEquals("同一个配对不能批第二次", SyncKeyActions.HandoffApprove.Used, oldPhone.actions.approveHandoff(account, oldPhone.localKey(), pending))
        assertNull("批准后不再挂在待处理列表", oldPhone.e2e.pendingHandoff())

        // 新手机取回密文解开 K‖VSK,再设本机二次验证密码并走 finishUnlock(adoptSyncKeys + acceptUnlocked)
        val approved = newPhone.actions.pollHandoff(account, session) as E2eSync.HandoffPoll.Approved
        assertEquals("密文只能取回一次", E2eSync.HandoffPoll.Used, newPhone.actions.pollHandoff(account, session))
        val newPin = "135790".toCharArray()
        val nk = newPhone.store.setupPin(newPin.copyOf())
        assertTrue(newPhone.actions.finishUnlock(account, nk, approved.keys))
        assertTrue(newPhone.e2e.state.value is E2eSync.State.Ready)
        val unlockedNewKey = (newPhone.store.unlockPin(newPin) as VaultStore.PinCheck.Ok).key
        assertArrayEquals("cmb-889900".toCharArray(), newPhone.store.get(unlockedNewKey, "招商银行登录密码"))
        assertEquals("授权迁移不改服务端密钥包(恢复码照常保留)", 1, puts.size)
        session.wipe()

        // 5 分钟过期后无法再批准或轮询
        val thirdPhone = Phone("third")
        thirdPhone.e2e.refresh(account)
        val expSession = thirdPhone.actions.startHandoff("Pixel 9")
        val expPending = oldPhone.e2e.pendingHandoff()!!
        nowMs += 300_001L
        assertNull(oldPhone.e2e.pendingHandoff())
        assertEquals(SyncKeyActions.HandoffApprove.Expired, oldPhone.actions.approveHandoff(account, oldPhone.localKey(), expPending))
        assertEquals(E2eSync.HandoffPoll.Expired, thirdPhone.actions.pollHandoff(account, expSession))
        expSession.wipe()
    }

    @Test fun oldPhoneRejectMakesNewPhoneSeeRejectedAtOnceAndBlocksApprove() {
        val oldPhone = Phone("old")
        oldPhone.e2e.refresh(account)
        val ok = oldPhone.store.setupPin(pin.copyOf())
        assertTrue(oldPhone.actions.commitSetup(account, ok, oldPhone.actions.prepare(account)) is E2eSync.Commit.Ok)
        val newPhone = Phone("new")
        newPhone.e2e.refresh(account)
        val session = newPhone.actions.startHandoff("Xiaomi 15")
        assertTrue(newPhone.actions.pollHandoff(account, session) is E2eSync.HandoffPoll.Pending)

        val pending = oldPhone.e2e.pendingHandoff()!!
        // 旧手机核对框点「取消」:真的拒绝
        assertTrue(oldPhone.actions.rejectHandoff(pending))
        // 新手机下一次轮询(或收到 rejected 事件后立刻轮询)就是「已拒绝」,不再是等待中
        assertEquals(E2eSync.HandoffPoll.Rejected, newPhone.actions.pollHandoff(account, session))
        // 卡片摘掉,拒绝过的请求旧手机也不能再批
        assertNull(oldPhone.e2e.pendingHandoff())
        assertEquals(SyncKeyActions.HandoffApprove.Used, oldPhone.actions.approveHandoff(account, oldPhone.localKey(), pending))
        session.wipe()
    }

    @Test fun rejectAgainstAnOldServerWithoutTheEndpointIsHarmless() {
        val oldPhone = Phone("old")
        oldPhone.e2e.refresh(account)
        val ok = oldPhone.store.setupPin(pin.copyOf())
        oldPhone.actions.commitSetup(account, ok, oldPhone.actions.prepare(account))
        val newPhone = Phone("new")
        newPhone.e2e.refresh(account)
        val session = newPhone.actions.startHandoff("Pixel 9")
        val pending = oldPhone.e2e.pendingHandoff()!!
        rejectSupported = false
        // 404:没什么可拒的,不抛错,新手机照旧等到过期
        assertTrue(oldPhone.actions.rejectHandoff(pending))
        assertTrue(newPhone.actions.pollHandoff(account, session) is E2eSync.HandoffPoll.Pending)
        session.wipe()
    }
}
