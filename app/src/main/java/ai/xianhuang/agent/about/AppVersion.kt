package ai.xianhuang.agent.about

/**
 * 版本号比较,按「主.次.修订[-预发布][+构建]」的习惯:开头的 v 去掉,数字段逐个比(缺的当 0),
 * 数字一样时正式版比带预发布后缀的新,两个都带后缀时按点分的各段比(数字按大小,文字按字典序,数字段排在文字段前)。
 * 构建后缀(+ 之后)不参与比较。
 *
 * 商店包的渠道后缀(`0.7.3.7-oppo`、`-vivo`、`-honor`、`-mi`、`-huawei`,见 [CHANNELS])不是预发布:比较前去掉,
 * 同一个版本号、后缀不同(或一个有一个没有)算一样新,不会互相提示升级;版本号不同照常比。
 */
object AppVersion {
    /** 商店包版本名的渠道后缀(构建参数 storeChannel 的取值)。 */
    val CHANNELS = setOf("mi", "honor", "oppo", "vivo", "huawei")

    fun normalize(v: String): String = v.trim().removePrefix("v").removePrefix("V").trim()

    /** 去掉开头的 v 和商店渠道后缀:`0.7.3.7-oppo` → `0.7.3.7`;不是渠道后缀的(`-beta.1`)原样留着。 */
    fun withoutChannel(v: String): String {
        val s = normalize(v)
        val suffix = s.substringAfter('-', "")
        return if (suffix.lowercase() in CHANNELS) s.substringBefore('-') else s
    }

    fun compare(a: String, b: String): Int {
        val (coreA, preA) = split(a)
        val (coreB, preB) = split(b)
        for (i in 0 until maxOf(coreA.size, coreB.size)) {
            val c = coreA.getOrElse(i) { 0 }.compareTo(coreB.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return when {
            preA == null && preB == null -> 0
            preA == null -> 1
            preB == null -> -1
            else -> comparePre(preA, preB)
        }
    }

    /** [candidate] 比 [current] 新。 */
    fun isNewer(candidate: String, current: String): Boolean = compare(candidate, current) > 0

    private fun split(v: String): Pair<List<Int>, String?> {
        val s = withoutChannel(normalize(v).substringBefore('+'))
        val core = s.substringBefore('-')
        val pre = if ('-' in s) s.substringAfter('-').takeIf { it.isNotEmpty() } else null
        val parts = core.split('.').map { part -> part.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        return parts to pre
    }

    private fun comparePre(a: String, b: String): Int {
        val pa = a.split('.')
        val pb = b.split('.')
        for (i in 0 until minOf(pa.size, pb.size)) {
            val na = pa[i].toIntOrNull()
            val nb = pb[i].toIntOrNull()
            val c = when {
                na != null && nb != null -> na.compareTo(nb)
                na != null -> -1
                nb != null -> 1
                else -> pa[i].compareTo(pb[i])
            }
            if (c != 0) return c
        }
        return pa.size.compareTo(pb.size)
    }
}
