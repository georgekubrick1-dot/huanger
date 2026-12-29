package ai.xianhuang.agent.account

import ai.xianhuang.agent.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 同意隐私政策之前,发往闲晃后端的设备头只带版本号;安装标识、机型、无障碍等状态同意之后才带。 */
class DeviceContextConsentTest {
    private val full = linkedMapOf("device" to "Xiaomi 23127PN0CC", "did" to "abc123", "a11y" to "on", "app" to "0.7.3.8", "tz" to "Asia/Shanghai")

    @Test fun beforeConsentOnlyTheVersion() {
        var read = 0
        val h = DeviceContext.headerFor(consented = false) { read++; full }
        assertEquals("app=" + java.net.URLEncoder.encode(BuildConfig.VERSION_NAME, "UTF-8"), h)
        // 没同意时连读都不读:安装标识不生成,无障碍、助手、通知状态不查
        assertEquals(0, read)
        for (key in listOf("did=", "device=", "android=", "a11y", "shell=", "notify=", "lang=", "tz=")) assertTrue(h, key !in h)
    }

    @Test fun afterConsentTheFullState() {
        assertEquals("device=Xiaomi%2023127PN0CC;did=abc123;a11y=on;app=0.7.3.8;tz=Asia%2FShanghai",
            DeviceContext.headerFor(consented = true) { full })
    }

    /** 所有加设备头的地方(拦截器、官方模型请求头)都经 header(),header() 先问 PrivacyGate。 */
    @Test fun everyPathGoesThroughTheGate() {
        val src = File("src/main/java/ai/xianhuang/agent/account/DeviceContext.kt").readText()
        assertTrue(src.contains("return headerFor(PrivacyGate.granted(app)) { fields(app) }"))
        assertTrue(src.contains("if (official(p)) mapOf(HEADER to header(context)) else emptyMap()"))
        assertEquals("安装标识只在 fields 里取", 1, Regex("""installId\(app\)""").findAll(src).count())
        val account = File("src/main/java/ai/xianhuang/agent/account/HuangerAccount.kt").readText()
        assertTrue(account.contains("deviceHeader = { DeviceContext.header(app) }"))
        // 别处不自己拼设备头、不绕过 header() 取安装标识
        val main = File("src/main/java")
        val others = main.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "DeviceContext.kt" }
            .filter { f -> f.readText().let { "DeviceContext.installId(" in it || "\"did\" to" in it } }.map { it.name }.toList()
        assertEquals(emptyList<String>(), others)
    }
}
