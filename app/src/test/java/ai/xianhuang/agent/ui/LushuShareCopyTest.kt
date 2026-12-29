package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.PioneerLevel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import ai.xianhuang.agent.account.PlazaItem
import ai.xianhuang.agent.account.MyShare
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.lushu.ShareEvent
import ai.xianhuang.agent.lushu.ShareState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class LushuShareCopyTest {
    @get:Rule val texts = ChineseTexts()

    /** 0.7.2:不再有返点、贡献值(决定 8;契约 I-5 rebate / percent 恒为 0,老服务端给了也不写)。 */
    @Test fun doneMessagesFollowMatch() {
        fun shared(rebate: Double, match: String?, reason: String?, role: String? = null, percent: Int? = null, auto: Boolean = false) =
            ShareEvent.Shared(rebate, match, reason, auto = auto, role = role, percent = percent, status = "shared")
        assertEquals("已分享，计开路人积分", LushuShareCopy.done(shared(186.0, "new_book", null, role = "pioneer")))
        assertEquals("已分享，计开路人积分", LushuShareCopy.done(shared(0.0, null, null, role = "pioneer")))
        assertEquals("已分享：你为这本路书补充了新路径，计开路人积分", LushuShareCopy.done(shared(40.0, "new_path", null, role = "contributor", percent = 15)))
        assertEquals("已分享：你为这本路书补充了新路径，计开路人积分\n比已有路径少两步",
            LushuShareCopy.done(shared(15.0, "new_path", " 比已有路径少两步 ", role = "contributor", percent = 15)))
        assertEquals("和已有路线相同，已帮它验证一次", LushuShareCopy.done(shared(5.0, "same_path", null)))
        assertEquals("已分享，谢谢你", LushuShareCopy.done(shared(93.0, null, null)))
        assertEquals("已分享，谢谢你", LushuShareCopy.done(shared(0.0, null, " ")))
        assertEquals("已自动发布 · 已分享，计开路人积分", LushuShareCopy.done(shared(10.0, "new_book", null, auto = true)))
        listOf(186.0, 0.0).forEach { r ->
            val t = LushuShareCopy.done(shared(r, "new_book", null))!!
            listOf("返", "点", "贡献").forEach { w -> assertFalse("$w in $t", w in t) }
        }
    }

    @Test fun itemDetailNeverShowsRebate() {
        val noRebate = MyShare("rs_1", 1_762_400_000_000, "查车票", "com.example.rail", "铁路 App", steps = 6, rebate = 0.0, uses = 37)
        assertEquals("铁路 App · 6 步 · 被用 37 次", itemDetailLine(noRebate, "铁路 App"))
        assertEquals("铁路 App · 6 步 · 被用 37 次", itemDetailLine(noRebate.copy(rebate = 186.0), "铁路 App"))
    }

    /** 路书 v3:待分享说存进了「我的路书」;没生成或服务端只存档(generated)什么都不说(0.7.3.4:「已记录」用户看不懂)。 */
    @Test fun donePendingAndLogged() {
        assertEquals("已存进「我的路书」，想分享时去那里点分享", LushuShareCopy.done(ShareEvent.Shared(40.0, "new_book", null, status = "pending")))
        assertEquals("已存进「我的路书」，想分享时去那里点分享", LushuShareCopy.done(ShareEvent.Shared(0.0, null, null, auto = true, status = "pending")))
        assertNull(LushuShareCopy.done(ShareEvent.Shared(30.0, "new_book", null, status = null)))
        val gate = ai.xianhuang.agent.account.PublishGate(false, false, 3, 6, listOf("goal_not_achieved", "too_few_steps"))
        assertNull(LushuShareCopy.done(ShareEvent.Shared(0.0, null, null, gate = gate)))
        // 记在这一轮上的压缩写法来回不丢
        assertEquals(gate, ai.xianhuang.agent.lushu.ShareGateCode.decode(ai.xianhuang.agent.lushu.ShareGateCode.encode(gate)))
        assertNull(ai.xianhuang.agent.lushu.ShareGateCode.decode("bad"))
        // 不认识的码不说
        assertNull(LushuShareCopy.reasons(ai.xianhuang.agent.account.PublishGate(false, true, 7, 6, listOf("future_code"))))
    }

    /** 录制的路书出卡但不计分(契约 §11):分享完那一句不提积分、点数。 */
    @Test fun recordedDoneMentionsNoPoints() {
        val t = LushuShareCopy.done(ai.xianhuang.agent.lushu.ShareEvent.Shared(0.0, "new_book", null, recorded = true))
        assertEquals("已分享录制的路书", t)
    }

    @Test fun rolesInChinese() {
        assertEquals("开路人", LushuShareCopy.role("pioneer"))
        // 服务端老数据的 fixer 不再显示身份
        assertNull(LushuShareCopy.role("fixer"))
        // 老数据的 contributor 是办成的分享,按开路人;不再出现「贡献人」
        assertEquals("开路人", LushuShareCopy.role("contributor"))
        assertNull(LushuShareCopy.role(null))
        assertEquals("开路人", LushuShareCopy.roleOfMatch("new_path"))
        assertEquals("开路人", LushuShareCopy.roleOfMatch("new_book"))
    }

    /** 路书 v3 我的路书只有 待分享 / 已分享;不认识的原样显示。 */
    @Test fun statusesInChinese() {
        assertEquals(listOf("待分享", "已分享", "mystery"), listOf("pending", "shared", "mystery").map(LushuShareCopy::status))
    }

    /** 新字段可选:分享结果、我的路书照样解析。 */
    @Test fun resultAndMineParseLeniently() {
        val json = ai.xianhuang.agent.account.LushuClient.json
        val old = json.decodeFromString<ai.xianhuang.agent.account.MyShare>("""{"id":"rs_1","status":"pending","hold":null,"publish":{}}""")
        assertEquals(true, old.pending); assertNull(old.sharedAt)
        val r = json.decodeFromString<ai.xianhuang.agent.account.ShareResult>("""{"created":true,"shareId":"rs_1","bookId":"rb_1","lifecycle":"shared","updated":false,"status":"candidate","publish":{"missing":[]}}""")
        assertEquals("shared", r.visible); assertEquals(emptyList<String>(), r.publish!!.missing)
    }

    /** 单击、长按、点状态标签都只打开详情,不弹撤回;撤回只在详情里;待分享的在详情里分享,已分享的能去广场。 */
    @Test fun tappingAShareOpensDetailAndWithdrawIsOnLongPressOrDetail() {
        val pending = ai.xianhuang.agent.account.MyShare("rs_1", status = "pending", bookId = "rb_1")
        assertEquals(ShareRowTaps(tapOpensDetail = true, longPressWithdraws = false, detailWithdraws = true, detailOpensPlaza = false, detailShares = true), ShareRowTaps.of(pending))
        assertEquals(ShareRowTaps(tapOpensDetail = true, longPressWithdraws = false, detailWithdraws = true, detailOpensPlaza = true, detailShares = false),
            ShareRowTaps.of(pending.copy(status = "shared")))
        assertEquals(ShareRowTaps(tapOpensDetail = true, longPressWithdraws = false, detailWithdraws = false, detailOpensPlaza = false),
            ShareRowTaps.of(pending.copy(status = "withdrawn")))
    }

    @Test fun pioneerLevelFieldsAreOptional() {
        // 原样展示服务端的 level / points / next(门槛 1,5,12,25,43,65,100),App 不自己推算
        val full = PioneerLevel("LUSHU_PIONEER", "开路人", 2, 7.0, JsonPrimitive(12))
        assertEquals("开路人 L2", LushuShareCopy.levelTitle(full))
        assertEquals("7 / 12 分升到下一级", LushuShareCopy.levelProgress(full))
        assertEquals(7f / 12f, LushuShareCopy.levelFraction(full)!!, 0.001f)
        // 满级 next 为 null:只写分数,没有进度条
        val top = PioneerLevel("LUSHU_PIONEER", "开路人", 7, 103.0, null)
        assertEquals("103 分", LushuShareCopy.levelProgress(top))
        assertNull(LushuShareCopy.levelFraction(top))
        val obj = PioneerLevel(level = 1, points = 3.0, next = Json.parseToJsonElement("""{"level":2,"points":5}"""))
        assertEquals(5.0, obj.nextPoints!!, 0.0)
        assertEquals("开路人 L1", LushuShareCopy.levelTitle(obj))
        val bare = PioneerLevel()
        assertEquals("开路人", LushuShareCopy.levelTitle(bare))
        assertNull(LushuShareCopy.levelProgress(bare))
        assertNull(LushuShareCopy.levelFraction(bare))
        assertEquals("7 分", LushuShareCopy.levelProgress(PioneerLevel(points = 7.0)))
    }

    @Test fun percentAcceptsFractionOrPercent() {
        assertEquals("92%", LushuShareCopy.percent(0.92))
        assertEquals("87%", LushuShareCopy.percent(87.0))
    }

    @Test fun plazaMetaSkipsMissingFields() {
        assertEquals("铁路 · 7 步 · 3 人共建", PlazaCopy.meta(PlazaItem("1", "x", "com.a", "铁路", steps = 7, contributors = 3)) { it })
        assertEquals("com.a", PlazaCopy.meta(PlazaItem("1", "x", "com.a")) { it })
        assertEquals("本机应用名", PlazaCopy.meta(PlazaItem("1", "x", "com.a")) { "本机应用名" })
        // 详情没给 shortestSteps:按路径里最短的写
        assertEquals("铁路 · 4 步", PlazaCopy.meta(PlazaItem("1", "x", "com.a", "铁路", steps = 6,
            pathList = listOf(ai.xianhuang.agent.account.PlazaPath("p2", JsonPrimitive(7)), ai.xianhuang.agent.account.PlazaPath("p1", JsonPrimitive(4))))) { it })
        assertEquals("", PlazaCopy.meta(PlazaItem("1")) { it })
    }
}

