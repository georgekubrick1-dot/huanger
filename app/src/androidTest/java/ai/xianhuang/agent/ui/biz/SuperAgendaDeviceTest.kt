package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaKind
import ai.xianhuang.agent.core.agenda.AgendaStatus
import ai.xianhuang.agent.core.agenda.CyclePrivacyMode
import ai.xianhuang.agent.core.agenda.InboxProposal
import ai.xianhuang.agent.core.agenda.ProposalChannel
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.task.TriggerRuntime
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.systemBarsFor
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 0.7.1 原生 Jetpack Compose「日程」页(全面对齐 Figma `闲晃 App 2.0` `199:313` + 零手填表单 + 晃儿说话小气泡闭环)真机端到端验收:
 * 1. 验证 `BizTab.Plan.label == "日程"` 且 `RnBizPages.forTab(BizTab.Plan) == null`,全屏窗影底与悬浮凹槽底栏;
 * 2. 验证极简无干扰顶栏(居中 18sp Bold「日程」),旧副标题「时序 · 全景日程」、顶栏「节律」开关、「+」新建按钮、悬浮输入框均已彻底移除;
 * 3. 验证底部中央晃儿头顶带向下尖角的 `QueryBubble` AI 毛玻璃对话气泡展示,并在完成「日程 → 晃儿 → 创建一条日程」闭环后永久收起;
 * 4. 验证毛玻璃三格概览与周/月历展开收起、FilterBar 分段胶囊、钉钉待确认收件箱一键「加入日程」、生理关怀卡片与「生理节律」图层(零手动打卡面板)、Figma ScheduleCard 母版(含待付款橙点、已取号绿签、高铁双站点卡、同行路线卡、晃儿自动卡)及单事项详情抽屉对话跳转;
 * 5. 输出浅色/深色高清真机实拍图至外部文件目录 `super-agenda-shots/`。
 */
