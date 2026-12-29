package ai.xianhuang.agent.account

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import javax.crypto.AEADBadTagException

/** 契约 `xh-e2e/1` 的测试向量(后端仓库 `docs/huanger-sync-e2e.md` 第 11 节、vectors.out.json):App 与服务端逐字节一致。 */
class E2eCodecTest {
    private val account = "cm3k9z0a10000xh2e2etest01"
    private val k = ByteArray(32) { it.toByte() }
    private val vsk = ByteArray(32) { (0x40 + it).toByte() }
    private val keys = E2eCodec.Keys(k)
    private fun h(s: String) = E2eCodec.unhex(s)
    private fun b(s: String) = E2eCodec.unb64(s)

    private val vpkB64 = "BGjsfPCM1BBuQ7FN6JVCZSK9CkUVDAJ+RceVNDTXR+e64685qI677oZ5u2HnhFw6icubWjI3w/2wsFh9uvQVEY0="
    private val pwWrapped = "JbaXLpUnk+3JnW0aA64zdYMPnpL+nDUJSjqzLky1yCxVZPZ2fTZrC2IS4UsSTKxtGZIW79S/IwAklOvrggR1wfyhGqmYX/acXpLJ5VgHDOI="
    private val rcWrapped = "Z83cSdWAHqW+yJeFrGhUlEi9k4tkXIyYG/JvsT7V+nVz5ncXJGXCvjC6fezqV+IWTXswBcDiwYarKxnZKr8Vw4Qy8MzukMiWiW+EWa32N8w="

    @Test fun subkeysAndKid() {
        assertEquals("855c7c2c4da2171a009107ee71ae3d9ab0605a223cb60938ef42788fec41efbb", E2eCodec.hex(keys.obj))
        assertEquals("52349e4846361f207ba80539929044a1e8bbec2e56022426888b1cbba39c45d2", E2eCodec.hex(keys.chunk))
        assertEquals("1fa6201b9727090033f78c289a98c346", keys.kid)
    }

    @Test fun vaultKeyPair() {
        val vpk = b(vpkB64)
        assertEquals("4d5b0b6697ec9846de0cd76a484c02bd", E2eCodec.vkid(vpk))
        assertTrue(E2eCodec.vaultPairMatches(vsk, vpk))
        assertFalse(E2eCodec.vaultPairMatches(k, vpk))
        // 生成的新密钥对自洽
        val (s, p) = E2eCodec.newVaultKeyPair()
        assertTrue(E2eCodec.vaultPairMatches(s, p))
    }

    @Test fun aadMatchesVector() {
        assertEquals("xh-e2e/1\ncm3k9z0a10000xh2e2etest01\nmemory\nmemory\n1fa6201b9727090033f78c289a98c346\n1795392000123",
            String(E2eCodec.blobAad(account, "memory", keys.kid, 1795392000123), Charsets.UTF_8))
    }

    @Test fun recoveryCode() {
        val code = E2eCodec.recoveryCode(h("0f1e2d3c4b5a69788796a5b4c3d2e1"))
        assertEquals("1WF2-TF2B-B9MQ-H1WP-MPTC-7MQ1", code)
        assertEquals("1WF2TF2BB9MQH1WPMPTC7MQ1", E2eCodec.normalizeRecovery(code))
        assertEquals("1WF2TF2BB9MQH1WPMPTC7MQ1", E2eCodec.normalizeRecovery(" 1wf2 tf2b-b9mq-h1wp-mptc-7mql "))
        assertEquals("1WF2TF2BB9MQH1WPMPTC7MQ1", E2eCodec.normalizeRecovery("１wf2-tf2b-b9mq-hiwp-mptc-7mq1"))
        assertNull(E2eCodec.normalizeRecovery("1WF2-TF2B-B9MQ-H1WP-MPTC"))
        assertNull(E2eCodec.normalizeRecovery("1WF2-TF2B-B9MQ-H1WP-MPTC-7MQU"))
        val key = E2eCodec.recoveryWrapKey("1WF2TF2BB9MQH1WPMPTC7MQ1", h("c0c1c2c3c4c5c6c7c8c9cacbcccdcecf"))
        assertEquals("b38581e86e84dc6c7dc59e1e28d7c72928fa017896209abafe736d059c2ba9c7", E2eCodec.hex(key))
        val w = SyncKeyPackage.wrapRecovery(account, keys.kid, SyncKeyPackage.Unwrapped(k.copyOf(), vsk.copyOf()), code,
            h("c0c1c2c3c4c5c6c7c8c9cacbcccdcecf"), h("d0d1d2d3d4d5d6d7d8d9dadb"))
        assertEquals(rcWrapped, E2eCodec.b64(w.wrapped))
    }

