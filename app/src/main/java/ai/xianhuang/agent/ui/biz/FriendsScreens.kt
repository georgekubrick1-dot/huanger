package ai.xianhuang.agent.ui.biz

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.ui.theme.HuangerIcons

/** 晃友:「晃友聊天」私聊会话列表,「晃儿提醒」消息盒子与本机晃儿提醒;点本机提醒 [onOpenConversationAt] 回到那个对话并定位到建它的那条。 */
@Composable
fun FriendsScreen(open: (BizPage) -> Unit, onOpenConversationAt: (String, String?) -> Unit) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember { FriendsState(pages, scope) }
    val tab by st.tab.collectAsState()
    Column(Modifier.fillMaxSize()) {
        XhTopBar("晃友", onBack = null)
        XhTabs(FriendsState.Tab.entries, tab, { it.label }, st::select)
        when (tab) {
            FriendsState.Tab.Chats -> ConversationList(st.conversations, open)
            FriendsState.Tab.Inbox -> RemindersList(st, open, onOpenConversationAt)
        }
    }
}

/**
 * 晃儿提醒:消息盒子(后端推送)和本机晃儿定时提醒已送达的记录按时间倒序合在一起;不是对话,点开跳到对应页面或对话。
 * 从后台回来时重读本机记录。
 */
@Composable
private fun RemindersList(st: FriendsState, open: (BizPage) -> Unit, onOpenConversationAt: (String, String?) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var snapshot by remember { mutableStateOf(ai.xianhuang.agent.task.TriggerRuntime.snapshot(context)) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        snapshot = ai.xianhuang.agent.task.TriggerRuntime.snapshot(context)
        onPauseOrDispose {}
    }
    val s by st.inbox.state.collectAsState()
    val list = rememberLazyListState()
    PagerEffects(st.inbox, list)
    // 消息盒子取不到时本机提醒照样显示
    val inboxFailed = s.initialError
    val rows = remember(s.items, s.endReached, inboxFailed, snapshot) {
        ReminderFeed.merge(s.items, snapshot.triggers, snapshot.windows, inboxComplete = s.endReached || inboxFailed,
            notices = ai.xianhuang.agent.task.TriggerRuntime.ledger(context).notices().map { it.row() })
    }
    if (rows.isEmpty() && PageStatus(s, "还没有晃儿提醒", st.inbox::retry)) return
    LazyColumn(Modifier.fillMaxSize().testTag("friends-reminders"), list) {
        items(rows, key = { it.key }) { r ->
            when (r) {
                is ReminderRow.Inbox -> ReminderItem(r.entry.title, r.entry.summary, BizCopy.shortTime(r.entry.occurredAt), r.entry.read) { st.open(r.entry)?.let(open) }
                is ReminderRow.Local -> ReminderItem("晃儿提醒", r.text, BizCopy.shortTime(java.time.Instant.ofEpochMilli(r.atMs).toString()), read = true) {
                    // 原对话已删(threadId 为空):去安排页;否则回到建它的对话,定位到建它的那一轮(见 ChatFocus.reminder)
                    if (r.threadId.isBlank()) open(BizPage.Schedules) else onOpenConversationAt(r.threadId, r.focus())
                }
            }
        }
        if (inboxFailed) item(key = "inbox-error") {
            Box(Modifier.fillMaxWidth().padding(XhSpace.Md), contentAlignment = Alignment.Center) {
                Text(
                    "消息盒子加载失败，点击重试", Modifier.clickable(role = Role.Button, onClick = st.inbox::retry).padding(XhSpace.Sm),
                    style = XhType.Caption.copy(color = XhColors.BrandOnSoft),
                )
            }
        }
        else item(key = "footer") { PagerFooter(st.inbox, s) }
    }
}

