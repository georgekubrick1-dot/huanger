package ai.xianhuang.agent.browser

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect

/** 网站图标的解码与整形(放进方块前统一成正方形、限定大小)。 */
object SiteIconBitmaps {
    /** 解出图标;边长超过 [maxPx] 两倍以上的先按 2 的幂缩着解(不为一张大图占一大块内存)。解不出为 null。 */
    fun decode(bytes: ByteArray, maxPx: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    /**
     * 整成正方形:短边小于 [minPx] 的不要;边长取长边、至多 [maxPx],图按比例居中放(不拉伸,四周透明)。
     */
    fun square(src: Bitmap, minPx: Int, maxPx: Int): Bitmap? {
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0 || minOf(w, h) < minPx) return null
        val side = minOf(maxOf(w, h), maxPx)
        if (w == h) return if (w == side) src else runCatching { Bitmap.createScaledBitmap(src, side, side, true) }.getOrNull()
        return runCatching {
            val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            val scale = side.toFloat() / maxOf(w, h)
            val dw = (w * scale).toInt().coerceAtLeast(1)
            val dh = (h * scale).toInt().coerceAtLeast(1)
            val left = (side - dw) / 2
            val top = (side - dh) / 2
            Canvas(out).drawBitmap(src, null, Rect(left, top, left + dw, top + dh), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            out
        }.getOrNull()
    }
}
