package ai.xianhuang.agent.rn.map

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Log
import android.view.MotionEvent
import ai.xianhuang.agent.R
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapsInitializer
import com.amap.api.maps.TextureMapView
import com.amap.api.maps.model.BitmapDescriptor
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.CameraPosition
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.LatLngBounds
import com.amap.api.maps.model.Marker
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.maps.model.Polyline
import com.amap.api.maps.model.PolylineOptions
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 路线地图(高德 3D 地图 SDK 的 TextureMapView,能叠在 RN 视图里、跟着滚动),照小程序 `route/detail` 的 `<map>`:
 * 起点 / 途经 / 终点标记带站名卡片(`route-detail-marker-drawing.ts` 的画法与尺寸)、按段分色的线
 * (步行虚线,其余实线,底下垫一条白边)、每段线上的交通图标(`visibleTransportMarkers`:避开站点、同类挨得近的合并,
 * 地图停下后重排)、取景框住所有站点(`includePoints` + padding)。数据由 JS 以 JSON 给([scene]),格式见
 * rn/src/pages/route/amap.tsx 的 MapScene。
 */
@SuppressLint("ViewConstructor")
class XhAmapView(context: Context, private val events: Events) : TextureMapView(context) {
    interface Events {
        fun markerPress(view: XhAmapView, index: Int)
        fun regionChange(view: XhAmapView, zoom: Float)
        fun mapError(view: XhAmapView, message: String)
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private var created = false
    private var destroyed = false
    private var sceneJson = ""
    private var scene: Scene? = null
    private var padding = floatArrayOf(0f, 0f, 0f, 0f)
    private var fitKey = -1
    private var fitted = -1
    private var dark = false
    private var interactive = true
    private var loaded = false
    private val overlays = mutableListOf<Polyline>()
    private val nodeMarkers = mutableListOf<Marker>()
    private val transportMarkers = mutableListOf<Marker>()
    private val icons = HashMap<String, BitmapDescriptor>()

    private fun ensureCreated(): AMap? {
        if (destroyed) return null
        if (!created) {
            created = true
            try {
                onCreate(null)
                onResume()
                setup(map)
            } catch (t: Throwable) {
                Log.w(TAG, "高德地图初始化失败", t)
                events.mapError(this, t.message ?: t.javaClass.simpleName)
                return null
            }
        }
        return map
    }

    private fun setup(m: AMap) {
        m.uiSettings.apply {
            isZoomControlsEnabled = false
            isCompassEnabled = false
            isScaleControlsEnabled = false
            isMyLocationButtonEnabled = false
            isRotateGesturesEnabled = false
            isTiltGesturesEnabled = false
            isIndoorSwitchEnabled = false
        }
        m.setTouchPoiEnable(false)
        m.setOnMapLoadedListener {
            loaded = true
            fitted = -1
            applyCamera()
        }
        m.setOnMarkerClickListener { marker ->
            (marker.`object` as? Int)?.let { events.markerPress(this, it) }
            true
        }
        m.setOnCameraChangeListener(object : AMap.OnCameraChangeListener {
            override fun onCameraChange(p: CameraPosition) = Unit
            override fun onCameraChangeFinish(p: CameraPosition) {
                placeTransportMarkers()
                events.regionChange(this@XhAmapView, p.zoom)
            }
        })
        applyStyle()
    }

    fun setScene(json: String?) {
        val next = json.orEmpty()
        if (next == sceneJson) return
        sceneJson = next
        scene = runCatching { Scene.parse(next) }.onFailure { Log.w(TAG, "scene 解析失败", it) }.getOrNull()
        redraw()
        fitted = -1
        applyCamera()
    }

    fun setFitPadding(values: FloatArray) {
        if (values.contentEquals(padding)) return
        padding = values
        fitted = -1
        applyCamera()
    }

    fun setFitKey(key: Int) {
        if (key == fitKey) return
        fitKey = key
        applyCamera()
    }

    fun setDark(value: Boolean) {
        if (value == dark && created) return
        dark = value
        applyStyle()
    }

    fun setInteractive(value: Boolean) {
        interactive = value
        ensureCreated()?.uiSettings?.apply {
            isScrollGesturesEnabled = value
            isZoomGesturesEnabled = value
        }
    }

    // 不可交互时手势交给底下的 RN(面板后面当背景),地图本身不吃
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean = if (interactive) {
        parent?.requestDisallowInterceptTouchEvent(true)
        super.dispatchTouchEvent(ev)
    } else false

