package ai.xianhuang.agent.account

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.crypto.AEADBadTagException

/**
 * 「旧手机给新手机授权」迁移同步钥匙(`xh-e2e/1 handoff`)的密码学与配对二维码(纯 JVM,不碰安卓):
 * - 新手机生成临时 X25519 密钥对 `(eskNew, epkNew)`,上传 `epkNew`;
 * - 6 位配对码由 `SHA-256("xh-e2e/1\nhandoff-code\n" + id + "\n" + kid + "\n" || epkNew)` 前 4 字节大端无符号整数 `mod 1_000_000` 确定性派生,
 *   新旧手机各算各的并与服务端核对,若中间人替换公钥则配对码必然不同;
 * - 旧手机核对配对码并输对二次验证密码解开 `K(32) ‖ VSK(32)` 后,生成临时 X25519 密钥对 `(eskOld, epkOld)`,
 *   计算 `Z = X25519(eskOld, epkNew)`(拒绝全零低阶点),用 `HKDF-SHA256(ikm = Z, salt = epkNew ‖ epkOld, info = "xh-e2e/1 handoff-wrap", len = 32)`
 *   派生封装钥,以 `AAD = aad(account, "handoff", id, kid, code)` 做 AES-256-GCM 封装上传;
 * - 服务端只存 Redis(TTL 5 分钟)并原样转发一次密文,从不持有任何能解开 `K‖VSK` 的材料。
 */
internal object HandoffCodec {
    const val PUB_BYTES = 32
    const val WRAPPED_BYTES = E2eCodec.WRAPPED_BYTES
    const val QR_PREFIX = "xh://sync-handoff?v=1"
    private val ID_RE = Regex("^[0-9a-f]{32}$")
    private val CODE_RE = Regex("^[0-9]{6}$")

    /** 临时 X25519 密钥对:[privateKey] 用完由调用方 [wipe]。 */
    class KeyPair(val privateKey: ByteArray, val publicKey: ByteArray) {
        fun wipe() = privateKey.fill(0)
    }

    /** 旧手机封好的 ECDH 载荷(直接对应 `POST /sync/handoff/:id/approve` 的字段)。 */
    data class Sealed(val ephemeralPublicKey: ByteArray, val nonce: ByteArray, val wrapped: ByteArray) {
        override fun equals(other: Any?) = other is Sealed &&
            ephemeralPublicKey.contentEquals(other.ephemeralPublicKey) &&
            nonce.contentEquals(other.nonce) &&
            wrapped.contentEquals(other.wrapped)
        override fun hashCode(): Int = ephemeralPublicKey.contentHashCode()
    }

    sealed interface Open {
        class Ok(val keys: SyncKeyPackage.Unwrapped) : Open
        /** 标签验不过(配对码、账号、kid 不一致或密文被改)或解出的 K/VSK 与服务端密钥包对不上。 */
        data object Corrupt : Open
    }

    fun generateKeyPair(randomScalar: ByteArray = E2eCodec.randomBytes(PUB_BYTES)): KeyPair {
        require(randomScalar.size == PUB_BYTES)
        val sk = randomScalar.copyOf()
        val pk = X25519.publicFromPrivate(sk)
        return KeyPair(sk, pk)
    }

    /** 公钥指纹:`hex(SHA-256(epk)[0..16])`(32 位小写 hex)。 */
    fun fingerprint(publicKey: ByteArray): String {
        require(publicKey.size == PUB_BYTES)
        return E2eCodec.hex(E2eCodec.sha256(publicKey).copyOf(16))
    }

    /** 确定性 6 位配对码:绑定配对 ID、同步钥 kid 与新机公钥。 */
    fun deriveCode(handoffId: String, kid: String, newPublicKey: ByteArray): String {
        require(ID_RE.matches(handoffId) && ID_RE.matches(kid) && newPublicKey.size == PUB_BYTES)
        val prefix = "${E2eCodec.V}\nhandoff-code\n$handoffId\n$kid\n".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").run {
            update(prefix); update(newPublicKey); digest()
        }
        val num = (ByteBuffer.wrap(digest, 0, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xffffffffL) % 1_000_000L
        return "%06d".format(num)
    }

    /** 界面展示成 `123 456`。 */
    fun formatCode(code: String): String =
        if (code.length == 6) "${code.substring(0, 3)} ${code.substring(3, 6)}" else code

    /** 包含配对 id 与公钥指纹的二维码内容(纯 ASCII,Byte 模式装进 QR Version 4)。 */
    fun qrPayload(handoffId: String, fingerprint: String): String {
        require(ID_RE.matches(handoffId) && ID_RE.matches(fingerprint))
        return "$QR_PREFIX&id=$handoffId&fp=$fingerprint"
    }

