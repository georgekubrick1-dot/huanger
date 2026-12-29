package ai.xianhuang.agent.ui

import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.view.Display
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.confirm.ConfirmationNotifier
import ai.xianhuang.agent.core.record.ContentCard
import ai.xianhuang.agent.core.record.ContentCards
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.SourceCard
import ai.xianhuang.agent.core.record.SourceCards
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.record.RunStore
import ai.xianhuang.agent.ui.components.DirectionalIcon
import ai.xianhuang.agent.ui.components.cardSurface
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerShapes
import ai.xianhuang.agent.ui.theme.HuangerSize
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 一轮下面的内容卡那一行:办完了、有运行记录可读的那一轮才有(见 [ContentCardsRow])。
 * [bizCards]:这一轮出过业务卡片(画在气泡里),就不再出兜底的信源卡。[openSide]:信源卡点开时在副屏打开那个 App(见 SidePeek);为 null 时在主屏打开。
 */
internal fun LazyListScope.contentCardsRow(index: Int, ex: Exchange, bizCards: Boolean = false, openSide: ((String) -> Unit)? = null) {
    val run = ex.recordedRun ?: return
    if (ex.status !is ExchangeStatus.Done) return
    item("c$index") { key(run) { ContentCardsRow(run, bizCards, openSide) } }
}

/**
 * 回答末尾的内容卡(见 [ContentCards]):找内容的题做完后,回答里点名的帖子、视频、书各一张,
 * 左边来源 App 的图标,右边名字和一行说明(作者、播放量、价格……)、「在 <App> 里打开」。点开按 [ContentLaunch] 把 App 拉到主屏。
 * 卡片从本机的运行记录里现算,不另存:记录被清掉(只留最近若干次)之后这一轮就没有卡了,和「来源」「查看过程」一样。
 */
@Composable
fun ContentCardsRow(runId: String, bizCards: Boolean = false, openSide: ((String) -> Unit)? = null) {
    val context = LocalContext.current
    val cards by produceState(ContentCardMemo.get(runId).orEmpty(), runId) {
        if (ContentCardMemo.get(runId) == null) value = withContext(Dispatchers.IO) {
            // 来源 App 的名字、图标和卡片一起备好:卡片出来时就是全的,不先闪一下包名
            ContentCardMemo.load(runId) { RunStore(context).events(it) }.onEach { c -> c.pkg?.let { SourceApps.load(context, it) } }
        }
    }
    if (cards.isNotEmpty()) {
        Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("content-cards"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            cards.forEach { ContentCardView(it) }
        }
        return
    }
    // 没有合适的卡片(没有内容卡、也没有业务卡片):兜底出信源卡,说清楚信息是从哪个 App 看来的
    if (!bizCards) SourceCardsRow(runId, openSide)
}

/**
 * 信源卡(见 [SourceCards]):这一轮没出业务卡片、也没出内容卡时的兜底。每个读过的第三方 App 一张富文本小卡:
 * 左边 App 图标,右边「信息来自 <App>」、在那里看了什么,最后一行「在副屏打开」;点开按 [openSide] 在副屏打开、小窗拉满。
 */
@Composable
private fun SourceCardsRow(runId: String, openSide: ((String) -> Unit)?) {
    val context = LocalContext.current
    val cards by produceState(SourceCardMemo.get(runId).orEmpty(), runId) {
        if (SourceCardMemo.get(runId) == null) value = withContext(Dispatchers.IO) {
            val skip = ai.xianhuang.agent.task.SidePeek.launchers(context) + context.packageName
            SourceCardMemo.load(runId, { RunStore(context).events(it) }) { it in skip }.onEach { SourceApps.load(context, it.pkg) }
        }
    }
    if (cards.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("source-cards"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        cards.forEach { SourceCardView(it, openSide) }
    }
}

/** 算过的信源卡按运行编号记着,同 [ContentCardMemo]:只记已经写下结局的运行。 */
internal object SourceCardMemo {
    private const val CAPACITY = 64
    private val done = object : LinkedHashMap<String, List<SourceCard>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<SourceCard>>?) = size > CAPACITY
    }

    @Synchronized fun get(runId: String): List<SourceCard>? = done[runId]

    /** 在后台线程调;[events] 读这次运行的全部事件,[skip] 是本机另外不算信源的包(桌面、闲晃自己)。 */
    fun load(runId: String, events: (String) -> List<RunEvent>, skip: (String) -> Boolean = { false }): List<SourceCard> {
        get(runId)?.let { return it }
        val all = runCatching { events(runId) }.getOrDefault(emptyList())
        val cards = runCatching { SourceCards.of(all, skip) }.getOrDefault(emptyList())
        if (all.any { it is RunEvent.TaskEnded }) synchronized(this) { done[runId] = cards }
        return cards
    }
}