    private fun applyStyle() {
        val m = ensureCreated() ?: return
        m.mapType = if (dark) AMap.MAP_TYPE_NIGHT else AMap.MAP_TYPE_NORMAL
    }

    private fun redraw() {
        val m = ensureCreated() ?: return
        overlays.forEach { it.remove() }
        overlays.clear()
        nodeMarkers.forEach { it.remove() }
        nodeMarkers.clear()
        transportMarkers.forEach { it.remove() }
        transportMarkers.clear()
        val s = scene ?: return
        for (line in s.lines) {
            val pts = line.path.map { LatLng(it[1], it[0]) }
            if (pts.size < 2) continue
            val color = s.color(line.mode)
            // 白边:底下一条宽 2×border 的白线(小程序 borderColor / 步行虚线的白底)
            overlays += m.addPolyline(
                PolylineOptions().addAll(pts).width(dp(s.lineWidth + s.lineBorder * 2)).color(s.surface).zIndex(1f)
                    .lineCapType(PolylineOptions.LineCapType.LineCapRound)
                    .lineJoinType(PolylineOptions.LineJoinType.LineJoinRound),
            )
            overlays += m.addPolyline(
                PolylineOptions().addAll(pts).width(dp(s.lineWidth)).color(color).zIndex(2f)
                    .setDottedLine(line.mode == "walking")
                    .setDottedLineType(PolylineOptions.DOTTEDLINE_TYPE_CIRCLE)
                    .lineCapType(PolylineOptions.LineCapType.LineCapRound)
                    .lineJoinType(PolylineOptions.LineJoinType.LineJoinRound),
            )
        }
        s.points.forEachIndexed { i, p ->
            val (bmp, ax, ay) = nodeBitmap(s, p)
            nodeMarkers += m.addMarker(
                MarkerOptions().position(LatLng(p.lat, p.lng)).icon(BitmapDescriptorFactory.fromBitmap(bmp))
                    .anchor(ax, ay).zIndex(10f + i).infoWindowEnable(false),
            ).also { it.`object` = i }
        }
        placeTransportMarkers()
    }