    private val keyPackageJson = """{"v":1,"kid":"1fa6201b9727090033f78c289a98c346","baseVersion":null,
        "vault":{"alg":"ecies-p256-hkdf-a256gcm","vkid":"4d5b0b6697ec9846de0cd76a484c02bd","publicKey":"$vpkB64"},
        "password":{"kdf":"pbkdf2-sha256","salt":"oKGio6SlpqeoqaqrrK2urw==","params":{"iterations":600000},"nonce":"sLGys7S1tre4ubq7","wrapped":"$pwWrapped"},
        "recovery":{"kdf":"hkdf-sha256","salt":"wMHCw8TFxsfIycrLzM3Ozw==","nonce":"0NHS09TV1tfY2drb","wrapped":"$rcWrapped"},
        "updatedAt":1795392000000}"""

    @Test fun keyPackageRoundTrip() {
        val o = Json.parseToJsonElement(keyPackageJson).jsonObject
        val pkg = SyncKeyPackage.parse(o)
        // 序列化回去与金样一致(字段与值)
        assertEquals(o, pkg.json(null))
        val ok = pkg.unlockRecovery(account, "1wf2-tf2b-b9mq-h1wp-mptc-7mq1") as SyncKeyPackage.Unlock.Ok
        assertArrayEquals(k, ok.keys.k); assertArrayEquals(vsk, ok.keys.vsk)
        // 别的客户端留下的 password 包装照收、原样写回,但本机不用它解锁(ADR 0048「16:04 修订」)
        assertTrue(pkg.password != null)
        assertEquals(SyncKeyPackage.Unlock.Wrong, pkg.unlockRecovery(account, "0000-0000-0000-0000-0000-0000"))
        // 换了账号(AAD)解不开
        assertEquals(SyncKeyPackage.Unlock.Wrong, pkg.unlockRecovery("other", "1WF2-TF2B-B9MQ-H1WP-MPTC-7MQ1"))
    }

    @Test fun unknownRecoveryKdfIsUnsupportedNotWrong() {
        val text = keyPackageJson.replace("\"kdf\":\"hkdf-sha256\"", "\"kdf\":\"hkdf-sha512\"")
        val pkg = SyncKeyPackage.parse(Json.parseToJsonElement(text).jsonObject)
        assertEquals(SyncKeyPackage.Unlock.Unsupported, pkg.unlockRecovery(account, "1WF2-TF2B-B9MQ-H1WP-MPTC-7MQ1"))
    }

    @Test fun packageWithoutPasswordRoundTrips() {
        // 0.6.19.0 起 App 建的包只有恢复码包装:不带 password 键
        val (pkg, keysNew, code) = SyncKeyPackage.create(account, 1795392000000)
        val o = pkg.json(null)
        assertFalse(o.containsKey("password"))
        val back = SyncKeyPackage.parse(o)
        assertNull(back.password)
        val ok = back.unlockRecovery(account, code) as SyncKeyPackage.Unlock.Ok
        assertArrayEquals(keysNew.k, ok.keys.k); assertArrayEquals(keysNew.vsk, ok.keys.vsk)
        // password: null 也收
        val withNull = kotlinx.serialization.json.JsonObject(o + ("password" to kotlinx.serialization.json.JsonNull))
        assertNull(SyncKeyPackage.parse(withNull).password)
    }