@Composable
private fun SourceCardView(card: SourceCard, openSide: ((String) -> Unit)?) {
    val context = LocalContext.current
    val c = HuangerTheme.colors
    val app by produceState(SourceApps.cached(card.pkg), card.pkg) {
        if (value == null) value = withContext(Dispatchers.IO) { SourceApps.load(context, card.pkg) }
    }
    val label = app?.label ?: card.pkg
    val action = stringResource(if (openSide != null) R.string.source_card_open_side else R.string.content_card_open, label)
    Row(
        Modifier.fillMaxWidth().cardSurface(c, HuangerShapes.Card).clip(HuangerShapes.Card)
            .clickable(onClickLabel = action, role = Role.Button) {
                if (openSide != null) openSide(card.pkg) else ContentLaunch.openApp(context, card.pkg)
            }
            .padding(horizontal = 14.dp, vertical = 12.dp).testTag("source-card"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)).background(c.neutralSoft), contentAlignment = Alignment.Center) {
            val bmp = app?.icon
            if (bmp != null) Image(bmp, null, Modifier.size(36.dp))
            else Text(label.take(1), style = HuangerType.Label.copy(fontWeight = FontWeight.SemiBold), color = c.ink2)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.source_card_title, label), style = HuangerType.Label.copy(fontWeight = FontWeight.SemiBold), color = c.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            card.seen?.let { Text(stringResource(R.string.source_card_seen, it), style = HuangerType.Hint, color = c.ink2, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            Text(if (openSide != null) stringResource(R.string.source_card_side_hint) else action, style = HuangerType.Hint, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DirectionalIcon(HuangerIcons.Chevron, null, Modifier.size(HuangerSize.SmallIcon), tint = c.ink3)
    }
}

/**
 * 算过的内容卡按运行编号记着(本进程内,最多 [CAPACITY] 次运行):对话流滚回这一轮时第一帧就是上次的结果,不重读整份记录、卡片不晚一拍冒出来。
 * 只记已经写下结局的运行(结局之后回答不再变);记录还没写完或读不到的不记,下次再读。
 */
internal object ContentCardMemo {
    private const val CAPACITY = 64
    private val done = object : LinkedHashMap<String, List<ContentCard>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ContentCard>>?) = size > CAPACITY
    }

    @Synchronized fun get(runId: String): List<ContentCard>? = done[runId]

    /** 在后台线程调;[events] 读这次运行的全部事件。 */
    fun load(runId: String, events: (String) -> List<RunEvent>): List<ContentCard> {
        get(runId)?.let { return it }
        val all = runCatching { events(runId) }.getOrDefault(emptyList())
        val cards = runCatching { ContentCards.of(all) }.getOrDefault(emptyList())
        if (all.any { it is RunEvent.TaskEnded }) synchronized(this) { done[runId] = cards }
        return cards
    }
}

