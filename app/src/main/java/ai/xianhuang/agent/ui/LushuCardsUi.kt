package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.components.shapeClickable
import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.cardui.CardAsk
import ai.xianhuang.agent.account.cardui.CardReportReason
import ai.xianhuang.agent.account.cardui.CardSort
import ai.xianhuang.agent.account.cardui.CardStep
import ai.xianhuang.agent.account.PioneerLevel
import ai.xianhuang.agent.account.cardui.LushuCard
import ai.xianhuang.agent.account.cardui.SceneList
import ai.xianhuang.agent.core.biz.LevelLabel
import ai.xianhuang.agent.lushu.CardPlazaUi
import ai.xianhuang.agent.lushu.Load
import ai.xianhuang.agent.lushu.MyCardsUi
import ai.xianhuang.agent.lushu.MyCardsViewModel
import ai.xianhuang.agent.ui.biz.MedalArt
import ai.xianhuang.agent.ui.biz.MembershipLook
import ai.xianhuang.agent.ui.biz.TrackInfo
import ai.xianhuang.agent.ui.components.AlertDialog
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.EmptyNote
import ai.xianhuang.agent.ui.components.FilterMenu
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.HuangerCard
import ai.xianhuang.agent.ui.components.SelectChip
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/*
 * 路书卡片(0.7.2,方案 §6、线框 ①②③⑤⑥⑦):广场卡片流、详情(含举报)、对话里的卡片气泡、失败卡上的「分享这次卡住的情况」、
 * 我的路书(我分享的 / 我用过的)、分享预览卡。付款只出现 money 标签和一句「花钱的步骤按安全中心设置执行」,不放开关(决定 13)。
 */

/** 卡片上的纯文字规则(单测覆盖)。 */
object LushuCardCopy {
    /** App 图标链里每个 App 的单字(「携 → 饿 → 滴」)。 */
    fun glyph(name: String): String = name.trim().firstOrNull()?.toString() ?: "?"

    /** 场景名:清单里有按清单,没有原样(老清单、离线)。 */
    fun sceneName(code: String, scenes: SceneList?): String = scenes?.nameOf(code) ?: SCENE_FALLBACK[code] ?: code

    /**
     * 场景条上「全部」之后的场景:服务端清单里的全部场景(0 张卡的也列),顺序照清单。
     * 清单没取到(没登录、网络失败)或是空的时为 null,场景条整条不显示,不拿写死的场景顶上。
     */
    fun sceneChips(scenes: SceneList?): List<ai.xianhuang.agent.account.cardui.SceneItem>? =
        scenes?.scenes?.filter { it.code.isNotBlank() }?.takeIf { it.isNotEmpty() }

    /** 详情成功率(百分比整数);服务端没给(用的人 < 5)为 null。 */
    fun okPercent(c: LushuCard): Int? = c.stats.okRate?.let { (it * 100).toInt().coerceIn(0, 100) }

    /**
     * 作者那一行。0.7.2.12 起路书只有开路人:办成的写「开路人 小*满」,老的没办成的卡只写昵称。
     * 官方卡(人设号跑出来的)用服务端下发的人设昵称,同样套「开路人 %s」;昵称为空才写 [officialName]「闲晃官方」。
     * 发布人昵称一律打码([maskNick]),人设号也一样。0.7.3.4 起不再写等级(人设号没有等级,两种卡统一不写)。
     */
    fun authorLine(c: LushuCard, officialName: String, pioneer: (String) -> String): String {
        val nick = maskNick(c.author?.nick)
        if (c.official) {
            val persona = maskNick(personaNick(c)) ?: return officialName
            return if (c.achieved) pioneer(persona) else persona
        }
        val who = nick ?: return ""
        return if (c.achieved) pioneer(who) else who
    }

    /** 后端给真官方号(没有人设昵称)的固定署名,见后端 lushu-cards.service.ts 的 OFFICIAL_NICK。 */
    const val SERVER_OFFICIAL_NICK = "闲晃官方"

