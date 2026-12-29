package ai.xianhuang.agent.core.cap.web

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * 下载能取哪些地址:先过 [WebUrlPolicy.checkNavigable](与 web_navigate 同一条规则),再不许本机、局域网与保留地址。
 * 下载是 App 自己在后台发请求,页面借它就能摸到手机所在局域网里的设备,所以比打开网页更严。
 * 每一次跳转、每一次域名解析都按这条规则查([guardedDns] 挡住解析到内网的域名)。
 */
object DownloadAddressPolicy {
    /** 不能取的原因;能取为 null。 */
    fun refusal(url: String): String? {
        WebUrlPolicy.checkNavigable(url)?.let { return it }
        val host = url.toHttpUrlOrNull()?.host ?: return "not a web address"
        return if (blockedHost(host)) "$host is a local or private network address" else null
    }

    /** 本机或局域网的名字,或字面上就是内网/保留的 IP。普通域名要等解析后由 [guardedDns] 判。 */
    fun blockedHost(host: String): Boolean {
        val h = host.trim().trimEnd('.').lowercase().removePrefix("[").removeSuffix("]")
        if (h.isEmpty() || h == "localhost" || LOCAL_SUFFIXES.any { h.endsWith(it) }) return true
        if (!IPV4.matches(h) && ':' !in h) return false
        // 字面 IP:getByName 不查 DNS
        val a = runCatching { InetAddress.getByName(h) }.getOrNull() ?: return true
        return blockedAddress(a)
    }

    fun blockedAddress(a: InetAddress): Boolean {
        if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return true
        val b = a.address
        return when (a) {
            is Inet4Address -> blockedV4(b)
            is Inet6Address -> {
                val u0 = b[0].toInt() and 0xff
                // fc00::/7 唯一本地;::ffff:a.b.c.d 与 64:ff9b::/96 内嵌的 IPv4 按 IPv4 判
                (u0 and 0xfe) == 0xfc ||
                    (b.copyOfRange(0, 10).all { it == 0.toByte() } && b[10] == 0xff.toByte() && b[11] == 0xff.toByte() && blockedV4(b.copyOfRange(12, 16))) ||
                    (b.copyOfRange(0, 12).contentEquals(NAT64) && blockedV4(b.copyOfRange(12, 16)))
            }
            else -> true
        }
    }

    private fun blockedV4(b: ByteArray): Boolean {
        val o0 = b[0].toInt() and 0xff
        val o1 = b[1].toInt() and 0xff
        return o0 == 0 || o0 == 10 || o0 == 127 || o0 >= 224 ||
            (o0 == 100 && o1 in 64..127) || (o0 == 169 && o1 == 254) || (o0 == 172 && o1 in 16..31) ||
            (o0 == 192 && o1 == 168) || (o0 == 192 && o1 == 0 && (b[2].toInt() and 0xff) == 0) || (o0 == 198 && o1 in 18..19)
    }

    /**
     * 解析到的地址里有一个是内网/保留地址就整个拒绝([BlockedAddress],消息里写明是哪个地址)。
     * 例外:域名解析出 fake-ip 段([fakeIp])放行。手机开着 fake-ip 代理(Clash/mihomo、sing-box、Surge 等)时
     * 所有域名都解析到这些段里,连接由代理按域名转出去,摸不到局域网;拦掉它这类手机上一个文件也下不了
     * (eval068 web-download-pdf、web-sandbox-csv/pdf 都是 blocked_address)。字面写这些地址的仍拒绝。
     */
    fun guardedDns(delegate: Dns = Dns.SYSTEM): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (blockedHost(hostname)) throw BlockedAddress(hostname, null)
            val all = delegate.lookup(hostname)
            all.firstOrNull { blockedAddress(it) && !fakeIp(it) }?.let { throw BlockedAddress(hostname, it.hostAddress) }
            return all
        }
    }

    /**
     * fake-ip 代理给域名分的地址段:IPv4 198.18.0.0/15(RFC 2544 测速段);IPv6 fc00::/8(唯一本地里局域网自己分配的是
     * fd00::/8,fc00::/8 没有真实局域网在用)和 fdfe:dcba:9876::/64(mihomo/Clash 默认的 IPv6 假地址段)。
     */
    fun fakeIp(a: InetAddress): Boolean {
        val b = a.address
        return when (a) {
            is Inet4Address -> (b[0].toInt() and 0xff) == 198 && (b[1].toInt() and 0xff) in 18..19
            is Inet6Address -> (b[0].toInt() and 0xff) == 0xfc || b.copyOfRange(0, 8).contentEquals(FAKE_IP6)
            else -> false
        }
    }

    /** [address] 是解析出来、被拦下的那个地址;主机名本身就被拦时为 null。 */
    class BlockedAddress(val host: String, val address: String?) : UnknownHostException(
        if (address == null) "$host is a local or private network address" else "$host resolves to $address, a local or private network address",
    )

    // getByName 还认 127.1 / 2130706433 / 0300.0250.0.1 这类短写、整数、八进制 IPv4;
    // 只由数字和点组成的主机都当字面 IP 交给它解析,再按解析结果判内网,别让短写绕过这道检查。
    private val IPV4 = Regex("^[0-9]+(?:\\.[0-9]+)*$")
    private val LOCAL_SUFFIXES = listOf(".localhost", ".local", ".lan", ".home.arpa", ".internal", ".intranet")
    private val NAT64 = byteArrayOf(0, 0x64, 0xff.toByte(), 0x9b.toByte(), 0, 0, 0, 0, 0, 0, 0, 0)
    private val FAKE_IP6 = byteArrayOf(0xfd.toByte(), 0xfe.toByte(), 0xdc.toByte(), 0xba.toByte(), 0x98.toByte(), 0x76, 0, 0)
}
