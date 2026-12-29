package ai.xianhuang.agent.task

import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.core.remote.RemoteHistory
import ai.xianhuang.agent.core.remote.RemoteHost
import ai.xianhuang.agent.mcp.McpRuntime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

/**
 * 「允许电脑查看历史记录」在真机上走一遍 HTTP:用 App 实际接给电脑连接的那份历史([McpRuntime] 的 history),
 * 读这台手机上已有的对话。只起一个本机回环的临时监听,不开开发者模式、不改会员资格;开关测完还原。
 * 只记条数,不把对话内容写进日志。要手机上至少有一段带运行记录的对话,没有就跳过。
 */
@RunWith(AndroidJUnit4::class)
class PhoneHistoryDeviceTest {
    private val app get() = ApplicationProvider.getApplicationContext<HuangerApp>()
    private val token = "h".repeat(43)
    private var port = 0

    private fun get(path: String): Pair<Int, JsonObject> {
        val c = URL("http://127.0.0.1:$port/api/v1$path").openConnection(Proxy.NO_PROXY) as HttpURLConnection
        c.setRequestProperty("Authorization", "Bearer $token")
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream).bufferedReader().readText()
        return code to Json.parseToJsonElement(text).jsonObject
    }

    private fun JsonObject.ids(list: String, key: String = "id") =
        getValue(list).jsonArray.mapNotNull { (it.jsonObject[key]?.jsonPrimitive)?.takeIf { p -> p.isString }?.content }

    @Test fun computerReadsRealHistoryOnlyWhileAllowed() {
        val history = McpRuntime::class.java.getDeclaredField("history").apply { isAccessible = true }.get(app.mcp) as RemoteHistory?
        assertNotNull("App 没把历史接给电脑连接", history)
        val settings = app.mcp.settings
        val before = settings.historyEnabled.value
        val host = RemoteHost(app.remoteTasks, { token }, 0, allowAllInterfaces = false, serverVersion = "test", history = history)
        try {
            host.start(); port = host.boundPort
            settings.setHistoryEnabled(false)
            assertEquals(403, get("/history/conversations").first)

            settings.setHistoryEnabled(true)
            val (code, page) = get("/history/conversations?limit=50")
            assertEquals(200, code)
            val chats = page.ids("conversations")
            var read = 0; var events = 0; var bodies = 0
            for (chat in chats) {
                val (turnsCode, turns) = get("/history/conversations/$chat?limit=50")
                if (turnsCode == 404) continue // 空对话
                assertEquals(200, turnsCode); read++
                for (run in turns.ids("turns", "run_id")) {
                    val (runCode, record) = get("/history/conversations/$chat/runs/$run?limit=50")
                    if (runCode == 404) continue // 运行记录已按保留期清掉
                    assertEquals(200, runCode)
                    events += record.getValue("events").jsonArray.size
                    chats.firstOrNull { it != chat }?.let { assertEquals("别的对话取不到这次运行", 404, get("/history/conversations/$it/runs/$run").first) }
                    val row = record.getValue("rows").jsonArray.map { it.jsonObject }.firstOrNull { it.getValue("captured").jsonPrimitive.boolean } ?: continue
                    assertEquals(200, get("/history/conversations/$chat/runs/$run/bodies/${row.getValue("id").jsonPrimitive.content}").first)
                    bodies++
                }
            }
            Log.i("PhoneHistoryDevice", "chats=${chats.size} read=$read events=$events bodies=$bodies")
            assumeTrue("这台手机没有带运行记录的对话", events > 0)

            settings.setHistoryEnabled(false)
            assertEquals("关掉立即失效", 403, get("/history/conversations/${chats.first()}").first)
        } finally {
            settings.setHistoryEnabled(before)
            host.stop()
        }
    }

    /**
     * 让真的 huanger CLI 和 MCP 客户端来连:`-e historyServeSeconds <秒,最多 600>` 才跑。只听本机回环,经 `adb forward` 连;
     * 令牌每次随机,只写在 App 自己的外部文件目录,用完删掉。到时间或那个文件被删就收。
     */
    @Test fun serveForTheComputerTools() {
        val seconds = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("historyServeSeconds")?.toLongOrNull()?.coerceAtMost(600)
        assumeTrue("没传 historyServeSeconds", seconds != null)
        val history = McpRuntime::class.java.getDeclaredField("history").apply { isAccessible = true }.get(app.mcp) as RemoteHistory?
        val settings = app.mcp.settings
        val before = settings.historyEnabled.value
        val once = (1..2).joinToString("") { java.util.UUID.randomUUID().toString().replace("-", "") }
        val host = RemoteHost(app.remoteTasks, { once }, 0, allowAllInterfaces = false, serverVersion = "test", history = history)
        val file = java.io.File(app.getExternalFilesDir(null), "history-serve.txt")
        try {
            host.start()
            settings.setHistoryEnabled(true)
            file.writeText("${host.boundPort} $once")
            val end = System.currentTimeMillis() + seconds!! * 1000
            while (System.currentTimeMillis() < end && file.exists()) Thread.sleep(500)
        } finally {
            file.delete()
            settings.setHistoryEnabled(before)
            host.stop()
        }
    }
}