    /** 后端给撤回 / 注销 / 关了「发布时显示我的昵称」的人的署名,见后端 lushu-cards.service.ts 的 ANONYMOUS。 */
    const val SERVER_ANONYMOUS_NICK = "匿名晃友"

    /**
     * 路书页上发布人(作者、开路人、共建者、走出路径的人)的昵称打码(0.7.3.4):
     * 一两个字只露首字(「小满」→「小*」);三个字露头尾(「张小三」→「张*三」);四个字及以上露头尾、中间两个星(「小满下班去哪吃」→「小**吃」)。
     * 已经带星号的(后端打过码的「测**」)原样;「闲晃官方」「匿名晃友」是固定署名不是个人昵称,原样;空为 null。
     * 按码点取字,表情不会被切成半个。
     */
    fun maskNick(nick: String?): String? {
        val t = nick?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (t == SERVER_OFFICIAL_NICK || t == SERVER_ANONYMOUS_NICK || '*' in t) return t
        val n = t.codePointCount(0, t.length)
        val head = t.substring(0, t.offsetByCodePoints(0, 1))
        if (n <= 2) return "$head*"
        val tail = t.substring(t.offsetByCodePoints(0, n - 1))
        return head + (if (n == 3) "*" else "**") + tail
    }

    /**
     * 人设号(lushu.officialAccounts 里有昵称的 xh_official_* 号)的昵称:author.official 为真、昵称不空、又不是后端兜底的「闲晃官方」。
     * 真官方号(昵称空或就是「闲晃官方」)、普通用户为 null。
     */
    fun personaNick(c: LushuCard): String? {
        if (!c.official) return null
        return c.author?.nick?.trim()?.takeIf { it.isNotEmpty() && it != SERVER_OFFICIAL_NICK }
    }

    /** 卡上打不打「官方」标签:只有真闲晃官方打;人设号跑出来的路书不打(广场卡、详情都一样)。 */
    fun officialTag(c: LushuCard): Boolean = c.official && personaNick(c) == null

    /** 「用第 1、2 步的结果」里的步号。 */
    fun usesText(s: CardStep): String? = s.usesSteps.takeIf { it.isNotEmpty() }?.joinToString("、")

    /**
     * 卡片上别人写的字(标题、每步要办成什么、要问你的项)给用户看的写法:数据里的遮盖符 ▢ 和槽 {n} 一律显示成「___」
     * (和分享预览、旧路书列表同一个约定,见 [ai.xianhuang.agent.lushu.LushuShareFlow.slotted]):▢ 不在多数系统字体里,
     * 真机上画成一个孤零零的方块,像缺字(0.7.3.4 荣耀、小米回归)。只管显示;卡片数据、交给晃儿的目标、上传的内容都不动。
     */
    fun shown(s: String): String = ai.xianhuang.agent.lushu.LushuShareFlow.slotted(s)

    /** 问用户的(source=ask)和先从手机取的(source=context)分开;给人看的,遮盖符按 [shown] 写。 */
    fun asked(asks: List<CardAsk>) = asks.filter { it.source != "context" }.map { shown(it.label) }
    fun fromPhone(asks: List<CardAsk>) = asks.filter { it.source == "context" }.map { shown(it.label) }

    /** 第一版场景清单(契约 §4.1)的兜底名字,服务端清单没取到时用。 */
    val SCENE_FALLBACK = mapOf(
        "commute" to "通勤", "ride_hailing" to "打车", "train" to "火车高铁", "flight" to "机票航班", "business_trip" to "出差",
        "hotel" to "酒店民宿", "navigation" to "导航路况", "food_delivery" to "外卖", "group_buy" to "团购到店", "grocery" to "买菜生鲜",
        "price_compare" to "比价", "online_shopping" to "网购下单", "express" to "快递物流", "period" to "生理期", "fitness" to "运动健身",
        "sleep" to "睡眠", "medical" to "用药就医", "weather" to "天气", "bills" to "账单缴费", "news" to "资讯热点",
        "entertainment" to "影音娱乐", "phone_settings" to "手机设置", "other" to "其他",
    )

