package ai.xianhuang.agent.core.net

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

class FriendlyNetworkErrorsTest {
    private val friendly = FriendlyNetworkErrors { if (it == NetworkTrouble.Offline) "网络未连接" else "网络不太好" }

    @Test fun classifies() {
        assertEquals(NetworkTrouble.Offline, FriendlyNetworkErrors.classify(UnknownHostException("Unable to resolve host \"api.example.com\"")))
        assertEquals(NetworkTrouble.Offline, FriendlyNetworkErrors.classify(IOException("wrap", ConnectException("refused"))))
        assertEquals(NetworkTrouble.Slow, FriendlyNetworkErrors.classify(SocketTimeoutException("timeout")))
        assertNull(FriendlyNetworkErrors.classify(IOException("Canceled")))
        assertNull(FriendlyNetworkErrors.classify(NetworkUnavailable("x", UnknownHostException())))
    }

    @Test fun unknownHostBecomesFriendlyMessage() {
        val http = OkHttpClient.Builder().addInterceptor(friendly)
            .proxy(java.net.Proxy.NO_PROXY).dns(NoDns).build()
        val e = runCatching { http.newCall(Request.Builder().url("https://api.example.com/").build()).execute() }.exceptionOrNull()
        assertTrue(e is NetworkUnavailable)
        assertEquals("网络未连接", e!!.message)
        assertFalse(e.message!!.contains("resolve"))
        assertTrue(e.cause is UnknownHostException)
    }

    @Test fun readTimeoutSaysSlow() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val http = OkHttpClient.Builder().addInterceptor(friendly).readTimeout(300, TimeUnit.MILLISECONDS).build()
            val e = runCatching { http.newCall(Request.Builder().url(server.url("/")).build()).execute() }.exceptionOrNull()
            assertEquals("网络不太好", e?.message)
        }
    }

    @Test fun httpErrorsPassThrough() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(500))
            val http = OkHttpClient.Builder().addInterceptor(friendly).build()
            http.newCall(Request.Builder().url(server.url("/")).build()).execute().use { assertEquals(500, it.code) }
        }
    }

    @Test fun netProxyClientsGetItOutermost() {
        val before = NetProxy.networkErrors
        try {
            NetProxy.networkErrors = friendly
            val c = NetProxy { "" }.client(OkHttpClient.Builder().addInterceptor { it.proceed(it.request()) })
            assertTrue(c.interceptors.first() === friendly)
            assertEquals(1, c.interceptors.count { it === friendly })
        } finally {
            NetProxy.networkErrors = before
        }
    }

    private object NoDns : okhttp3.Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> =
            throw UnknownHostException("Unable to resolve host \"$hostname\": No address associated with hostname")
    }
}
