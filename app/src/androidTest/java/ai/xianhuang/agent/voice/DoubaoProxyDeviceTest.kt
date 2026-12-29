package ai.xianhuang.agent.voice

import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.xianhuang.agent.core.net.NetProxy
import ai.xianhuang.agent.core.trigger.ConditionOutcome
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** 豆包语音在真机上经「网络代理」连:用正式代码那条连接,临时把代理指到本机一个假代理,看它有没有来要隧道。不带真凭据,不连外网。 */
@RunWith(AndroidJUnit4::class)
class DoubaoProxyDeviceTest {
    @Test fun speechConnectsThroughTheNetworkProxy() {
        val first = AtomicReference<String>()
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val accept = thread {
            runCatching {
                server.accept().use { s ->
                    first.set(s.getInputStream().bufferedReader().readLine())
                    s.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".toByteArray())
                }
            }
        }
        val shared = NetProxy.shared
        val before = NetProxy.sharedSource
        try {
            NetProxy.sharedSource = { "http://127.0.0.1:${server.localPort}" }
            shared.changed()
            runBlocking {
                withTimeoutOrNull(15_000) {
                    runCatching { DoubaoTransport().connect(DoubaoCredentials(apiKey = "not-a-real-key"), DoubaoProtocol.resources.first()) }
                }
            }
            accept.join(2_000)
            assertTrue("代理收到的第一行:${first.get()}", first.get().orEmpty().startsWith("CONNECT "))
        } finally {
            NetProxy.sharedSource = before
            shared.changed()
            server.close()
        }
    }

    @Test fun conditionAnswerWithASentenceBeforeTheJson() {
        val r = ConditionOutcome.parse("我查过了:\n```json\n{\"met\":true,\"evidence\":\"降到 620\"}\n```\n以上。")
        assertEquals(ConditionOutcome.Checked(true, "降到 620"), r)
    }
}
