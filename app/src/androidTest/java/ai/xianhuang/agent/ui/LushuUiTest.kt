package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.MyLushu
import ai.xianhuang.agent.account.MyLushuSummary
import ai.xianhuang.agent.account.MyShare
import ai.xianhuang.agent.account.PlazaDetail
import ai.xianhuang.agent.account.PlazaItem
import ai.xianhuang.agent.account.PlazaStep
import ai.xianhuang.agent.account.PioneerLevel
import ai.xianhuang.agent.account.PlazaPath
import ai.xianhuang.agent.lushu.PendingShare
import kotlinx.serialization.json.JsonPrimitive
import ai.xianhuang.agent.core.lushu.PreviewStep
import ai.xianhuang.agent.lushu.Load
import ai.xianhuang.agent.lushu.PlazaUi
import ai.xianhuang.agent.lushu.ShareSheet
import ai.xianhuang.agent.ui.components.PageBackground
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import androidx.compose.ui.test.performScrollTo
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 路书的界面:结果下面的分享入口、预览(以后自动分享)、授权说明(完整说明链接)、不能分享、我的路书(勋章等级、补分享)、广场与多路径详情、勋章升级。
 * 每屏浅色、深色各截一张,存到 App 外部目录 lushu-shots/(adb pull 出来看)。
 */
