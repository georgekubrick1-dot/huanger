package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.DeletionPreview
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 注销最终确认的权益作废提醒(0.6.17):用固定的注销预览(有会员加点数 / 什么都没有 / 取预览中)渲染第二步确认框,
 * 核对文字与按钮,并截图到外部文件目录 deletion-shots/(adb pull 出来人工看)。
 */
@RunWith(AndroidJUnit4::class)
class AccountDeleteWarningTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val full = DeletionPreview(DeletionPreview.Member("premium", "畅享会员", "2027-01-04", 60), 45500.0, 5000.0, "granted", 2)
    private val nothing = DeletionPreview(null, 0.0, 0.0, "none", 0)

    private var state by mutableStateOf<DeletePreviewState>(DeletePreviewState.Loading)
    private var dark by mutableStateOf(false)

    private fun dialog() = compose.setContent {
        HuangerTheme(dark = dark, reduceMotion = true) {
            AccountDeleteDialog(2, false, onDismiss = {}, onConfirm = {}, preview = state)
        }
    }

    private fun save(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
        val dir = File(context.getExternalFilesDir(null), "deletion-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun memberAndPoints() {
        state = DeletePreviewState.Loaded(full)
        dialog()
        compose.onNodeWithText("注销后，你的畅享会员（剩余 60 天）、全部 45,500 点数、新人礼都将作废且不可恢复。", substring = true).assertExists()
        compose.onNodeWithText("已支付的订单不予退款。", substring = true).assertExists()
        compose.onNodeWithText("放弃权益，确定注销").assertExists()
        compose.onNodeWithTag("account-delete-confirm").assertIsEnabled()
        save("delete-warning-member-points-light")
        compose.runOnIdle { dark = true }
        save("delete-warning-member-points-dark")
    }

    @Test fun nothingToForfeit() {
        state = DeletePreviewState.Loaded(nothing)
        dialog()
        compose.onNodeWithText("你目前没有会员和点数，注销不会作废任何权益。", substring = true).assertExists()
        compose.onNodeWithText("不予退款", substring = true).assertDoesNotExist()
        compose.onNodeWithText("确定注销").assertExists()
        save("delete-warning-nothing-light")
    }

    @Test fun loadingBlocksConfirm() {
        state = DeletePreviewState.Loading
        dialog()
        compose.onNodeWithText("正在核对你的会员和点数…", substring = true).assertExists()
        compose.onNodeWithTag("account-delete-confirm").assertIsNotEnabled()
        save("delete-warning-loading-light")
    }
}
