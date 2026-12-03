package ai.xianhuang.agent.core.net

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 连不上网时给用户看的那句话已经换好的网络错误;[cause] 是原始异常(代理归类、日志照旧能看到)。
 * 界面直接显示 [message] 即可,不会再出现「Unable to resolve host …」这类系统原话。
 */
class NetworkUnavailable(message: String, cause: IOException) : IOException(message, cause)

/** 断网/超时分两种说法,文字由 App 按界面语言给。 */
enum class NetworkTrouble { Offline, Slow }

/**
 * 放在 OkHttp 客户端最外层:请求没发出去或没收到回复(断网、找不到主机、连不上、超时、TLS 握手断了)时,
 * 把系统原话换成 [text] 给的、按界面语言写的一句话,抛 [NetworkUnavailable]。取消请求不动(照旧是原异常)。
 */
class FriendlyNetworkErrors(private val text: (NetworkTrouble) -> String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response =
        try {
            chain.proceed(chain.request())
        } catch (e: IOException) {
            val trouble = classify(e) ?: throw e
            if (chain.call().isCanceled()) throw e
            throw NetworkUnavailable(runCatching { text(trouble) }.getOrElse { e.message.orEmpty() }, e)
        }

    companion object {
        /** 哪一类网络问题;不是网络问题(已经换过的、取消、读写本地出错之类)为 null。 */
        fun classify(e: IOException): NetworkTrouble? {
            if (e is NetworkUnavailable) return null
            val chain = generateSequence(e as Throwable) { it.cause }.take(6).toList()
            return when {
                chain.any { it is UnknownHostException || it is ConnectException || it is NoRouteToHostException } -> NetworkTrouble.Offline
                chain.any { it is SocketTimeoutException } -> NetworkTrouble.Slow
                chain.any { it is SSLException } -> NetworkTrouble.Slow
                chain.any { it is InterruptedIOException && it.message.orEmpty().contains("timeout", true) } -> NetworkTrouble.Slow
                else -> null
            }
        }
    }
}
