package ai.xianhuang.agent.core.geo

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** WGS-84(手机 GPS)→ GCJ-02(国内地图坐标),与后端 `geo.math.ts` 的 `wgsToGcj` 同一算法;国外坐标原样返回。 */
object Gcj02 {
    private const val A = 6378245.0
    private const val EE = 0.006693421622965943

    /** 返回 (纬度, 经度)。 */
    fun fromWgs84(lat: Double, lng: Double): Pair<Double, Double> {
        if (lng < 72.004 || lng > 137.8347 || lat < 0.8293 || lat > 55.8271) return lat to lng
        var dLat = tLat(lng - 105, lat - 35)
        var dLng = tLng(lng - 105, lat - 35)
        val rad = lat / 180 * PI
        val magic = 1 - EE * sin(rad) * sin(rad)
        val sq = sqrt(magic)
        dLat = dLat * 180 / ((A * (1 - EE)) / (magic * sq) * PI)
        dLng = dLng * 180 / (A / sq * cos(rad) * PI)
        return (lat + dLat) to (lng + dLng)
    }

    private fun tLat(x: Double, y: Double) = -100 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x)) +
        (20 * sin(6 * x * PI) + 20 * sin(2 * x * PI)) * 2 / 3 +
        (20 * sin(y * PI) + 40 * sin(y / 3 * PI)) * 2 / 3 +
        (160 * sin(y / 12 * PI) + 320 * sin(y * PI / 30)) * 2 / 3

    private fun tLng(x: Double, y: Double) = 300 + x + 2 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x)) +
        (20 * sin(6 * x * PI) + 20 * sin(2 * x * PI)) * 2 / 3 +
        (20 * sin(x * PI) + 40 * sin(x / 3 * PI)) * 2 / 3 +
        (150 * sin(x / 12 * PI) + 300 * sin(x / 30 * PI)) * 2 / 3
}
