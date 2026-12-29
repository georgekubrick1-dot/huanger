package ai.xianhuang.agent.vault

import ai.xianhuang.agent.core.vault.VaultLockout
import ai.xianhuang.agent.settings.AesGcmKeyCipher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator
import javax.xml.parsers.DocumentBuilderFactory

/** 密码箱的本机存储:加解密往返、错误次数与锁定、文件里没有明文、放在不备份的目录里。测试里的密码都是假的。 */
class VaultStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private var now = 1_000_000L
    private fun store(dir: File = File(tmp.root, "vault")) = VaultStore(dir, AesGcmKeyCipher { key }, clock = { now })
    private val pin = "246813".toCharArray()
    private val fake = "975318"

    @Test fun roundTripWithPin() {
        val s = store()
        val k = s.setupPin(pin.copyOf())
        assertFalse(s.put(k, "支付宝支付密码", null, fake.toCharArray()))
        assertEquals(listOf("支付宝支付密码"), s.names())
        // 换一个进程(新对象)读回:先用 6 位数字解开数据钥
        val again = store()
        assertEquals(VaultStore.Mode.Pin, again.mode())
        val ok = again.unlockPin(pin.copyOf()) as VaultStore.PinCheck.Ok
        assertArrayEquals(fake.toCharArray(), again.get(ok.key, "支付宝支付密码"))
        assertNull(again.get(ok.key, "没有这项"))
        // 改密后重录:同名替换
        assertTrue(again.put(ok.key, "支付宝支付密码", null, "864201".toCharArray()))
        assertArrayEquals("864201".toCharArray(), again.get(ok.key, "支付宝支付密码"))
    }

    @Test fun fileHoldsNoPlaintext() {
        val dir = File(tmp.root, "vault")
        val s = store(dir)
        val k = s.setupPin(pin.copyOf())
        s.put(k, "支付宝支付密码", null, fake.toCharArray())
        val bytes = File(dir, VaultStore.FILE).readBytes()
        val text = String(bytes, Charsets.ISO_8859_1)
        assertFalse(text.contains(fake))
        assertFalse(String(bytes, Charsets.UTF_8).contains("支付宝"))
        assertFalse(text.contains("246813"))
    }

    @Test fun wrongCodesCoolDownThenLock() {
        val s = store()
        s.setupPin(pin.copyOf())
        repeat(VaultLockout.FREE_TRIES) { assertTrue(s.unlockPin("000000".toCharArray()) is VaultStore.PinCheck.Wrong) }
        assertTrue(s.unlockPin("000000".toCharArray()) is VaultStore.PinCheck.Wrong)
        // 第 5 次错之后要等:对的也不收
        assertTrue(s.unlockPin(pin.copyOf()) is VaultStore.PinCheck.Wait)
        now += 61_000
        assertTrue(s.unlockPin(pin.copyOf()) is VaultStore.PinCheck.Ok)
        // 对了清零;再连错到上限就锁定,对的也打不开
        repeat(VaultLockout.MAX_FAILURES) { now += 10 * 60 * 60_000L; s.unlockPin("111111".toCharArray()) }
        now += 24 * 60 * 60_000L
        assertEquals(VaultStore.PinCheck.Locked, s.unlockPin(pin.copyOf()))
        // 次数存在文件里,重开也还是锁着
        assertEquals(VaultStore.PinCheck.Locked, store().unlockPin(pin.copyOf()))
    }

    @Test fun clearRemovesEverything() {
        val dir = File(tmp.root, "vault")
        val s = store(dir)
        s.put(s.setupPin(pin.copyOf()), "银行卡密码", null, fake.toCharArray())
        s.clear()
        assertNull(s.mode())
        assertTrue(s.names().isEmpty())
        assertFalse(File(dir, VaultStore.FILE).exists())
    }

    @Test fun deleteOneLeavesOthersAndSettings() {
        val s = store()
        val k = s.setupPin(pin.copyOf())
        s.put(k, "支付宝支付密码", "在支付宝付款时输入", fake.toCharArray())
        s.put(k, "银行卡密码", null, "13572468".toCharArray())
        s.unlockPin("000000".toCharArray()) // 记一次错,删一项不该清零
        assertTrue(s.delete("支付宝支付密码"))
        assertFalse(s.delete("支付宝支付密码"))
        // 换一个进程读回:另一项、验证方式、错误次数都在
        val again = store()
        assertEquals(listOf(VaultStore.Listed("银行卡密码", null)), again.listed())
        assertEquals(VaultStore.Mode.Pin, again.mode())
        val ok = again.unlockPin(pin.copyOf()) as VaultStore.PinCheck.Ok
        assertArrayEquals("13572468".toCharArray(), again.get(ok.key, "银行卡密码"))
        assertNull(again.get(ok.key, "支付宝支付密码"))
    }

    @Test fun listAndDeleteNeverDecrypt() {
        val dir = File(tmp.root, "vault")
        val s = store(dir)
        val k = s.setupPin(pin.copyOf())
        s.put(k, "a", "用途", fake.toCharArray())
        s.put(k, "b", null, fake.toCharArray())
        // 列出和删除不收数据钥:签名上就没有 K;再把各项密文换成坏的,列出、删除照样成功,说明没去解密
        val d = File(dir, VaultStore.FILE)
        val raw = String(AesGcmKeyCipher { key }.decrypt(d.readBytes()), Charsets.UTF_8)
        val broken = Regex("\"blob\":\"[^\"]*\"").replace(raw, "\"blob\":\"AAAA\"")
        d.writeBytes(AesGcmKeyCipher { key }.encrypt(broken.toByteArray(Charsets.UTF_8)))
        val fresh = store(dir)
        assertEquals(listOf(VaultStore.Listed("a", "用途"), VaultStore.Listed("b", null)), fresh.listed())
        assertTrue(fresh.delete("a"))
        assertEquals(listOf("b"), fresh.names())
        // 列表类型里只有名字和用途
        assertEquals(setOf("name", "purpose"), VaultStore.Listed::class.java.declaredFields.map { it.name }.filterNot { it.startsWith("$") }.toSet())
    }

    @Test fun entryIsBoundToItsName() {
        val s = store()
        val k = s.setupPin(pin.copyOf())
        s.put(k, "a", null, fake.toCharArray())
        // 名字作附加认证:别的钥匙解不开
        val other = VaultCrypto.newDataKey()
        assertTrue(runCatching { s.get(other, "a") }.isFailure)
    }

    @Test fun charsRoundTripWithoutStrings() {
        val c = "支付975318".toCharArray()
        assertArrayEquals(c, VaultCrypto.chars(VaultCrypto.utf8(c)))
    }

    /** 不进系统备份:App 不允许备份,密码箱在 no_backup 下(Vault.get 用 noBackupFilesDir)。 */
    @Test fun excludedFromBackup() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val app = doc.getElementsByTagName("application").item(0) as org.w3c.dom.Element
        assertEquals("false", app.getAttributeNS("http://schemas.android.com/apk/res/android", "allowBackup"))
        val src = File("src/main/java/ai/xianhuang/agent/vault/Vault.kt").readText()
        assertTrue(src.contains("noBackupFilesDir"))
        // 导出对话只碰 files 下的 runs 和工作区
        assertFalse(File("src/main/java/ai/xianhuang/agent/record/ConversationArchive.kt").readText().contains("noBackupFilesDir"))
        // 对话同步只在 no_backup 下放自己的加密块缓存(record-sync-e2e,ADR 0048),不碰密码箱目录;
        // 密码箱上云只经 CloudSync 拿封好的条目(VaultStore.syncEntries),不读 vault.bin
        for (f in listOf("account/RecordCloud.kt", "account/CloudSync.kt")) {
            val text = File("src/main/java/ai/xianhuang/agent/$f").readText()
            assertFalse(f, Regex("""noBackupFilesDir\s*,\s*"vault""").containsMatchIn(text) || text.contains("vault.bin"))
        }
        assertTrue(File("src/main/java/ai/xianhuang/agent/account/RecordCloud.kt").readText().contains("\"record-sync-e2e/"))
    }

    // ---------- 0.6.19 文本条目、6 位校验码必选(ADR 0047) ----------

    @Test fun textEntriesRoundTripWithTheirKind() {
        val dir = File(tmp.root, "vault")
        val s = store(dir)
        val k = s.setupPin(pin.copyOf())
        val id = "11010519491231002X"
        s.put(k, "身份证", null, id.toCharArray(), ai.xianhuang.agent.core.vault.VaultKind.IdNumber)
        s.put(k, "12306登录密码", null, "Hunter2!x".toCharArray(), ai.xianhuang.agent.core.vault.VaultKind.Password)
        s.put(k, "支付宝支付密码", null, fake.toCharArray())
        // 不合规矩的不存
        assertTrue(runCatching { s.put(k, "银行卡", null, "4111111111111112".toCharArray(), ai.xianhuang.agent.core.vault.VaultKind.CardNumber) }.isFailure)
        val again = store(dir)
        assertEquals(mapOf("身份证" to ai.xianhuang.agent.core.vault.VaultKind.IdNumber, "12306登录密码" to ai.xianhuang.agent.core.vault.VaultKind.Password,
            "支付宝支付密码" to ai.xianhuang.agent.core.vault.VaultKind.Digits), again.kinds())
        val ok = again.unlockPin(pin.copyOf()) as VaultStore.PinCheck.Ok
        assertArrayEquals(id.toCharArray(), again.get(ok.key, "身份证"))
        assertArrayEquals("Hunter2!x".toCharArray(), again.get(ok.key, "12306登录密码"))
        val text = String(File(dir, VaultStore.FILE).readBytes(), Charsets.ISO_8859_1)
        assertFalse(text.contains("002X")); assertFalse(text.contains("Hunter2"))
    }

    @Test fun pinIsRequiredAndCountsWrongTries() {
        val s = store()
        // 没建箱:不能验证,也不能存
        assertNull(s.pinRemaining())
        assertEquals(VaultStore.PinCheck.Locked, s.pinBlocked())
        assertTrue(runCatching { s.setupPin("12345".toCharArray()) }.isFailure)
        s.setupPin(pin.copyOf())
        assertTrue(s.hasPin()); assertFalse(s.fingerprintOn())
        assertEquals(VaultLockout.MAX_FAILURES, s.pinRemaining())
        val w = s.unlockPin("000000".toCharArray()) as VaultStore.PinCheck.Wrong
        assertEquals(VaultLockout.MAX_FAILURES - 1, w.remaining)
        assertEquals(VaultLockout.MAX_FAILURES - 1, s.pinRemaining())
        assertTrue(s.unlockPin(pin.copyOf()) is VaultStore.PinCheck.Ok)
        assertEquals(VaultLockout.MAX_FAILURES, s.pinRemaining())
        // 关指纹不要 K,6 位校验码照旧
        assertTrue(s.disableBiometric())
        assertTrue(s.unlockPin(pin.copyOf()) is VaultStore.PinCheck.Ok)
    }

    @Test fun oldFingerprintOnlyVaultGetsAPinAndKeepsItsEntries() {
        // 0.6.18 以前只用指纹建的箱:用一把普通 AES 钥匙代替密钥库的指纹钥匙
        val bioKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val dir = File(tmp.root, "vault")
        val k = VaultCrypto.newDataKey()
        val enc = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply { init(javax.crypto.Cipher.ENCRYPT_MODE, bioKey) }
        val wrapped = java.util.Base64.getEncoder().encodeToString(enc.doFinal(k))
        val iv = java.util.Base64.getEncoder().encodeToString(enc.iv)
        val blob = java.util.Base64.getEncoder().encodeToString(VaultCrypto.seal(VaultCrypto.dataKey(k), fake.toByteArray(), "entry:老密码".toByteArray()))
        dir.mkdirs()
        File(dir, VaultStore.FILE).writeBytes(AesGcmKeyCipher { key }.encrypt(
            """{"mode":"biometric","wrapped":"$wrapped","iv":"$iv","entries":[{"name":"老密码","blob":"$blob"}]}""".toByteArray()))
        val s = store(dir)
        assertEquals(VaultStore.Mode.Biometric, s.mode()); assertFalse(s.hasPin()); assertTrue(s.fingerprintOn())
        s.addPin(k.copyOf(), pin.copyOf())
        val again = store(dir)
        assertTrue(again.hasPin()); assertTrue(again.fingerprintOn())
        val ok = again.unlockPin(pin.copyOf()) as VaultStore.PinCheck.Ok
        assertArrayEquals(fake.toCharArray(), again.get(ok.key, "老密码"))
        // 原来那份指纹包的 K 还能解开
        val dec = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply { init(javax.crypto.Cipher.DECRYPT_MODE, bioKey, javax.crypto.spec.GCMParameterSpec(128, again.biometricIv())) }
        assertArrayEquals(k, again.unlockBiometric(dec))
    }

    @Test fun entryWithoutLocalBlobIsTreatedAsMissing() {
        // 云端恢复的条目可能只有封给同步公钥的那份(0.6.20):本机没有 blob 时当没有,不崩
        val dir = File(tmp.root, "vault")
        val s = store(dir)
        val k = s.setupPin(pin.copyOf())
        s.put(k, "a", null, fake.toCharArray())
        val d = File(dir, VaultStore.FILE)
        val raw = String(AesGcmKeyCipher { key }.decrypt(d.readBytes()), Charsets.UTF_8)
        d.writeBytes(AesGcmKeyCipher { key }.encrypt(Regex(",?\"blob\":\"[^\"]*\"").replace(raw, "").toByteArray()))
        val again = store(dir)
        assertEquals(listOf("a"), again.names())
        assertNull(again.get((again.unlockPin(pin.copyOf()) as VaultStore.PinCheck.Ok).key, "a"))
    }

    @Test fun syncEntriesCarryKindAndSealedCopyAndRestoreNeedsAPin() {
        val (vsk, vpk) = ai.xianhuang.agent.account.E2eCodec.newVaultKeyPair()
        val syncK = ByteArray(32) { 7 }
        val a = store(File(tmp.root, "a"))
        val k = a.setupPin(pin.copyOf())
        a.put(k, "身份证", "订票", "11010519491231002X".toCharArray(), ai.xianhuang.agent.core.vault.VaultKind.IdNumber)
        a.adoptSyncKeys(k, syncK, vsk, vpk, "acct")
        // 接上之后新存的也另封一份给 VPK
        a.put(k, "支付宝支付密码", null, fake.toCharArray())
        val up = a.syncEntries()!!
        assertEquals(setOf("身份证" to "id_number", "支付宝支付密码" to "digits"), up.map { it.name to it.kind }.toSet())
        assertTrue(up.all { it.sealed != null })
        // 本机包着的同步钥要二次验证密码才解得开
        val (k2, vsk2) = a.syncSecrets((a.unlockPin(pin.copyOf()) as VaultStore.PinCheck.Ok).key)!!
        assertArrayEquals(syncK, k2); assertArrayEquals(vsk, vsk2)

        // 新手机:先合进云端条目,设二次验证密码之前当作没设置
        val b = store(File(tmp.root, "b"))
        assertTrue(b.mergeSync(up, vpk, "acct", now))
        assertNull(b.mode())
        val bk = b.setupPin(pin.copyOf())
        assertEquals(listOf("身份证", "支付宝支付密码").sorted(), b.names().sorted())
        assertNull("VSK 接上前解不开", b.get(bk, "身份证"))
        b.adoptSyncKeys(bk, syncK, vsk, vpk, "acct")
        assertArrayEquals("11010519491231002X".toCharArray(), b.get(bk, "身份证"))
        assertEquals(ai.xianhuang.agent.core.vault.VaultKind.IdNumber, b.kinds()["身份证"])
        // 删一项写墓碑;另一台合并后也没了
        now += 1000
        assertTrue(b.delete("支付宝支付密码"))
        assertTrue(a.mergeSync(b.syncEntries()!!, vpk, "acct", now))
        assertEquals(listOf("身份证"), a.names())
        // 重置:同步封装作废,本机自己录的条目还在
        a.dropSync()
        assertNull(a.syncEntries()); assertFalse(a.hasVsk())
        assertEquals(listOf("身份证"), a.names())
    }

    @Test fun adoptingSyncKeysRequiresTheSixDigitPin() {
        // 0.6.18 以前只用指纹建的箱(没有 6 位码):不能接上同步钥
        val dir = File(tmp.root, "vault")
        val k = VaultCrypto.newDataKey()
        dir.mkdirs()
        File(dir, VaultStore.FILE).writeBytes(AesGcmKeyCipher { key }.encrypt("""{"mode":"biometric","wrapped":"AAAA","iv":"AAAA"}""".toByteArray()))
        val s = store(dir)
        val (vsk, vpk) = ai.xianhuang.agent.account.E2eCodec.newVaultKeyPair()
        assertTrue(runCatching { s.adoptSyncKeys(k, ByteArray(32), vsk, vpk, "acct") }.isFailure)
    }
}