    /**
     * 路书页顶部两枚勋章卡(0.7.2,契约 I-3):两条线都读会员成长线([TrackInfo],或 me/cards 的 lines),按新门槛算进度;
     * 不再用 `/me/lushu` 的 pioneerLevel、也不再按 role=contributor 数条数。[count] 是分享办成 / 卡住的次数。
     */
    fun lineMedal(code: String, name: String, track: TrackInfo?, line: PioneerLevel?, countText: String): LushuMedal {
        val level = track?.level ?: line?.level ?: 0
        val points = track?.points ?: line?.points?.toInt() ?: 0
        val next = track?.let { MembershipLook.threshold(it, it.level + 1) } ?: line?.nextPoints?.toInt()
        val gap = when {
            next != null -> "距 ${LevelLabel.of(level + 1)} 还差 ${(next - points).coerceAtLeast(0)} 分"
            level >= 1 -> "已达到最高等级"
            else -> null
        }
        val fraction = track?.let { t -> MembershipLook.stepProgress(t)?.let { (d, n) -> d.toFloat() / n } }
            ?: next?.let { n -> (points.toFloat() / n).coerceIn(0f, 1f) } ?: if (level >= 1) 1f else 0f
        val title = if (level <= 0) "$name · 未解锁" else "$name ${LevelLabel.of(level)}"
        return LushuMedal(code, title, countText, null, gap, fraction, MedalArt.artLevel(level), level >= 1)
    }
}

/** 一枚标签(官方 / 场景 / 卡在第 N 步)。 */
@Composable
private fun CardTag(text: String, strong: Boolean = false, grey: Boolean = false) {
    val c = HuangerTheme.colors
    Text(text, Modifier.background(if (strong) c.accentSoft else c.fill, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
        style = HuangerType.Hint, color = if (strong) c.accent else if (grey) c.ink3 else c.ink2, maxLines = 1)
}

/** App 图标链:手机上装了的用这个 App 的图标,没装的退回首字圆点「携 → 饿 → 滴」。 */
@Composable
internal fun AppChain(card: LushuCard, modifier: Modifier = Modifier) {
    val c = HuangerTheme.colors
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        card.apps.forEachIndexed { i, a ->
            if (i > 0) Text(" → ", style = HuangerType.Hint, color = c.ink3)
            AppLogo(a.packageName, a.name)
        }
        if (card.trigger.label.isNotBlank()) Text("  ⏱ ${card.trigger.label}", style = HuangerType.Hint, color = c.ink3, maxLines = 1)
    }
}

/**
 * 一个 App 的图标(22dp 圆角);没装、取不到图标时是首字圆点。图标在后台线程取,取过的记在 [AppIcons] 里。
 * 广场的卡是按位置排的,换筛选后同一个位置会换成别的 App:按包名分开记,不然会留着上一个 App 的图标。
 */
@Composable
internal fun AppLogo(pkg: String, name: String) = androidx.compose.runtime.key(pkg) {
    val c = HuangerTheme.colors
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val icon by androidx.compose.runtime.produceState(AppIcons.cached(pkg), pkg) {
        if (value == null && pkg.isNotBlank()) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AppIcons.load(ctx, pkg) }
    }
    val shape = RoundedCornerShape(6.dp)
    val bmp = icon
    if (bmp != null) {
        androidx.compose.foundation.Image(bmp, name, Modifier.size(22.dp).then(Modifier.clip(shape)).testTag("rbc-app-logo"))
    } else {
        Box(Modifier.size(22.dp).background(c.fill, CircleShape), contentAlignment = Alignment.Center) {
            Text(LushuCardCopy.glyph(name), style = HuangerType.Hint, color = c.ink2)
        }
    }
}