class ShareRowViewTest {
    @get:Rule val texts = ChineseTexts()

    private fun ex(state: String? = null, status: ExchangeStatus = ExchangeStatus.Done("好了", null), route: String? = "route-1") =
        Exchange("查车票", emptyList(), status, live = false, runId = "r1",
            share = LushuShareRow.of(Turn("查车票", "好了", "succeeded", runId = "r1", shareRoute = route, shareState = state, shareId = "rs_1", shareRebate = 50.0)))

    @Test fun offerOnlyForDoneTurnsWithARoute() {
        assertEquals(ShareRowView.Offer(), ShareRowView.of(ex()) { true })
        assertNull(ShareRowView.of(ex()) { false })
        assertNull(ShareRowView.of(ex(route = null)) { true })
        assertNull(ShareRowView.of(ex(status = ExchangeStatus.Failed("没成"))) { true })
    }

    @Test fun autoShareOnShowsThisLushusStatusInsteadOfOffer() {
        // 0.6.19.0:这一轮走了自动发布时不问「去分享」,写这本路书的分享状态(待分享 / 已分享)
        assertEquals(ShareRowView.AutoPending, ShareRowView.of(ex(ShareState.AUTO)) { true })
        assertEquals(ShareRowView.Shared(50.0, "rs_1"), ShareRowView.of(ex(ShareState.SHARED)) { true })
        // 本机拒绝过的(已生成,用户不可见):什么都不显示
        val rejected = Exchange("查车票", emptyList(), ExchangeStatus.Done("好了", null), live = false, runId = "r1",
            share = LushuShareRow.of(Turn("查车票", "好了", "succeeded", runId = "r1", shareRoute = "route-1", shareReject = "label_personal")))
        assertNull(ShareRowView.of(rejected) { true })
    }

