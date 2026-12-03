package ai.xianhuang.agent.task

import ai.xianhuang.agent.DeviceTaskState
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport
import ai.xianhuang.agent.cap.phone.a11y.launchableApps
import ai.xianhuang.agent.core.model.Part
import android.content.Intent
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Read-only launcher enumeration under the actual application UID and the real TaskService tool wiring. */
@RunWith(AndroidJUnit4::class)
class InstalledAppsDeviceTest {
    @Test fun listsInstalledAppsBeforeFirstPhoneLaunch() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val app = context.applicationContext as HuangerApp
        val expected = InstrumentationRegistry.getArguments().getString("expectedApps")
            ?.split(',')?.filter { it.isNotBlank() }.orEmpty()
        val direct = launchableApps(context.packageManager, context.packageName).map { it.first }.toSet()
        val application = launchableApps(app.packageManager, app.packageName).map { it.first }.toSet()
        println("PHONE_APPS uid=${Process.myUid()} target=${context.packageName} op=${context.opPackageName} app=${app.packageName} targetCount=${direct.size} appCount=${application.size} expected=$expected")
        assertTrue("application UID cannot enumerate launchers", application.isNotEmpty())
        assertTrue("missing expected installed apps: ${expected - application}", application.containsAll(expected))
        assertEquals(application, direct)
        assertFalse("another task must not be interrupted", DeviceTaskState.busy.value)
        val model = ScriptedModel().apply { intent = "ACT" }
        try {
            testTasks.modelFactory = { _, _ -> model }
            testTasks.lightModelFactory = { _, _ -> null }
            testTasks.visionModelFactory = { _, _ -> null }
            context.startActivity(Intent(context, ai.xianhuang.agent.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            TaskService.start(context, "只列出手机已安装的 App，不打开任何应用，不改变设置", "apps-test-${UUID.randomUUID()}")
            model.awaitCall()
            model.answer("""{"intent":"act","goal":"只读取已安装应用","tier":"quick"}""")
            model.awaitCall()
            model.feed("phone_list_apps", "{}")
            fun response() = Json.parseToJsonElement(model.awaitCall().messages.flatMap { it.parts }
                .filterIsInstance<Part.ToolResult>().last().content).jsonObject.also {
                    assertEquals("tool error: ${it["error"]}", JsonPrimitive(true), it["ok"])
                }
            var result = response()
            // A normal phone can have enough apps to trigger ResultCap. Follow the same
            // read_result paging exposed to the model, then compare the complete package set.
            if ("packages" !in result) {
                assertEquals("missing package list without a capped result: ${result.keys}", JsonPrimitive(true), result["truncated"])
                val id = result["resultId"]!!.jsonPrimitive.content
                val total = result["totalChars"]!!.jsonPrimitive.int
                val raw = StringBuilder()
                while (raw.length < total) {
                    model.feed("read_result", buildJsonObject {
                        put("resultId", id); put("offset", raw.length); put("maxChars", 10_000)
                    }.toString())
                    val page = response()
                    assertEquals(raw.length, page["offset"]!!.jsonPrimitive.int)
                    val text = page["text"]!!.jsonPrimitive.content
                    assertTrue("read_result made no progress", text.isNotEmpty())
                    raw.append(text)
                }
                assertEquals(total, raw.length)
                result = Json.parseToJsonElement(raw.toString()).jsonObject
            }
            val packages = result["packages"]!!.jsonArray
                .map { it.jsonPrimitive.content }.toSet()
            println("PHONE_APPS toolCount=${packages.size} expectedPresent=${packages.containsAll(expected)} display=${testTasks.agentDisplayId.value}")
            assertEquals("real tool lost installed apps", application, packages)
            assertEquals("listing must not create a display", -1, testTasks.agentDisplayId.value)
        } finally {
            TaskService.cancel(context)
            DeviceSupport.pollUntil(10_000) { DeviceTaskState.busy.value.takeIf { !it } }
            testTasks.modelFactory = TaskEnvironment.defaultModelFactory
            testTasks.lightModelFactory = TaskEnvironment.defaultLightModelFactory
            testTasks.visionModelFactory = TaskEnvironment.defaultVisionModelFactory
        }
    }
}