    fun handoffAad(account: String, handoffId: String, kid: String, code: String): ByteArray {
        require(ID_RE.matches(handoffId) && ID_RE.matches(kid) && CODE_RE.matches(code))
        return E2eCodec.aad(account, "handoff", handoffId, kid, code)
    }

    /** 旧手机封装 `K(32) ‖ VSK(32)` 给新手机公钥 [newPublicKey];[keys] 由调用方清零。 */
    fun seal(
        account: String,
        handoffId: String,
        kid: String,
        code: String,
        newPublicKey: ByteArray,
        keys: SyncKeyPackage.Unwrapped,
        oldKeyPair: KeyPair = generateKeyPair(),
        nonce: ByteArray = E2eCodec.randomBytes(E2eCodec.NONCE_BYTES),
    ): Sealed {
        require(E2eCodec.kid(keys.k) == kid) { "keys kid mismatch" }
        val shared = X25519.sharedSecret(oldKeyPair.privateKey, newPublicKey)
        val wrapKey = E2eCodec.hkdf(shared, "${E2eCodec.V} handoff-wrap", 32, newPublicKey + oldKeyPair.publicKey)
        val plain = keys.k + keys.vsk
        try {
            val wrapped = E2eCodec.gcmSeal(wrapKey, nonce, plain, handoffAad(account, handoffId, kid, code))
            return Sealed(oldKeyPair.publicKey.copyOf(), nonce.copyOf(), wrapped)
        } finally {
            oldKeyPair.wipe()
            shared.fill(0)
            wrapKey.fill(0)
            plain.fill(0)
        }
    }

    /** 新手机用临时私钥解开旧手机传回的密文,并核对解出的 K 与 VSK 跟服务端密钥包 `(kid, vpk)` 一致。 */
    fun open(
        account: String,
        handoffId: String,
        kid: String,
        code: String,
        newKeyPair: KeyPair,
        vpk: ByteArray,
        oldPublicKey: ByteArray,
        nonce: ByteArray,
        wrapped: ByteArray,
    ): Open {
        if (oldPublicKey.size != PUB_BYTES || nonce.size != E2eCodec.NONCE_BYTES || wrapped.size != WRAPPED_BYTES) {
            return Open.Corrupt
        }
        val shared = runCatching { X25519.sharedSecret(newKeyPair.privateKey, oldPublicKey) }.getOrNull() ?: return Open.Corrupt
        val wrapKey = E2eCodec.hkdf(shared, "${E2eCodec.V} handoff-wrap", 32, newKeyPair.publicKey + oldPublicKey)
        val bundle = try {
            E2eCodec.gcmOpen(wrapKey, nonce, wrapped, handoffAad(account, handoffId, kid, code))
        } catch (_: AEADBadTagException) {
            return Open.Corrupt
        } finally {
            shared.fill(0)
            wrapKey.fill(0)
        }
        if (bundle.size != E2eCodec.BUNDLE_BYTES) {
            bundle.fill(0)
            return Open.Corrupt
        }
        val k = bundle.copyOfRange(0, 32)
        val vsk = bundle.copyOfRange(32, 64)
        bundle.fill(0)
        if (E2eCodec.kid(k) != kid || !E2eCodec.vaultPairMatches(vsk, vpk)) {
            k.fill(0); vsk.fill(0)
            return Open.Corrupt
        }
        return Open.Ok(SyncKeyPackage.Unwrapped(k, vsk))
    }

    /**
     * RFC 7748 X25519 纯 Kotlin 实现(兼容 Android minSdk 29 与桌面 JVM 单测,不依赖 Android 11 才齐的 JCA XEC)。
     * 标量按 RFC 7748 第 5 节 clamp,公钥最高位按规范清零,Montgomery 梯形固定 255 步,全零共享密钥一律拒绝。
     */
    internal object X25519 {
        private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
        private val A24: BigInteger = BigInteger.valueOf(121665)
        private val BASE_U = ByteArray(PUB_BYTES).apply { this[0] = 9 }

        fun publicFromPrivate(privateKey: ByteArray): ByteArray = scalarMult(privateKey, BASE_U)

