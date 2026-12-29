package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.viewer.Zoom
import ai.xianhuang.agent.ui.viewer.zoomable
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.ui.components.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 私聊里的一张图(大图查看页用):后端的图有 [url]/[cacheKey];还没发出去或发送失败的只有本地 [local]。
 * [clientMessageId] 用来在「发送中 → 发出」换了列表键之后还认得是同一张。
 */
internal data class ChatImage(
    val key: String,
    val clientMessageId: String?,
    val url: String?,
    val cacheKey: String?,
    val local: LocalImage?,
    val send: SendStatus,
    val failure: String?,
)

internal object ChatImages {
    /** 会话里所有图片消息,按时间从早到晚(和气泡同序);名片、文字不算。 */
    fun of(bubbles: List<ChatBubble>): List<ChatImage> = bubbles.mapNotNull { b ->
        val url = b.message.imageUrl
        if (b.message.card != null || (url == null && b.localImage == null)) return@mapNotNull null
        ChatImage(b.key, b.message.clientMessageId, url, b.message.imageMediaId, if (url == null) b.localImage else null, b.send, b.failure)
    }

    /** 先按列表键找,找不到(刚发出去换了键)再按 clientMessageId 找;都没有为 null。 */
    fun indexOf(images: List<ChatImage>, key: String, clientMessageId: String?): Int? =
        images.indexOfFirst { it.key == key }.takeIf { it >= 0 }
            ?: clientMessageId?.let { cid -> images.indexOfFirst { it.clientMessageId == cid }.takeIf { it >= 0 } }

    /** 「2 / 5」;只有一张时不显示。 */
    fun counter(index: Int, total: Int): String? = if (total > 1) "${index + 1} / $total" else null

    /** 发送中、发送失败的那张在大图上方标一句;发出去的为 null。 */
    fun statusText(img: ChatImage): String? = when (img.send) {
        SendStatus.Sent -> null
        SendStatus.Sending -> "发送中…"
        SendStatus.Failed -> img.failure ?: "发送失败"
    }

    /** 大图取得比气泡大(气泡 720),缓存键另起,不和缩略图互相顶掉。 */
    const val FULL_SIDE = 2048
    fun fullKey(img: ChatImage): String? = (img.cacheKey ?: img.url?.let(NetImages::keyOf))?.let { "full:$it" }
}

/**
 * 私聊大图:黑底全屏,双指缩放、放大后单指拖、双击放大或还原;点一下、点右上角关闭或按返回收起。
 * 会话里有几张图就能左右翻,顶上「2 / 5」。发送中、发送失败的图用本地原图,顶上写着状态。
 */
@Composable
internal fun ChatImageViewer(images: List<ChatImage>, start: Int, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // 0.7.3.10:窗口按整屏放,Android 15+ 上不再下移一个状态栏高、底部状态被裁(见 EdgeToEdgeDialogWindow)
        ai.xianhuang.agent.ui.components.EdgeToEdgeDialogWindow(lightSystemBars = false)
        val pager = rememberPagerState(initialPage = start.coerceIn(0, (images.size - 1).coerceAtLeast(0))) { images.size }
        Box(Modifier.fillMaxSize().background(Color.Black).testTag("chat-image-viewer")) {
            HorizontalPager(pager, Modifier.fillMaxSize(), key = { images[it].key }, beyondViewportPageCount = 1) { page ->
                val zoom = remember { Zoom() }
                // 翻走的那页还原,翻回来是原大小
                LaunchedEffect(pager.currentPage) { if (pager.currentPage != page) zoom.reset() }
                ViewerPage(images[page], zoom, onClose)
            }
            val current = images.getOrNull(pager.currentPage)
            Row(
                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(44.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    ChatImages.counter(pager.currentPage, images.size)?.let {
                        Text(it, Modifier.testTag("chat-image-counter"), style = XhType.Body.copy(color = Color.White, fontWeight = FontWeight.Medium))
                    }
                }
                Box(
                    Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = "关闭", onClick = onClose).testTag("chat-image-close"),
                    contentAlignment = Alignment.Center,
                ) { Icon(HuangerIcons.Close, "关闭", Modifier.size(22.dp), tint = Color.White) }
            }
            current?.let(ChatImages::statusText)?.let { s ->
                val failed = current.send == SendStatus.Failed
                Row(
                    Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp)
                        .clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 14.dp, vertical = 6.dp)
                        .testTag("chat-image-status"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (!failed) Spinner(14.dp)
                    Text(s, style = XhType.Body.copy(color = if (failed) Color(0xFFFF8A80) else Color.White))
                }
            }
        }
    }
}

/** 取大图的结果:取着(先拿缩略图顶上)、取到、取不到。 */
private sealed interface Full {
    data class Loading(val preview: Bitmap?) : Full
    data class Ready(val bitmap: Bitmap) : Full
    data object Failed : Full
}

@Composable
private fun ViewerPage(img: ChatImage, zoom: Zoom, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val thumbKey = img.cacheKey ?: img.url?.let(NetImages::keyOf)
    val full by produceState<Full>(Full.Loading(thumbKey?.let(NetImages::cached)), img.key, img.url, img.local) {
        val local = img.local
        val url = img.url
        val b = when {
            local != null -> withContext(Dispatchers.Default) { runCatching { NetImages.decode(local.bytes, ChatImages.FULL_SIDE) }.getOrNull() }
            url != null -> NetImages.load(url, ChatImages.fullKey(img)!!, ChatImages.FULL_SIDE, context)
            else -> null
        }
        value = if (b != null) Full.Ready(b) else Full.Failed
    }
    Box(
        Modifier.fillMaxSize().testTag("chat-image-page:${img.key}")
            .pointerInput(zoom) { detectTapGestures(onTap = { onClose() }, onDoubleTap = { zoom.toggle() }) },
        contentAlignment = Alignment.Center,
    ) {
        when (val f = full) {
            is Full.Ready -> ZoomedBitmap(f.bitmap, zoom)
            is Full.Loading -> {
                f.preview?.let { ZoomedBitmap(it, zoom) }
                Spinner(28.dp)
            }
            Full.Failed -> Text("图片加载失败", style = XhType.Body.copy(color = Color.White.copy(alpha = 0.8f)))
        }
    }
}

@Composable
private fun ZoomedBitmap(bitmap: Bitmap, zoom: Zoom) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    Image(image, "图片", Modifier.fillMaxSize().zoomable(zoom, panWithOneFinger = true).testTag("chat-image-full"), contentScale = ContentScale.Fit)
}