/** 广场里的一张卡(线框 ①,广场只列办成的):标签、一句话玩法、App 链 + 触发、结果 · 用过 · 花钱标记、署名 + 主按钮。 */
@Composable
internal fun LushuCardItem(card: LushuCard, scenes: SceneList?, onOpen: () -> Unit, onUse: (() -> Unit)?, modifier: Modifier = Modifier) {
    val c = HuangerTheme.colors
    HuangerCard(modifier.padding(bottom = 10.dp).testTag("rbc-card-${card.shareId}")) {
        Column(Modifier.clickable(onClick = onOpen).padding(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (LushuCardCopy.officialTag(card)) CardTag(stringResource(R.string.rbc_tag_official), strong = true)
                CardTag(LushuCardCopy.sceneName(card.scene, scenes))
            }
            Text(LushuCardCopy.shown(card.title), Modifier.padding(top = 8.dp).testTag("rbc-card-title"), style = HuangerType.BodyStrong, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            AppChain(card, Modifier.padding(top = 6.dp))
            if (card.achieved) Row(Modifier.padding(top = 6.dp)) {
                Text("✓ " + stringResource(R.string.rbc_achieved) + " · " + stringResource(R.string.rbc_used_by, card.stats.uses), style = HuangerType.Hint, color = c.ink2)
                if (card.hasMoney) Text(" · " + stringResource(R.string.rbc_money), Modifier.testTag("rbc-money"), style = HuangerType.Hint, color = c.accent)
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(authorText(card), Modifier.weight(1f), style = HuangerType.Hint, color = c.ink3, maxLines = 1)
                if (onUse != null && card.usable) HuangerButton(stringResource(R.string.rbc_use), onUse, Modifier.testTag("rbc-use"), size = ButtonSize.Small)
            }
            if (card.similar > 0) Text(stringResource(R.string.rbc_similar, card.similar), Modifier.padding(top = 6.dp), style = HuangerType.Hint, color = c.ink3)
        }
    }
}

@Composable
private fun authorText(card: LushuCard): String {
    val pioneer = stringResource(R.string.rbc_author_pioneer)
    return LushuCardCopy.authorLine(card, stringResource(R.string.rbc_official_name)) { pioneer.format(it) }
}

/**
 * 场景条(横滑胶囊,广场和我的路书共用):第一项「全部」,后面是服务端清单里的全部场景(见 [LushuCardCopy.sceneChips])。
 * 清单没取到时整条不画。[tag] 是测试标签前缀:广场 `rbc-scene`,我的路书 `rbc-mine-scene`。
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun SceneBar(scenes: SceneList?, selected: String?, onScene: (String?) -> Unit, tag: String, modifier: Modifier = Modifier) {
    val chips = LushuCardCopy.sceneChips(scenes) ?: return
    // 切回页签时场景条重新画:把选中的那枚滚进可见区,不让它藏在右边
    val shown = remember { BringIntoViewRequester() }
    LaunchedEffect(selected, chips.size) { if (selected != null) runCatching { shown.bringIntoView() } }
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("${tag}s"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SelectChip(stringResource(R.string.rbc_scene_all), selected == null, { onScene(null) }, Modifier.testTag("$tag-all"))
        chips.forEach { s ->
            val m = Modifier.testTag("$tag-${s.code}")
            SelectChip(s.name, selected == s.code, { onScene(s.code) }, if (selected == s.code) m.bringIntoViewRequester(shown) else m)
        }
    }
    Spacer(Modifier.height(8.dp))
}

/** 广场筛选:场景分类条(横滑)、App 下拉、排序。广场只看办成的(0.7.2.12 起不再有结果筛选);没有品牌筛选(决定 5)。 */
@Composable
internal fun CardFilters(ui: CardPlazaUi, onScene: (String?) -> Unit, onApp: (String?) -> Unit, onSort: (CardSort) -> Unit) {
    SceneBar(ui.scenes, ui.query.scene, onScene, "rbc-scene")
    Row(Modifier.fillMaxWidth().testTag("rbc-filters"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val all = stringResource(R.string.rbc_app_all)
        FilterMenu(all, listOf<Pair<String?, String>>(null to all) + ui.apps.map { (k, v) -> k to v }, ui.query.apps.firstOrNull(), onApp, Modifier.weight(1f).testTag("rbc-filter-app"))
        val sorts = listOf(CardSort.Hot to stringResource(R.string.rb_plaza_hot), CardSort.New to stringResource(R.string.rb_plaza_new), CardSort.Likes to stringResource(R.string.rb_plaza_likes))
        FilterMenu(sorts.first().second, sorts.map { (k, v) -> k as CardSort? to v }, ui.query.sort, { onSort(it ?: CardSort.Hot) }, Modifier.weight(1f).testTag("rbc-filter-sort"))
    }
}

/** 卡片流 + 空状态 / 出错 / 加载更多。 */
@Composable
internal fun CardList(ui: CardPlazaUi, onOpen: (LushuCard) -> Unit, onUse: (LushuCard) -> Unit, onMore: () -> Unit, onRetry: () -> Unit) {
    when (val s = ui.items) {
        Load.Loading -> MineSkeleton()
        is Load.Error -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            EmptyNote(if (s.signedOut) stringResource(R.string.rb_plaza_login) else stringResource(R.string.rbc_offline))
            if (!s.signedOut) HuangerButton(stringResource(R.string.retry), onRetry, kind = ButtonKind.Secondary, size = ButtonSize.Small)
        }
        is Load.Ready -> {
            // 选了一个场景、这类一张卡也没有:「还没有这类路书」;别的筛选落空照旧
            if (ui.sceneEmpty) EmptyNote(stringResource(R.string.rbc_scene_empty), Modifier.testTag("rbc-scene-empty"))
            else if (s.data.isEmpty()) {
                EmptyNote(stringResource(R.string.rbc_filter_empty) + "\n" + stringResource(R.string.rbc_filter_empty_note), Modifier.testTag("rbc-empty"))
            }
            s.data.forEach { card -> LushuCardItem(card, ui.scenes, { onOpen(card) }, { onUse(card) }) }
            ui.next?.let { AutoLoadMore(it, ui.loadingMore, onMore) }
        }
    }
}

/**
 * 详情(线框 ②):标签、标题、触发、用过与办成率、步骤链(每步 App、要办成什么、用到前一步的什么)、晃儿可能问你的、
 * 一句「花钱的步骤按安全中心设置执行」(有花钱步骤时)、适用版本、开路人、举报、底部「用这个」(卡住的不给)。
 */
@Composable
internal fun LushuCardDetail(card: LushuCard, scenes: SceneList?, onUse: (() -> Unit)?, onLike: () -> Unit, onReport: (CardReportReason) -> Unit) {
    val c = HuangerTheme.colors
    var reporting by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag("rbc-detail")) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (LushuCardCopy.officialTag(card)) CardTag(stringResource(R.string.rbc_tag_official), strong = true)
            CardTag(LushuCardCopy.sceneName(card.scene, scenes))
            card.scenes2.forEach { CardTag(LushuCardCopy.sceneName(it, scenes)) }
        }
        Text(LushuCardCopy.shown(card.title), Modifier.padding(top = 10.dp).testTag("rbc-detail-title"), style = HuangerType.Title, color = c.ink)
        if (card.trigger.label.isNotBlank()) Text("⏱ " + card.trigger.label, Modifier.padding(top = 4.dp), style = HuangerType.Hint, color = c.ink2)
        if (card.achieved) Text(LushuCardCopy.okPercent(card)?.let { stringResource(R.string.rbc_detail_stats, card.stats.uses, it) }
            ?: stringResource(R.string.rbc_used_by, card.stats.uses), Modifier.padding(top = 4.dp), style = HuangerType.Hint, color = c.ink3)
        when {
            card.removed -> Text(stringResource(R.string.rbc_removed), Modifier.padding(top = 8.dp).testTag("rbc-removed"), style = HuangerType.Hint, color = c.warn)
            card.withdrawn -> Text(stringResource(R.string.rbc_withdrawn), Modifier.padding(top = 8.dp), style = HuangerType.Hint, color = c.ink3)
        }
        GroupLabel(stringResource(R.string.rbc_detail_steps), Modifier.padding(top = 12.dp))
        HuangerCard {
            card.steps.forEach { s ->
                Row(Modifier.fillMaxWidth().padding(14.dp).testTag("rbc-step-${s.n}")) {
                    // 序号弱化成小号次要色;App 名加粗当主角,后面的说明照正文
                    Text("${s.n}", Modifier.width(18.dp).padding(top = 3.dp).testTag("rbc-step-no-${s.n}"), style = HuangerType.Hint, color = c.ink3)
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val line = androidx.compose.ui.text.buildAnnotatedString {
                                val app = s.app.name.trim()
                                if (app.isNotEmpty()) {
                                    pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, color = c.ink))
                                    append(app); pop()
                                    append(" · ")
                                }
                                append(LushuCardCopy.shown(s.goal))
                            }
                            Text(line, Modifier.weight(1f), style = HuangerType.Body, color = c.ink2)
                            if (s.money == "pay_entry") CardTag(stringResource(R.string.rbc_money), strong = true)
                        }
                        LushuCardCopy.usesText(s)?.let { Text(stringResource(R.string.rbc_detail_uses_step, it), style = HuangerType.Hint, color = c.ink3) }
                        if (s.result == "failed") Text(stringResource(R.string.rbc_detail_failed_step), style = HuangerType.Hint, color = c.warn)
                    }
                }
            }
        }
        if (card.asks.isNotEmpty()) {
            GroupLabel(stringResource(R.string.rbc_detail_asks), Modifier.padding(top = 12.dp))
            HuangerCard {
                Column(Modifier.padding(14.dp)) {
                    LushuCardCopy.asked(card.asks).takeIf { it.isNotEmpty() }?.let { Text(it.joinToString(" · "), style = HuangerType.Body, color = c.ink) }
                    LushuCardCopy.fromPhone(card.asks).takeIf { it.isNotEmpty() }?.let {
                        Text(stringResource(R.string.rbc_detail_context, it.joinToString("、")), style = HuangerType.Hint, color = c.ink3)
                    }
                }
            }
        }
        // 决定 13:只此一句,不放付款保护开关、不跳设置
        if (card.hasMoney) Text(stringResource(R.string.rbc_detail_money_note), Modifier.padding(top = 10.dp).testTag("rbc-money-note"), style = HuangerType.Hint, color = c.ink3)
        val versions = listOfNotNull(card.minEngine?.let { stringResource(R.string.rbc_detail_versions, it) }) +
            card.versions?.apps.orEmpty().mapNotNull { (pkg, v) -> card.steps.firstOrNull { it.app.packageName == pkg }?.app?.name?.let { "$it $v" } }
        if (versions.isNotEmpty()) Text(versions.joinToString(" · "), Modifier.padding(top = 6.dp), style = HuangerType.Hint, color = c.ink3)
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(authorText(card), Modifier.weight(1f), style = HuangerType.Hint, color = c.ink2)
            TextButton(onLike) { Text(stringResource(if (card.likedByMe) R.string.rb_detail_unlike else R.string.rb_detail_like) + " ${card.stats.likes}") }
            TextButton({ reporting = true }, Modifier.testTag("rbc-report")) { Text(stringResource(R.string.rbc_report), color = c.ink3) }
        }
        if (onUse != null && card.usable) HuangerButton(stringResource(R.string.rbc_use), onUse, Modifier.fillMaxWidth().padding(top = 8.dp).testTag("rbc-detail-use"))
    }
    if (reporting) ReportDialog({ reporting = false }) { reporting = false; onReport(it) }
}

