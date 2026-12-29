package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.ui.components.pressRipple
import ai.xianhuang.agent.ui.components.pressTarget
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.ui.theme.HuangerIcons

/*
 * 情报站的页面(会员中心在 MembershipScreens.kt)。数据只经 [BizPages](LocalBizPages),状态在 MemberTipStates.kt。
 * 规则(字数、图片数、推荐理由)全部取自后端,页面不写死。
 */

// ---------- 情报站 ----------

@Composable
fun TipsScreen(onBack: () -> Unit, open: (BizPage) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember { TipsState(pages, scope) }
    val kind by st.kind.collectAsState()
    val pager by st.list.collectAsState()
    val s by pager.state.collectAsState()
    val list = rememberLazyListState()
    PagerEffects(pager, list)
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar("情报站", onBack)
            LazyColumn(Modifier.fillMaxSize().navigationBarsPadding().testTag("tips"), list,
                contentPadding = PaddingValues(XhSpace.Page), verticalArrangement = Arrangement.spacedBy(XhSpace.Md)) {
                item { Text("把你知道的好地方告诉大家，被采纳就给对应的成长线加分", style = XhType.Caption) }
                items(TipKind.entries) { k -> KindCard(k) { open(BizPage.TipCompose(k)) } }
                item { Text("我的投稿", style = XhType.Title, modifier = Modifier.padding(top = XhSpace.Sm)) }
                item {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        XhChip("全部", kind == null, { st.select(null) })
                        TipKind.entries.forEach { k -> XhChip(k.label, kind == k, { st.select(k) }) }
                    }
                }
                when {
                    s.initialLoading -> item { CenterState { Spinner(28.dp) } }
                    s.initialError -> item { ErrorState(s.error!!, pager::retry) }
                    s.empty -> item { EmptyState("还没有投稿，从上面挑一种开始吧") }
                    else -> items(s.items, key = { it.id }) { t -> TipRow(t) { open(BizPage.Tip(t.id)) } }
                }
                item { PagerFooter(s, pager::retry) }
            }
        }
    }
}

@Composable
private fun KindCard(k: TipKind, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(XhRadius.Md)).background(XhColors.Surface)
            .border(0.6.dp, XhColors.Line, RoundedCornerShape(XhRadius.Md))
            .clickable(role = Role.Button, onClickLabel = k.slogan, onClick = onClick).padding(XhSpace.Lg),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Md),
    ) {
        Box(Modifier.size(40.dp).background(XhColors.AccentSoft, CircleShape), contentAlignment = Alignment.Center) {
            Icon(kindIcon(k), null, Modifier.size(20.dp), tint = XhColors.Brand)
        }
        Column(Modifier.weight(1f)) {
            Text(k.label, style = XhType.Body.copy(fontWeight = FontWeight.SemiBold))
            Text(k.slogan, style = XhType.Hint)
        }
        Text("去投稿", style = XhType.Caption.copy(color = XhColors.Brand, fontWeight = FontWeight.SemiBold))
    }
}

private fun kindIcon(k: TipKind) = when (k) {
    TipKind.Dining -> HuangerIcons.Heart
    TipKind.Fun -> HuangerIcons.Spark
    TipKind.Photo -> HuangerIcons.PhotoCamera
}

@Composable
private fun TipRow(t: TipItem, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(XhRadius.Md)).background(XhColors.Surface).clickable(role = Role.Button, onClick = onClick).padding(XhSpace.Md),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Md),
    ) {
        NetImage(t.images.firstOrNull()?.url, Modifier.size(56.dp), RoundedCornerShape(XhRadius.Sm), cacheKey = t.images.firstOrNull()?.mediaId?.let { "tip:$it" })
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(t.name ?: t.body, style = XhType.Body.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(t.kind?.label, BizCopy.day(t.createdAt)).joinToString(" · "), style = XhType.Hint)
        }
        StatusTag(t.status)
    }
}

@Composable
private fun StatusTag(status: String) {
    val good = status == "ADOPTED"
    val bad = status == "REJECTED" || status == "DUPLICATE"
    XhTag(
        TipForms.statusLabel(status),
        background = when { good -> XhColors.Success.copy(alpha = 0.12f); bad -> XhColors.SoftButton; else -> XhShopCard.TagBackground },
        color = when { good -> XhColors.Success; bad -> XhColors.Text2; else -> XhColors.Brand },
    )
}