@RunWith(AndroidJUnit4::class)
class LushuUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val preview = ShareSheet.Preview(
        "在铁路 App 查▢到▢的车票",
        listOf(PreviewStep("打开 App", "打开「铁路 App」"), PreviewStep("点击", "点击「出发地」"), PreviewStep("输入", "输入▢"),
            PreviewStep("点击", "点击「到达地」"), PreviewStep("输入", "输入▢"), PreviewStep("点击", "点击「查询」")),
        publishable = true,
    )

    private val mine = MyLushu(
        listOf(
            MyShare("rs_1", 1_762_400_000_000, "在铁路 App 查车票", "com.example.rail", null, 6, 186.0, status = "shared", uses = 37, role = "pioneer"),
            MyShare("rs_2", 1_762_300_000_000, "查快递到哪了", "com.example.express", null, 4, 40.0, status = "pending", uses = 0, role = "contributor"),
            MyShare("rs_3", 1_762_200_000_000, "看会员权益", "com.example.video", "视频 App", 5, 0.0, status = "pending", uses = 2),
        ),
        MyLushuSummary(total = 2, pending = 1, shared = 1, helped = 37, rebate = 226.0, pioneer = 1),
        // 和服务端门槛 1,5,12,25,43,65,100 一致:7 分在 L2,下一级要 12 分
        PioneerLevel("LUSHU_PIONEER", "开路人", 2, 7.0, JsonPrimitive(12)),
    )
    /** 模拟本机 PackageManager:装了的给应用名,没装的原样返回包名(和 ConfirmationNotifier.appLabel 一样)。 */
    private val installed = mapOf("com.example.rail" to "铁路 App", "com.example.express" to "快递查询")
    private val localLabel: (String) -> String = { installed[it] ?: it }

    private val pending = listOf(PendingShare("c1", "r9", "route-9", "查明天去上海的车票", 1_762_400_000_000))

    private val plaza = PlazaUi(
        items = Load.Ready(listOf(
            PlazaItem("rb_1", "在铁路 App 查车票", "com.example.rail", "铁路 App", 6, 12, 830, 0.94, "晃***友"),
            PlazaItem("rb_2", "查快递到哪了", "com.example.express", null, 4, 3, 120, null, null),
        )),
        apps = mapOf("com.example.rail" to "铁路 App", "com.example.express" to "com.example.express"),
        next = "c2",
    )

    private var scene by mutableStateOf<Pair<Boolean, @Composable () -> Unit>?>(null)
    private var hosted = false

    /** 一个测试里只能 setContent 一次:换内容靠改 [scene]。 */
    private fun shot(name: String, dark: Boolean, content: @Composable () -> Unit) {
        scene = dark to content
        if (!hosted) {
            hosted = true
            compose.setContent {
                scene?.let { (d, c) ->
                    HuangerTheme(dark = d, reduceMotion = true) {
                        PageBackground(Modifier.testTag("shot")) {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) { c() }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        save("$name-${if (dark) "dark" else "light"}", compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap())
    }

    private fun save(name: String, bmp: Bitmap) {
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "lushu-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun offerLineShowsGrowthAndActions() {
        var shared = 0; var no = 0
        compose.setContent { HuangerTheme(dark = false, reduceMotion = true) { ShareOfferLine({ shared++ }, { no++ }) } }
        compose.onNodeWithText("这次办成了，分享成路书？").assertIsDisplayed()
        compose.onNodeWithText("计入贡献值与开路人等级，帮其他人更快办成").assertIsDisplayed()
        compose.onNodeWithTag("rb-offer-go").performClick()
        compose.onNodeWithTag("rb-offer-no").performClick()
        assertEquals(1 to 1, shared to no)
    }

    @Test fun offerScreens() {
        for (dark in listOf(false, true)) shot("01-offer", dark) {
            ShareOfferLine({}, {})
            ShareOfferLine({}, {}, recorded = true)
            SharedLine(0.0, {}, match = "new_book")
            SharedLine(186.0, {}, match = "new_book")
            SharedLine(12.0, {}, match = "new_path", auto = true)
        }
    }

    /**
     * 0.6.14 OPPO A3x 复测 43_rb_mine2(用户确认):我的路书单击一条 = 打开详情,不弹撤回;撤回在详情里(或长按),还要再确认。
     */
    @Test fun tappingAMyShareOpensDetailNotWithdraw() {
        var opened: MyShare? = null
        var withdrawn = 0
        var detail by mutableStateOf<MyShare?>(null)
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = true) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    MineSection(mine, localLabel, emptyList(), {}, onOpen = { opened = it; detail = it })
                }
                detail?.let { MyShareDetailDialog(it, localLabel, onDismiss = { detail = null }, onWithdraw = { withdrawn++ }) }
            }
        }
        compose.onNodeWithText("查快递到哪了").performClick()
        compose.waitForIdle()
        assertEquals("rs_2", opened?.id)
        assertEquals(0, withdrawn)
        compose.onNodeWithTag("rb-mine-detail").assertIsDisplayed()
        compose.onNodeWithText("撤回这本路书？").assertDoesNotExist()
        // 撤回在详情里
        compose.onNodeWithTag("rb-mine-detail-withdraw").performClick()
        compose.waitForIdle()
        assertEquals(1, withdrawn)
        // 长按、点「待分享」标签也只进详情,不弹撤回
        detail = null
        opened = null
        compose.onNodeWithText("查快递到哪了").performTouchInput { longClick() }
        compose.waitForIdle()
        assertEquals("rs_2", opened?.id)
        detail = null
        opened = null
        compose.onNode(hasText("待分享") and hasText("查快递到哪了")).performClick()
        compose.waitForIdle()
        assertEquals("rs_2", opened?.id)
        assertEquals(1, withdrawn)
        compose.onNodeWithText("撤回这本路书？").assertDoesNotExist()
    }

    @Test fun withdrawnShareOnlyReopensOnExplicitClick() {
        var opened = 0
        compose.setContent { HuangerTheme(dark = false, reduceMotion = true) { WithdrawnShareLine { opened++ } } }
        compose.onNodeWithText("已撤回这本路书").assertIsDisplayed()
        compose.onNodeWithText("重新分享").assertIsDisplayed()
        assertEquals(0, opened)
        compose.onNodeWithTag("rb-reshare").performClick()
        assertEquals(1, opened)
    }

    /** 0.6.18.3 用户截图:32 步,浮层高度有限时「提交决定」不能被裁掉。步骤区让位,按钮行始终在屏上。 */
    @Test fun manyStepsStillShowSubmitInShortSheet() {
        var share = 0
        val long = preview.copy(task = "在时钟清除所有闹钟", steps = List(32) { PreviewStep("滚动", "向下滚动") })
        compose.setContent {
            HuangerTheme(dark = true, reduceMotion = true) {
                Column(Modifier.fillMaxWidth().height(640.dp).testTag("short-sheet")) { ShareSheetContent(long, { share++ }, {}, {}) }
            }
        }
        compose.onNodeWithText("分享路书").assertIsDisplayed().performClick()
        compose.onNodeWithText("提交决定").assertIsDisplayed().performClick()
        assertEquals(1, share)
        save("08-many-steps-short", compose.onNodeWithTag("short-sheet").captureToImage().asAndroidBitmap())
    }

    /** 同上,但放进真的 ModalBottomSheet(和 LushuShareSheetHost 一样):浮层给内容的高度有上限,按钮行的底边不超出屏幕。 */
    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Test fun manyStepsStillShowSubmitInRealSheet() {
        var share = 0
        val long = preview.copy(task = "在时钟清除所有闹钟", steps = List(32) { PreviewStep("滚动", "向下滚动") })
        compose.setContent {
            HuangerTheme(dark = true, reduceMotion = true) {
                ai.xianhuang.agent.ui.components.ModalBottomSheet(
                    onDismissRequest = {},
                    sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
                    containerColor = HuangerTheme.colors.surface,
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                ) { ShareSheetContent(long, { share++ }, {}, {}) }
            }
        }
        compose.waitForIdle()
        val submit = compose.onNodeWithText("提交决定").assertIsDisplayed().fetchSemanticsNode()
        val bottom = submit.boundsInWindow.bottom
        val windowH = submit.layoutInfo.coordinates.findRootCoordinates().size.height
        assert(bottom <= windowH) { "提交决定 底边 $bottom 超出窗口高 $windowH" }
        compose.onNodeWithText("分享路书").assertIsDisplayed().performClick()
        compose.onNodeWithText("提交决定").performClick()
        assertEquals(1, share)
        save("08-many-steps-real-sheet", compose.onNodeWithTag("rb-sheet").captureToImage().asAndroidBitmap())
    }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Test fun previewListsStepsAndWhatIsNotShared() {
        var share = 0
        shot("02-preview-tap", false) { ShareSheetContent(preview, { share++ }, {}, {}) }
        compose.onNodeWithTag("rb-task").assertIsDisplayed()
        // 0.7.0.3:遮盖处界面上写 ___,不再画 ▢(它在多数系统字体里没有字形,真机上是一个孤零零的方块)
        compose.onNodeWithText("在铁路 App 查___到___的车票").assertIsDisplayed()
        compose.onNodeWithText("▢", substring = true).assertDoesNotExist()
        // 0.6.14.2:顶部不再显示「看看分享什么」,原文案只作为浮层的 paneTitle 给读屏
        compose.onNodeWithText("看看分享什么").assertDoesNotExist()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "看看分享什么")).assertExists()
        compose.onNodeWithText("截图、录屏、你和晃儿的对话", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("分享路书会计入贡献值、开路人等级与勋章").performScrollTo().assertIsDisplayed()
        // A8:决策卡,勾选在卡里;先选「分享路书」再点「提交决定」才分享
        compose.onNodeWithTag("rb-decision").assertIsDisplayed()
        compose.onNodeWithTag("rb-auto-share").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("分享路书").performScrollTo().performClick()
        assertEquals(0, share)
        // 0.6.18.3:决策卡不在滚动区里,不用滚就能点到「提交决定」
        compose.onNodeWithText("提交决定").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, share)
        for (dark in listOf(false, true)) shot("02-preview", dark) { ShareSheetContent(preview, {}, {}, {}) }
        // 带把手的样子(和 LushuShareSheetHost 里 ModalBottomSheet 一样的把手、底色、圆角),看把手到「任务」的间距
        for (dark in listOf(false, true)) shot("02-preview-sheet", dark) {
            Column(Modifier.fillMaxWidth().background(HuangerTheme.colors.surface, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))) {
                BottomSheetDefaults.DragHandle(Modifier.align(Alignment.CenterHorizontally))
                ShareSheetContent(preview, {}, {}, {})
            }
        }
    }

    @Test fun rulesLinkRejectedFailedAndSignIn() {
        var opened = 0
        shot("03-rules-tap", false) { ShareSheetContent(preview, {}, {}, {}, {}, { opened++ }) }
        compose.onNodeWithTag("rb-rules-full").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, opened)
        for (dark in listOf(false, true)) {
            shot("04-rejected", dark) { ShareSheetContent(ShareSheet.Rejected("任务说法里有个人信息,没法写成通用的名字,不能分享"), {}, {}, {}) }
            shot("05-failed", dark) { ShareSheetContent(ShareSheet.Failed("路线里有疑似个人信息，未收", preview), {}, {}, {}) }
            shot("06-sign-in", dark) { ShareSheetContent(ShareSheet.NeedsSignIn, {}, {}, {}) }
        }
    }

    @Test fun myRoutesBody() {
        shot("07-my-routes-check", false) { MineBody(mine, localLabel, pending) }
        compose.onNodeWithTag("rb-level").assertIsDisplayed()
        compose.onNodeWithText("开路人 L2").assertIsDisplayed()
        // 文案是「7 / 12 分升到下一级」，只认分数部分
        compose.onNodeWithText("7 / 12 分", substring = true).assertIsDisplayed()
        compose.onNodeWithText("开路 1 本").assertIsDisplayed()
        // App 名:本机查到的、服务端给的;都没有才是包名
        compose.onNodeWithText("铁路 App", substring = true).assertExists()
        compose.onNodeWithText("快递查询 · ", substring = true).assertIsDisplayed()
        compose.onNodeWithText("视频 App · ", substring = true).assertIsDisplayed()
        compose.onAllNodesWithText("待分享")[0].assertExists()
        compose.onNodeWithText("查明天去上海的车票").performScrollTo().assertIsDisplayed()
        for (dark in listOf(false, true)) {
            shot("07-my-routes", dark) { MineBody(mine, localLabel, pending) }
            shot("08-my-routes-empty", dark) { MineBody(MyLushu(), { it }, emptyList()) }
        }
    }

    @Test fun plazaAndDetail() {
        for (dark in listOf(false, true)) {
            shot("09-plaza", dark) { PlazaList(plaza, localLabel, {}, {}, {}) }
            shot("10-plaza-detail", dark) {
                val b = (plaza.items as Load.Ready).data.first().copy(pathList = listOf(
                    PlazaPath("p1", JsonPrimitive(4), 94.0, 830, listOf(PlazaStep("打开 App", "打开「铁路 App」"), PlazaStep("输入", "输入{1}"), PlazaStep("点击", "点击「查询」"))),
                    PlazaPath("p2", JsonPrimitive(7), 81.0, 12)))
                PlazaDetailBody(PlazaDetail(b), localLabel)
            }
            shot("12-plaza-login", dark) { SignInPrompt("登录后才能看路书广场") {} }
        }
    }

    /** 0.6.11 详情页改版:概览、路径、步骤时间线、共建者(只写比例)、我的贡献、点赞。 */
    private fun richDetail(): PlazaDetail {
        val steps = listOf(
            PlazaStep("点击", "打开美团，点顶部搜索框"),
            PlazaStep("输入", "输入「奶茶」，点「外卖」分类"),
            PlazaStep("点击", "排序选「价格从低到高」"),
            PlazaStep("点击", "筛选「15 元以下」"),
            PlazaStep("点击", "选第一家店的招牌奶茶，选规格"),
            PlazaStep("点击", "点「去结算」，核对金额和地址"),
            PlazaStep("等待", "停在付款页，交给你确认"),
        )
        val b = PlazaItem("rb_0123456789abcdef", "在美团点一杯 15 元以下的奶茶", "com.sankuai.meituan", "美团", contributors = 7, uses = 214, successRate = 92.0,
            pioneer = "周**", publishedAt = 1794153600000, paths = 3, shortestSteps = 7, likeCount = 36, likedByMe = false,
            pathList = listOf(
                PlazaPath("p1", JsonPrimitive(7), 94.0, 156, steps, ai.xianhuang.agent.account.PathBuilder("李**", "verifier")),
                PlazaPath("p2", JsonPrimitive(9), 88.0, 51, emptyList(), ai.xianhuang.agent.account.PathBuilder("周**", "pioneer")),
                PlazaPath("p3", JsonPrimitive(11), 71.0, 7, emptyList(), ai.xianhuang.agent.account.PathBuilder("王**", "verifier"))),
            builders = listOf(
                ai.xianhuang.agent.account.PlazaBuilder("周**", "pioneer", 1, 52),
                ai.xianhuang.agent.account.PlazaBuilder("李**", "verifier", 1, 30),
                ai.xianhuang.agent.account.PlazaBuilder("王**", "verifier", 1, 12)),
            others = ai.xianhuang.agent.account.PlazaOthers(4, 6),
            mine = ai.xianhuang.agent.account.PlazaMine("verifier", 2, 1, 8),
            appVersions = mapOf("com.sankuai.meituan" to "12.31"))
        return PlazaDetail(b)
    }

    @Test fun detailRedesign() {
        val d = richDetail()
        for (dark in listOf(false, true)) shot("13-detail-v2", dark) { PlazaDetailBody(d, localLabel) {} }
        compose.onNodeWithTag("rb-plaza-builders").assertExists()
        compose.onNodeWithTag("rb-like").assertExists()
    }

    /** 录屏用:动效打开,停 8 秒(adb screenrecord 在外面录)。 */
    @Test fun detailMotionForRecording() {
        val d = richDetail()
        val dark = InstrumentationRegistry.getArguments().getString("dark") == "1"
        compose.setContent {
            var liked by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(d) }
            HuangerTheme(dark = dark, reduceMotion = false) {
                PageBackground(Modifier.testTag("shot")) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        PlazaDetailBody(liked, localLabel) {
                            val b = liked.book
                            liked = liked.copy(book = b.copy(likedByMe = !b.likedByMe, likeCount = b.likeCount + if (b.likedByMe) -1 else 1))
                        }
                    }
                }
            }
        }
        Thread.sleep(3000)
        compose.onNodeWithTag("rb-like").performClick()
        Thread.sleep(5000)
    }

    /** 广场换筛选后同一个位置换了 App:图标要跟着换,不能留着上一个的。 */
    @Test fun appLogoFollowsThePackageInTheSameSlot() {
        var pkg by androidx.compose.runtime.mutableStateOf("com.android.settings")
        compose.setContent { HuangerTheme(dark = false, reduceMotion = true) { AppLogo(pkg, "某应用") } }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("rbc-app-logo").fetchSemanticsNodes().isNotEmpty() }
        pkg = "no.such.app.installed"
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("rbc-app-logo").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("某").assertExists()
    }

    @Test fun levelCelebration() {
        compose.setContent { HuangerTheme(dark = false, reduceMotion = true) { LevelCelebration(PioneerLevel(name = "开路人", level = 3)) {} } }
        compose.onNodeWithText("恭喜，你升到了「开路人 L3」").assertIsDisplayed()
    }
}

/** 我的路书一页的主体(徽章 + 列表),截图用;页面本身在 [LushuScreen] 里。 */
@androidx.compose.runtime.Composable
private fun MineBody(data: MyLushu, label: (String) -> String, pending: List<ai.xianhuang.agent.lushu.PendingShare>) {
    Column {
        LevelBadges(data)
        MineSection(data, label, pending, {})
    }
}
