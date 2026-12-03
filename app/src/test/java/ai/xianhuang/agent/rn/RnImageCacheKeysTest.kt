package ai.xianhuang.agent.rn

import org.junit.Assert.assertEquals
import org.junit.Test

/** RN 图片缓存键:去掉签名参数,同一对象换了签名命中同一缓存;改变图片内容的参数保留。 */
class RnImageCacheKeysTest {
    @Test fun stripsOssV1Signature() {
        assertEquals(
            "https://b.oss-cn-hangzhou.aliyuncs.com/avatar/a.webp",
            RnImageCacheKeys.stripSigning("https://b.oss-cn-hangzhou.aliyuncs.com/avatar/a.webp?OSSAccessKeyId=AK&Expires=1700000000&Signature=abc%3D"),
        )
    }

    @Test fun differentSignaturesGiveSameKey() {
        val a = RnImageCacheKeys.stripSigning("https://h/x.jpg?Expires=1&OSSAccessKeyId=k&Signature=s1&security-token=t")
        val b = RnImageCacheKeys.stripSigning("https://h/x.jpg?Expires=2&OSSAccessKeyId=k&Signature=s2&security-token=t2")
        assertEquals(a, b)
    }

    @Test fun stripsOssV4AndS3ButKeepsProcessing() {
        assertEquals(
            "https://h/x.jpg?x-oss-process=image%2Fresize%2Cw_200",
            RnImageCacheKeys.stripSigning(
                "https://h/x.jpg?x-oss-process=image%2Fresize%2Cw_200&x-oss-signature-version=OSS4-HMAC-SHA256&x-oss-credential=c&x-oss-date=d&x-oss-expires=60&x-oss-signature=s",
            ),
        )
        assertEquals("https://h/y.png?v=3", RnImageCacheKeys.stripSigning("https://h/y.png?X-Amz-Signature=s&v=3&X-Amz-Expires=60"))
    }

    @Test fun leavesOthersUntouched() {
        listOf(
            "https://h/plain.png",
            "https://h/q.png?v=2&w=100",
            "asset:/avatars/default-1.webp",
            "file:///data/x.png?Expires=1",
        ).forEach { assertEquals(it, RnImageCacheKeys.stripSigning(it)) }
    }

    @Test fun keepsFragment() {
        assertEquals("https://h/a.png#f", RnImageCacheKeys.stripSigning("https://h/a.png?Signature=s#f"))
    }
}
