package ai.xianhuang.agent.realtime

import ai.xianhuang.agent.about.CheckStatus
import ai.xianhuang.agent.about.ReleaseInfo
import ai.xianhuang.agent.about.ReleaseNotes
import ai.xianhuang.agent.about.ReleaseSheet
import ai.xianhuang.agent.about.UpdateState
import ai.xianhuang.agent.core.biz.BizDestination
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.R
import ai.xianhuang.agent.settings.AgendaHeadsUpRule
import ai.xianhuang.agent.settings.HeadsUpStep
import ai.xianhuang.agent.settings.HeadsUpSwitch
import ai.xianhuang.agent.ui.AgendaHeadsUpCopy
import ai.xianhuang.agent.ui.biz.BizApiPages
import ai.xianhuang.agent.ui.biz.BizNavigator
import ai.xianhuang.agent.ui.biz.BizPage
import ai.xianhuang.agent.ui.biz.BizTab
import android.app.NotificationManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** 0.6.17 新版本推送与更新浮层:频道选择、提醒落点、更新内容要点、浮层状态、晃儿通知点开拉起浮层。 */
class ReleaseSheetTest {
    @get:Rule val texts = ChineseTexts()

    @After fun reset() = ReleaseSheet.close()

    // ---------- 频道 ----------

    @Test fun freshInstallCreatesHighImportanceChannel() {
        val p = ReleaseChannel.plan(emptyList())
        assertEquals(ReleaseChannel.Plan("app_release_alert", create = true, delete = emptyList(), health = ReleaseChannel.Health.HeadsUp), p)
    }

    @Test fun legacyDefaultChannelIsReplacedByHighOne() {
        val p = ReleaseChannel.plan(listOf(ReleaseChannel.Snapshot("app_release", NotificationManager.IMPORTANCE_DEFAULT)))
        assertEquals("app_release_alert", p.id)
        assertTrue(p.create)
        assertEquals(listOf("app_release"), p.delete)
    }

    @Test fun legacyChannelTurnedOffStaysOff() {
        val p = ReleaseChannel.plan(listOf(ReleaseChannel.Snapshot("app_release", NotificationManager.IMPORTANCE_NONE)))
        assertEquals("app_release", p.id)
        assertFalse(p.create)
        assertTrue(p.delete.isEmpty())
        assertEquals(ReleaseChannel.Health.Off, p.health)
    }

    @Test fun existingNewChannelKeepsUserChoice() {
        assertEquals(ReleaseChannel.Health.HeadsUp, ReleaseChannel.plan(listOf(ReleaseChannel.Snapshot("app_release_alert", NotificationManager.IMPORTANCE_HIGH))).health)
        val lowered = ReleaseChannel.plan(listOf(ReleaseChannel.Snapshot("app_release_alert", NotificationManager.IMPORTANCE_LOW),
            ReleaseChannel.Snapshot("app_release", NotificationManager.IMPORTANCE_DEFAULT)))
        assertEquals(ReleaseChannel.Health.Quiet, lowered.health)
        assertFalse(lowered.create)
        assertEquals(listOf("app_release"), lowered.delete)
        assertEquals(ReleaseChannel.Health.Off, ReleaseChannel.plan(listOf(ReleaseChannel.Snapshot("app_release_alert", NotificationManager.IMPORTANCE_NONE))).health)
    }

    // ---------- 落点 ----------

    @Test fun deliveryPrefersSystemNotificationAndFallsBackInApp() {
        assertEquals(ReleasePushPolicy.Delivery.System, ReleasePushPolicy.delivery(canNotify = true, appVisible = false))
        assertEquals(ReleasePushPolicy.Delivery.System, ReleasePushPolicy.delivery(canNotify = true, appVisible = true))
        assertEquals(ReleasePushPolicy.Delivery.InAppNow, ReleasePushPolicy.delivery(canNotify = false, appVisible = true))
        assertEquals(ReleasePushPolicy.Delivery.InAppLater, ReleasePushPolicy.delivery(canNotify = false, appVisible = false))
    }

    // ---------- 更新内容 ----------

    @Test fun notesBecomeSectionsOfBullets() {
        val s = ReleaseNotes.parse(
            """
            # v0.6.17
            ## 新功能
            - **新版本提醒**更醒目:横幅弹出
            * 晃儿通知里点[新版本](https://x.y)直接更新
            ## 修复
            1. 修复 `进度条` 卡住
            普通一行
            **Full Changelog**: https://github.com/a/b/compare/x...y
            """.trimIndent(),
        )
        assertEquals(2, s.size)
        assertEquals("新功能", s[0].title)
        assertEquals(listOf("新版本提醒更醒目:横幅弹出", "晃儿通知里点新版本直接更新"), s[0].items)
        assertEquals("修复", s[1].title)
        assertEquals(listOf("修复 进度条 卡住", "普通一行"), s[1].items)
    }

    @Test fun pushNotesWithoutHeadingsAndItemCap() {
        val s = ReleaseNotes.parse("新功能\n- a\n- b", maxItems = 2)
        assertEquals(listOf(ReleaseNotes.Section(null, listOf("新功能", "a"))), s)
        assertTrue(ReleaseNotes.parse("").isEmpty())
    }

    // ---------- 浮层状态 ----------

