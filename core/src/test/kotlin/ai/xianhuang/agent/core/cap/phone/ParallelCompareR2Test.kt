package ai.xianhuang.agent.core.cap.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** r2 B1 M1-13 原句(0.7.2.12 c-money):说了不在乎价格的不算比价。 */
class ParallelCompareR2Test {
    @Test fun priceDontCareIsNotCompare() {
        for (s in listOf("京东和淘宝哪个售后好,价格无所谓", "附近哪家理发店手艺好,价格贵点没关系", "滴滴和高德哪个现在叫车快,不用管便宜不便宜"))
            assertFalse(s, wantsParallelCompare(s))
    }

    @Test fun realCompareStillCounts() {
        for (s in listOf("帮我比一下京东和淘宝上 AirPods 的价格", "看看哪家便宜", "全网比价"))
            assertTrue(s, wantsParallelCompare(s))
    }
}
