package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.settings.Prerequisites
import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * 0.6.16.1:四个业务页(发现、安排、晃友、我的)和它们的子页面上,左边缘右滑打开左侧栏(同对话页那一个 ChatWithDrawer,
 * MainActivity 的 Route.Biz 用 overPage = true 包住 BizHost);页面中间的横向滚动、地图拖动不误开。
 * 页面用占位内容代替真业务页(真业务页要后端和 RN 包):占位页上有一条横向列表,地图页是一个按下就
 * requestDisallowInterceptTouchEvent 的原生 View(同 XhAmapView.dispatchTouchEvent)。
 */
@RunWith(AndroidJUnit4::class)
class BizDrawerSwipeUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ConversationStore(File(context.cacheDir, "biz-drawer-test-" + UUID.randomUUID()))

    private val actions = object : TaskActions {
        override fun start(goal: String, conversationId: String) {}
        override fun cancel() {}
        override fun resume() {}
        override fun takeOver() {}
        override fun handBack() {}
        override fun finishedMyself() {}
        override fun skip() {}
        override fun answer(text: String) {}
        override fun approve(key: Int) {}
        override fun decline(key: Int) {}
    }

    /** 四个业务 Tab 根页面和各自的一个子页面(BizPage 的编码,见 BizNav.kt)。 */
    private val pages = listOf(
        "tab|Discover", "shop|s1",
        "tab|Plan", "route|r1",
        "tab|Friends", "user|u1",
        "tab|Me", "membership",
    )

    private var page by mutableStateOf("tab|Discover")
    private var dark by mutableStateOf(false)
    private var mapTouched = 0

    private fun setUp() {
        val vm = ChatViewModel(
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            MutableStateFlow(TaskState.Idle), MutableStateFlow(Takeover.Stage.None), actions, store,
        )
        compose.setContent {
            HuangerTheme(dark = dark) {
                ChatWithDrawer(
                    vm, Prerequisites.Check(emptyList()), reduceMotion = false,
                    conversations = { store.list() },
                    onMemory = {}, onBrowser = {}, onSettings = {},
                    overPage = true,
                ) { _, _ -> FakeBizPage(page) }
            }
        }
        compose.waitForIdle()
    }

    @androidx.compose.runtime.Composable
    private fun FakeBizPage(code: String) {
        Column(Modifier.fillMaxSize().background(if (dark) Color(0xFF1B1B1B) else Color.White).testTag("page-$code")) {
            Text(code, Modifier.height(48.dp))
            // 页面中间一条横向列表(宝藏店铺卡片、页签条之类)
            LazyRow(Modifier.fillMaxWidth().height(120.dp).testTag("row"), rememberLazyListState()) {
                items(30) { Box(Modifier.size(100.dp).background(Color(0xFFFD6715).copy(alpha = 0.2f + (it % 5) * 0.15f))) }
            }
            // 地图(路线详情等):原生 View,一按下就不让外层拦截
            AndroidView(
                factory = { c ->
                    object : View(c) {
                        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                            parent?.requestDisallowInterceptTouchEvent(true)
                            if (ev.actionMasked == MotionEvent.ACTION_MOVE) mapTouched++
                            return true
                        }
                    }.apply { setBackgroundColor(0xFF9EC9A0.toInt()) }
                },
                modifier = Modifier.fillMaxWidth().height(240.dp).testTag("map"),
            )
        }
    }

    private fun drawerLeft(): Dp = compose.onNodeWithTag("drawer", useUnmergedTree = true).getUnclippedBoundsInRoot().left

    private fun closeDrawer() {
        // 系统返回:业务页上侧栏开着时先关侧栏(不退页面)
        androidx.test.espresso.Espresso.pressBack()
        compose.waitForIdle()
        compose.onNodeWithTag("page-$page").assertExists()
    }

    private fun swipeFromEdge(tag: String) = compose.onNodeWithTag(tag).performTouchInput {
        swipe(Offset(4f, height * 0.85f), Offset(width * 0.7f, height * 0.85f), durationMillis = 300)
    }

    private fun shot(name: String) {
        val dir = File(context.getExternalFilesDir(null), "06161-biz-drawer").apply { mkdirs() }
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { b ->
            File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            b.recycle()
        }
    }

    @Test fun edgeSwipeOpensDrawerOnEveryBizPageAndChild() {
        setUp()
        val closed = drawerLeft()
        for (p in pages) {
            compose.runOnUiThread { page = p }
            compose.waitForIdle()
            swipeFromEdge("page-$p")
            compose.waitForIdle()
            assertTrue("$p:左边缘右滑没打开侧栏($closed → ${drawerLeft()})", drawerLeft() > closed)
            closeDrawer()
            assertEquals("$p:点遮罩后侧栏没关上", closed, drawerLeft())
        }
    }

    @Test fun middleHorizontalScrollDoesNotOpenDrawer() {
        setUp()
        val closed = drawerLeft()
        // 横向列表中间往右滑:列表自己滚,不开侧栏
        compose.onNodeWithTag("row").performTouchInput {
            swipe(Offset(width * 0.4f, height / 2f), Offset(width * 0.95f, height / 2f), durationMillis = 300)
        }
        compose.waitForIdle()
        assertEquals("横向列表中间右滑误开了侧栏", closed, drawerLeft())
        // 页面中间(不在边缘)往右滑:也不开
        compose.onNodeWithTag("page-$page").performTouchInput {
            swipe(Offset(width * 0.3f, 24f), Offset(width * 0.9f, 24f), durationMillis = 300)
        }
        compose.waitForIdle()
        assertEquals("页面中间右滑误开了侧栏", closed, drawerLeft())
    }

    @Test fun mapDragDoesNotOpenDrawer() {
        setUp()
        compose.runOnUiThread { page = "route|r1" }
        compose.waitForIdle()
        val closed = drawerLeft()
        mapTouched = 0
        // 地图中间拖、甚至从地图的左边缘起手往右拖:都归地图
        compose.onNodeWithTag("map").performTouchInput {
            swipe(Offset(width * 0.3f, height / 2f), Offset(width * 0.9f, height / 2f), durationMillis = 300)
        }
        compose.waitForIdle()
        compose.onNodeWithTag("map").performTouchInput {
            swipe(Offset(4f, height / 2f), Offset(width * 0.8f, height / 2f), durationMillis = 300)
        }
        compose.waitForIdle()
        assertEquals("拖地图误开了侧栏", closed, drawerLeft())
        assertTrue("地图没收到拖动", mapTouched > 0)
    }

    @Test fun darkAndLightDrawerShots() {
        for (d in listOf(false, true)) {
            compose.runOnUiThread { dark = d }
            if (!d) setUp()
            compose.waitForIdle()
            val closed = drawerLeft()
            swipeFromEdge("page-$page")
            compose.waitForIdle()
            assertTrue(drawerLeft() > closed)
            shot(if (d) "dark-open" else "light-open")
            closeDrawer()
        }
    }
}
