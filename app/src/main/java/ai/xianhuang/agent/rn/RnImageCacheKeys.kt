package ai.xianhuang.agent.rn

import android.net.Uri
import com.facebook.imagepipeline.cache.DefaultCacheKeyFactory

/**
 * RN 图片(Fresco)的缓存键:去掉 OSS / S3 的签名参数。
 *
 * 后端给的头像、图片多是 15 分钟到 1 小时有效的签名地址,每次取资料、会话列表都会重新签名。Fresco 默认按完整地址
 * 当缓存键,换了签名内存、磁盘缓存都认不出,同一张头像每次进「我的」、晃友页都重新下载,先空着再冒出来(0.6.18.3)。
 * 这里只去掉签名用的那几个参数,`x-oss-process` 这类会改变图片内容的参数保留;对象内容用新路径发布(同个人封面缓存)。
 */
object RnImageCacheKeys {
    private val signing = setOf(
        "expires", "ossaccesskeyid", "signature", "security-token",
        "x-oss-signature", "x-oss-signature-version", "x-oss-credential", "x-oss-date", "x-oss-expires",
        "x-oss-additional-headers", "x-oss-security-token", "x-oss-ac-source-ip", "x-oss-ac-subnet-mask",
    )

    private fun isSigning(name: String): Boolean {
        val n = name.lowercase()
        return n in signing || n.startsWith("x-amz-")
    }

    /** 去掉签名参数后的地址;不是 http(s) 或没有签名参数时原样返回。 */
    fun stripSigning(url: String): String {
        if (!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) return url
        val q = url.indexOf('?')
        if (q < 0) return url
        val hash = url.indexOf('#', q).let { if (it < 0) url.length else it }
        val params = url.substring(q + 1, hash).split('&').filter { it.isNotEmpty() }
        val kept = params.filterNot { p ->
            val name = p.substringBefore('=')
            isSigning(runCatching { java.net.URLDecoder.decode(name, "UTF-8") }.getOrDefault(name))
        }
        if (kept.size == params.size) return url
        val base = url.substring(0, q)
        val fragment = url.substring(hash)
        return (if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}") + fragment
    }

    /** 交给 Fresco 的键工厂:内存缓存、磁盘缓存都按去掉签名的地址认。 */
    val factory: DefaultCacheKeyFactory = object : DefaultCacheKeyFactory() {
        override fun getCacheKeySourceUri(sourceUri: Uri): Uri {
            val s = sourceUri.toString()
            val stripped = stripSigning(s)
            return if (stripped == s) sourceUri else Uri.parse(stripped)
        }
    }
}