    /**
     * 0.7.3.9 回归 L1:自动分享开着、没同意 lushu-v5、旧授权又没覆盖的短路书,收尾时没走自动发布(没记成 AUTO),
     * 结果下面以前只有一行点不了的「已开启自动发布路书 · 这本路书：待分享」。照常给「去分享」(ADR 0066),每天问几轮照旧算。
     */
    @Test fun autoShareOnButNotAutoSubmittedStillOffers() {
        assertEquals(ShareRowView.Offer(), ShareRowView.of(ex()) { true })
        assertNull(ShareRowView.of(ex()) { false })
        // 收尾时走了自动发布的照旧只写状态
        assertEquals(ShareRowView.AutoPending, ShareRowView.of(ex(ShareState.AUTO)) { true })
    }

    /**
     * 0.7.3.11:同意过分享的账号(自动发布开着)当天问满了,以前这一轮什么入口都没有,「我的路书」里也找不到。
     * 改成不出问句卡、留一行带「去分享」的状态;没同意过的、点过「不了」的、本机拒绝过的照旧不出。
     */
    @Test fun agreedAccountKeepsAQuietEntryWhenTheAskQuotaIsUsedUp() {
        assertEquals(ShareRowView.Quiet, ShareRowView.of(ex(), agreed = true) { false })
        // 还能问的时候照常问
        assertEquals(ShareRowView.Offer(), ShareRowView.of(ex(), agreed = true) { true })
        // 没同意过分享的账号:问满了照旧不出
        assertNull(ShareRowView.of(ex(), agreed = false) { false })
        // 这一轮处理过的不因为同意过就再冒出来
        assertNull(ShareRowView.of(ex(ShareState.DISMISSED), agreed = true) { false })
        assertEquals(ShareRowView.AutoPending, ShareRowView.of(ex(ShareState.AUTO), agreed = true) { false })
        val rejected = Exchange("查车票", emptyList(), ExchangeStatus.Done("好了", null), live = false, runId = "r1",
            share = LushuShareRow.of(Turn("查车票", "好了", "succeeded", runId = "r1", shareRoute = "route-1", shareReject = "label_personal")))
        assertNull(ShareRowView.of(rejected, agreed = true) { false })
        assertNull(ShareRowView.of(ex(status = ExchangeStatus.Failed("没成")), agreed = true) { false })
    }