        fun sharedSecret(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray {
            require(peerPublicKey.size == PUB_BYTES && peerPublicKey.any { it != 0.toByte() }) { "invalid X25519 public key" }
            val out = scalarMult(privateKey, peerPublicKey)
            // RFC 7748 Section 6.1:拒绝全零输出(低阶点)
            require(out.any { it != 0.toByte() }) { "low-order X25519 point" }
            return out
        }

        fun scalarMult(scalarBytes: ByteArray, uBytes: ByteArray): ByteArray {
            require(scalarBytes.size == PUB_BYTES && uBytes.size == PUB_BYTES)
            val k = scalarBytes.copyOf()
            k[0] = (k[0].toInt() and 248).toByte()
            k[31] = ((k[31].toInt() and 127) or 64).toByte()
            val uMasked = uBytes.copyOf()
            uMasked[31] = (uMasked[31].toInt() and 127).toByte()

            val x1 = decodeLittleEndian(uMasked).mod(P)
            var x2 = BigInteger.ONE
            var z2 = BigInteger.ZERO
            var x3 = x1
            var z3 = BigInteger.ONE
            var swap = 0

            try {
                for (t in 254 downTo 0) {
                    val kt = (k[t ushr 3].toInt() ushr (t and 7)) and 1
                    swap = swap xor kt
                    if (swap != 0) {
                        val tx = x2; x2 = x3; x3 = tx
                        val tz = z2; z2 = z3; z3 = tz
                    }
                    swap = kt

                    val a = x2.add(z2).mod(P)
                    val aa = a.multiply(a).mod(P)
                    val b = x2.subtract(z2).mod(P)
                    val bb = b.multiply(b).mod(P)
                    val e = aa.subtract(bb).mod(P)
                    val c = x3.add(z3).mod(P)
                    val d = x3.subtract(z3).mod(P)
                    val da = d.multiply(a).mod(P)
                    val cb = c.multiply(b).mod(P)
                    val sum = da.add(cb).mod(P)
                    val diff = da.subtract(cb).mod(P)
                    x3 = sum.multiply(sum).mod(P)
                    z3 = x1.multiply(diff.multiply(diff).mod(P)).mod(P)
                    x2 = aa.multiply(bb).mod(P)
                    z2 = e.multiply(aa.add(A24.multiply(e)).mod(P)).mod(P)
                }
                if (swap != 0) {
                    val tx = x2; x2 = x3; x3 = tx
                    val tz = z2; z2 = z3; z3 = tz
                }
                val res = x2.multiply(z2.modPow(P.subtract(BigInteger.TWO), P)).mod(P)
                return encodeLittleEndian(res)
            } finally {
                k.fill(0)
            }
        }

        private fun decodeLittleEndian(b: ByteArray): BigInteger {
            val be = ByteArray(b.size) { i -> b[b.size - 1 - i] }
            return BigInteger(1, be)
        }

        private fun encodeLittleEndian(n: BigInteger): ByteArray {
            val be = n.toByteArray()
            val out = ByteArray(PUB_BYTES)
            var src = be.size - 1
            var dst = 0
            while (src >= 0 && dst < PUB_BYTES) {
                out[dst++] = be[src--]
            }
            return out
        }
    }
}

/**
 * 标准 ISO/IEC 18004 QR Code 编码器(Byte 模式、纠错等级 L,支持 Version 1..6,最长 134 字节):
 * 用于把 `xh://sync-handoff?v=1&id=<32hex>&fp=<32hex>`(90 字节 → Version 5,37×37 模块)画在 Compose `Canvas` 上。
 */
internal object HandoffQr {
    class Matrix(val size: Int, private val dark: BooleanArray) {
        fun get(x: Int, y: Int): Boolean = dark[y * size + x]
    }

    private data class Spec(val version: Int, val totalCodewords: Int, val ecCodewordsPerBlock: Int, val blocks: Int, val align: IntArray)

    // ISO/IEC 18004 Table 7 & Table 9 (ECC Level L)
    private val SPECS = listOf(
        Spec(1, 26, 7, 1, intArrayOf()),
        Spec(2, 44, 10, 1, intArrayOf(6, 18)),
        Spec(3, 70, 15, 1, intArrayOf(6, 22)),
        Spec(4, 100, 20, 1, intArrayOf(6, 26)),
        Spec(5, 134, 26, 1, intArrayOf(6, 30)),
        Spec(6, 172, 18, 2, intArrayOf(6, 34)),
    )

