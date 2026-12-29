package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Switch
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.6.16.2:账号与会员页「云端同步」卡里删除云端副本的进度。
 * 0.6.16 进度是卡片里的裸 Text,没有行的内边距,贴着卡片左边被圆角裁掉。现在进度在「删除本账号云端副本」行的副标题位置:
 * 和「立即同步」的副标题左对齐、在卡片里面,进度数字变化时行高不变(卡片不抖),大字号不截断。
 * 浅色/深色 × 字号 1 / 1.3 / 2 截图在外部文件目录 clouddelete-shots/(adb pull 出来人工看)。不登录、不联网。
 */
@RunWith(AndroidJUnit4::class)
class RecordCloudDeleteProgressTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private var dark by mutableStateOf(false)
    private var fontScale by mutableFloatStateOf(1f)
    private var status by mutableStateOf<String?>(null)
    private var busy by mutableStateOf(false)

    /** 和 [RecordCloudRows] 同样的三行;前两行不依赖账号,用 [ListRow] 照搬文案。 */
    private fun card() = compose.setContent {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Column(Modifier.width(400.dp).background(HuangerTheme.colors.bg).padding(16.dp).testTag("shot")) {
                    GroupCard(Modifier.testTag("card")) {
                        ListRow(null, "云端同步", "已关闭，后续记录不再上传；云端副本未删除", first = true) { Switch(false, onCheckedChange = null) }
                        ListRow(null, "立即同步", "对话停止或 30 秒无新变化时自动同步，也可现在同步一次")
                        RecordCloudDeleteRow(signedIn = true, busy = busy, status = status, onClick = {})
                    }
                }
            }
        }
    }

    @Test fun progressStaysInsideRowAlignedWithSubtitles() {
        card()
        val shots = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "clouddelete-shots").apply { mkdirs() }
        for (scale in listOf(1f, 1.3f, 2f)) for (night in listOf(false, true)) {
            compose.runOnIdle { fontScale = scale; dark = night; busy = true; status = RecordCloudDeleteCopy.progress(1, 512) }
            compose.waitForIdle()
            val card = compose.onNodeWithTag("card").getUnclippedBoundsInRoot()
            val row = compose.onNodeWithTag("record-cloud-delete")
            val firstHeight = row.getUnclippedBoundsInRoot().height
            row.assertHasNoClickAction()
            for ((done, total) in listOf(9 to 512, 81 to 512, 511 to 512, 512 to 512)) {
                compose.runOnIdle { status = RecordCloudDeleteCopy.progress(done, total) }
                compose.waitForIdle()
                val text = compose.onNodeWithText(RecordCloudDeleteCopy.progress(done, total)).getUnclippedBoundsInRoot()
                val syncSub = compose.onNodeWithText("立即同步").getUnclippedBoundsInRoot()
                val name = "scale=$scale dark=$night $done/$total: $text / card $card"
                assertEquals("进度和其他行文字左对齐 $name", syncSub.left.value, text.left.value, 0.5f)
                assertTrue("进度在卡片左内边距里 $name", text.left >= card.left + 15.dp)
                assertTrue("进度不出卡片右边 $name", text.right <= card.right)
                assertTrue("进度在卡片上下之内 $name", text.top >= card.top && text.bottom <= card.bottom)
                assertEquals("进度变化时行高不变 $name", firstHeight.value, row.getUnclippedBoundsInRoot().height.value, 0.5f)
                if (done == 81) {
                    val image = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
                    File(shots, "progress-font-${(scale * 100).toInt()}-${if (night) "dark" else "light"}.png").outputStream().use {
                        image.compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                }
            }
        }
        // 删完显示结果,仍在同一位置
        compose.runOnIdle { fontScale = 1f; dark = false; busy = false; status = RecordCloudDeleteCopy.done(512) }
        val done = compose.onNodeWithText(RecordCloudDeleteCopy.done(512)).getUnclippedBoundsInRoot()
        assertEquals(compose.onNodeWithText("立即同步").getUnclippedBoundsInRoot().left.value, done.left.value, 0.5f)
    }
}
