package ai.xianhuang.agent.im

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 待发图片读成上传用的字节:按 EXIF 方向摆正、长边缩到 [MAX_EDGE] 以内,统一压成 JPEG(后端只收 jpeg/png/webp,上限 10MB)。
 */
class AndroidImageSource(private val context: Context) : ImageSource {
    override suspend fun load(ref: String): Pair<ByteArray, String> = withContext(Dispatchers.IO) {
        val uri = if (ref.startsWith("/")) Uri.fromFile(File(ref)) else Uri.parse(ref)
        val src = ImageDecoder.createSource(context.contentResolver, uri)
        val bmp = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val scale = MAX_EDGE.toFloat() / maxOf(w, h)
            if (scale < 1f) decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
        bmp.recycle()
        out.toByteArray() to "image/jpeg"
    }

    companion object {
        const val MAX_EDGE = 2048
        const val QUALITY = 85
    }
}