@RunWith(AndroidJUnit4::class)
class SuperAgendaDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val createdAgendaIds = mutableListOf<String>()
    private val createdTriggerIds = mutableListOf<String>()
    private var previousCycleRecords: List<String> = emptyList()

    @After
    fun tearDown() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val app = ctx.applicationContext as HuangerApp
        createdAgendaIds.forEach { id -> runCatching { app.agenda.remove(id) } }
        app.agenda.all().filter { it.threadId == "local-inbox" || it.id.startsWith("devtest_") }.forEach {
            runCatching { app.agenda.remove(it.id) }
        }
        createdTriggerIds.forEach { id -> runCatching { TriggerRuntime.remove(ctx, id) } }
        app.superAgenda.current().cycle.records
            .filter { it.id !in previousCycleRecords }
            .forEach { runCatching { app.superAgenda.removeCycleRecord(it.id) } }
        runCatching { app.superAgenda.setCyclePrivacy(CyclePrivacyMode.Full) }
        runCatching { app.superAgenda.resetHuangerLoopForTest() }
    }

    private fun saveShot(name: String) {
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(300, 3000)
        val dir = File(
            InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),
            "super-agenda-shots",
        ).apply { mkdirs() }
        val bmp = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun superAgendaFigmaAlignmentAndClosedLoopShots() {
        assertEquals("日程", BizTab.Plan.label)
        assertNull("BizTab.Plan 必须恒走原生 Compose,不返回 RN 组件名", RnBizPages.forTab(BizTab.Plan))

        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val app = ctx.applicationContext as HuangerApp
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)

        // 锁定竖屏并授予系统日历读写权限,保证 100% 竖屏画幅与干净界面
        compose.runOnUiThread {
            compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.apply {
            runCatching { grantRuntimePermission(ctx.packageName, android.Manifest.permission.READ_CALENDAR) }
            runCatching { grantRuntimePermission(ctx.packageName, android.Manifest.permission.WRITE_CALENDAR) }
        }

        fun todayAt(h: Int, m: Int): Long = today.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

        // 重置为新用户尚未完成「日程 → 晃儿 → 创建日程」闭环的状态,让中央晃儿说话气泡自然浮现;清空残留候选确保单条测试候选精确闭环
        app.superAgenda.resetHuangerLoopForTest()
        app.superAgenda.current().proposals.forEach { old ->
            runCatching { app.superAgenda.markProposalState(old.id, ai.xianhuang.agent.core.agenda.ProposalState.Dismissed) }
        }
        previousCycleRecords = app.superAgenda.current().cycle.records.map { it.id }
        app.superAgenda.setCyclePrivacy(CyclePrivacyMode.Full)
        app.superAgenda.logPeriodStart(today.minusDays(1), endDate = today.plusDays(3), source = "huanger", note = "devtest")

        val propId = "devtest_prop_${System.currentTimeMillis()}"
        app.superAgenda.mergeProposals(
            listOf(
                InboxProposal(
                    id = propId,
                    dedupKey = "devtest_dedup_${System.currentTimeMillis()}",
                    title = "0.7.1 日程体验评审会",
                    startAtMs = todayAt(10, 0),
                    endAtMs = todayAt(11, 0),
                    channel = ProposalChannel.DingTalk,
                    groupOrSender = "产品研发群 · 林薇",
                    quote = "@全体成员 今天上午10点在星云会议室对齐日程改版细节",
                    place = "星云会议室",
                ),
            ),
        )

        val runSuffix = System.currentTimeMillis().toString()
        val queueItem = AgendaItem(
            id = "devtest_queue_$runSuffix",
            threadId = "conv-queue-01",
            title = "巷口家常菜 · 排队取号",
            atMs = todayAt(12, 10),
            endMs = todayAt(13, 10),
            queueNo = "A23",
            spec = "2人 · 预计12:25到店",
            kind = AgendaKind.Booking,
            createdAtMs = System.currentTimeMillis(),
        )
        val museumTicket = AgendaItem(
            id = "devtest_pay_$runSuffix",
            threadId = "conv-pay-02",
            title = "城市美术馆 · 秋季特展门票",
            atMs = todayAt(14, 0),
            endMs = todayAt(15, 30),
            spec = "1张",
            amountCents = 6000,
            status = AgendaStatus.AWAITING_PAYMENT,
            kind = AgendaKind.Todo,
            createdAtMs = System.currentTimeMillis(),
        )
        val transitItem = AgendaItem(
            id = "devtest_ticket_$runSuffix",
            threadId = "conv-rail-01",
            runId = "run-88",
            title = "G1208 上海虹桥 → 北京南",
            atMs = todayAt(17, 30),
            endMs = todayAt(22, 0),
            place = "上海虹桥站 8B检票口",
            spec = "05车 06F 一等座",
            kind = AgendaKind.Ticket,
            createdAtMs = System.currentTimeMillis(),
        )
        app.agenda.add(queueItem)
        app.agenda.add(museumTicket)
        app.agenda.add(transitItem)
        createdAgendaIds += listOf(queueItem.id, museumTicket.id, transitItem.id)

        val reminderTrigId = "devtest_rem_$runSuffix"
        val autoTrigId = "devtest_trig_$runSuffix"
        TriggerRuntime.schedule(
            ctx,
            TriggerDefinition(
                id = reminderTrigId,
                threadId = "conv-rem-01",
                goal = "提醒喝水活动",
                reminderText = "起来走走，喝杯水",
                nextAtMs = todayAt(15, 30),
                enabled = true,
                calendarTime = "15:30",
                calendarZone = zone.id,
            ),
        )
        TriggerRuntime.schedule(
            ctx,
            TriggerDefinition(
                id = autoTrigId,
                threadId = "conv-auto-01",
                goal = "晚间巡检明日天气与早高峰路况",
                nextAtMs = todayAt(23, 0),
                enabled = true,
                calendarTime = "23:00",
                calendarZone = zone.id,
            ),
        )
        createdTriggerIds += listOf(reminderTrigId, autoTrigId)

        val tripIso = Instant.ofEpochMilli(todayAt(19, 30)).toString()
        val fakePages = DeviceStubBizPages(
            tripsList = listOf(
                TripItem(
                    route = RouteItem(
                        id = "route-westlake",
                        title = "街区小展 → 树下咖啡 → 落日江滩",
                        cityName = "武汉",
                        meetingName = "黎黄陂路街头博物馆",
                        departureAt = tripIso,
                        nodes = listOf(
                            RouteNodeItem(title = "街区小展"),
                            RouteNodeItem(title = "树下咖啡"),
                            RouteNodeItem(title = "落日江滩"),
                        ),
                    ),
                    role = "OWNER",
                ),
            ),
        )

        var dark by mutableStateOf(false)
        var planView by mutableStateOf(PlanView.Timeline)
        val openedConversations = mutableListOf<Pair<String, String?>>()
        val askedPrompts = mutableListOf<String>()

        compose.setContent {
            SideEffect { compose.activity.systemBarsFor(dark) }
            CompositionLocalProvider(LocalBizPages provides fakePages) {
                HuangerTheme(dark = dark, reduceMotion = true) {
                    Box(Modifier.fillMaxSize().testTag("super-agenda-shot-root")) {
                        PlanScreen(
                            open = {},
                            onOpenConversation = { id -> openedConversations += id to null },
                            view = planView,
                            onView = { planView = it },
                            onOpenConversationAt = { id, focus -> openedConversations += id to focus },
                            onAskHuanger = { prompt -> askedPrompts += prompt },
                            onSendToHuanger = { prompt -> askedPrompts += prompt },
                        )
                        BizTabBar(
                            selected = BizTab.Plan,
                            unread = 2,
                            modifier = Modifier.align(Alignment.BottomCenter),
                            onSelect = { tab ->
                                if (tab == BizTab.Huanger) app.superAgenda.markHuangerLoopStarted()
                            },
                        )
                    }
                }
            }
        }

        compose.waitForIdle()

        // 等待晃儿头顶说话小气泡弹性「冒出来」动效稳定后断言尺寸与显示
        SystemClock.sleep(480)
        compose.waitForIdle()

        // 1. 断言顶栏与底栏均为「日程」,顶部三栏统计模块与旧干扰控件全部不存在,中央晃儿头顶说话小气泡紧凑浮现(不铺满整行)
        compose.onNodeWithTag("super-agenda-nav-title").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("日程").fetchSemanticsNodes().size >= 2)
        compose.onNodeWithText("时序 · 全景日程").assertDoesNotExist()
        compose.onNodeWithText("件安排").assertDoesNotExist()
        compose.onNodeWithText("待你处理 ›").assertDoesNotExist()
        compose.onNodeWithText("下一件 ›").assertDoesNotExist()
        compose.onNodeWithTag("super-agenda-add-btn").assertDoesNotExist()
        compose.onNodeWithText("扫群聊").assertDoesNotExist()
        val rootBounds = compose.onNodeWithTag("super-agenda-shot-root").fetchSemanticsNode().boundsInRoot
        val bubbleBounds = compose.onNodeWithTag("super-agenda-huanger-bubble").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("晃儿气泡不应铺满整行 (bubbleW=${bubbleBounds.width}, rootW=${rootBounds.width})", bubbleBounds.width < rootBounds.width * 0.76f)
        compose.onNodeWithTag("biz-tabs").assertIsDisplayed()
        saveShot("01-light-overview-inbox-and-bubble")

        val lightLum = sampleBackdropLuminance()

        // 2. 滚动聚焦待确认收件箱并点击「加入日程」确认钉钉候选事项进入当日时间流
        compose.onNodeWithTag("plan-timeline").performScrollToNode(hasTestTag("super-agenda-inbox"))
        compose.waitForIdle()
        compose.onNodeWithTag("super-agenda-inbox").assertIsDisplayed()
        compose.onNodeWithText("加入日程").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("super-agenda-inbox").assertDoesNotExist()
        SystemClock.sleep(2300)
        compose.onNodeWithTag("plan-timeline").performScrollToNode(hasTestTag("super-agenda-cycle-card"))
        compose.waitForIdle()
        compose.onNodeWithTag("super-agenda-cycle-card").assertIsDisplayed()
        saveShot("02-light-timeline-with-huanger-bubble")

        // 3. 向下滚动验收 Figma ScheduleCard 母版:排队(已取号 A23)、待付款(14:00 橙点 + 待付款胶囊)、提醒、高铁卡、同行路线卡
        compose.onNodeWithTag("plan-timeline").performScrollToNode(hasText("已取号 A23"))
        compose.waitForIdle()
        compose.onNodeWithText("已取号 A23").assertIsDisplayed()
        compose.onNodeWithTag("plan-timeline").performScrollToNode(hasText("待付款"))
        compose.onNodeWithText("待付款").assertIsDisplayed()
        saveShot("03a-light-figma-cards-queue-and-pay")

        compose.onNodeWithTag("plan-timeline").performScrollToNode(hasText("街区小展 → 树下咖啡 → 落日江滩"))
        compose.waitForIdle()
        compose.onNodeWithText("上海虹桥").assertIsDisplayed()
        compose.onNodeWithText("G1208").assertIsDisplayed()
        saveShot("03-light-figma-schedule-cards")

        // 4. 展开整月毛玻璃日历舱(先滚回顶部)
        compose.onNodeWithTag("plan-timeline").performScrollToNode(hasText("月历"))
        compose.waitForIdle()
        compose.onNodeWithText("月历").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("收起").assertIsDisplayed()
        saveShot("04-light-month-calendar-expanded")
        compose.onNodeWithText("收起").performClick()
        compose.onNodeWithText("月历").assertIsDisplayed()

        val handle = compose.onNodeWithTag("calendar-expand-handle")
        handle.performTouchInput { swipe(center, center + Offset(0f, 72.dp.toPx()), 180L) }
        compose.onNodeWithText("收起").assertIsDisplayed()
        saveShot("04-drag-down-month-expanded")
        handle.performTouchInput { swipe(center, center - Offset(0f, 72.dp.toPx()), 180L) }
        compose.onNodeWithText("月历").assertIsDisplayed()
        saveShot("04-drag-up-week-collapsed")

        // 5. 切换到「生理节律」图层:验证零手填打卡表单,展示晃儿经期关怀与美柚同步卡
        val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.onNode(hasText("生理节律") and isTab).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("plan-timeline").performScrollToNode(hasTestTag("super-agenda-cycle-overview"))
        compose.waitForIdle()
        compose.onNodeWithTag("super-agenda-cycle-overview").assertIsDisplayed()
        compose.onNodeWithText("从美柚同步").assertIsDisplayed()
        saveShot("05-light-cycle-layer-care")
        compose.onNodeWithTag("plan-timeline").performScrollToNode(hasText("全部") and isTab)
        compose.waitForIdle()
        compose.onNode(hasText("全部") and isTab).performClick()
        compose.waitForIdle()

        // 6. 切换深色模式 (`13 · 安排·深色`):验收深色窗影底、#404040 卡片、深色毛玻璃概览舱与深色晃儿说话气泡
        compose.runOnIdle { dark = true }
        compose.waitForIdle()
        val darkLum = sampleBackdropLuminance()
        assertTrue("深色模式整体亮度应显著低于浅色模式 (dark=$darkLum, light=$lightLum)", darkLum < lightLum * 0.55f)
        saveShot("06-dark-overview-and-bubble")

        compose.onNodeWithTag("plan-timeline").performScrollToNode(hasText("街区小展 → 树下咖啡 → 落日江滩"))
        compose.waitForIdle()
        saveShot("07-dark-figma-schedule-cards")

        // 7. 验证「日程 → 点晃儿说话气泡 → 晃儿创建一条日程」闭环完成后,气泡永久收起不再打扰
        compose.onNodeWithTag("plan-timeline").performScrollToNode(hasText("月历"))
        compose.waitForIdle()
        compose.runOnIdle { dark = false }
        compose.waitForIdle()
        compose.onNodeWithTag("super-agenda-huanger-bubble").performClick()
        compose.waitForIdle()
        assertTrue("点击晃儿气泡应唤醒晃儿对话", askedPrompts.isNotEmpty())
        compose.runOnIdle { app.superAgenda.onHuangerCreatedScheduleItem() }
        compose.waitForIdle()
        compose.onNodeWithTag("super-agenda-huanger-bubble").assertDoesNotExist()
        saveShot("08-light-clean-after-bubble-loop-completed")

        // 8. 点击高铁卡片打开 Figma 风格单事项详情抽屉(EventDetailSheet)并验证「看对话」精准跳转
        compose.onNodeWithTag("plan-timeline").performScrollToNode(hasText("G1208"))
        compose.waitForIdle()
        compose.onNodeWithText("G1208").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("交给晃儿跟进").assertIsDisplayed()
        compose.onNodeWithText("写入手机系统日历").assertIsDisplayed()
        saveShot("09-light-event-detail-sheet")

        compose.onNodeWithText("看对话").performClick()
        compose.waitForIdle()
        assertEquals("conv-rail-01", openedConversations.last().first)

        val timeline = compose.onNodeWithTag("plan-timeline")
        fun showText(text: String) {
            timeline.performScrollToNode(hasText(text))
            compose.onNodeWithText(text).assertIsDisplayed()
        }
        var selected = today
        fun selectDay(date: LocalDate) {
            showText("月历")
            val target = "agenda-day-$date"
            if (compose.onAllNodes(hasTestTag(target)).fetchSemanticsNodes().isEmpty()) {
                compose.onNodeWithTag("agenda-calendar").performTouchInput {
                    if (date < selected) swipeRight() else swipeLeft()
                }
            }
            compose.onNodeWithTag(target).performClick()
            selected = date
        }

        selectDay(today.minusDays(1))
        showText("这一天没有安排")
        compose.onNodeWithText("交晃儿安排").assertDoesNotExist()
        compose.onNodeWithText("跟晃儿说句话", substring = true).assertDoesNotExist()
        saveShot("past-day-empty")
        showText("月历")
        saveShot("calendar-week-past-grey")
        compose.onNodeWithText("月历").performClick()
        showText("收起")
        saveShot("calendar-month-past-grey")
        val lightMonthLum = sampleBackdropLuminance()
        compose.runOnIdle { dark = true }
        compose.waitUntil(timeoutMillis = 5_000) { sampleBackdropLuminance() < lightMonthLum * 0.55f }
        saveShot("calendar-month-past-grey-dark")
        compose.runOnIdle { dark = false }
        compose.onNodeWithText("收起").performClick()

        selectDay(today.plusDays(1))
        timeline.performScrollToNode(hasText("生活出行") and isTab)
        compose.onNode(hasText("生活出行") and isTab).performClick()
        showText("交晃儿安排")
        saveShot("future-day-empty")
        timeline.performScrollToNode(hasText("全部") and isTab)
        compose.onNode(hasText("全部") and isTab).performClick()

        val past = today.minusDays(2)
        for (hour in listOf(9, 14)) {
            val start = past.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
            val item = AgendaItem(
                id = "devtest_gap_${hour}_$runSuffix", threadId = "conv-gap", title = "历史安排 $hour",
                atMs = start, endMs = start + 30 * 60_000L, createdAtMs = start,
            )
            app.agenda.add(item)
            createdAgendaIds += item.id
        }
        selectDay(past)
        showText("历史安排 14")
        compose.onNodeWithText("历史安排 9").assertIsDisplayed()
        compose.onNodeWithText("点此交晃儿安排", substring = true).assertDoesNotExist()
    }

    private fun sampleBackdropLuminance(): Float {
        val px = compose.onNodeWithTag("super-agenda-shot-root").captureToImage().toPixelMap()
        val samples = (1..8).flatMap { x ->
            (1..8).map { y -> px[px.width * x / 9, px.height * y / 9].luminance() }
        }
        return samples.average().toFloat()
    }
}

