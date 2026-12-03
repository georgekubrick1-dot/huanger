package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.PlazaBrand
import ai.xianhuang.agent.account.PlazaDetail
import ai.xianhuang.agent.account.PlazaItem
import ai.xianhuang.agent.account.PlazaPath
import ai.xianhuang.agent.account.PlazaStep
import ai.xianhuang.agent.routebook.Load
import ai.xianhuang.agent.routebook.PlazaUi
import ai.xianhuang.agent.ui.components.PageBackground
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.6.15 路书品牌:广场列表上方的品牌筛选(全部品牌 + 本机品牌在前 + 本数)、筛选没生效时的提示;
 * 系统相关的路书详情里「录制手机」一行(品牌 · 机型 · 系统版本,未知写「未知品牌」)。
 * 浅色深色各截一张,存到 App 外部目录 routebook-brand/。
 */
@RunWith(AndroidJUnit4::class)
class RoutebookBrandShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val brands = listOf(PlazaBrand("honor", "荣耀", 3), PlazaBrand("vivo", "vivo", 5), PlazaBrand("oppo", "OPPO", 2), PlazaBrand("unknown", "未知品牌", 9))
    private val items = listOf(
        PlazaItem("rb_1", "在设置里关掉个性化广告", "com.android.settings", "系统设置", contributors = 3, successRate = 92.0, pioneer = "晃**", shortestSteps = 6, brand = "honor", model = "AGI-AN00"),
        PlazaItem("rb_2", "打开省电模式", "com.hihonor.systemmanager", "系统设置", contributors = 1, successRate = 80.0, pioneer = "测**", shortestSteps = 5, brand = "honor"),
    )

    private var dark by mutableStateOf(false)
    private var ui by mutableStateOf(PlazaUi())
    private var detail by mutableStateOf<PlazaDetail?>(null)

    private fun host() = compose.setContent {
        HuangerTheme(dark = dark, reduceMotion = true) {
            PageBackground(Modifier.width(360.dp).height(760.dp).testTag("shot")) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    val d = detail
                    if (d != null) PlazaDetailBody(d, { it })
                    else {
                        PlazaFilters(ui, { it }, {}, {})
                        PlazaList(ui, { it }, {}, {}, {})
                    }
                }
            }
        }
    }

    private fun save(name: String) {
        compose.waitForIdle()
        Thread.sleep(400)
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "routebook-brand").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun brandFilterAndDetailDeviceLightAndDark() {
        // 本机是荣耀:排最前(ViewModel 排好的顺序),选中荣耀
        ui = PlazaUi(items = Load.Ready(items), brand = "honor", brands = listOf(brands[0], brands[1], brands[2], brands[3]))
        host()
        compose.onNodeWithTag("rb-brand-filter").assertIsDisplayed()
        // 下拉菜单收起时胶囊上写当前选中的品牌
        compose.onNodeWithText("荣耀 3").assertIsDisplayed()
        save("plaza-brand-light")
        dark = true
        save("plaza-brand-dark")
        // 服务端没认 brand 参数
        dark = false
        ui = ui.copy(brandIgnored = true)
        compose.onNodeWithTag("rb-brand-ignored").assertIsDisplayed()
        save("plaza-brand-ignored-light")
        // 老服务端:没有可选品牌,不显示筛选
        ui = PlazaUi(items = Load.Ready(items.map { it.copy(brand = null, model = null) }))
        compose.onNodeWithTag("rb-brand-filter").assertDoesNotExist()
        save("plaza-old-server-light")

        val path = PlazaPath("rp_1", JsonPrimitive(6), 92.0, 12, listOf(PlazaStep("打开应用", "设置"), PlazaStep("点击", "点击『隐私』"), PlazaStep("点击", "点击『广告与隐私』")),
            brand = "honor", model = "AGI-AN00", osVersion = "14 (SDK 34)")
        detail = PlazaDetail(items[0].copy(systemRelated = true, osVersion = "14 (SDK 34)", pathList = listOf(path), paths = 1, uses = 12))
        compose.onNodeWithTag("rb-detail-device").assertIsDisplayed()
        compose.onNodeWithText("录制手机：荣耀 · AGI-AN00 · Android 14").assertIsDisplayed()
        save("detail-system-light")
        dark = true
        save("detail-system-dark")
        // 老路书:品牌未知
        detail = PlazaDetail(items[0].copy(systemRelated = true, brand = "unknown", model = null, pathList = listOf(path.copy(brand = "unknown", model = null, osVersion = null))))
        compose.onNodeWithText("录制手机：未知品牌").assertIsDisplayed()
        save("detail-system-unknown-dark")
        // 非系统相关:不显示
        detail = PlazaDetail(items[0].copy(packageName = "ctrip.android.view", appName = "携程旅行", systemRelated = false, pathList = listOf(path)))
        compose.onNodeWithTag("rb-detail-device").assertDoesNotExist()
        dark = false
        save("detail-app-light")
    }
}
