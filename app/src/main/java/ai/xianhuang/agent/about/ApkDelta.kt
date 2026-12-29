package ai.xianhuang.agent.about

import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/** 补丁不能用:格式、长度、哈希任何一样不对。调用方删掉补丁,改下整包。 */
class DeltaRejected(message: String) : IOException(message)

/**
 * APK 增量补丁 XHDLT1 的应用端(格式见 docs/dev/apk-delta.md)。
 * 从手机上已装的旧 APK 加补丁流式拼出新 APK:写到 `<目标>.part`,长度与 SHA-256 都对上头里写的才改名成目标文件。
 * 只防坏补丁拼出错文件;拼好的包之后仍走 [ApkIntegrity] 与 [ApkUpdater.installIntent] 的全部校验。
 */
object ApkDelta {
    private val MAGIC = byteArrayOf('X'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'L'.code.toByte(),
        'T'.code.toByte(), '1'.code.toByte(), 0, 0)
    private const val VERSION = 1
    private const val FLAG_XZ = 1
    const val HEADER_SIZE = 96
    private const val OP_END = 0
    private const val OP_COPY = 1
    private const val OP_DATA = 2
    private const val OP_BSDIFF = 3
    /** 单个 BSDIFF 条目在内存里拼(dex 最大十几 MB);超过就当坏补丁。 */
    private const val MAX_BSDIFF_ENTRY = 64L * 1024 * 1024
    /** 解码内存上限(KiB),preset 6 实际约 9 MiB。 */
    private const val XZ_MEMORY_KIB = 64 * 1024

    /** 拼包要另留的余量(字节)。 */
    const val SPACE_MARGIN = 20L * 1024 * 1024

    /**
     * 这次更新用哪个补丁;返回空就下整包。要求:清单给了新包的 SHA-256 与大小、补丁的 from 是已装 APK、
     * 这个新包没回落过([refused] 里是回落过的新包 SHA-256)、剩余空间够放补丁 + 新包 + 余量。
     */
    fun choose(release: ReleaseInfo, installedSha256: String?, refused: Set<String>, freeBytes: Long): ApkPatch? {
        val target = release.apkDigest?.takeIf { it.startsWith("sha256:") }?.substringAfter(':')?.lowercase() ?: return null
        val size = release.apkSize ?: return null
        if (installedSha256 == null || target in refused) return null
        val patch = release.patches.firstOrNull { it.fromSha256.equals(installedSha256, ignoreCase = true) } ?: return null
        if (patch.size == null || patch.digest == null || patch.size >= size) return null
        if (freeBytes < patch.size + size + SPACE_MARGIN) return null
        return patch
    }

    data class Header(val oldSha256: String, val newSha256: String, val newSize: Long, val bodySize: Long, val xz: Boolean)

    fun readHeader(patch: File): Header {
        if (patch.length() < HEADER_SIZE) throw DeltaRejected("truncated header")
        val head = ByteArray(HEADER_SIZE)
        patch.inputStream().use { DataInputStream(it).readFully(head) }
        if (!head.copyOfRange(0, 8).contentEquals(MAGIC)) throw DeltaRejected("bad magic")
        val d = DataInputStream(head.inputStream(8, HEADER_SIZE - 8))
        val version = d.readUnsignedShort()
        val flags = d.readUnsignedShort()
        d.readInt()
        if (version != VERSION || flags and FLAG_XZ.inv() != 0) throw DeltaRejected("unsupported patch")
        val old = ByteArray(32).also(d::readFully).hex()
        val new = ByteArray(32).also(d::readFully).hex()
        val newSize = d.readLong()
        val body = d.readLong()
        if (newSize <= 0 || body < 0 || patch.length() != HEADER_SIZE + body) throw DeltaRejected("length mismatch")
        return Header(old, new, newSize, body, flags and FLAG_XZ != 0)
    }