    @Test fun rotatingRecoveryVoidsTheOldCode() {
        val (pkg, keysNew, oldCode) = SyncKeyPackage.create(account, 1)
        val newCode = SyncKeyPackage.newRecoveryCode()
        val next = pkg.withRecovery(account, SyncKeyPackage.Unwrapped(keysNew.k.copyOf(), keysNew.vsk.copyOf()), newCode, 2)
        assertEquals(pkg.kid, next.kid); assertArrayEquals(pkg.vpk, next.vpk)
        assertEquals(SyncKeyPackage.Unlock.Wrong, next.unlockRecovery(account, oldCode))
        assertTrue(next.unlockRecovery(account, newCode) is SyncKeyPackage.Unlock.Ok)
        // 别的包的钥不能拿来换
        val other = SyncKeyPackage.create(account, 3).second
        assertTrue(runCatching { pkg.withRecovery(account, other, newCode, 4) }.isFailure)
        // 带着 password 的老包换恢复码后 password 去掉
        val legacy = SyncKeyPackage.parse(Json.parseToJsonElement(keyPackageJson).jsonObject)
        assertNull(legacy.withRecovery(account, SyncKeyPackage.Unwrapped(k.copyOf(), vsk.copyOf()), newCode, 5).password)
    }

    @Test fun vaultKindMapsToCloudTypeAndCategory() {
        assertEquals("digits" to null, VaultSyncPayload.toCloud("digits"))
        assertEquals("digits" to null, VaultSyncPayload.toCloud(null))
        assertEquals("text" to "id_number", VaultSyncPayload.toCloud("id_number"))
        assertEquals("id_number", VaultSyncPayload.fromCloud("text", "id_number"))
        assertEquals("password", VaultSyncPayload.fromCloud("text", null))
        assertEquals("digits", VaultSyncPayload.fromCloud("digits", null))
        assertEquals("digits", VaultSyncPayload.fromCloud(null, null))
    }

    @Test fun memoryBlob() {
        val plain = """{"v":1,"updatedAt":1795392000123,"items":[{"id":"m1","kind":"fact","content":"用户常住南京鼓楼区","keywords":["住址"]}]}"""
        val aad = E2eCodec.blobAad(account, "memory", keys.kid, 1795392000123)
        val enc = E2eCodec.sealObject(keys, plain.toByteArray(), aad, h("e0e1e2e3e4e5e6e7e8e9eaeb"))
        val ct = "495otSfdxEyUYHLZR2/fmjNw+dAG8Zyyp+8hYFHr8MuLvAyPLtCgEmn3LvrM0krcDVaXi0g+n9wHig9aPAAjpNk/6mY5ypKyQ6YRu7ZurYK8OH0FMMnVqRUatVnIymoz+/HsRqg0WPYj/sY88xA/9nHwRVGcmIOS2Q0Bu78fE4bfwGds1nTJeUvyGj28cPh3vcd+"
        assertEquals(ct, E2eCodec.b64(enc.ct))
        assertEquals("4OHi4+Tl5ufo6err", E2eCodec.b64(enc.nonce))
        val parsed = E2eCodec.Enc.parse(enc.json())
        assertEquals(plain, String(E2eCodec.openObject(keys, parsed, aad)))
        // 篡改用例:挪到 skills 下解不开
        try { E2eCodec.openObject(keys, parsed, E2eCodec.blobAad(account, "skills", keys.kid, 1795392000123)); fail() } catch (_: AEADBadTagException) {}
        // 改时间戳解不开
        try { E2eCodec.openObject(keys, parsed, E2eCodec.blobAad(account, "memory", keys.kid, 1795392000124)); fail() } catch (_: AEADBadTagException) {}
    }