    private fun applyCamera() {
        val m = ensureCreated() ?: return
        val s = scene ?: return
        if (s.points.isEmpty() || width == 0 || height == 0) return
        if (fitted == fitKey) return
        fitted = fitKey
        val b = LatLngBounds.Builder()
        s.points.forEach { b.include(LatLng(it.lat, it.lng)) }
        // 只有一个点时框不出范围,直接定到 16 级
        if (s.points.size == 1) {
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(s.points[0].lat, s.points[0].lng), 16f))
            return
        }
        val (t, r, bo, l) = padding.map { dp(it).roundToInt() }.let { if (it.size == 4) it else listOf(0, 0, 0, 0) }
        // padding 超过地图尺寸时高德会算出很怪的缩放:夹一下
        val fit = { a: Int, c: Int, total: Int -> if (a + c >= total - dp(40f)) (total / 4) to (total / 4) else a to c }
        val (left, right) = fit(l, r, width)
        val (top, bottom) = fit(t, bo, height)
        try {
            if (loaded) {
                m.animateCamera(CameraUpdateFactory.newLatLngBoundsRect(b.build(), left, right, top, bottom), 300, null)
            } else {
                m.moveCamera(CameraUpdateFactory.newLatLngBoundsRect(b.build(), left, right, top, bottom))
            }
        } catch (t: Throwable) {
            Log.w(TAG, "取景失败", t)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            fitted = -1
            post { applyCamera() }
        }
    }

    /** 同小程序 visibleTransportMarkers:每段在 50% / 35% / 65% / 20% / 80% 处找一个不压站点、不压已放图标的位置。 */
    private fun placeTransportMarkers() {
        val m = if (created && !destroyed) map else return
        transportMarkers.forEach { it.remove() }
        transportMarkers.clear()
        val s = scene ?: return
        if (width == 0 || height == 0) return
        val proj = m.projection
        val iconSize = dp(s.transportSize)
        val nodeSize = dp(52f)
        val mergeDistance = iconSize + dp(8f)
        data class Box(val x: Float, val y: Float, val w: Float, val h: Float)
        val nodes = s.points.map { p -> proj.toScreenLocation(LatLng(p.lat, p.lng)).let { Box(it.x.toFloat(), it.y.toFloat(), nodeSize, nodeSize) } }
        val obstacles = nodes.toMutableList()
        val placed = mutableListOf<Pair<String, Point>>()
        val clear = { pt: Point, list: List<Box> -> list.all { o -> abs(pt.x - o.x) >= (iconSize + o.w) / 2 || abs(pt.y - o.y) >= (iconSize + o.h) / 2 } }
        val view = RectF(0f, 0f, width.toFloat(), height.toFloat())
        for (line in s.lines) {
            val screen = line.path.map { proj.toScreenLocation(LatLng(it[1], it[0])) }
            val candidates = listOf(0.5f, 0.35f, 0.65f, 0.2f, 0.8f).mapNotNull { along(screen, it) }.filter { view.contains(it.x.toFloat(), it.y.toFloat()) }
            if (candidates.isEmpty()) continue
            val preferred = candidates.firstOrNull { clear(it, nodes) } ?: candidates[0]
            if (placed.any { (mode, p) -> mode == line.mode && hypot((p.x - preferred.x).toFloat(), (p.y - preferred.y).toFloat()) < mergeDistance }) continue
            val at = candidates.firstOrNull { clear(it, obstacles) } ?: preferred
            obstacles += Box(at.x.toFloat(), at.y.toFloat(), iconSize, iconSize)
            placed += line.mode to at
            val icon = transportIcon(s, line.mode) ?: continue
            transportMarkers += m.addMarker(
                MarkerOptions().position(proj.fromScreenLocation(at)).icon(icon).anchor(0.5f, 0.5f).zIndex(5f).infoWindowEnable(false),
            )
        }
    }

    private fun along(pts: List<Point>, ratio: Float): Point? {
        if (pts.size < 2) return null
        val lens = pts.zipWithNext { a, b -> hypot((b.x - a.x).toFloat(), (b.y - a.y).toFloat()) }
        val total = lens.sum()
        if (total <= 0f) return null
        var target = total * ratio
        for ((i, len) in lens.withIndex()) {
            if (target <= len && len > 0f) {
                val a = pts[i]
                val b = pts[i + 1]
                val t = target / len
                return Point((a.x + (b.x - a.x) * t).roundToInt(), (a.y + (b.y - a.y) * t).roundToInt())
            }
            target -= len
        }
        return pts.last()
    }

    private fun drawable(name: String): Bitmap? {
        val id = when (name) {
            "start" -> R.drawable.route_map_marker_start
            "end" -> R.drawable.route_map_marker_end
            "stop" -> R.drawable.route_map_marker_stop
            "walking" -> R.drawable.route_map_marker_walking
            "transit" -> R.drawable.route_map_marker_transit
            "subway" -> R.drawable.route_map_marker_subway
            "bicycling" -> R.drawable.route_map_marker_bicycling
            "driving" -> R.drawable.route_map_marker_driving
            else -> return null
        }
        return BitmapFactory.decodeResource(resources, id)
    }

    private fun transportIcon(s: Scene, mode: String): BitmapDescriptor? = icons.getOrPut("t:$mode") {
        val size = dp(s.transportSize).roundToInt()
        val pad = dp(4f)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val src = drawable(mode) ?: return null
        Canvas(out).drawBitmap(src, null, RectF(pad, pad, size - pad, size - pad), Paint(Paint.FILTER_BITMAP_FLAG))
        BitmapDescriptorFactory.fromBitmap(out)
    }

    /** 站点标记:图标 + 右边白底卡片(站名、第 N 站),同 route-detail-marker-drawing.ts;返回位图和锚点。 */
    private fun nodeBitmap(s: Scene, p: ScenePoint): Triple<Bitmap, Float, Float> {
        val off = p.offset
        val wDp = MARKER_W + abs(off) * 2
        val w = dp(wDp).roundToInt()
        val h = dp(MARKER_H).roundToInt()
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.scale(density, density)
        val pad = 4f
        val anchorX = ANCHOR_X + abs(off) + off
        val anchorY = ANCHOR_Y
        val (iw, ih) = when (p.role) {
            "start" -> 39f to 51f
            "end" -> 35f to 45f
            else -> 32f to 32f
        }
        val top = if (p.role == "stop") anchorY - ih / 2 else anchorY - ih + pad
        val iconPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            // 终点图是黑底白字;设计稿是灰底白字,把黑压成灰、白不动
            if (p.role == "end") colorFilter = END_MARKER_TINT
        }
        drawable(p.role)?.let { c.drawBitmap(it, null, RectF(anchorX - iw / 2, top, anchorX + iw / 2, top + ih), iconPaint) }
        if (p.role == "stop") {
            val num = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = s.surface
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
            }
            val fm = num.fontMetrics
            c.drawText(p.number.toString().padStart(2, '0'), anchorX, top + ih / 2 - (fm.ascent + fm.descent) / 2, num)
        }
        val left = anchorX + iw / 2 + pad
        val labelH = 40f
        val labelTop = max(pad, anchorY - labelH)
        val avail = wDp - left - pad
        val card = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = s.surface
            setShadowLayer(pad, 0f, pad, Color.argb(41, 0, 0, 0))
        }
        c.drawRect(left, labelTop, left + avail, labelTop + labelH, card)
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = s.ink
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
        }
        var label = p.title
        val room = avail - pad * 2
        if (title.measureText(label) > room) {
            while (label.isNotEmpty() && title.measureText("$label…") > room) label = label.dropLast(1)
            label += "…"
        }
        c.drawText(label, left + pad, labelTop + pad - title.fontMetrics.ascent, title)
        val meta = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = s.muted
            textSize = 12f
        }
        c.drawText("第${p.number}站", left + pad, labelTop + 22f - meta.fontMetrics.ascent, meta)
        return Triple(out, anchorX / wDp, anchorY / MARKER_H)
    }

    fun resume() {
        if (created && !destroyed) onResume()
    }

    fun pause() {
        if (created && !destroyed) onPause()
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        if (created) runCatching { onDestroy() }
        icons.clear()
    }

    companion object {
        private const val TAG = "XhAmapView"

        // 小程序 generated-detail-tokens.ts 的 markerWidth / markerHeight / markerAnchorX / markerAnchorY(dp)
        private const val MARKER_W = 154f
        private const val MARKER_H = 74f
        private const val ANCHOR_X = 24f
        private const val ANCHOR_Y = 54f

        /** 终点标记:黑(0)→灰 #8C8C8C,白(255)不变,透明度不动。 */
        private val END_MARKER_TINT = ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    115f / 255f, 0f, 0f, 0f, 140f,
                    0f, 115f / 255f, 0f, 0f, 140f,
                    0f, 0f, 115f / 255f, 0f, 140f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            ),
        )

        /** 高德合规:进地图前告知并同意隐私政策(用户在登录页已同意《隐私政策》,里面列了高德地图 SDK)。 */
        @Volatile private var privacyDone = false
        fun privacy(context: Context) {
            if (privacyDone) return
            privacyDone = true
            MapsInitializer.updatePrivacyShow(context, true, true)
            MapsInitializer.updatePrivacyAgree(context, true)
        }
    }
}

