package ai.xianhuang.agent.core.account

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 按账号封存本机个人数据。
 *
 * 退出登录时把这个账号的个人数据打包，用账号数据密钥（DEK，AES-256）加密成一个封存包，
 * 校验能完整解开、内容一致后才删明文；重新登录取回同一把 DEK 后解开还原。
 *
 * 红线（不丢数据）：
 * - 封存包写完并逐文件校验通过前，一个明文都不删；任何一步失败都保留全部明文（等于 0.6.10 的行为）。
 * - 打包后被改过的文件（大小或修改时间变了）不删，留着明文。
 * - 封存包从不覆盖：每次封存一个新文件，按时间顺序解开。
 * - 解开时先整包解到暂存目录、认证全部通过才往回放；目标位置已有文件时不覆盖，先把它挪到旁边的
 *   `<名字>.before-restore-<时间>`；全部放回后才删封存包。DEK 不对、包损坏、空间不够都保留封存包。
 *
 * 格式：头 `XHSEAL` + 版本 1；之后是一串分块，每块 `[密文长度 int][IV 12 字节][密文]`，AES-GCM，
 * 附加认证数据 = 账号标识 + 块序号 + 是否最后一块，防止换账号、调换、截断。明文是一串条目：
 * `[类型 byte][相对路径 UTF][修改时间 long][长度 long][内容]`，类型 0 表示结束。
 */