    /** 0.7.3.10:大文件边下边写(不整份进内存),内容与整份下载一样;块缓存放不下时照样下得完,长度不对抛错。 */
    @Test fun downloadToStreamsChunksAndMatchesDownload() {
        val parts = listOf("第一块".toByteArray(), ByteArray(1000) { (it % 7).toByte() }, "尾".toByteArray())
        val sealed = parts.map { E2eCodec.sealChunk(keys, account, it) }
        val blocks = sealed.associate { it.id to it.block }
        var gets = 0
        val api = object : RecordV2Api {
            override fun missing(hashes: List<String>) = emptyList<String>()
            override fun putBlob(hash: String, data: ByteArray, conversation: String?) = 0
            override fun putManifest(id: String, conversation: String, baseRevision: Long?, files: List<RecordFile>) = 0L
            override fun getManifest(id: String): RemoteManifest? = null
            override fun getBlob(hash: String): ByteArray { gets++; return blocks.getValue(hash) }
        }
        val whole = parts.fold(ByteArray(0)) { a, b -> a + b }
        val file = E2eFile("attachments/a.bin", whole.size.toLong(), sealed.map { E2eChunkRef(it.id, E2eCodec.b64(it.key), it.plainLen) })
        assertArrayEquals(whole, RecordV3Sync.download(api, keys, account, file, HashMap()))
        // 缓存只放得下最小的那块:三块都下、都写出去
        gets = 0
        val out = java.io.ByteArrayOutputStream()
        val cache = BlobCache(16)
        RecordV3Sync.downloadTo(api, keys, account, file, cache, out)
        assertArrayEquals(whole, out.toByteArray())
        assertEquals(3, gets)
        assertTrue(cache.values.sumOf { it.size } <= 16)
        assertThrows(IllegalStateException::class.java) {
            RecordV3Sync.downloadTo(api, keys, account, file.copy(size = whole.size + 1L), HashMap(), java.io.ByteArrayOutputStream())
        }
    }

    @Test fun chunks() {
        val c1 = E2eCodec.sealChunk(keys, account, h("7b227475726e73223a5b5d7d0a"))
        assertEquals("7gm/kBu9ihg+R/lH9VL5W+3pJpfN63H0iipCCqX6Qjk=", E2eCodec.b64(c1.key))
        assertEquals("01234c5b7f30e4b5e79b4b836ec9604100e63f36bc54ae7188739486a378", E2eCodec.hex(c1.block))
        assertEquals("cab6a5a1ee8b7b9b6729bcf3ac62739579038ef295d22acb054e48e0e861b35a", c1.id)
        val c2 = E2eCodec.sealChunk(keys, account, "你好，晃儿".toByteArray())
        assertEquals("P67wLFp4JKPOedMhP69nrf0WLf7cxOt5MvHrx90NGOM=", E2eCodec.b64(c2.key))
        assertEquals("01ecbbb836323474b8632dc80f6fb6f524f932448056ccc1f9d9152c99c35c8c", E2eCodec.hex(c2.block))
        assertEquals("403e7b34fd08e099396f0a865946b4746eeef8707251bd995a1bfab47c58ce7e", c2.id)
        assertEquals("你好，晃儿", String(E2eCodec.openChunk(keys, account, c2.id, c2.key, c2.block)))
        val bad = c2.block.copyOf().also { it[5] = (it[5].toInt() xor 1).toByte() }
        try { E2eCodec.openChunk(keys, account, c2.id, c2.key, bad); fail() } catch (_: E2eFormat) {}
        assertEquals(8388544, E2eCodec.CHUNK_PLAIN)
    }