    /** 上传了但没生成路书(服务器只存档,没有分享号):这一轮下面什么都不显示(0.7.3.4 以前是一行看不懂的「已记录」)。 */
    @Test fun archivedOnlyUploadShowsNoRow() {
        val archived = Exchange("查红包", emptyList(), ExchangeStatus.Done("好了", null), live = false, runId = "r1",
            share = LushuShareRow.of(Turn("查红包", "好了", "succeeded", runId = "r1", shareRoute = "route-1", shareState = ShareState.SHARED)))
        assertNull(ShareRowView.of(archived) { true })
    }

    @Test fun recordedTurnAlwaysOffersWithoutAmount() {
        // 录制的路书:用户自己要录的,不受每天问几次的限制;不写返点金额
        assertEquals(ShareRowView.Offer(recorded = true), ShareRowView.of(ex(route = "recorded-abc")) { false })
        assertEquals(ShareRowView.Shared(50.0, "rs_1"), ShareRowView.of(ex(ShareState.SHARED, route = "recorded-abc")) { true })
    }

    /** 直达工具一步办成的:没有入口,只说一句不用路书;不占每天问几次的名额。 */
    @Test fun oneStepTurnSaysNoRouteNeeded() {
        var asked = 0
        val t = Turn("明早7点叫我", "好了", "succeeded", runId = "r1", shareOneStep = true)
        val e = Exchange("明早7点叫我", emptyList(), ExchangeStatus.Done("好了", null), live = false, runId = "r1", share = LushuShareRow.of(t))
        assertEquals(ShareRowView.OneStep, ShareRowView.of(e) { asked++; true })
        assertEquals(0, asked)
        assertEquals("这件事晃儿一步就能办，不用路书", ai.xianhuang.agent.i18n.tr(ai.xianhuang.agent.R.string.rb_offer_one_step))
        // 旧记录没有这个字段:什么都不显示
        assertNull(LushuShareRow.of(Turn("明早7点叫我", "好了", "succeeded", runId = "r1")))
    }

