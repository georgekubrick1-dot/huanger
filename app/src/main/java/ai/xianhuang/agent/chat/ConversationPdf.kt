package ai.xianhuang.agent.chat

import android.app.Activity
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * 导出 PDF(移植自上游 Mika 58c031215):把对话正文排成一页 HTML,放进一个不显示的 WebView,排好版后交给系统打印,
 * 用户在系统打印界面选「另存为 PDF」。系统打印和「另存为 PDF」是安卓自带的,所有手机都有,不另带 PDF 库。
 * 只排对话页上显示的正文([ConversationStore.shownBody]:用户的话和晃儿的回复),不含操作记录、截图和模型请求;
 * 全程在本机,不上传。打印界面关掉(存了或取消)后释放 WebView。
 */
internal object ConversationPdf {
    /** 页面里用到的文字(按 App 语言取好再传进来,这里不碰资源)。 */
    class Labels(val user: String, val agent: String, val exportedAt: (String) -> String)

    /**
     * 对话正文排成的 HTML:标题、导出时间、按先后每条一段(谁说的、几点、原文)。原文按纯文本转义、保留换行,
     * 不当 HTML 解释,也不加载任何外部资源。
     */
    fun html(title: String, messages: List<BodyMessage>, labels: Labels, now: Long, locale: Locale = Locale.getDefault()): String {
        val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale)
        val body = messages.sortedWith(BodyMessage.ORDER).filter { it.text.isNotBlank() }.joinToString("\n") { m ->
            val user = m.author == "user"
            val who = if (user) labels.user else labels.agent
            val at = if (m.atMs > 0) " · " + escape(time.format(Date(m.atMs))) else ""
            "<section class=\"msg ${if (user) "user" else "agent"}\"><div class=\"who\">${escape(who)}$at</div>" +
                "<div class=\"text\">${escape(m.text.trim())}</div></section>"
        }
        return """<!DOCTYPE html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>${escape(title)}</title>
<style>
body{font-family:sans-serif;color:#222;margin:24px;line-height:1.6;font-size:14px}
h1{font-size:20px;margin:0 0 4px}
.meta{color:#888;font-size:12px;margin-bottom:20px}
.msg{margin:0 0 14px;page-break-inside:avoid}
.who{color:#888;font-size:12px;margin-bottom:2px}
.user .text{background:#f3f0ea;border-radius:8px;padding:8px 12px}
.text{white-space:pre-wrap;word-wrap:break-word}
</style></head><body>
<h1>${escape(title)}</h1>
<div class="meta">${escape(labels.exportedAt(time.format(Date(now))))}</div>
$body
</body></html>
"""
    }

    internal fun escape(s: String): String = buildString(s.length) {
        for (ch in s) when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(ch)
        }
    }

    /** 打印中的 WebView:打印界面关掉前一直留着引用,免得排版途中被回收。 */
    private val printing = mutableSetOf<WebView>()

    /** 在 [activity] 上排版 [html] 并打开系统打印界面;在主线程调。[jobName] 是打印任务名(也是另存时的默认文件名)。 */
    fun print(activity: Activity, html: String, jobName: String) {
        val webView = WebView(activity)
        webView.settings.javaScriptEnabled = false
        webView.settings.allowFileAccess = false
        webView.settings.allowContentAccess = false
        webView.settings.blockNetworkLoads = true
        printing += webView
        var started = false
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest): Boolean = true

            override fun onPageFinished(view: WebView, url: String?) {
                if (started) return
                started = true
                val inner = view.createPrintDocumentAdapter(jobName)
                val adapter = object : PrintDocumentAdapter() {
                    override fun onStart() = inner.onStart()

                    override fun onLayout(
                        oldAttributes: PrintAttributes?,
                        newAttributes: PrintAttributes,
                        cancellationSignal: CancellationSignal?,
                        callback: LayoutResultCallback,
                        extras: Bundle?,
                    ) = inner.onLayout(oldAttributes, newAttributes, cancellationSignal, callback, extras)

                    override fun onWrite(
                        pages: Array<out PageRange>,
                        destination: ParcelFileDescriptor,
                        cancellationSignal: CancellationSignal?,
                        callback: WriteResultCallback,
                    ) = inner.onWrite(pages, destination, cancellationSignal, callback)

                    override fun onFinish() {
                        inner.onFinish()
                        printing -= view
                        view.destroy()
                    }
                }
                runCatching {
                    activity.getSystemService(PrintManager::class.java)
                        .print(jobName, adapter, PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build())
                }.onFailure { printing -= view; view.destroy() }
            }
        }
        webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
    }

    /** 打印任务名 / 默认文件名:对话标题去掉文件名里不能有的字符,过长截断;标题空时用 [fallback]。 */
    fun jobName(title: String, fallback: String): String {
        val clean = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(MAX_NAME)
        return clean.ifEmpty { fallback }
    }

    private const val MAX_NAME = 60
}