@Composable
fun TipDetailScreen(id: String, onBack: () -> Unit, open: (BizPage) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember(id) { TipDetailState(pages, scope, id) }
    LaunchedEffect(st) { st.load() }
    val tip by st.tip.collectAsState()
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar("我的投稿", onBack)
            LoadableContent(tip, st::load) { t ->
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(XhSpace.Page),
                    verticalArrangement = Arrangement.spacedBy(XhSpace.Md)) {
                    XhCard {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                StatusTag(t.status)
                                Text(t.kind?.label.orEmpty(), style = XhType.Caption)
                            }
                            Text(TipForms.statusHint(t), style = XhType.Body)
                            t.reviewNote?.takeIf(String::isNotBlank)?.let { Text("运营说明：$it", style = XhType.Caption) }
                            if (t.canResubmit && t.kind != null) {
                                XhButton("修改后重新提交", { open(BizPage.TipCompose(t.kind, t.id)) }, Modifier.fillMaxWidth().padding(top = 4.dp))
                            }
                            t.resubmissionId?.let { rid -> TextButton({ open(BizPage.Tip(rid)) }) { Text("看重新提交的那条", color = XhColors.Brand) } }
                        }
                    }
                    if (t.images.isNotEmpty()) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            t.images.forEach { NetImage(it.url, Modifier.size(104.dp), RoundedCornerShape(XhRadius.Sm), cacheKey = "tip:${it.mediaId}", fallback = if (it.url == null) "图片已失效" else null) }
                        }
                    }
                    t.name?.let { Text(it, style = XhType.PageTitle) }
                    t.address?.let { Text(it, style = XhType.Caption) }
                    Text(t.body, style = XhType.Body)
                    TipDetailLines(t)
                    BizCopy.day(t.createdAt)?.let { Text("提交于 $it", style = XhType.Hint) }
                }
            }
        }
    }
}

@Composable
private fun TipDetailLines(t: TipItem) {
    val pages = LocalBizPages.current
    // 推荐理由、场所分类只存 code,名字从表单规则里取(取不到就不显示)
    var opts by remember { mutableStateOf<TipOptionsInfo?>(null) }
    LaunchedEffect(Unit) { opts = runCatching { pages.tipOptions() }.getOrNull() }
    val d = t.details
    val lines = buildList {
        when (t.kind) {
            TipKind.Dining -> {
                opts?.let { o -> d.reasonCodes.mapNotNull { c -> o.reasons.firstOrNull { it.code == c }?.name }.takeIf { it.isNotEmpty() }?.let { add("推荐理由：" + it.joinToString("、")) } }
                d.perPersonCents?.let { add("人均：${TipForms.yuan(it)} 元") }
                d.recommendedDishes?.let { add("推荐菜：$it") }
            }
            TipKind.Fun -> {
                opts?.categories?.firstOrNull { it.code == d.categoryCode }?.let { add("场所分类：${it.name}") }
                d.ticketCents?.let { add(if (it == 0) "门票：免费" else "门票：${TipForms.yuan(it)} 元") }
            }
            TipKind.Photo -> d.bestTime?.let { add("最佳拍摄时间：$it") }
            null -> Unit
        }
    }
    lines.forEach { Text(it, style = XhType.Caption) }
}