    /**
     * 拼包。[expectedSha256]/[expectedSize] 是清单里新安装包的摘要和大小,必须与补丁头一致;[base] 的 SHA-256 必须是补丁的 from。
     * 成功时 [target] 就是新 APK;任何失败抛 [DeltaRejected](或 IO 错误),不留 [target] 与半成品。
     */
    fun apply(base: File, patch: File, target: File, expectedSha256: String, expectedSize: Long?, baseSha256: String? = null) {
        val h = readHeader(patch)
        if (!h.newSha256.equals(expectedSha256, ignoreCase = true)) throw DeltaRejected("patch is for another APK")
        if (expectedSize != null && expectedSize != h.newSize) throw DeltaRejected("size mismatch")
        val actualBase = baseSha256 ?: sha256(base)
        if (!actualBase.equals(h.oldSha256, ignoreCase = true)) throw DeltaRejected("base APK does not match patch")
        val part = File(target.path + ".part")
        target.delete()
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var written = 0L
            RandomAccessFile(base, "r").use { old ->
                val fos = FileOutputStream(part)
                BufferedOutputStream(fos, 1 shl 16).use { out ->
                    fun emit(b: ByteArray, off: Int, len: Int) {
                        written += len
                        if (written > h.newSize) throw DeltaRejected("output longer than declared")
                        out.write(b, off, len)
                        digest.update(b, off, len)
                    }
                    val raw = BufferedInputStream(patch.inputStream(), 1 shl 16)
                    raw.skipFully(HEADER_SIZE.toLong())
                    val body: InputStream = if (h.xz) XZInputStream(raw, XZ_MEMORY_KIB) else raw
                    body.use { stream ->
                        run(DataInputStream(stream), old, ::emit)
                        // 读到流尾:xz 在这里核对块校验与索引,END 之后不许有多余数据
                        if (stream.read() != -1) throw DeltaRejected("trailing data after END")
                    }
                    out.flush()
                    fos.fd.sync()
                }
            }
            if (written != h.newSize) throw DeltaRejected("output length mismatch")
            if (!digest.digest().hex().equals(h.newSha256, ignoreCase = true)) throw DeltaRejected("output SHA-256 mismatch")
            if (!part.renameTo(target)) throw IOException("cannot move rebuilt APK")
        } catch (e: EOFException) {
            throw DeltaRejected("truncated op stream")
        } catch (e: org.tukaani.xz.XZIOException) {
            throw DeltaRejected("bad xz stream: ${e.message}")
        } catch (e: org.tukaani.xz.CorruptedInputException) {
            throw DeltaRejected("bad xz stream: ${e.message}")
        } finally {
            part.delete()
        }
    }

    private fun run(ops: DataInputStream, old: RandomAccessFile, emit: (ByteArray, Int, Int) -> Unit) {
        val buf = ByteArray(1 shl 16)
        val oldSize = old.length()
        while (true) {
            when (ops.readUnsignedByte()) {
                OP_END -> return
                OP_COPY -> {
                    val off = ops.readLong()
                    var n = ops.readLong()
                    if (off < 0 || n < 0 || off > oldSize - n) throw DeltaRejected("copy out of range")
                    old.seek(off)
                    while (n > 0) {
                        val k = minOf(n, buf.size.toLong()).toInt()
                        old.readFully(buf, 0, k)
                        emit(buf, 0, k)
                        n -= k
                    }
                }
                OP_DATA -> {
                    var n = ops.readLong()
                    if (n < 0) throw DeltaRejected("bad data length")
                    while (n > 0) {
                        val k = minOf(n, buf.size.toLong()).toInt()
                        ops.readFully(buf, 0, k)
                        emit(buf, 0, k)
                        n -= k
                    }
                }
                OP_BSDIFF -> {
                    val piece = bspatch(ops, old, oldSize)
                    emit(piece, 0, piece.size)
                }
                else -> throw DeltaRejected("unknown op")
            }
        }
    }

    /** 一个 BSDIFF 操作:旧条目 [off, off+len) 加差分拼出新条目(bspatch 语义,旧数据越界处按 0)。 */
    private fun bspatch(ops: DataInputStream, old: RandomAccessFile, oldSize: Long): ByteArray {
        val off = ops.readLong()
        val len = ops.readLong()
        val newLen = ops.readLong()
        val count = ops.readLong()
        if (off < 0 || len < 0 || off > oldSize - len || len > MAX_BSDIFF_ENTRY) throw DeltaRejected("bsdiff source out of range")
        if (newLen < 0 || newLen > MAX_BSDIFF_ENTRY || count < 0) throw DeltaRejected("bsdiff size out of range")
        val src = ByteArray(len.toInt())
        old.seek(off)
        old.readFully(src)
        val out = ByteArray(newLen.toInt())
        var npos = 0
        var opos = 0L
        for (i in 0 until count) {
            val x = ops.readLong()
            val y = ops.readLong()
            val z = ops.readLong()
            if (x < 0 || y < 0 || x > newLen - npos || y > newLen - npos - x) throw DeltaRejected("bsdiff control out of range")
            ops.readFully(out, npos, x.toInt())
            for (j in 0 until x.toInt()) {
                val p = opos + j
                if (p in 0 until len) out[npos + j] = (out[npos + j] + src[p.toInt()]).toByte()
            }
            npos += x.toInt()
            ops.readFully(out, npos, y.toInt())
            npos += y.toInt()
            opos += x + z
        }
        if (npos.toLong() != newLen) throw DeltaRejected("bsdiff length mismatch")
        return out
    }

    fun sha256(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(1 shl 16).use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                sha.update(buffer, 0, n)
            }
        }
        return sha.digest().hex()
    }

    private fun InputStream.skipFully(n: Long) {
        var left = n
        while (left > 0) {
            val k = skip(left)
            if (k <= 0) { if (read() < 0) throw EOFException() else left-- } else left -= k
        }
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}
