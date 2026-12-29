package ai.xianhuang.agent.core.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Gcj02Test {
    @Test fun matchesBackendWgsToGcj() {
        // 期望值是后端 geo.math.ts 的 wgsToGcj 对同一点算出来的(武汉、北京天安门)
        val (lat, lng) = Gcj02.fromWgs84(30.5928, 114.3055)
        assertEquals(30.590390564305725, lat, 1e-9)
        assertEquals(114.31094488843175, lng, 1e-9)
        val (bLat, bLng) = Gcj02.fromWgs84(39.9087, 116.3975)
        assertEquals(39.91010349934476, bLat, 1e-9)
        assertEquals(116.40374357265176, bLng, 1e-9)
    }

    @Test fun offsetInChinaIsHundredsOfMeters() {
        val (lat, lng) = Gcj02.fromWgs84(39.9087, 116.3975)
        assertTrue(abs(lat - 39.9087) in 0.0005..0.01 && abs(lng - 116.3975) in 0.0005..0.01)
    }

    @Test fun outsideChinaUnchanged() {
        assertEquals(51.5 to -0.12, Gcj02.fromWgs84(51.5, -0.12))
        assertEquals(35.68 to 139.76, Gcj02.fromWgs84(35.68, 139.76)) // 东京经度超出范围
        assertEquals(-33.86 to 151.2, Gcj02.fromWgs84(-33.86, 151.2))
    }
}
