package ai.xianhuang.agent.core.cap.web

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 短写 / 整数 / 八进制 IPv4 也是本机或内网地址,不能绕过下载前的字面 IP 检查(移植上游 #548)。 */
class DownloadShortIpv4Test {
    @Test fun shortIntegerAndOctalIpv4LiteralsAreRefused() {
        for (u in listOf(
            "http://127.1/", "http://2130706433/", "http://0300.0250.0.1/",
            "http://192.168.1/", "http://10.1/", "http://169.254.169.254/",
        )) assertNotNull(u, DownloadAddressPolicy.refusal(u))
    }

    @Test fun guardedDnsRefusesShortLiteralsBeforeLookup() {
        val dns = DownloadAddressPolicy.guardedDns(object : okhttp3.Dns {
            override fun lookup(hostname: String) = error("must not reach DNS for $hostname")
        })
        for (h in listOf("127.1", "2130706433", "0300.0250.0.1")) {
            assertTrue(h, runCatching { dns.lookup(h) }.exceptionOrNull() is DownloadAddressPolicy.BlockedAddress)
        }
    }

    @Test fun ordinaryDomainsAndPublicLiteralsStillPass() {
        for (u in listOf("https://example.com/a.pdf", "http://8.8.8.8/x", "http://172.32.0.1/")) {
            assertNull(u, DownloadAddressPolicy.refusal(u))
        }
    }
}