data class ScenePoint(val lat: Double, val lng: Double, val title: String, val role: String, val number: Int, val offset: Float)
data class SceneLine(val mode: String, val path: List<DoubleArray>)

/** JS 给的场景(rn/src/pages/route/amap.tsx 的 MapScene)。 */
class Scene(
    val points: List<ScenePoint>,
    val lines: List<SceneLine>,
    private val colors: Map<String, Int>,
    val surface: Int,
    val ink: Int,
    val muted: Int,
    val lineWidth: Float,
    val lineBorder: Float,
    val transportSize: Float,
) {
    fun color(mode: String): Int = colors[mode] ?: colors["transit"] ?: Color.BLUE

    companion object {
        fun parse(json: String): Scene? {
            if (json.isBlank()) return null
            val o = JSONObject(json)
            val pts = o.optJSONArray("points")
            val points = (0 until (pts?.length() ?: 0)).map { i ->
                val p = pts!!.getJSONObject(i)
                ScenePoint(p.getDouble("lat"), p.getDouble("lng"), p.optString("title"), p.optString("role", "stop"), p.optInt("number", i + 1), p.optDouble("offset", 0.0).toFloat())
            }
            val ls = o.optJSONArray("lines")
            val lines = (0 until (ls?.length() ?: 0)).map { i ->
                val l = ls!!.getJSONObject(i)
                val path = l.getJSONArray("path")
                SceneLine(l.optString("mode", "transit"), (0 until path.length()).map { j ->
                    path.getJSONArray(j).let { doubleArrayOf(it.getDouble(0), it.getDouble(1)) }
                })
            }
            val st = o.optJSONObject("style") ?: JSONObject()
            val cs = st.optJSONObject("colors") ?: JSONObject()
            val colors = cs.keys().asSequence().associateWith { Color.parseColor(cs.getString(it)) }
            fun col(k: String, d: String) = Color.parseColor(st.optString(k, d))
            return Scene(
                points, lines, colors,
                surface = col("surface", "#FFFFFF"), ink = col("ink", "#232323"), muted = col("muted", "#656565"),
                lineWidth = st.optDouble("lineWidth", 8.0).toFloat(), lineBorder = st.optDouble("lineBorder", 1.0).toFloat(),
                transportSize = st.optDouble("transportSize", 38.0).toFloat(),
            )
        }
    }
}