class AccountSeal(
    /** 应用数据根目录（Android 上是 `dataDir`），条目路径都相对它。 */
    private val root: File,
    private val random: SecureRandom = SecureRandom(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val chunkSize: Int = DEFAULT_CHUNK,
) {

    sealed interface SealResult {
        /** 已封存并删除明文。[kept] 是打包后被改过、因此保留明文的文件。 */
        data class Sealed(val bundle: File?, val files: Int, val bytes: Long, val kept: List<String>) : SealResult
        /** 没封存，明文原样保留。 */
        data class Failed(val reason: String, val cause: Throwable? = null) : SealResult
    }

    sealed interface UnsealResult {
        /** 已还原并删除封存包。[conflicts] 是原已存在、被挪到旁边留着的文件（相对路径）。 */
        data class Restored(val bundles: Int, val files: Int, val conflicts: List<String>) : UnsealResult
        /** 没有封存包。 */
        data object Nothing : UnsealResult
        /** 解不开（DEK 不对、包损坏等），封存包原样保留，现有文件一个没动。 */
        data class Failed(val reason: String, val cause: Throwable? = null) : UnsealResult
    }

    /**
     * 把 [entries]（相对 [root] 的文件或目录，不存在的跳过）封存到 [bundleDir] 下一个新封存包。
     * 没有任何文件时不写包，返回 Sealed(bundle=null)。
     */
    fun seal(dek: ByteArray, account: String, entries: List<String>, bundleDir: File): SealResult {
        if (dek.size != KEY_BYTES) return SealResult.Failed("bad key length ${dek.size}")
        val files = try {
            collect(entries)
        } catch (e: Exception) {
            return SealResult.Failed("collect: ${e.message}", e)
        }
        if (files.isEmpty()) return SealResult.Sealed(null, 0, 0, emptyList())
        if (!bundleDir.isDirectory && !bundleDir.mkdirs()) return SealResult.Failed("mkdir $bundleDir")
        // 上次封存写到一半被杀留下的半个包:没改名成正式包,明文一个没删,直接丢掉
        bundleDir.listFiles { f -> f.isFile && f.name.startsWith("sealed-") && f.name.endsWith(".bin.tmp") }.orEmpty().forEach { it.delete() }
        val name = nextBundleName(bundleDir)
        val tmp = File(bundleDir, "$name.tmp")
        val packed = LinkedHashMap<String, Packed>()
        try {
            FileOutputStream(tmp).use { fos ->
                val enc = SealOutputStream(fos, dek, account)
                val out = DataOutputStream(enc)
                for (f in files) {
                    val rel = relative(f)
                    val size = f.length()
                    val mtime = f.lastModified()
                    out.writeByte(TYPE_FILE)
                    out.writeUTF(rel)
                    out.writeLong(mtime)
                    out.writeLong(size)
                    val md = MessageDigest.getInstance("SHA-256")
                    var copied = 0L
                    FileInputStream(f).use { input ->
                        val buf = ByteArray(BUF)
                        while (copied < size) {
                            val n = input.read(buf, 0, minOf(buf.size.toLong(), size - copied).toInt())
                            if (n < 0) throw EOFException("$rel shrank while sealing")
                            out.write(buf, 0, n)
                            md.update(buf, 0, n)
                            copied += n
                        }
                    }
                    packed[rel] = Packed(f, size, mtime, md.digest())
                }
                out.writeByte(TYPE_END)
                out.flush()
                enc.finish()
                fos.fd.sync()
            }
            verify(tmp, dek, account, packed)
            val bundle = File(bundleDir, name)
            if (bundle.exists() || !tmp.renameTo(bundle)) throw IllegalStateException("rename $tmp")
            // 封存包落盘、校验通过后才删明文；打包后又被改过的留着
            val kept = ArrayList<String>()
            for ((rel, p) in packed) {
                if (p.file.length() != p.size || p.file.lastModified() != p.mtime) kept += rel
                else p.file.delete()
            }
            pruneEmptyDirs(entries)
            return SealResult.Sealed(bundle, packed.size, packed.values.sumOf { it.size }, kept)
        } catch (e: Throwable) {
            tmp.delete()
            return SealResult.Failed("seal: ${e.message}", e)
        }
    }

    /** 解开 [bundleDir] 下全部封存包（按时间顺序）。 */
    fun unseal(dek: ByteArray, account: String, bundleDir: File): UnsealResult {
        val bundles = bundlesIn(bundleDir)
        if (bundles.isEmpty()) return UnsealResult.Nothing
        if (dek.size != KEY_BYTES) return UnsealResult.Failed("bad key length ${dek.size}")
        var files = 0
        val conflicts = ArrayList<String>()
        for (bundle in bundles) {
            val staging = File(bundleDir, "${bundle.name}.staging")
            try {
                staging.deleteRecursively()
                val staged = extract(bundle, dek, account, staging)
                val stamp = clock()
                for ((rel, mtime) in staged) {
                    val src = File(staging, rel)
                    val dst = File(root, rel)
                    if (dst.isFile && sameContent(src, dst)) {
                        // 上次解到一半进程被杀、这个文件已放回过:内容一样就不再挪一份到旁边
                        src.delete()
                        dst.setLastModified(mtime)
                        files++
                        continue
                    }
                    if (dst.exists()) {
                        // 登录后、解开前新写的同名文件(如登录时接上的官方模型):挪到旁边留着,不覆盖、不删
                        val aside = File(dst.parentFile, "${dst.name}.before-restore-$stamp")
                        if (!dst.renameTo(aside)) throw IllegalStateException("cannot move aside $rel")
                        conflicts += relative(aside)
                    }
                    dst.parentFile?.mkdirs()
                    if (!src.renameTo(dst)) {
                        src.copyTo(dst, overwrite = false)
                        src.delete()
                    }
                    dst.setLastModified(mtime)
                    files++
                }
                bundle.delete()
                staging.deleteRecursively()
            } catch (e: Throwable) {
                // 暂存里没放回去的文件留在暂存目录也无妨：封存包还在，下次重解
                staging.deleteRecursively()
                return UnsealResult.Failed("unseal ${bundle.name}: ${e.message}", e)
            }
        }
        return UnsealResult.Restored(bundles.size, files, conflicts)
    }

    /** [bundleDir] 下有没有待解开的封存包。 */
    fun hasBundles(bundleDir: File): Boolean = bundlesIn(bundleDir).isNotEmpty()

    // ---- 内部 ----

    private class Packed(val file: File, val size: Long, val mtime: Long, val sha: ByteArray)

    private fun collect(entries: List<String>): List<File> {
        val rootCanon = root.canonicalFile
        val out = LinkedHashMap<String, File>()
        for (e in entries.flatMap(::expand)) {
            val f = File(root, e)
            if (!f.canonicalFile.path.startsWith(rootCanon.path)) throw IllegalArgumentException("outside root: $e")
            f.walkTopDown()
                .onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }
                .filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) }
                .forEach { out.putIfAbsent(it.canonicalPath, it) }
        }
        return out.values.toList()
    }

    /** 条目最后一段以 `*` 结尾时按前缀匹配同目录下的文件(如 `files/runs-v3.json*` 含 `.tmp`、`.corrupt-1`)。 */
    internal fun expand(entry: String): List<String> {
        if (!entry.endsWith("*")) return listOf(entry)
        val parentPath = entry.substringBeforeLast('/', "")
        val prefix = entry.substringAfterLast('/').removeSuffix("*")
        val parent = if (parentPath.isEmpty()) root else File(root, parentPath)
        return parent.list().orEmpty().filter { it.startsWith(prefix) }.sorted()
            .map { if (parentPath.isEmpty()) it else "$parentPath/$it" }
    }

    /** 删除 [entries](支持同样的 `*` 前缀);用于退出时「清除」类数据。 */
    fun delete(entries: List<String>) {
        val rootCanon = root.canonicalFile
        for (e in entries.flatMap(::expand)) {
            val f = File(root, e)
            if (!f.canonicalFile.path.startsWith(rootCanon.path)) continue
            if (java.nio.file.Files.isSymbolicLink(f.toPath())) f.delete() else f.deleteRecursively()
        }
    }

    /** [entries] 里有没有任何文件。 */
    fun anyFiles(entries: List<String>): Boolean = runCatching { collect(entries).isNotEmpty() }.getOrDefault(false)

    private fun sameContent(a: File, b: File): Boolean {
        if (a.length() != b.length()) return false
        fun sha(f: File) = MessageDigest.getInstance("SHA-256").also { md ->
            FileInputStream(f).use { input -> val buf = ByteArray(BUF); while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        }.digest()
        return MessageDigest.isEqual(sha(a), sha(b))
    }

    private fun relative(f: File): String = f.absoluteFile.relativeTo(root.absoluteFile).invariantSeparatorsPath

    private fun pruneEmptyDirs(entries: List<String>) {
        for (e in entries) {
            val f = File(root, e)
            if (f.isDirectory) f.walkBottomUp().filter { it.isDirectory && (it.list()?.isEmpty() == true) && it != f }
                .forEach { it.delete() }
        }
    }

    private fun nextBundleName(dir: File): String {
        var t = clock()
        while (File(dir, "sealed-$t.bin").exists() || File(dir, "sealed-$t.bin.tmp").exists()) t++
        return "sealed-$t.bin"
    }

    private fun bundlesIn(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && BUNDLE_RE.matches(f.name) }.orEmpty()
            .sortedBy { BUNDLE_RE.matchEntire(it.name)!!.groupValues[1].toLong() }

    /** 整包解一遍，逐文件比对摘要；有任何不一致抛异常。 */
    private fun verify(bundle: File, dek: ByteArray, account: String, packed: Map<String, Packed>) {
        val seen = HashSet<String>()
        FileInputStream(bundle).use { fis ->
            val input = DataInputStream(SealInputStream(fis, dek, account))
            val buf = ByteArray(BUF)
            while (true) {
                val type = input.readByte().toInt()
                if (type == TYPE_END) break
                require(type == TYPE_FILE) { "bad entry type $type" }
                val rel = input.readUTF()
                input.readLong()
                var left = input.readLong()
                val md = MessageDigest.getInstance("SHA-256")
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) throw EOFException("truncated $rel")
                    md.update(buf, 0, n)
                    left -= n
                }
                val p = packed[rel] ?: throw IllegalStateException("unexpected $rel")
                check(MessageDigest.isEqual(p.sha, md.digest())) { "digest mismatch $rel" }
                seen += rel
            }
            check(input.read() == -1) { "trailing data" }
        }
        check(seen == packed.keys) { "missing ${packed.keys - seen}" }
    }

    /** 解到暂存目录；返回 相对路径 → 修改时间。认证不过抛异常。 */
    private fun extract(bundle: File, dek: ByteArray, account: String, staging: File): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        val stagingCanon = staging.absoluteFile.normalize()
        FileInputStream(bundle).use { fis ->
            val input = DataInputStream(SealInputStream(fis, dek, account))
            val buf = ByteArray(BUF)
            while (true) {
                val type = input.readByte().toInt()
                if (type == TYPE_END) break
                require(type == TYPE_FILE) { "bad entry type $type" }
                val rel = input.readUTF()
                val mtime = input.readLong()
                var left = input.readLong()
                val dst = File(staging, rel).absoluteFile.normalize()
                require(dst.path.startsWith(stagingCanon.path + File.separator)) { "bad path $rel" }
                dst.parentFile?.mkdirs()
                FileOutputStream(dst).use { fo ->
                    while (left > 0) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) throw EOFException("truncated $rel")
                        fo.write(buf, 0, n)
                        left -= n
                    }
                    fo.fd.sync()
                }
                out[rel] = mtime
            }
            check(input.read() == -1) { "trailing data" }
        }
        return out
    }

    /** 分块 AES-GCM 加密流。必须调 [finish] 写出最后一块。 */
    private inner class SealOutputStream(
        private val out: OutputStream,
        dek: ByteArray,
        private val account: String,
    ) : OutputStream() {
        private val key = SecretKeySpec(dek, "AES")
        private val buf = ByteArray(chunkSize)
        private var len = 0
        private var index = 0L
        private var finished = false

        init {
            out.write(MAGIC)
            out.write(VERSION)
        }

        override fun write(b: Int) {
            if (len == buf.size) emit(false)
            buf[len++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, n: Int) {
            var o = off
            var left = n
            while (left > 0) {
                if (len == buf.size) emit(false)
                val k = minOf(left, buf.size - len)
                System.arraycopy(b, o, buf, len, k)
                len += k; o += k; left -= k
            }
        }

        fun finish() {
            check(!finished)
            emit(true)
            finished = true
            out.flush()
        }

        private fun emit(last: Boolean) {
            val iv = ByteArray(IV_BYTES).also(random::nextBytes)
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            c.updateAAD(aad(account, index, last))
            val ct = c.doFinal(buf, 0, len)
            val d = DataOutputStream(out)
            d.writeInt(ct.size)
            d.write(iv)
            d.write(ct)
            index++
            len = 0
        }
    }

    /** 分块 AES-GCM 解密流。没读到最后一块就到文件尾视为截断。 */
    private class SealInputStream(input: InputStream, dek: ByteArray, private val account: String) : InputStream() {
        private val d = DataInputStream(input)
        private val key = SecretKeySpec(dek, "AES")
        private var chunk = ByteArray(0)
        private var pos = 0
        private var index = 0L
        private var sawLast = false

        init {
            val magic = ByteArray(MAGIC.size)
            d.readFully(magic)
            require(magic.contentEquals(MAGIC)) { "not a seal bundle" }
            require(d.readUnsignedByte() == VERSION) { "unsupported seal version" }
        }

        private fun fill(): Boolean {
            while (pos >= chunk.size) {
                if (sawLast) return false
                val n = d.readInt()
                require(n in TAG_BITS / 8..(1 shl 26)) { "bad chunk size $n" }
                val iv = ByteArray(IV_BYTES).also(d::readFully)
                val ct = ByteArray(n).also(d::readFully)
                // 先按「不是最后一块」认证，不过再按「最后一块」认证
                chunk = open(iv, ct, false) ?: open(iv, ct, true)?.also { sawLast = true }
                    ?: throw javax.crypto.AEADBadTagException("chunk $index failed authentication")
                pos = 0
                index++
                if (sawLast) require(d.read() == -1) { "data after last chunk" }
            }
            return true
        }

        private fun open(iv: ByteArray, ct: ByteArray, last: Boolean): ByteArray? = try {
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            c.updateAAD(aad(account, index, last))
            c.doFinal(ct)
        } catch (_: javax.crypto.AEADBadTagException) {
            null
        }

        override fun read(): Int {
            if (!fill()) return -1
            return chunk[pos++].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!fill()) return -1
            val k = minOf(len, chunk.size - pos)
            System.arraycopy(chunk, pos, b, off, k)
            pos += k
            return k
        }
    }

    companion object {
        const val KEY_BYTES = 32
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val DEFAULT_CHUNK = 1 shl 20
        private const val BUF = 64 * 1024
        private const val TYPE_END = 0
        private const val TYPE_FILE = 1
        private const val VERSION = 1
        private val MAGIC = "XHSEAL".toByteArray(Charsets.US_ASCII)
        private val BUNDLE_RE = Regex("sealed-(\\d+)\\.bin")

        private fun aad(account: String, index: Long, last: Boolean): ByteArray {
            val a = account.toByteArray(Charsets.UTF_8)
            val bb = java.nio.ByteBuffer.allocate(MAGIC.size + 4 + a.size + 8 + 1)
            bb.put(MAGIC).putInt(a.size).put(a).putLong(index).put(if (last) 1 else 0)
            return bb.array()
        }
    }
}
