package ai.xianhuang.agent.cap.phone.a11y

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 在安装后的 APK 中实际加载两套本地模型识别中英文。 */
@RunWith(AndroidJUnit4::class)
class PhoneOcrTest {
    @Test fun bundledModelsRecognizeChineseAndEnglish() = runBlocking {
        val bitmap = Bitmap.createBitmap(1080, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 96f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        canvas.drawText("中文测试", 80f, 170f, paint)
        canvas.drawText("HELLO OCR", 80f, 350f, paint)

        val lines = PhoneOcr.read(bitmap)
        assertTrue(lines.toString(), lines.any { "中文" in it.text })
        assertTrue(lines.toString(), lines.any { "HELLO" in it.text.uppercase() })
    }

    /** 标题和右边隔得很开的数量「x2」画在同一行:识别成一行时也要切成两行,数量有自己的框(0.7.3.10,OcrLineSplit)。 */
    @Test fun farApartQuantityGetsItsOwnLine() = runBlocking {
        val bitmap = Bitmap.createBitmap(1080, 300, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 48f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        canvas.drawText("当当网 示例书名甲乙丙", 60f, 170f, paint)
        canvas.drawText("x2", 960f, 170f, paint)

        val lines = PhoneOcr.read(bitmap)
        android.util.Log.i("PhoneOcrTest", "lines=$lines")
        val qty = lines.filter { it.text.trim().lowercase().replace('×', 'x') == "x2" }
        assertTrue(lines.toString(), qty.isNotEmpty())
        // 数量的框只在右边,不从标题拉过来
        assertTrue(lines.toString(), qty.all { it.bounds[0] > 800 })
    }
}