@Composable
private fun ContentCardView(card: ContentCard) {
    val context = LocalContext.current
    val c = HuangerTheme.colors
    val app by produceState(card.pkg?.let(SourceApps::cached), card.pkg) {
        val p = card.pkg
        if (p != null && value == null) value = withContext(Dispatchers.IO) { SourceApps.load(context, p) }
    }
    // 网页上读到的写域名;App 的名字还没取到时先写包名
    val label = app?.label ?: card.host ?: card.pkg.orEmpty()
    Row(
        Modifier.fillMaxWidth().cardSurface(c, HuangerShapes.Card).clip(HuangerShapes.Card)
            .clickable(onClickLabel = stringResource(R.string.content_card_open, label), role = Role.Button) { ContentLaunch.open(context, card) }
            .padding(horizontal = 14.dp, vertical = 12.dp).testTag("content-card"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)).background(c.neutralSoft), contentAlignment = Alignment.Center) {
            val bmp = app?.icon
            when {
                bmp != null -> Image(bmp, null, Modifier.size(36.dp))
                // 网页上读到的:地球图标;App 图标取不到(卸了、看不到)退回名字首字
                card.pkg == null -> Icon(HuangerIcons.Globe, null, Modifier.size(20.dp), tint = c.ink2)
                else -> Text(label.take(1), style = HuangerType.Label.copy(fontWeight = FontWeight.SemiBold), color = c.ink2)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(card.title, style = HuangerType.Label.copy(fontWeight = FontWeight.SemiBold), color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            card.meta?.let { Text(it, style = HuangerType.Hint, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Text(stringResource(R.string.content_card_open, label), style = HuangerType.Hint, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DirectionalIcon(HuangerIcons.Chevron, null, Modifier.size(HuangerSize.SmallIcon), tint = c.ink3)
    }
}

/**
 * 来源 App 的名字和图标,按包名记着(本进程内;一次任务用到的 App 就几个):对话流滚回来时第一帧就有。
 * 名字读不到(没装、看不到)时是包名,图标取不到为 null(界面退回首字)。
 */
private object SourceApps {
    class Look(val label: String, val icon: ImageBitmap?)

    private const val ICON_PX = 96
    private val looks = java.util.concurrent.ConcurrentHashMap<String, Look>()

    fun cached(pkg: String): Look? = looks[pkg]

    /** 在后台线程调。 */
    fun load(context: Context, pkg: String): Look = looks[pkg] ?: Look(ConfirmationNotifier.appLabel(context, pkg), appIcon(context, pkg)).also { looks[pkg] = it }

    private fun appIcon(context: Context, pkg: String): ImageBitmap? = runCatching {
        val d = context.packageManager.getApplicationIcon(pkg)
        val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, ICON_PX, ICON_PX)
        d.draw(Canvas(bmp))
        bmp.asImageBitmap()
    }.getOrNull()
}

/**
 * 点开内容卡:按 [steps] 的先后试,哪个打开了就停。都在主屏(默认屏)上开。
 * 1. App 链接(只交给来源 App);2. 网页地址交给来源 App(它认得自己的分享链接);
 * 3. 打开来源 App:任务结束时留着的那一页还在就回到那一页,不在就是 App 首页;4. 网页地址用浏览器开。
 */
object ContentLaunch {
    sealed interface Step {
        data class View(val url: String, val pkg: String?) : Step
        data class Launch(val pkg: String) : Step
    }

    fun steps(card: ContentCard): List<Step> = listOfNotNull(
        card.appUrl?.takeIf { card.pkg != null }?.let { Step.View(it, card.pkg) },
        card.webUrl?.takeIf { card.pkg != null }?.let { Step.View(it, card.pkg) },
        card.pkg?.let { Step.Launch(it) },
        card.webUrl?.let { Step.View(it, null) },
    )

    fun open(context: Context, card: ContentCard) {
        val opened = steps(card).any { s ->
            val intent = when (s) {
                // BROWSABLE:只交给声明了能从链接打开的界面(和应用内别处开外链的写法一致)
                is Step.View -> Intent(Intent.ACTION_VIEW, Uri.parse(s.url)).addCategory(Intent.CATEGORY_BROWSABLE).apply { s.pkg?.let(::setPackage) }
                is Step.Launch -> context.packageManager.getLaunchIntentForPackage(s.pkg)
            } ?: return@any false
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle())
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
        if (!opened) Toast.makeText(context, tr(R.string.content_card_unavailable), Toast.LENGTH_SHORT).show()
    }

    /** 在主屏打开 [pkg](信源卡在副屏打不开时的退路):任务留下的那一页还在就回到那一页。 */
    fun openApp(context: Context, pkg: String) = open(context, ContentCard(pkg, null, pkg, null, null, null))
}
