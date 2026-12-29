package ai.xianhuang.agent.core.cap.web

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress

class DownloadAddressPolicyTest {
    @Test fun localAndPrivateAddressesAreRefused() {
        for (u in listOf(
            "http://localhost/x", "http://LOCALHOST./x", "http://printer.local/x", "http://a.localhost/x", "http://nas.lan/",
            "http://127.0.0.1/x", "http://127.9.9.9/", "http://10.1.2.3/", "http://172.16.0.1/", "http://172.31.255.255/",
            "http://192.168.1.1/", "http://169.254.169.254/latest/meta-data", "http://100.64.0.1/", "http://0.0.0.0/",
            "http://[::1]/", "http://[fe80::1]/", "http://[fd00::1]/", "http://[::ffff:192.168.0.1]/", "http://224.0.0.1/",
        )) assertNotNull(u, DownloadAddressPolicy.refusal(u))
    }

    @Test fun publicAddressesPass() {
        for (u in listOf("https://example.com/a.pdf", "http://8.8.8.8/x", "https://[2606:4700::1111]/", "http://172.32.0.1/", "http://11.0.0.1/")) {
            assertNull(u, DownloadAddressPolicy.refusal(u))
        }
    }

    @Test fun sameRuleAsNavigationFirst() {
        assertNotNull(DownloadAddressPolicy.refusal("file:///data/data/x"))
        assertNotNull(DownloadAddressPolicy.refusal("intent://x#Intent;package=a.b;end"))
        assertNotNull(DownloadAddressPolicy.refusal("javascript:alert(1)"))
    }

    @Test fun namesThatResolveToThePrivateNetworkAreRefusedAtLookup() {
        val fake = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = when (hostname) {
                "rebind.example" -> listOf(InetAddress.getByName("93.184.216.34"), InetAddress.getByName("192.168.0.10"))
                else -> listOf(InetAddress.getByName("93.184.216.34"))
            }
        }
        val dns = DownloadAddressPolicy.guardedDns(fake)
        assertEquals(1, dns.lookup("example.com").size)
        try { dns.lookup("rebind.example"); fail("private address passed") } catch (e: DownloadAddressPolicy.BlockedAddress) { }
        try { dns.lookup("localhost"); fail("localhost passed") } catch (e: DownloadAddressPolicy.BlockedAddress) { }
    }

    @Test fun fakeIpProxyAnswersPassButLiteralBenchmarkAddressesDoNot() {
        val proxy = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = listOf(InetAddress.getByName("198.18.6.28"))
        }
        assertEquals(1, DownloadAddressPolicy.guardedDns(proxy).lookup("www.w3.org").size)
        assertNotNull(DownloadAddressPolicy.refusal("http://198.18.6.28/dummy.pdf"))
        assertFalse(DownloadAddressPolicy.fakeIp(InetAddress.getByName("198.20.0.1")))
    }

    @Test fun addressClasses() {
        assertTrue(DownloadAddressPolicy.blockedAddress(InetAddress.getByName("198.18.0.1")))
        assertFalse(DownloadAddressPolicy.blockedAddress(InetAddress.getByName("1.1.1.1")))
        assertTrue(DownloadAddressPolicy.blockedAddress(InetAddress.getByName("64:ff9b::a00:1"))) // NAT64 里的 10.0.0.1
    }

    /**
     * 代理 Fake-IP 模式给公网域名的假地址:IPv4 198.18.0.0/15、IPv6 fc00::/8 与 fdfe:dcba:9876::/64 经域名解析得到时放行;
     * 字面写这些地址的照旧拒绝(闲晃原有规则);真正的局域网与本机照旧拦。
     */
    @Test fun fakeIpRangesPassThroughDnsButLanAndLoopbackStayBlocked() {
        for (a in listOf("198.18.0.1", "198.19.0.7", "fc00::2", "fc00:0:3fff::1", "fdfe:dcba:9876::1", "::ffff:198.18.0.5")) {
            assertTrue(a, DownloadAddressPolicy.fakeIp(InetAddress.getByName(a)))
        }
        for (a in listOf(
            "10.0.0.1", "172.16.0.1", "192.168.1.1", "169.254.1.1", "100.64.0.1", "127.0.0.1", "0.0.0.0",
            "::1", "fe80::1", "fd00::1", "fd12:3456:789a::1", "fdfe:dcba:9877::1", "::ffff:10.0.0.1",
        )) {
            val addr = InetAddress.getByName(a)
            assertTrue(a, DownloadAddressPolicy.blockedAddress(addr) && !DownloadAddressPolicy.fakeIp(addr))
        }
        val fakeIp = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                listOf(InetAddress.getByName("198.18.0.42"), InetAddress.getByName("fdfe:dcba:9876::2"), InetAddress.getByName("fc00::9"))
        }
        assertEquals(3, DownloadAddressPolicy.guardedDns(fakeIp).lookup("httpbin.org").size)
        assertNotNull(DownloadAddressPolicy.refusal("http://[fdfe:dcba:9876::2]/x"))
        assertNotNull(DownloadAddressPolicy.refusal("http://[fc00::9]/x"))
    }

    @Test fun refusalNamesTheBlockedAddress() {
        val lan = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = listOf(InetAddress.getByName("192.168.0.10"))
        }
        try {
            DownloadAddressPolicy.guardedDns(lan).lookup("rebind.example"); fail("private address passed")
        } catch (e: DownloadAddressPolicy.BlockedAddress) {
            assertTrue(e.message, "rebind.example" in e.message.orEmpty() && "192.168.0.10" in e.message.orEmpty())
        }
        assertTrue(DownloadAddressPolicy.refusal("http://10.1.2.3/x").orEmpty().contains("10.1.2.3"))
    }
}