@Composable
private fun ReportDialog(onDismiss: () -> Unit, onPick: (CardReportReason) -> Unit) {
    val labels = mapOf(
        CardReportReason.Spam to R.string.rbc_report_spam, CardReportReason.Porn to R.string.rbc_report_porn, CardReportReason.Abuse to R.string.rbc_report_abuse,
        CardReportReason.Fraud to R.string.rbc_report_fraud, CardReportReason.Illegal to R.string.rbc_report_illegal, CardReportReason.Other to R.string.rbc_report_other,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rbc_report_title)) },
        text = {
            Column(Modifier.testTag("rbc-report-reasons")) {
                labels.forEach { (r, id) -> TextButton({ onPick(r) }, Modifier.fillMaxWidth().testTag("rbc-report-${r.wire}")) { Text(stringResource(id)) } }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * 对话里的路书卡片气泡(线框 ③,用户这一侧):「路书 · 别人分享的玩法」、标题、App 链 + 触发。
 * 卡片下架时整张置灰并写「这张路书已下架」(决定 11·12)。消息类型和发送在 app-core 线程,这里只画。
 */
@Composable
fun LushuCardBubble(card: LushuCard, modifier: Modifier = Modifier, onOpen: (() -> Unit)? = null) {
    val c = HuangerTheme.colors
    val shape = RoundedCornerShape(16.dp)
    val base = modifier.testTag("rbc-bubble").background(c.accentSoft, shape)
    Column((if (onOpen != null) base.shapeClickable(shape, onClick = onOpen) else base).padding(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            CardTag(LushuCopy.TITLE, strong = true)
            Text(stringResource(R.string.rbc_bubble_label), style = HuangerType.Hint, color = c.ink3)
        }
        Text(LushuCardCopy.shown(card.title), Modifier.padding(top = 6.dp).testTag("rbc-bubble-title"), style = HuangerType.BodyStrong, color = if (card.removed) c.ink3 else c.ink)
        AppChain(card, Modifier.padding(top = 4.dp))
        if (card.removed) Text(stringResource(R.string.rbc_removed), Modifier.padding(top = 4.dp), style = HuangerType.Hint, color = c.warn)
    }
}

/** 我的路书一组筛完是空时,标题下的一行小字。 */
@Composable
internal fun GroupEmpty(text: String, tag: String) =
    Text(text, Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag(tag), style = HuangerType.Hint, color = HuangerTheme.colors.ink3)

/**
 * 我的路书(线框 ⑥):顶上和广场同一条场景条,按卡片自己的场景本机筛;
 * 我分享的(已发布 / 待分享 / 复核中,办成 / 卡住标),我用过的(再用一次;下架的不给)。
 * 选了场景:两组都空只画一句「你还没有这类路书」;只有一组空,在那组标题下画小字。
 */
@Composable
internal fun MyCardsSection(
    ui: MyCardsUi, scenes: SceneList?, onOpen: (LushuCard) -> Unit, onShare: (LushuCard) -> Unit, onUse: (LushuCard) -> Unit,
    onGoPlaza: () -> Unit, onSignIn: () -> Unit, onScene: (String?) -> Unit = {},
) {
    val c = HuangerTheme.colors
    val scene = ui.scene
    if ((ui.shared as? Load.Error)?.signedOut != true) SceneBar(scenes, scene, onScene, "rbc-mine-scene")
    val view = MyCardsViewModel.sceneView(ui)
    // 选了场景、两组都空:整页一句,不画两组标题
    if (view.allEmpty) { EmptyNote(stringResource(R.string.rbc_mine_scene_empty), Modifier.testTag("rbc-mine-scene-empty")); return }
    when (val s = ui.shared) {
        Load.Loading -> MineSkeleton()
        is Load.Error -> if (s.signedOut) SignInPrompt(stringResource(R.string.rb_not_signed_in), onSignIn)
            else EmptyNote(stringResource(R.string.rbc_offline))
        is Load.Ready -> {
            val items = view.shared ?: s.data.items
            GroupLabel(stringResource(R.string.rbc_mine_shared, if (scene != null) items.size else s.data.summary.total.takeIf { it > 0 } ?: s.data.items.size))
            if (scene != null && items.isEmpty()) GroupEmpty(stringResource(R.string.rbc_mine_scene_shared_empty), "rbc-mine-scene-shared-empty")
            else if (items.isEmpty()) Column(Modifier.fillMaxWidth().testTag("rbc-mine-empty"), horizontalAlignment = Alignment.CenterHorizontally) {
                EmptyNote(stringResource(R.string.rbc_mine_empty) + "\n" + stringResource(R.string.rbc_mine_empty_note))
                HuangerButton(stringResource(R.string.rbc_go_plaza), onGoPlaza, kind = ButtonKind.Secondary, size = ButtonSize.Small)
            }
            items.forEach { card ->
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp).testTag("rbc-mine-${card.shareId}"), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable { onOpen(card) }.padding(vertical = 8.dp)) {
                        Text(LushuCardCopy.shown(card.title), style = HuangerType.BodyStrong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val state = when {
                            MyCardsViewModel.suspended(card) -> stringResource(R.string.rbc_status_review)
                            MyCardsViewModel.pending(card) -> stringResource(R.string.rbc_status_pending)
                            card.achieved -> stringResource(R.string.rbc_status_published) + " · " + stringResource(R.string.rbc_used_by, card.stats.uses)
                            else -> stringResource(R.string.rbc_status_published) + " · " + stringResource(R.string.rbc_tag_stuck, card.stuckStep ?: 0, card.stuckAppName.orEmpty())
                        }
                        Text(state, style = HuangerType.Hint, color = c.ink3, maxLines = 1)
                    }
                    if (MyCardsViewModel.pending(card)) HuangerButton(stringResource(R.string.rb_mine_detail_share), { onShare(card) }, Modifier.testTag("rbc-mine-share"), size = ButtonSize.Small)
                    else CardTag(stringResource(if (card.achieved) R.string.rbc_achieved else R.string.rbc_stuck), strong = card.achieved, grey = !card.achieved)
                }
            }
        }
    }
    when (val u = ui.used) {
        is Load.Ready -> {
            val used = view.used ?: u.data
            GroupLabel(stringResource(R.string.rbc_mine_used, used.size), Modifier.padding(top = 12.dp))
            if (used.isEmpty() && scene != null) GroupEmpty(stringResource(R.string.rbc_mine_scene_used_empty), "rbc-mine-scene-used-empty")
            else if (used.isEmpty()) EmptyNote(stringResource(R.string.rbc_used_empty))
            used.forEach { card ->
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp).testTag("rbc-used-${card.shareId}"), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable { onOpen(card) }.padding(vertical = 8.dp)) {
                        Text(LushuCardCopy.shown(card.title), style = HuangerType.BodyStrong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (card.removed) stringResource(R.string.rbc_removed) else listOfNotNull(card.lastUsedAt?.let { shareDay(it) },
                            stringResource(R.string.rbc_achieved).takeIf { MyCardsViewModel.usedOk(card) }).joinToString(" · "), style = HuangerType.Hint, color = c.ink3)
                    }
                    if (!card.removed) HuangerButton(stringResource(R.string.rbc_use_again), { onUse(card) }, Modifier.testTag("rbc-use-again"), kind = ButtonKind.Secondary, size = ButtonSize.Small)
                }
            }
        }
        else -> Unit
    }
}