    fun encode(text: String): Matrix {
        val payload = text.toByteArray(Charsets.UTF_8)
        // Byte 模式头部:4 bit mode(0100) + 8 bit 长度 = 12 bits(2 字节不到),算容量留 2 字节余量
        val spec = SPECS.firstOrNull { payload.size + 2 <= it.totalCodewords - it.ecCodewordsPerBlock * it.blocks }
            ?: throw IllegalArgumentException("QR payload too long: ${payload.size}")
        val dataCap = spec.totalCodewords - spec.ecCodewordsPerBlock * spec.blocks
        val data = buildDataCodewords(payload, dataCap)
        val all = interleaveWithEc(data, spec)
        val size = spec.version * 4 + 17
        val modules = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)

        fun setFunc(x: Int, y: Int, v: Boolean) {
            modules[y * size + x] = v
            isFunction[y * size + x] = true
        }

        // 三个 7x7 定位图案 + 分隔白边
        fun drawFinder(cx: Int, cy: Int) {
            for (dy in -4..4) for (dx in -4..4) {
                val x = cx + dx; val y = cy + dy
                if (x in 0 until size && y in 0 until size) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    setFunc(x, y, dist != 2 && dist != 4)
                }
            }
        }
        drawFinder(3, 3)
        drawFinder(size - 4, 3)
        drawFinder(3, size - 4)

        // 时钟线
        for (i in 8 until size - 8) {
            if (!isFunction[6 * size + i]) setFunc(i, 6, i % 2 == 0)
            if (!isFunction[i * size + 6]) setFunc(6, i, i % 2 == 0)
        }

        // 校正图案(避开三个定位角)
        val pos = spec.align
        for (ay in pos) for (ax in pos) {
            if ((ax == 6 && ay == 6) || (ax == 6 && ay == size - 7) || (ax == size - 7 && ay == 6)) continue
            for (dy in -2..2) for (dx in -2..2) {
                val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                setFunc(ax + dx, ay + dy, dist != 1)
            }
        }

        // Dark module + 预留格式信息位
        setFunc(8, size - 8, true)
        for (i in 0..8) {
            if (i != 6) {
                if (!isFunction[8 * size + i]) setFunc(i, 8, false)
                if (!isFunction[i * size + 8]) setFunc(8, i, false)
            }
        }
        for (i in 0..7) {
            if (!isFunction[8 * size + (size - 1 - i)]) setFunc(size - 1 - i, 8, false)
            if (!isFunction[(size - 1 - i) * size + 8]) setFunc(8, size - 1 - i, false)
        }

