package ai.xianhuang.agent.ui

import android.content.Intent
import android.net.Uri
import android.os.Build

/**
 * 别的 App 经系统分享发来的内容:[text] 是分享的文字或链接(带标题时标题在前),[uris] 是分享的图片、文件。
 * 放进新对话:文字填进输入框(后面空一行等用户写要做什么),文件挂在输入框上方,随这句话一起发出。
 */
data class ShareIn(val text: String, val uris: List<String>) {
    /** 填进输入框的样子:分享的内容,空一行,光标停在后面让用户补一句需求。 */
    fun draft(): String = if (text.isBlank()) "" else text.trim() + "\n\n"

    companion object {
        /** 文字最长留多少字(超长的网页正文分享截断,模型要细看可以打开链接)。 */
        const val MAX_TEXT = 4000

        fun from(intent: Intent?): ShareIn? {
            intent ?: return null
            if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return null
            val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
            val body = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            val uris = streams(intent).map(Uri::toString)
            return of(subject, body, uris)
        }

        /** 纯逻辑部分(单测用):标题和正文去重拼起来,截断过长的文字。 */
        fun of(subject: String, body: String, uris: List<String>): ShareIn? {
            val text = when {
                subject.isEmpty() -> body
                body.isEmpty() -> subject
                body.startsWith(subject) || subject in body -> body
                else -> "$subject\n$body"
            }.take(MAX_TEXT)
            if (text.isBlank() && uris.isEmpty()) return null
            return ShareIn(text, uris.distinct().take(9))
        }

        @Suppress("DEPRECATION")
        private fun streams(intent: Intent): List<Uri> = when (intent.action) {
            Intent.ACTION_SEND_MULTIPLE -> if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                else intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> listOfNotNull(if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_STREAM))
        }
    }
}
