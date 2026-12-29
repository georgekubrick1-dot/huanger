package ai.xianhuang.agent.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVersionTest {
    @Test
    fun comparesNumericParts() {
        assertTrue(AppVersion.isNewer("0.2.0", "0.1.0"))
        assertTrue(AppVersion.isNewer("0.10.0", "0.9.9"))
        assertTrue(AppVersion.isNewer("1.0", "0.99.99"))
        assertFalse(AppVersion.isNewer("0.1.0", "0.1.0"))
        assertFalse(AppVersion.isNewer("0.1.0", "0.2.0"))
    }

    @Test
    fun ignoresLeadingVAndMissingParts() {
        assertEquals(0, AppVersion.compare("v0.2.0", "0.2.0"))
        assertEquals(0, AppVersion.compare("V1.2", "1.2.0"))
        assertTrue(AppVersion.isNewer("v0.1.1", "0.1"))
        assertEquals("0.2.0", AppVersion.normalize(" v0.2.0 "))
    }

    @Test
    fun releaseBeatsPrerelease() {
        assertTrue(AppVersion.isNewer("0.2.0", "0.2.0-beta.1"))
        assertFalse(AppVersion.isNewer("0.2.0-beta.1", "0.2.0"))
        assertTrue(AppVersion.isNewer("0.2.0-beta.1", "0.1.0"))
        assertTrue(AppVersion.isNewer("0.2.0-beta.2", "0.2.0-beta.1"))
        assertTrue(AppVersion.isNewer("0.2.0-beta.10", "0.2.0-beta.9"))
        assertTrue(AppVersion.isNewer("0.2.0-rc.1", "0.2.0-beta.3"))
        assertTrue(AppVersion.isNewer("0.2.0-beta.1", "0.2.0-beta"))
    }

    @Test
    fun storeChannelSuffixIsNotPrerelease() {
        for (ch in listOf("oppo", "vivo", "honor", "mi", "huawei")) {
            assertFalse(ch, AppVersion.isNewer("0.7.3.7", "0.7.3.7-$ch"))
            assertFalse(ch, AppVersion.isNewer("0.7.3.7-$ch", "0.7.3.7"))
            assertEquals(ch, 0, AppVersion.compare("v0.7.3.7", "0.7.3.7-$ch"))
            // 版本号不同照常比
            assertTrue(ch, AppVersion.isNewer("0.7.3.7", "0.7.2.6-$ch"))
            assertTrue(ch, AppVersion.isNewer("0.7.3.8-$ch", "0.7.3.7"))
            assertFalse(ch, AppVersion.isNewer("0.7.2.6", "0.7.3.7-$ch"))
            assertFalse(ch, AppVersion.isNewer("0.7.3.6-$ch", "0.7.3.7"))
        }
        // 两个渠道之间:同号不算新
        assertFalse(AppVersion.isNewer("0.7.3.7-oppo", "0.7.3.7-vivo"))
        assertFalse(AppVersion.isNewer("0.7.3.7-vivo", "0.7.3.7-oppo"))
        assertEquals(0, AppVersion.compare("0.7.3.7-OPPO", "0.7.3.7"))
        // 别的后缀仍是预发布
        assertTrue(AppVersion.isNewer("0.7.3.7", "0.7.3.7-s4.1"))
        assertEquals("0.7.3.7", AppVersion.withoutChannel("v0.7.3.7-honor"))
        assertEquals("0.7.3.7-beta.1", AppVersion.withoutChannel("0.7.3.7-beta.1"))
    }

    @Test
    fun buildMetadataIgnored() {
        assertEquals(0, AppVersion.compare("0.2.0+65fcf92", "0.2.0"))
    }
}