private class DeviceStubBizPages(
    private val tripsList: List<TripItem> = emptyList(),
) : BizPages {
    override val myAccountId: String = "devtest-account"
    override suspend fun cities(): List<City> = emptyList()
    override suspend fun location(): GeoPoint? = null
    override suspend fun shops(city: String?, query: String?, sort: PlaceSort, at: GeoPoint?, cursor: String?, limit: Int) = Page<ShopItem>(emptyList(), null)
    override suspend fun shop(id: String): ShopInfo = error("unused")
    override suspend fun shopBranches(id: String, cursor: String?, limit: Int) = Page<ShopItem>(emptyList(), null)
    override suspend fun shopDeals(id: String, cursor: String?, limit: Int) = Page<DealItem>(emptyList(), null)
    override suspend fun spots(type: SpotType, city: String?, query: String?, cursor: String?, limit: Int) = Page<SpotItem>(emptyList(), null)
    override suspend fun spot(type: SpotType, id: String): SpotInfo = error("unused")
    override suspend fun curations(city: String, cursor: String?, limit: Int) = Page<CurationItem>(emptyList(), null)
    override suspend fun curationShops(listId: String, cursor: String?, limit: Int) = Page<ShopItem>(emptyList(), null)
    override suspend fun routes(city: String?, query: String?, cursor: String?, limit: Int) = Page<RouteItem>(emptyList(), null)
    override suspend fun route(id: String): RouteInfo = error("unused")
    override suspend fun applyRoute(id: String, message: String?) {}
    override suspend fun withdrawApplication(applicationId: String) {}
    override suspend fun deleteRoute(id: String) {}
    override suspend fun routeMap(id: String): RouteMapInfo = RouteMapInfo(emptyList(), null, null)
    override suspend fun routeMapImage(id: String, w: Int, h: Int): ByteArray = ByteArray(0)
    override suspend fun trips(cursor: String?, limit: Int): Page<TripItem> = Page(tripsList, null)
    override suspend fun user(accountId: String): UserInfo = UserInfo(accountId, "测试用户")
    override suspend fun follow(accountId: String) {}
    override suspend fun unfollow(accountId: String) {}
    override suspend fun follows(kind: FollowKind, accountId: String, cursor: String?, limit: Int) = Page<UserItem>(emptyList(), null)
    override suspend fun users(query: String?, cursor: String?, limit: Int) = Page<UserItem>(emptyList(), null)
    override suspend fun updateProfile(displayName: String?, signature: String?, tags: List<String>?, avatarMediaId: String?) = UserInfo("devtest-account", displayName.orEmpty())
    override suspend fun uploadAvatar(bytes: ByteArray, mimeType: String): String = ""
    override suspend fun favorites(type: FavoriteType, cursor: String?, limit: Int) = Page<FavoriteItem>(emptyList(), null)
    override suspend fun favoriteStatus(type: FavoriteType, id: String): Boolean = false
    override suspend fun setFavorite(type: FavoriteType, id: String, on: Boolean, title: String?, coverUrl: String?) {}
    override suspend fun conversations(cursor: String?, limit: Int) = Page<ConversationItem>(emptyList(), null)
    override suspend fun conversation(id: String) = ConversationItem(id, "会话")
    override suspend fun openDirect(peerAccountId: String) = ConversationItem("c-$peerAccountId", "会话", peerAccountId)
    override suspend fun messages(conversationId: String, cursor: String?, limit: Int) = Page<MessageItem>(emptyList(), null)
    override suspend fun sendText(conversationId: String, clientMessageId: String, text: String) = MessageItem("1", clientMessageId, myAccountId, 1L, text)
    override suspend fun sendImage(conversationId: String, clientMessageId: String, bytes: ByteArray, mimeType: String) = MessageItem("1", clientMessageId, myAccountId, 1L, "")
    override suspend fun markRead(conversationId: String, upToSequence: Long?) {}
    override fun incoming(conversationId: String): Flow<MessageItem> = emptyFlow()
    override fun newClientMessageId(): String = "cid-1"
    override suspend fun inbox(cursor: String?, limit: Int) = Page<InboxEntry>(emptyList(), null)
    override suspend fun markInboxRead(id: String) {}
    override suspend fun membership() = MembershipInfo(TrackInfo("TOTAL", "总等级", 0, 0, "L0", 1), emptyList())
    override suspend fun membershipUnits(track: String?, cursor: String?, limit: Int) = Page<UnitItem>(emptyList(), null)
    override suspend fun setFeaturedBadges(codes: List<String>?) = membership()
    override suspend fun tipOptions() = TipOptionsInfo(emptyList(), emptyList(), 9, emptyList())
    override suspend fun myTips(kind: TipKind?, cursor: String?, limit: Int) = Page<TipItem>(emptyList(), null)
    override suspend fun tip(id: String): TipItem = error("unused")
    override suspend fun uploadTipImage(bytes: ByteArray, mimeType: String): String = ""
    override suspend fun submitTip(s: TipSubmission, idempotencyKey: String): TipItem = error("unused")
    override suspend fun tipSpot(): TipSpot? = null
}