// ---------- 写投稿 ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TipComposeScreen(kind: TipKind, resubmissionOfId: String?, onBack: () -> Unit, pickImage: ImagePick, toast: (String) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember(kind, resubmissionOfId) { TipComposeState(pages, scope, kind, resubmissionOfId) }
    LaunchedEffect(st) { st.load() }
    NoticeToast(st)
    val setup by st.setup.collectAsState()
    val f by st.form.collectAsState()
    val locating by st.locating.collectAsState()
    val submitting by st.submitting.collectAsState()
    val uploading by st.uploading.collectAsState()
    val problem by st.problem.collectAsState()
    val done by st.done.collectAsState()
    LaunchedEffect(done) { if (done != null) { toast("已提交，审核结果会发到消息盒子"); onBack() } }
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar(if (resubmissionOfId != null) "重新提交 · ${kind.label}" else kind.label, onBack)
            LoadableContent(setup, st::load) { ready ->
                val rule = ready.rule
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(XhSpace.Page).testTag("tip-compose"),
                    verticalArrangement = Arrangement.spacedBy(XhSpace.Lg)) {
                    Text(rule.title, style = XhType.PageTitle)
                    // 名称:干饭雷达是店名,乐子侦探是场所名,机位可不填
                    TipField(if (kind == TipKind.Dining) "店名" else "地点名称", f.name, { v -> st.edit { it.copy(name = v) } },
                        required = rule.nameRequired, counter = "${TipForms.chars(f.name)}/${TipForms.NAME_MAX}")
                    // 位置
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("位置 *", style = XhType.Caption)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Sm)) {
                            Text(f.spot?.let { it.address ?: "已定位（%.5f, %.5f）".format(it.lat, it.lng) } ?: "还没有位置，请在现场获取",
                                Modifier.weight(1f), style = XhType.Body.copy(color = if (f.spot == null) XhColors.Text3 else XhColors.Text))
                            XhButton(if (f.spot == null) "获取位置" else "重新定位", st::locate, primary = false, busy = locating)
                        }
                        Text("城市：${cityName(f.cityCode)}", style = XhType.Hint)
                    }
                    TipField(TipForms.bodyLabel(kind), f.body, { v -> st.edit { it.copy(body = v) } }, required = true, single = false,
                        counter = "${TipForms.chars(f.body)}/${rule.bodyMax}", hint = "至少 ${rule.bodyMin} 个字")
                    // 图片
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("图片 *（${f.images.size}/${rule.imagesMax}，至少 ${rule.imagesMin} 张）", style = XhType.Caption)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            f.images.forEachIndexed { i, img ->
                                Box(Modifier.size(84.dp)) {
                                    NetImage(img.localUri.ifEmpty { null }, Modifier.matchParentSize(), RoundedCornerShape(XhRadius.Sm),
                                        cacheKey = img.mediaId?.let { "tip:$it" } ?: img.localUri)
                                    if (img.mediaId == null) Box(Modifier.matchParentSize(), contentAlignment = Alignment.Center) { Spinner(20.dp) }
                                    val press = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                                    Box(Modifier.align(Alignment.TopEnd).size(28.dp).pressTarget(press, role = Role.Button, onClickLabel = "删掉这张") { st.removeImage(i) }, contentAlignment = Alignment.Center) {
                                        Icon(HuangerIcons.Close, "删掉这张", Modifier.size(16.dp).background(XhColors.Text.copy(alpha = 0.55f), CircleShape).pressRipple(press, CircleShape).padding(2.dp), tint = XhColors.Inverse)
                                    }
                                }
                            }
                            if (f.images.size < rule.imagesMax) {
                                Box(
                                    Modifier.size(84.dp).clip(RoundedCornerShape(XhRadius.Sm)).background(XhColors.AccentSoft)
                                        .clickable(role = Role.Button, onClickLabel = "添加图片") { pickImage { st.addImage(it, rule.imagesMax) } },
                                    contentAlignment = Alignment.Center,
                                ) { Icon(HuangerIcons.Plus, "添加图片", Modifier.size(24.dp), tint = XhColors.Brand) }
                            }
                        }
                    }
                    when (kind) {
                        TipKind.Dining -> {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("推荐理由 *（${f.reasons.size}/${ready.options.maxReasons}）", style = XhType.Caption)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ready.options.reasons.forEach { r -> XhChip(r.name, r.code in f.reasons, { st.toggleReason(r.code, ready.options.maxReasons) }) }
                                }
                            }
                            TipField("人均（元，选填）", f.price, { v -> st.edit { it.copy(price = v) } }, numeric = true)
                            TipField("推荐菜（选填）", f.extra, { v -> st.edit { it.copy(extra = v) } }, counter = "${TipForms.chars(f.extra)}/${TipForms.EXTRA_MAX}")
                        }
                        TipKind.Fun -> {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("场所分类 *", style = XhType.Caption)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ready.options.categories.forEach { c -> XhChip(c.name, f.category == c.code, { st.edit { it.copy(category = c.code) } }) }
                                }
                            }
                            TipField("门票（元，免费填 0，不清楚不填）", f.price, { v -> st.edit { it.copy(price = v) } }, numeric = true)
                        }
                        TipKind.Photo -> TipField("最佳拍摄时间（选填）", f.extra, { v -> st.edit { it.copy(extra = v) } },
                            counter = "${TipForms.chars(f.extra)}/${TipForms.EXTRA_MAX}", hint = "如：傍晚日落前后")
                    }
                    problem?.let { Text(it, style = XhType.Caption.copy(color = XhColors.Danger)) }
                    XhButton(if (uploading > 0) "图片上传中…" else "提交", st::submit, Modifier.fillMaxWidth(), enabled = uploading == 0, busy = submitting)
                    Text("提交后由运营人工审核，采纳后给「${kind.label}」成长线加分", style = XhType.Hint)
                }
            }
        }
    }
}

private fun cityName(code: String?): String = when (code) {
    null -> "未选"
    "wuhan" -> "武汉"
    else -> code
}

@Composable
private fun TipField(
    label: String, value: String, onChange: (String) -> Unit, required: Boolean = false, single: Boolean = true,
    counter: String? = null, hint: String? = null, numeric: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row {
            Text(label + if (required) " *" else "", Modifier.weight(1f), style = XhType.Caption)
            counter?.let { Text(it, style = XhType.Hint) }
        }
        OutlinedTextField(
            value, onChange, Modifier.fillMaxWidth().heightIn(min = if (single) 0.dp else 120.dp), singleLine = single, minLines = if (single) 1 else 4,
            placeholder = hint?.let { { Text(it) } },
            keyboardOptions = if (numeric) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
        )
    }
}