    @Test fun manifestSchema3() {
        val inner = """{"v":1,"conversation":"c-20261117-0001","device":"Honor X60","files":[{"path":"conversation.json","size":13,"chunks":[{"id":"cab6a5a1ee8b7b9b6729bcf3ac62739579038ef295d22acb054e48e0e861b35a","k":"7gm/kBu9ihg+R/lH9VL5W+3pJpfN63H0iipCCqX6Qjk=","n":13}]},{"path":"attachments/备注.txt","size":15,"chunks":[{"id":"403e7b34fd08e099396f0a865946b4746eeef8707251bd995a1bfab47c58ce7e","k":"P67wLFp4JKPOedMhP69nrf0WLf7cxOt5MvHrx90NGOM=","n":15}]},{"path":"meta/empty","size":0,"chunks":[]}]}"""
        val aad = E2eCodec.manifestAad(account, "3f2c1d7e-0b7a-3c55-9d0e-8a1b2c3d4e5f", keys.kid, 1795392000456)
        assertEquals("xh-e2e/1\ncm3k9z0a10000xh2e2etest01\nmanifest\n3f2c1d7e-0b7a-3c55-9d0e-8a1b2c3d4e5f\n1fa6201b9727090033f78c289a98c346\n1795392000456", String(aad))
        val enc = E2eCodec.sealObject(keys, inner.toByteArray(), aad, h("f0f1f2f3f4f5f6f7f8f9fafb"))
        assertTrue(E2eCodec.b64(enc.ct).startsWith("ZoYgHXtDUTzqGttj0MZ3EidkTF6We9+gcJKMPDsUY05jaTGjmUZ4RI1EEHVbp1QzhJKLmh7XuN+AYaZZtjYr8+8PLoUN9pReT0FM"))
        assertTrue(E2eCodec.b64(enc.ct).endsWith("i45oETd4i0GuVLoB1Q=="))
        val m = RecordE2e.parseInner(inner, "c-20261117-0001")
        assertEquals(3, m.files.size)
        assertEquals(listOf("cab6a5a1ee8b7b9b6729bcf3ac62739579038ef295d22acb054e48e0e861b35a", "403e7b34fd08e099396f0a865946b4746eeef8707251bd995a1bfab47c58ce7e"), m.blobIds())
    }

    @Test fun vaultEntry() {
        val vpk = b(vpkB64)
        val sealed = E2eCodec.sealVaultEntryWith(ByteArray(32) { (0x60 + it).toByte() },
            b("BL+X0O4YZqrG+Agm663ELz2B4ba48pj10+vnVCt8tIOn3o8U3d6aoudlsuYOzmDPobCVaDqPb2Kvi6zuf036GOo="),
            h("101112131415161718191a1b"), vpk, account, "身份证", "11010519491231002X".toByteArray())
        assertEquals("BL+X0O4YZqrG+Agm663ELz2B4ba48pj10+vnVCt8tIOn3o8U3d6aoudlsuYOzmDPobCVaDqPb2Kvi6zuf036GOoQERITFBUWFxgZGhvlHZvhspDnJZGYUmoIQ9i8sfun2+xpv24xer0HS5wlUymU", E2eCodec.b64(sealed))
        assertEquals("11010519491231002X", String(E2eCodec.openVaultEntry(vsk, vpk, account, "身份证", sealed)))
        try { E2eCodec.openVaultEntry(vsk, vpk, account, "银行卡", sealed); fail() } catch (_: AEADBadTagException) {}
        val fresh = E2eCodec.sealVaultEntry(vpk, account, "支付宝", "123456".toByteArray())
        assertEquals("123456", String(E2eCodec.openVaultEntry(vsk, vpk, account, "支付宝", fresh)))
    }

    @Test fun vaultBlob() {
        val plain = """{"v":1,"updatedAt":1795392000789,"vkid":"4d5b0b6697ec9846de0cd76a484c02bd","entries":[{"name":"身份证","purpose":"订机票、酒店实名","type":"text","category":"id_number","updatedAt":1795392000789,"sealed":"BL+X0O4YZqrG+Agm663ELz2B4ba48pj10+vnVCt8tIOn3o8U3d6aoudlsuYOzmDPobCVaDqPb2Kvi6zuf036GOoQERITFBUWFxgZGhvlHZvhspDnJZGYUmoIQ9i8sfun2+xpv24xer0HS5wlUymU"},{"name":"旧银行卡","deleted":true,"updatedAt":1795391999789}]}"""
        val aad = E2eCodec.blobAad(account, "vault", keys.kid, 1795392000789)
        val enc = E2eCodec.sealObject(keys, plain.toByteArray(), aad, h("202122232425262728292a2b"))
        assertTrue(E2eCodec.b64(enc.ct).startsWith("goGCHG0K2bpTY6+py5ldzpJNMJm1AcSB"))
        assertTrue(E2eCodec.b64(enc.ct).endsWith("al6BS9D4bmE="))
        val parsed = VaultSyncPayload.parse(plain)
        assertEquals(2, parsed.entries.size)
        assertEquals("身份证", parsed.entries[0].name)
        assertTrue(parsed.entries[1].deleted)
    }

}
