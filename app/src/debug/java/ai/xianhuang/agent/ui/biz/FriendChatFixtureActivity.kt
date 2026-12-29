package ai.xianhuang.agent.ui.biz

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import ai.xianhuang.agent.ui.theme.HuangerTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 只在 debug 包里有:私聊页(真实的 [ChatThreadPage])配一份固定的会话,对方发来两张图、我发出一张、
 * 一张发送中、一张发送失败。图都是本机画的、存在 cacheDir,不发网络、不登录。
 *
 *   adb shell am start -n xianhuang.mobile.dev/ai.xianhuang.agent.ui.biz.FriendChatFixtureActivity
 */
class FriendChatFixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val thread = FriendChatFixture.thread(this)
        setContent {
            HuangerTheme(reduceMotion = true) {
                ChatThreadPage(thread, onBack = ::finish, open = {}, pickImage = {})
            }
        }
    }
}

object FriendChatFixture {
    const val PEER = "peer-1"
    const val ME = "me-id"

    /** 画一张带字的渐变图,存成 JPEG,返回 file:// 地址和字节。 */
    fun picture(context: Context, name: String, label: String, from: Int, to: Int, w: Int = 1200, h: Int = 900): Pair<String, ByteArray> {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), from, to, Shader.TileMode.CLAMP) })
        val grid = Paint().apply { color = Color.argb(60, 255, 255, 255); strokeWidth = 3f }
        for (x in 0..w step 100) canvas.drawLine(x.toFloat(), 0f, x.toFloat(), h.toFloat(), grid)
        for (y in 0..h step 100) canvas.drawLine(0f, y.toFloat(), w.toFloat(), y.toFloat(), grid)
        canvas.drawText(label, w / 2f, h / 2f + 40f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 120f; textAlign = Paint.Align.CENTER; isFakeBoldText = true })
        val bytes = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        val f = File(File(context.cacheDir, "fx-friend-chat").also { it.mkdirs() }, "$name.jpg").also { it.writeBytes(bytes) }
        return "file://${f.absolutePath}" to bytes
    }

    fun bubbles(context: Context): List<ChatBubble> {
        val (u1, _) = picture(context, "peer-1", "对方 · 西湖", Color.rgb(253, 103, 21), Color.rgb(255, 196, 120))
        val (u2, _) = picture(context, "peer-2", "对方 · 龙井", Color.rgb(34, 139, 94), Color.rgb(160, 220, 170), 900, 1200)
        val (u3, _) = picture(context, "mine-1", "我 · 晚饭", Color.rgb(60, 90, 200), Color.rgb(150, 190, 255))
        val (_, b4) = picture(context, "mine-sending", "发送中", Color.rgb(120, 80, 160), Color.rgb(220, 180, 240))
        val (_, b5) = picture(context, "mine-failed", "发送失败", Color.rgb(170, 50, 50), Color.rgb(250, 160, 140))
        fun img(id: String, seq: Long, sender: String, url: String) = ChatBubble(MessageItem(id, null, sender, seq, "[图片]", imageUrl = url, imageMediaId = "m-$id"), mine = sender == ME)
        fun text(id: String, seq: Long, sender: String, t: String) = ChatBubble(MessageItem(id, null, sender, seq, t), mine = sender == ME)
        return listOf(
            text("t1", 1, PEER, "周末去西湖拍的，给你看看"),
            img("i1", 2, PEER, u1),
            img("i2", 3, PEER, u2),
            text("t2", 4, ME, "好看！我这边晚饭"),
            img("i3", 5, ME, u3),
            ChatBubble(MessageItem(null, "cid-sending", ME, Long.MAX_VALUE, "[图片]"), mine = true, send = SendStatus.Sending, localImage = LocalImage(b4, "image/jpeg")),
            ChatBubble(MessageItem(null, "cid-failed", ME, Long.MAX_VALUE, "[图片]"), mine = true, send = SendStatus.Failed, localImage = LocalImage(b5, "image/jpeg")),
        )
    }

    fun thread(context: Context): ChatThreadView = FakeThread(bubbles(context))

    /** 固定数据的会话:不发网络,发送、重发、已读全是空操作。 */
    class FakeThread(initial: List<ChatBubble>) : ChatThreadView {
        override val conversation: StateFlow<Loadable<ConversationItem>> =
            MutableStateFlow(Loadable.Ready(ConversationItem(id = "c-fx", title = "小晃", avatarUrl = null, peerAccountId = PEER, preview = null, lastAt = null, unread = 0, canSend = true)))
        override val bubbles = MutableStateFlow(initial)
        override val history: StateFlow<PageState<*>> = MutableStateFlow(PageState<MessageItem>(endReached = true))
        override val notice: StateFlow<String?> = MutableStateFlow(null)
        override fun noticeShown() {}
        override fun load() {}
        override fun loadOlder() {}
        override fun retryHistory() {}
        override fun sendText(raw: String) = false
        override fun sendImage(image: PickedImage) {}
        override fun retry(clientMessageId: String) {}
        override fun markRead() {}
    }
}