        // 按蛇形从右到左填入数据与纠错 bit
        var bitIdx = 0
        val totalBits = all.size * 8
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                val upward = ((size - 1 - right) / 2) % 2 == 0
                val y = if (upward) size - 1 - vert else vert
                for (j in 0..1) {
                    val x = right - j
                    if (!isFunction[y * size + x]) {
                        val bit = if (bitIdx < totalBits) ((all[bitIdx ushr 3].toInt() ushr (7 - (bitIdx and 7))) and 1) == 1 else false
                        modules[y * size + x] = bit
                        bitIdx++
                    }
                }
            }
            right -= 2
        }

        // 选惩罚分最低的掩码(0..7)
        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestGrid = modules
        for (mask in 0..7) {
            val trial = modules.copyOf()
            applyMask(trial, isFunction, size, mask)
            writeFormatBits(trial, size, mask)
            val p = penalty(trial, size)
            if (p < bestPenalty) {
                bestPenalty = p; bestMask = mask; bestGrid = trial
            }
        }
        check(bestMask in 0..7)
        return Matrix(size, bestGrid)
    }

    private fun buildDataCodewords(payload: ByteArray, capacity: Int): ByteArray {
        val bits = ArrayList<Int>(capacity * 8)
        fun pushBits(v: Int, len: Int) {
            for (i in len - 1 downTo 0) bits.add((v ushr i) and 1)
        }
        pushBits(0b0100, 4) // Byte mode
        pushBits(payload.size, 8)
        for (b in payload) pushBits(b.toInt() and 0xff, 8)
        val maxBits = capacity * 8
        repeat(minOf(4, maxBits - bits.size)) { bits.add(0) }
        while (bits.size % 8 != 0) bits.add(0)
        val out = ByteArray(capacity)
        for (i in 0 until bits.size / 8) {
            var v = 0
            for (j in 0..7) v = (v shl 1) or bits[i * 8 + j]
            out[i] = v.toByte()
        }
        var padIdx = bits.size / 8
        var toggle = true
        while (padIdx < capacity) {
            out[padIdx++] = (if (toggle) 0xEC else 0x11).toByte()
            toggle = !toggle
        }
        return out
    }

    private fun interleaveWithEc(data: ByteArray, spec: Spec): ByteArray {
        val blockSize = data.size / spec.blocks
        val dataBlocks = Array(spec.blocks) { i -> data.copyOfRange(i * blockSize, (i + 1) * blockSize) }
        val gen = rsGenerator(spec.ecCodewordsPerBlock)
        val ecBlocks = Array(spec.blocks) { i -> rsRemainder(dataBlocks[i], gen) }
        val out = ByteArray(spec.totalCodewords)
        var pos = 0
        for (col in 0 until blockSize) for (b in 0 until spec.blocks) out[pos++] = dataBlocks[b][col]
        for (col in 0 until spec.ecCodewordsPerBlock) for (b in 0 until spec.blocks) out[pos++] = ecBlocks[b][col]
        return out
    }

    private fun gfMul(x: Int, y: Int): Int {
        var r = 0
        var a = x
        var b = y
        for (i in 7 downTo 0) {
            r = (r shl 1) xor ((r ushr 7) * 0x11D)
            r = r xor (((b ushr i) and 1) * a)
        }
        return r
    }

    private fun rsGenerator(degree: Int): ByteArray {
        val g = ByteArray(degree)
        g[degree - 1] = 1
        var root = 1
        repeat(degree) {
            for (j in 0 until degree) {
                g[j] = (gfMul(g[j].toInt() and 0xff, root) xor (if (j + 1 < degree) g[j + 1].toInt() and 0xff else 0)).toByte()
            }
            root = gfMul(root, 0x02)
        }
        return g
    }

    private fun rsRemainder(data: ByteArray, gen: ByteArray): ByteArray {
        val res = ByteArray(gen.size)
        for (b in data) {
            val factor = (b.toInt() xor res[0].toInt()) and 0xff
            System.arraycopy(res, 1, res, 0, res.size - 1)
            res[res.size - 1] = 0
            for (i in gen.indices) res[i] = (res[i].toInt() xor gfMul(gen[i].toInt() and 0xff, factor)).toByte()
        }
        return res
    }

    private fun applyMask(grid: BooleanArray, isFunc: BooleanArray, size: Int, mask: Int) {
        for (y in 0 until size) for (x in 0 until size) {
            if (isFunc[y * size + x]) continue
            val invert = when (mask) {
                0 -> (x + y) % 2 == 0
                1 -> y % 2 == 0
                2 -> x % 3 == 0
                3 -> (x + y) % 3 == 0
                4 -> (y / 2 + x / 3) % 2 == 0
                5 -> (x * y) % 2 + (x * y) % 3 == 0
                6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
                else -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
            }
            if (invert) grid[y * size + x] = !grid[y * size + x]
        }
    }

    /** ECC Level L 的格式指示符为 `01` (ISO/IEC 18004 Annex C BCH(15,5) 掩码 0x5412)。 */
    private fun writeFormatBits(grid: BooleanArray, size: Int, mask: Int) {
        val data = (0b01 shl 3) or mask
        var rem = data
        repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
        val bits = ((data shl 10) or rem) xor 0x5412
        fun bit(i: Int) = ((bits ushr i) and 1) == 1

        for (i in 0..5) grid[i * size + 8] = bit(i)
        grid[7 * size + 8] = bit(6)
        grid[8 * size + 8] = bit(7)
        grid[8 * size + 7] = bit(8)
        for (i in 9..14) grid[8 * size + (14 - i)] = bit(i)

        for (i in 0..7) grid[8 * size + (size - 1 - i)] = bit(i)
        for (i in 8..14) grid[(size - 15 + i) * size + 8] = bit(i)
    }

    private fun penalty(grid: BooleanArray, size: Int): Int {
        var score = 0
        for (y in 0 until size) {
            var runColor = grid[y * size]
            var runLen = 1
            for (x in 1 until size) {
                val c = grid[y * size + x]
                if (c == runColor) {
                    runLen++
                    if (runLen == 5) score += 3 else if (runLen > 5) score += 1
                } else { runColor = c; runLen = 1 }
            }
        }
        for (x in 0 until size) {
            var runColor = grid[x]
            var runLen = 1
            for (y in 1 until size) {
                val c = grid[y * size + x]
                if (c == runColor) {
                    runLen++
                    if (runLen == 5) score += 3 else if (runLen > 5) score += 1
                } else { runColor = c; runLen = 1 }
            }
        }
        for (y in 0 until size - 1) for (x in 0 until size - 1) {
            val c = grid[y * size + x]
            if (c == grid[y * size + x + 1] && c == grid[(y + 1) * size + x] && c == grid[(y + 1) * size + x + 1]) score += 3
        }
        return score
    }
}