    private val r617 = ReleaseInfo("0.6.17", "0.6.17", "## 新功能\n- 横幅", "2026-11-15", "https://p", "https://apk")

    @Test fun resolvePrefersCheckedReleaseAndKeepsForce() {
        val offer = ReleaseSheet.Offer("0.6.17", 98, "推送说明", force = true)
        val r = ReleaseSheet.resolve(offer, UpdateState(latest = r617, update = r617, status = CheckStatus.Done), checked = true, current = "0.6.16.1")
        assertEquals("0.6.17", r.version)
        assertEquals("## 新功能\n- 横幅", r.notes)
        assertTrue(r.force)
        assertEquals(ReleaseSheet.Action.Update(r617), r.action)
    }

    @Test fun resolveWhileCheckingShowsPushedVersion() {
        val r = ReleaseSheet.resolve(ReleaseSheet.Offer("0.6.17", notes = "推送说明"), UpdateState(status = CheckStatus.Checking), checked = false, current = "0.6.16.1")
        assertEquals(ReleaseSheet.Action.Checking, r.action)
        assertEquals("推送说明", r.notes)
        assertFalse(r.force)
    }

    @Test fun resolveUpToDateAndUnavailable() {
        assertEquals(ReleaseSheet.Action.UpToDate,
            ReleaseSheet.resolve(ReleaseSheet.Offer("0.6.16.1"), UpdateState(), checked = false, current = "0.6.17").action)
        assertEquals(ReleaseSheet.Action.Unavailable,
            ReleaseSheet.resolve(ReleaseSheet.Offer("0.6.17"), UpdateState(status = CheckStatus.Failed), checked = true, current = "0.6.16.1").action)
        // 强制升级拦着时,哪怕推送没说强更,浮层也不给「稍后」
        assertTrue(ReleaseSheet.resolve(ReleaseSheet.Offer("0.6.17"), UpdateState(), checked = false, current = "0.6.16.1", upgradeRequired = true).force)
    }

    @Test fun forcedOfferIsNotReplacedBySoftOne() {
        ReleaseSheet.open(ReleaseSheet.Offer("0.6.17", force = true))
        ReleaseSheet.open(ReleaseSheet.Offer("0.6.17", source = ReleaseSheet.Source.Inbox))
        assertTrue(ReleaseSheet.offer.value!!.force)
        ReleaseSheet.close()
        assertNull(ReleaseSheet.offer.value)
    }

    // ---------- 晃儿通知 ----------

    @Test fun inboxReleaseEntryOpensSheetInsteadOfPage() {
        val d = BizDestination.ofInbox("APP_RELEASE", "0.6.17")
        assertEquals(BizDestination.AppRelease("0.6.17"), d)
        assertNull(BizDestination.ofInbox("APP_RELEASE", " "))
        val page = BizApiPages.page(d!!)
        assertEquals(BizPage.Release("0.6.17"), page)
        assertEquals(page, BizPage.decode(BizPage.encode(page!!)))
        assertEquals("release|0.6.17", BizPage.encode(page))

        val nav = BizNavigator(listOf(BizPage.Tab(BizTab.Friends)))
        nav.push(BizPage.Inbox)
        nav.push(page)
        assertEquals(listOf(BizPage.Tab(BizTab.Friends), BizPage.Inbox), nav.stack)
        assertEquals(ReleaseSheet.Offer("0.6.17", source = ReleaseSheet.Source.Inbox), ReleaseSheet.offer.value)
    }

    // ---------- 浮层 v2:文案与通知引导(复用安排悬浮通知的说明) ----------

    @Test fun sheetTitleAndSubtitleCopy() {
        assertEquals("发现新版本 0.6.17", tr(R.string.release_sheet_title, "0.6.17"))
        assertEquals("当前 0.6.16.1", tr(R.string.release_sheet_current, "0.6.16.1"))
        assertEquals("安装包 181 MB", tr(R.string.release_sheet_size, "181 MB"))
        assertEquals("立即更新", tr(R.string.release_sheet_update_now))
        assertEquals("稍后", tr(R.string.release_sheet_later))
    }

    @Test fun notifyAskReusesAgendaHeadsUpStepsWithReleaseChannel() {
        // 同一套步骤:没给权限先要权限;频道被调低去频道页;品牌开关读不到不追着问
        assertEquals(HeadsUpStep.RequestPermission, AgendaHeadsUpRule.step(36, false, false, null, brandHasHiddenSwitch = false))
        assertEquals(HeadsUpStep.OpenChannel, AgendaHeadsUpRule.step(36, true, true, NotificationManager.IMPORTANCE_DEFAULT, brandHasHiddenSwitch = false))
        assertNull(AgendaHeadsUpRule.step(36, true, true, NotificationManager.IMPORTANCE_HIGH, brandHasHiddenSwitch = false))
        assertEquals("点「去开启」，打开「新版本提醒」的「在屏幕上弹出」。",
            AgendaHeadsUpCopy.hint(HeadsUpStep.OpenChannel, HeadsUpSwitch.Other, tr(R.string.release_channel)))
        // 安排那边默认仍是「安排提醒」
        assertEquals("点「去开启」，打开「日程提醒」的「在屏幕上弹出」。", AgendaHeadsUpCopy.hint(HeadsUpStep.OpenChannel, HeadsUpSwitch.Other))
    }
}
