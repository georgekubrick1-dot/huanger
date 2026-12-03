package ai.xianhuang.agent.account

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceHeaderInterceptorTest {
    private val server = MockWebServer().apply { start() }

    @After fun tearDown() = server.shutdown()

    private fun send(host: String?, header: String?, preset: String? = null): String? {
        server.enqueue(MockResponse())
        val client = OkHttpClient.Builder().addInterceptor(DeviceHeaderInterceptor({ host }, { header })).build()
        val req = Request.Builder().url(server.url("/v1/huanger/records/backups")).apply { preset?.let { header(DeviceContext.HEADER, it) } }.build()
        client.newCall(req).execute().close()
        return server.takeRequest().getHeader(DeviceContext.HEADER)
    }

    @Test fun addsHeaderForBackendHost() = assertEquals("did=abc;a11y_fix=none", send(server.hostName, "did=abc;a11y_fix=none"))

    @Test fun leavesOtherHostsAlone() = assertNull(send("example.com", "did=abc"))

    @Test fun keepsHeaderAlreadyOnRequest() = assertEquals("did=own", send(server.hostName, "did=abc", preset = "did=own"))

    @Test fun skipsWhenHeaderUnavailable() = assertNull(send(server.hostName, null))
}