@Composable
private fun ReminderItem(title: String, summary: String?, time: String, read: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = XhSpace.Page, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(XhSpace.Md),
    ) {
        Box(Modifier.padding(top = 6.dp).size(8.dp).clip(CircleShape).background(if (read) XhColors.Line else XhColors.Brand))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row {
                Text(title, Modifier.weight(1f), style = XhType.Body.copy(fontWeight = if (read) FontWeight.Normal else FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(time, style = XhType.Hint)
            }
            summary?.let { Text(it, style = XhType.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun ConversationList(pager: Pager<ConversationItem>, open: (BizPage) -> Unit) {
    val s by pager.state.collectAsState()
    val list = rememberLazyListState()
    PagerEffects(pager, list)
    if (PageStatus(s, "还没有私聊，去「发现 › 找晃友」认识新朋友", pager::retry)) return
    LazyColumn(Modifier.fillMaxSize(), list) {
        items(s.items, key = { it.id }) { c ->
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { open(BizPage.Conversation(c.id)) }.padding(horizontal = XhSpace.Page, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Md),
            ) {
                Avatar(c.avatarUrl, c.title, 48.dp, seed = c.peerAccountId)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(c.title, Modifier.weight(1f), style = XhType.Body.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(BizCopy.shortTime(c.lastAt), style = XhType.Hint)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(c.preview.orEmpty(), Modifier.weight(1f), style = XhType.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (c.unread > 0) UnreadBadge(c.unread)
                    }
                }
            }
        }
        item { PagerFooter(s, pager::retry) }
    }
}

@Composable
private fun UnreadBadge(n: Int) {
    Box(Modifier.heightIn(min = 18.dp).widthIn(min = 18.dp).clip(CircleShape).background(XhColors.Brand).padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
        Text(if (n > 99) "99+" else "$n", style = XhType.Hint.copy(color = XhColors.Inverse, fontWeight = FontWeight.Bold))
    }
}

@Composable
internal fun InboxList(st: FriendsState, open: (BizPage) -> Unit) {
    val s by st.inbox.state.collectAsState()
    val list = rememberLazyListState()
    PagerEffects(st.inbox, list)
    if (PageStatus(s, "消息盒子是空的", st.inbox::retry)) return
    LazyColumn(Modifier.fillMaxSize(), list) {
        items(s.items, key = { it.id }) { e ->
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { st.open(e)?.let(open) }.padding(horizontal = XhSpace.Page, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(XhSpace.Md),
            ) {
                Box(Modifier.padding(top = 6.dp).size(8.dp).clip(CircleShape).background(if (e.read) XhColors.Line else XhColors.Brand))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row {
                        Text(e.title, Modifier.weight(1f), style = XhType.Body.copy(fontWeight = if (e.read) FontWeight.Normal else FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(BizCopy.shortTime(e.occurredAt), style = XhType.Hint)
                    }
                    e.summary?.let { Text(it, style = XhType.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
        item { PagerFooter(st.inbox, s) }
    }
}

@Composable
private fun PagerFooter(pager: Pager<*>, s: PageState<*>) = PagerFooter(s, pager::retry)

/** 从用户主页「发私聊」:先开会话(拿后端会话 id),再换成私聊页。 */
@Composable
fun DirectScreen(peerAccountId: String, onBack: () -> Unit, replace: (BizPage) -> Unit) {
    val pages = LocalBizPages.current
    var value by remember { mutableStateOf<Loadable<ConversationItem>>(Loadable.Loading) }
    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(attempt) {
        value = Loadable.Loading
        value = runCatching { pages.openDirect(peerAccountId) }.fold({ Loadable.Ready(it) }, { Loadable.Failed(it.asBizError()) })
        (value as? Loadable.Ready)?.let { replace(BizPage.Conversation(it.value.id)) }
    }
    XhPage {
        Column(Modifier.fillMaxSize()) {
            XhTopBar("私聊", onBack)
            LoadableContent(value, { attempt++ }) { }
        }
    }
}

/** 私聊页:文字和图片;发送中、失败点击重发都在气泡旁边写着。 */
@Composable
fun ChatPage(conversationId: String, onBack: () -> Unit, open: (BizPage) -> Unit, pickImage: ImagePick) {
    val pages = LocalBizPages.current
    val scope = rememberCoroutineScope()
    val st = remember(conversationId) { pages.chatThread(conversationId, scope) }
    ChatThreadPage(st, onBack, open, pickImage)
}

/** 私聊页本体;[ChatPage] 给它接上会话数据,界面测试和 fixture 直接给假的 [ChatThreadView]。 */
@Composable
internal fun ChatThreadPage(st: ChatThreadView, onBack: () -> Unit, open: (BizPage) -> Unit, pickImage: ImagePick) {
    LaunchedEffect(st) { st.load() }
    NoticeToast(st.notice, st::noticeShown)
    // 看着这个会话时不弹它的通知;切到后台、离开页面就恢复
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(st, lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) st.viewing(true)
            if (e == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) st.viewing(false)
        }
        lifecycle.lifecycle.addObserver(obs)
        onDispose { lifecycle.lifecycle.removeObserver(obs); st.viewing(false) }
    }
    val sendable by (st.canSend ?: remember { kotlinx.coroutines.flow.MutableStateFlow(true) }).collectAsState()
    val conv by st.conversation.collectAsState()
    val bubbles by st.bubbles.collectAsState()
    val hist by st.history.collectAsState()
    val c = (conv as? Loadable.Ready)?.value
    // 列表倒过来排:最新的在最下面,往上滑到顶取更早的
    val list = rememberLazyListState()
    val nearTop by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.layoutInfo.totalItemsCount - 4 } ?: false } }
    LaunchedEffect(nearTop, hist.loading, bubbles.size) { if (nearTop && !hist.loading) st.loadOlder() }
    LaunchedEffect(bubbles.lastOrNull()?.key) { if (bubbles.isNotEmpty()) { list.animateScrollToItem(0); st.markRead() } }
    var draft by rememberSaveable { mutableStateOf("") }
    // 正在看的大图:气泡的列表键 + clientMessageId(发送中那张发出去后换了键也认得)
    var viewing by remember { mutableStateOf<Pair<String, String?>?>(null) }
    val images = remember(bubbles) { ChatImages.of(bubbles) }
    val chatColors = ai.xianhuang.agent.ui.theme.HuangerTheme.colors
    val stateInk = if (chatColors.isDark) chatColors.ink2 else XhColors.Text2
    val hintInk = if (chatColors.isDark) chatColors.ink2 else XhColors.Text3
    XhPage {
        ChatBackdrop()
        Column(Modifier.fillMaxSize().imePadding()) {
            ChatHeader(c, onBack, open)
            Box(Modifier.weight(1f)) {
                when {
                    hist.initialError -> ErrorState(hist.error!!, st::retryHistory, textColor = stateInk)
                    hist.initialLoading -> CenterState { Spinner(24.dp) }
                    bubbles.isEmpty() -> EmptyState("打个招呼吧", textColor = stateInk)
                    else -> LazyColumn(Modifier.fillMaxSize().testTag("chat-thread-list"), list, reverseLayout = true, contentPadding = PaddingValues(horizontal = XhChat.ThreadPaddingH, vertical = XhChat.ThreadPaddingTop), verticalArrangement = Arrangement.spacedBy(XhChat.RowGap)) {
                        items(bubbles.asReversed(), key = { it.key }) { b -> Bubble(b, c?.avatarUrl, c?.title.orEmpty(), c?.peerAccountId, onOpenCard = { open(BizPage.User(it)) }, onOpenImage = { viewing = b.key to b.message.clientMessageId }) { b.message.clientMessageId?.let(st::retry) } }
                        item { if (hist.items.isNotEmpty()) PagerFooter(hist, st::retryHistory, "没有更早的消息了", textColor = hintInk) }
                    }
                }
            }
            if (c?.canSend == false || !sendable) {
                Text("对方账号不可用，暂时不能发消息", Modifier.fillMaxWidth().background(XhColors.Surface).navigationBarsPadding().padding(XhSpace.Page), style = XhType.Hint)
            } else {
                Composer(draft, { draft = it }, onSend = { if (st.sendText(draft)) draft = "" }, onImage = { pickImage(st::sendImage) })
            }
        }
    }
    viewing?.let { (key, cid) ->
        // 那张图没了(撤回、换会话)就收起
        val start = ChatImages.indexOf(images, key, cid)
        if (start == null) LaunchedEffect(key) { viewing = null }
        else ChatImageViewer(images, start, onClose = { viewing = null })
    }
}

@Composable
private fun Bubble(b: ChatBubble, peerAvatar: String?, peerName: String, peerSeed: String?, onOpenCard: (String) -> Unit, onOpenImage: () -> Unit, onRetry: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(), horizontalArrangement = if (b.mine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!b.mine) { Avatar(peerAvatar, peerName, 36.dp, seed = peerSeed); Box(Modifier.size(8.dp)) }
        if (b.mine) SendMark(b.send, b.failure, onRetry)
        val img = b.message.imageUrl
        val local = b.localImage
        val card = b.message.card
        if (card != null) {
            ContactCardBubble(card, RoundedCornerShape(XhChat.ImageRadius)) { onOpenCard(card.accountId) }
        } else if (img != null || local != null) {
            val shape = RoundedCornerShape(XhChat.ImageRadius)
            // 点图看大图(XIAN-433);发送中、失败的也能点开看本地原图,重发仍点旁边的「!」
            Box(
                Modifier.size(XhChat.ImageWidth, XhChat.ImageHeight).clip(shape)
                    .clickable(role = Role.Image, onClickLabel = "查看大图", onClick = onOpenImage).testTag("chat-image-bubble:${b.key}"),
            ) {
                if (img != null) NetImage(img, Modifier.matchParentSize(), shape, cacheKey = b.message.imageMediaId, contentDescription = "图片")
                else LocalPreview(local!!, Modifier.matchParentSize())
            }
        } else {
            // 小程序 .bubble--mine / .bubble--other:自己的是橙到珊瑚 135° 渐变,对方的是白色半透明玻璃加细边;尾角在靠外的下角
            val big = XhChat.BubbleRadius
            val tail = XhChat.BubbleTail
            val shape = if (b.mine) RoundedCornerShape(big, big, tail, big) else RoundedCornerShape(big, big, big, tail)
            val fill = if (b.mine) Modifier.background(XhChat.MineBrush, shape)
            else Modifier.shadow(XhChat.OtherShadowElevation, shape, ambientColor = XhChat.OtherShadow, spotColor = XhChat.OtherShadow)
                .background(XhChat.OtherBrush, shape).background(XhChat.OtherSheen, shape)
                .border(XhChat.Hairline, XhChat.OtherBorder, shape)
            Text(
                b.message.text,
                Modifier.widthIn(min = XhChat.BubbleMinWidth, max = 270.dp).then(fill).clip(shape)
                    .padding(horizontal = XhChat.BubblePadH, vertical = XhChat.BubblePadV),
                style = XhChat.BubbleText.copy(color = if (b.mine) XhChat.MineText else XhChat.OtherText),
            )
        }
    }
}

/** 私聊页背景:与 AI 对话页(`HomeBackground`)同一套暖光窗影,深浅各一张,不叠白雾。资源放 nodpi,不按密度放大。 */
@Composable
internal fun ChatBackdrop() {
    val colors = ai.xianhuang.agent.ui.theme.HuangerTheme.colors
    val dark = colors.isDark
    Box(Modifier.fillMaxSize().background(if (dark) colors.bg else Color.White).testTag("chat-thread-backdrop")) {
        androidx.compose.foundation.Image(
            painterResource(if (dark) R.drawable.home_window_dark else R.drawable.home_window_light),
            null, Modifier.matchParentSize().testTag(if (dark) "chat-thread-background-dark" else "chat-thread-background-light"),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        )
    }
}

/** 顶栏:返回 + 居中的对方头像和名字(小程序 `.chat-contact-header`),点头像、名字看对方主页。 */
@Composable
private fun ChatHeader(c: ConversationItem?, onBack: () -> Unit, open: (BizPage) -> Unit) {
    val colors = ai.xianhuang.agent.ui.theme.HuangerTheme.colors
    val ink = if (colors.isDark) colors.ink else XhColors.Text
    Box(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(horizontal = 4.dp, vertical = 4.dp)) {
        Box(
            Modifier.align(Alignment.TopStart).size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onBack),
            contentAlignment = Alignment.Center,
        ) { Icon(HuangerIcons.Back, "返回", Modifier.size(22.dp), tint = ink) }
        val peer = c?.peerAccountId
        Column(
            Modifier.align(Alignment.TopCenter).padding(horizontal = 56.dp).clip(RoundedCornerShape(XhRadius.Md))
                .then(if (peer != null) Modifier.clickable(role = Role.Button, onClickLabel = "查看主页") { open(BizPage.User(peer)) } else Modifier)
                .padding(horizontal = XhSpace.Sm, vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(XhChat.HeaderGap),
        ) {
            if (c != null) Avatar(c.avatarUrl, c.title, XhChat.HeaderAvatar, seed = c.peerAccountId)
            else Box(Modifier.size(XhChat.HeaderAvatar))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    c?.title ?: "私聊", Modifier.weight(1f, fill = false),
                    style = XhType.Body.copy(color = ink, fontSize = XhChat.HeaderNameSize, lineHeight = XhChat.HeaderNameLine, fontWeight = FontWeight.SemiBold),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (peer != null) Icon(HuangerIcons.Chevron, null, Modifier.padding(start = 4.dp).size(12.dp), tint = ink)
            }
        }
    }
}

/**
 * 个人名片(ADR 0037):头像、昵称、简介,底部「个人名片」。点了进这个人的主页;账号已停用或注销时置灰、不能点。
 */
@Composable
internal fun ContactCardBubble(card: ai.xianhuang.agent.im.ChatContactCard, shape: androidx.compose.ui.graphics.Shape, onOpen: () -> Unit) {
    val colors = ai.xianhuang.agent.ui.theme.HuangerTheme.colors
    val surface = if (colors.isDark) colors.surface else XhColors.Surface
    val ink = if (colors.isDark) colors.ink else XhColors.Text
    val secondaryInk = if (colors.isDark) colors.ink2 else XhColors.Text2
    val hintInk = if (colors.isDark) colors.ink3 else XhColors.Text3
    val divider = if (colors.isDark) colors.edge else XhColors.Text2.copy(alpha = 0.12f)
    val name = if (card.available) card.displayName else "该用户已注销"
    Column(
        Modifier.width(240.dp).clip(shape).background(surface).testTag("chat-contact-card")
            .then(if (card.available) Modifier.clickable(role = Role.Button, onClickLabel = "查看主页", onClick = onOpen) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(card.avatarUrl, name, 40.dp)
            Column(Modifier.padding(start = 10.dp)) {
                Text(name, style = XhType.Body.copy(color = if (card.available) ink else secondaryInk, fontWeight = FontWeight.Medium), maxLines = 1)
                card.intro?.let { Text(it, style = XhType.Hint.copy(color = hintInk), maxLines = 2) }
            }
        }
        Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(1.dp).background(divider))
        Text("个人名片", Modifier.padding(top = 6.dp), style = XhType.Hint.copy(color = hintInk))
    }
}

/** 本地选的图(发送中、失败)直接解码显示。 */
@Composable
private fun LocalPreview(img: LocalImage, modifier: Modifier) {
    val bmp = remember(img) { NetImages.decode(img.bytes, 480) }
    Box(modifier.background(XhColors.AccentSoft)) {
        if (bmp != null) androidx.compose.foundation.Image(bmp.asImageBitmapCompat(), "图片", Modifier.matchParentSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
    }
}

private fun android.graphics.Bitmap.asImageBitmapCompat() = this.asImageBitmap()

/** 气泡左边:发送中转圈,失败是红色「!」点击重发。 */
@Composable
private fun SendMark(s: SendStatus, failure: String?, onRetry: () -> Unit) {
    when (s) {
        SendStatus.Sent -> Unit
        SendStatus.Sending -> Box(Modifier.padding(end = 6.dp)) { Spinner(14.dp) }
        SendStatus.Failed -> Row(
            Modifier.padding(end = 6.dp).clip(RoundedCornerShape(XhRadius.Sm)).clickable(role = Role.Button, onClickLabel = "重新发送", onClick = onRetry).padding(4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Box(Modifier.size(16.dp).clip(CircleShape).background(XhColors.Danger), contentAlignment = Alignment.Center) {
                Text("!", style = XhType.Hint.copy(color = XhColors.Inverse, fontWeight = FontWeight.Bold))
            }
            Text(failure?.let { "$it，点击重试" } ?: "发送失败，点击重试", style = XhType.Hint.copy(color = XhColors.Danger))
        }
    }
}

@Composable
private fun Composer(text: String, onChange: (String) -> Unit, onSend: () -> Unit, onImage: () -> Unit) {
    val colors = ai.xianhuang.agent.ui.theme.HuangerTheme.colors
    val inputBrush = if (colors.isDark) SolidColor(colors.surface) else XhChat.ComposerBrush
    val inputBorder = if (colors.isDark) colors.edge else XhChat.ComposerBorder
    val inputInk = if (colors.isDark) colors.ink else XhColors.Text
    val placeholderInk = if (colors.isDark) colors.ink2 else XhColors.Text3
    // 背景连续铺到输入区,只保留输入胶囊边框,不横切一道亮线。
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = XhChat.ComposerPadH, vertical = XhChat.ComposerPadV),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(XhSpace.Sm),
        ) {
            val pill = RoundedCornerShape(50)
            Row(
                Modifier.weight(1f).heightIn(min = XhChat.ComposerHeight).clip(pill).background(inputBrush)
                    .border(1.dp, inputBorder, pill),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(XhChat.ComposerHeight).clip(CircleShape).clickable(role = Role.Button, onClickLabel = "发图片", onClick = onImage), contentAlignment = Alignment.Center) {
                    Icon(HuangerIcons.Photo, "发图片", Modifier.size(22.dp), tint = XhColors.Brand)
                }
                Box(Modifier.weight(1f).padding(end = 14.dp, top = 9.dp, bottom = 9.dp)) {
                    if (text.isEmpty()) Text("说点什么…", style = XhType.Body.copy(color = placeholderInk))
                    BasicTextField(text, onChange, Modifier.fillMaxWidth(), textStyle = XhType.Body.copy(color = inputInk), maxLines = 5, cursorBrush = SolidColor(XhColors.Brand))
                }
            }
            XhButton("发送", onSend, enabled = text.isNotBlank())
        }
    }
}