    /** 0.6.9 记下的「只能按位置点,不分享」:0.7.0 起不再说不分享;别的分类照旧说一句为什么,带 App 名,不占每天问几次的名额。 */
    @Test fun blockedTurnSaysWhy() {
        var asked = 0
        val t = Turn("领取每日游戏福利", "好了", "succeeded", runId = "r1", shareBlock = "blind_taps", shareBlockApp = "金铲铲之战")
        val e = Exchange("领取每日游戏福利", emptyList(), ExchangeStatus.Done("好了", null), live = false, runId = "r1", share = LushuShareRow.of(t))
        assertNull(ShareRowView.of(e) { asked++; true })
        val w = Turn("任务", "好了", "succeeded", runId = "r1", shareBlock = "wrong_app", shareBlockApp = "金铲铲之战")
        val e2 = Exchange("任务", emptyList(), ExchangeStatus.Done("好了", null), live = false, runId = "r1", share = LushuShareRow.of(w))
        assertEquals(ShareRowView.Blocked(ai.xianhuang.agent.core.lushu.ShareBlock.WrongApp.sentence("金铲铲之战")),
            ShareRowView.of(e2) { asked++; true })
        assertEquals(0, asked)
    }

    @Test fun handledTurnsDoNotAskAgain() {
        var asked = 0
        assertNull(ShareRowView.of(ex(ShareState.DISMISSED)) { asked++; true })
        assertEquals(ShareRowView.Shared(50.0, "rs_1"), ShareRowView.of(ex(ShareState.SHARED)) { asked++; true })
        assertEquals(ShareRowView.Withdrawn, ShareRowView.of(ex(ShareState.WITHDRAWN)) { asked++; true })
        assertEquals(0, asked)
    }

    /** App 名:服务端给的 appName 优先,其次本机查到的应用名,都没有才是包名。 */
    @Test fun appNamePrefersServerThenLocalThenPackage() {
        val installed = mapOf("com.example.rail" to "铁路 App")
        val lookup: (String) -> String = { installed[it] ?: it }
        assertEquals("12306", AppNames.of("12306", "com.example.rail", lookup))
        assertEquals("铁路 App", AppNames.of(null, "com.example.rail", lookup))
        assertEquals("铁路 App", AppNames.of(" ", "com.example.rail", lookup))
        assertEquals("com.example.video", AppNames.of(null, "com.example.video", lookup))
        assertEquals("com.example.video", AppNames.of(null, "com.example.video") { error("PackageManager down") })
        assertEquals("com.example.video", AppNames.of(null, "com.example.video") { "" })
        assertNull(AppNames.of(null, " ", lookup))
        // 真机:服务器没有名字时把包名填进 appName,不能当名字用
        assertEquals("铁路 App", AppNames.of("com.example.rail", "com.example.rail", lookup))
        assertEquals("铁路 App", AppNames.of("com.example.rail", null, lookup))
        assertEquals("打开 App 铁路 App", AppNames.replacePackages("打开 App com.example.rail", lookup))
        assertEquals("点击『v1.2』", AppNames.replacePackages("点击『v1.2』", lookup))
    }

    /** 路书筛选菜单不出现包名:手机上查不到、内置知识也没有的只剩包名,不进菜单;内置知识里有的用登记名;同名合并。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun filterOptionsNeverShowPackageNames() {
        val lookup: (String) -> String = { if (it == "com.example.rail") "铁路 App" else it }
        val opts = AppNames.filterOptions(listOf(
            "com.example.rail" to null,
            "com.example.unknown" to null,
            "com.example.unknown2" to "com.example.unknown2",
            "com.autonavi.minimap" to null,
            "com.example.rail.lite" to "铁路 App",
        ), lookup)
        assertEquals(listOf("com.example.rail" to "铁路 App", "com.autonavi.minimap" to "高德地图").sortedBy { it.second }, opts)
        assertNull(AppNames.filterName(null, "com.example.unknown", lookup))
    }
}
