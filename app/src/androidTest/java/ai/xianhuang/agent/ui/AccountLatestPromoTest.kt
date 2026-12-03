package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.account.PointsPromos
import ai.xianhuang.agent.ui.components.EmptyNote
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 账号与会员页 0.6.16:用和 [AccountScreen] 同一个骨架 [AccountPageBody] 核对
 * 手机号 → 最新活动 → 原有内容 → 退出登录 → 注销账号 的上下顺序、两条活动各自到期各自隐藏(11-30 / 12-31)、
 * 点「注销账号」仍进原来的两步确认。浅色深色截图在外部文件目录 latestpromo-shots/(adb pull 出来人工看)。
 */
@RunWith(AndroidJUnit4::class)
class AccountLatestPromoTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()
    @get:Rule(order = Int.MIN_VALUE) val noCapsule = ai.xianhuang.agent.NoCapsuleOverlay()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** 北京 2026-11-13 20:00;11-30 23:59:59;12-01 00:00;12-31 23:59:59;2027-01-01 00:00。 */
    private val before = 1794571200000L
    private val lastSecond = 1796054399000L
    private val after = 1796054400000L
    private val weeklyLastSecond = 1798732799000L
    private val afterAll = 1798732800000L

    private val points = HuangerPoints(0.0, 0.0, 500.0, weekly = 500.0, weeklyRemaining = 500.0, enforced = true,
        promos = PointsPromos(true, 0.0, 500.0))

    private var now by mutableLongStateOf(before)
    private var dark by mutableStateOf(false)
    private var deleteStep by mutableIntStateOf(0)
    private var signOutTaps by mutableIntStateOf(0)

    private fun page() = compose.setContent {
        HuangerTheme(dark = dark, reduceMotion = true) {
            Column(Modifier.width(400.dp).background(HuangerTheme.colors.bg).padding(horizontal = 16.dp).testTag("shot")) {
                AccountPageBody(
                    phoneRow = { ListRow(HuangerIcons.Spark, "登录的手机号", first = true) { RowValue("138****0000") } },
                    points = points,
                    onSignOut = { signOutTaps++ },
                    onDelete = { deleteStep = 1 },
                    now = now,
                ) {
                    GroupLabel("会员", Modifier.testTag("account-member"))
                    GroupCard {
                        ListRow(HuangerIcons.Star, MemberCopy.status(points), MemberCopy.statusLine(points), first = true) { RowValue("未开通") }
                    }
                    GroupLabel("我的设备（1/3）")
                    GroupCard { EmptyNote("还没有绑定的设备") }
                    FooterNote("闲晃禁止刷单、刷评、批量营销、套现等行为，违者封号且不退积分。详见用户协议。")
                }
            }
            if (deleteStep > 0) AccountDeleteDialog(deleteStep, false, onDismiss = { deleteStep = 0 }, onConfirm = {
                if (deleteStep == 1) deleteStep = 2 else deleteStep = 0
            })
        }
    }

    private fun top(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot().top

    private fun save(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(context.getExternalFilesDir(null), "latestpromo-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun orderPhonePromoRestSignOutDelete() {
        page()
        val order = listOf("account-phone", "account-latest-promo", "account-member", "account-sign-out", "account-delete").map { top(it) }
        assertEquals(order.sorted(), order)
        assertTrue(order.zipWithNext().all { (a, b) -> a < b })
        compose.onNodeWithText("首次注册即送一个月轻享会员").assertExists()
        compose.onNodeWithText("每周首次赠送 500 点").assertExists()
        save("account-latestpromo-light")
        compose.runOnIdle { dark = true }
        save("account-latestpromo-dark")
    }

    @Test fun eachLineHidesOnItsOwnDay() {
        now = lastSecond
        page()
        compose.onNodeWithText("首次注册即送一个月轻享会员").assertExists()
        compose.onNodeWithText("每周首次赠送 500 点").assertExists()
        compose.onNodeWithText("至 12 月 31 日").assertExists()
        // 12-01 起:注册送会员这条消失,每周点数还在
        compose.runOnIdle { now = after }
        compose.onNodeWithText("首次注册即送一个月轻享会员").assertDoesNotExist()
        compose.onNodeWithText("每周首次赠送 500 点").assertExists()
        compose.onNodeWithTag("account-latest-promo").assertExists()
        save("account-december-light")
        compose.runOnIdle { now = weeklyLastSecond }
        compose.onNodeWithText("每周首次赠送 500 点").assertExists()
        // 2027-01-01 起:两条都过了,整块隐藏
        compose.runOnIdle { now = afterAll }
        compose.onNodeWithTag("account-latest-promo").assertDoesNotExist()
        compose.onNodeWithText("最新活动").assertDoesNotExist()
        // 其余照常:手机号、退出登录、注销账号还在
        compose.onNodeWithTag("account-phone").assertExists()
        compose.onNodeWithTag("account-sign-out").assertExists()
        compose.onNodeWithTag("account-delete").assertExists()
        save("account-expired-light")
        compose.runOnIdle { dark = true }
        save("account-expired-dark")
    }

    @Test fun deleteRowOpensOriginalTwoStepFlow() {
        page()
        compose.onNodeWithText("退出登录").performClick()
        compose.runOnIdle { assertEquals(1, signOutTaps) }
        compose.onNodeWithTag("account-delete").performClick()
        compose.onNodeWithText("注销闲晃账号？").assertExists()
        compose.onNodeWithTag("account-delete-confirm").performClick()
        compose.onNodeWithText("确定注销？").assertExists()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("确定注销？").assertDoesNotExist()
    }
}