/** 私聊页的尺寸和颜色,取小程序 `--jy-component-chat-*` 令牌(rpx ÷ 2 = dp)。 */
private object XhChat {
    val Hairline = 0.5.dp
    val ThreadPaddingH = 12.dp
    val ThreadPaddingTop = 14.dp
    val RowGap = 12.dp
    val HeaderAvatar = 41.dp
    val HeaderGap = 4.dp
    val HeaderNameSize = 14.sp
    val HeaderNameLine = 20.sp
    val BubbleRadius = 20.dp
    val BubbleTail = 5.dp
    val BubblePadH = 14.dp
    val BubblePadV = 8.dp
    val BubbleMinWidth = 56.dp
    val BubbleText = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal)
    val ImageWidth = 210.dp
    val ImageHeight = 150.dp
    val ImageRadius = 12.dp
    /** `accent` → `scene.color.coral`。 */
    val MineBrush = Brush.linearGradient(listOf(Color(0xFFFD6715), Color(0xFFFF8A58)), start = Offset.Zero, end = Offset.Infinite)
    val MineText = Color(0xFFFFFFFF)
    val OtherText = Color(0xFF3F3F3F)
    /** `bubble-other-glass-fallback` → `glass-tint`。 */
    val OtherBrush = Brush.linearGradient(listOf(Color(0xF0FFFEFC), Color(0xE0FFFEFC)), start = Offset.Zero, end = Offset.Infinite)
    /** 上半截的高光(`::before`,高 56%,透明度 0.24)。 */
    val OtherSheen = Brush.verticalGradient(0f to Color.White.copy(alpha = 0.96f * 0.24f), 0.56f to Color.White.copy(alpha = 0.12f * 0.24f), 0.5601f to Color.Transparent)
    val OtherBorder = Color(0xE6EAE3DB)
    val OtherShadow = Color(0x176B3E26)
    val OtherShadowElevation = 4.dp
    val ComposerHeight = 44.dp
    val ComposerPadH = 16.dp
    val ComposerPadV = 10.dp
    /** `composer-input-glass-fallback` → `glass-tint`。 */
    val ComposerBrush = Brush.linearGradient(listOf(Color(0x70FFFFFF), Color(0x2EFFFFFF)), start = Offset.Zero, end = Offset.Infinite)
    val ComposerBorder = Color(0xB8FFFFFF)
}
