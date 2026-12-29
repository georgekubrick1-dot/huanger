package ai.xianhuang.agent.rn

import ai.xianhuang.agent.core.agenda.*
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.trigger.TriggerSnapshot
import ai.xianhuang.agent.rn.spec.NativeXhHostSpec
import ai.xianhuang.agent.ui.biz.RnPlans
import android.app.Application
import com.facebook.react.BaseReactPackage
import com.facebook.react.PackageList
import com.facebook.react.ReactNativeApplicationEntryPoint
import com.facebook.react.bridge.*
import com.facebook.react.defaults.DefaultReactHost
import com.facebook.react.module.model.ReactModuleInfo
import com.facebook.react.module.model.ReactModuleInfoProvider

/** Instrumentation-only bridge. No account, disk, HTTP, alarms, navigation or payment side effects. */
internal class AgendaFixtureHost(context: ReactApplicationContext, private val data: FixtureData) : NativeXhHostSpec(context) {
    companion object {
        var empty = false
        val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val bridgeEvents = java.util.concurrent.CopyOnWriteArrayList<String>()
        @Volatile var preflightJson: String? = null
        @Volatile var resolvedJson: String? = null
        @Volatile var bridgeError: Throwable? = null

        fun assertSnapshot(json: String, empty: Boolean, expectedLabels: Map<String, String>) {
            val snapshot = org.json.JSONObject(json)
            val labels = snapshot.getJSONObject("labels")
            check(expectedLabels.isNotEmpty())
            expectedLabels.forEach { (key, expected) ->
                check(expected.isNotBlank()) { "Empty target resource: $key" }
                check(labels.getString(key) == expected) { "Target resource mismatch for $key: $labels" }
            }
            val agenda = snapshot.getJSONArray("agenda")
            val schedules = snapshot.getJSONArray("schedules")
            if (empty) {
                check(agenda.length() == 0 && schedules.length() == 0)
            } else {
                check(agenda.length() == 1 && schedules.length() == 1)
                check(agenda.getJSONObject(0).getString("id") == "fixture-ready")
                check(agenda.getJSONObject(0).getString("title") == "合成待用餐券")
                check(schedules.getJSONObject(0).getString("id") == "fixture-reminder")
                check(schedules.getJSONObject(0).getString("title") == "合成本地提醒")
                check(schedules.getJSONObject(0).getString("line").isNotBlank())
            }
        }

        fun install(app: Application, expectedLabels: Map<String, String>): AutoCloseable {
            calls.clear(); bridgeEvents.clear()
            preflightJson = null; resolvedJson = null; bridgeError = null
            val data = FixtureData(empty)
            // Same real memory stores/RnPlans instance later supplied to the actual native bridge.
            preflightJson = data.plans.snapshot().toString()
            assertSnapshot(requireNotNull(preflightJson), empty, expectedLabels)
            ReactNativeApplicationEntryPoint.loadReactNative(app)
            val field = RnHost::class.java.getDeclaredField("host").apply { isAccessible = true }
            check(field.get(RnHost) == null) { "Use a fresh instrumentation process; refusing to replace an existing RN host" }
            val defaultField = DefaultReactHost::class.java.getDeclaredField("reactHost").apply { isAccessible = true }
            check(defaultField.get(DefaultReactHost) == null) { "Existing default RN host: run each fixture method in a fresh process" }
            val packages = PackageList(app).packages.filterNot { it is XhPackage } + object : BaseReactPackage() {
                override fun getModule(name: String, context: ReactApplicationContext): NativeModule? =
                    if (name == NAME) AgendaFixtureHost(context, data) else null
                override fun getReactModuleInfoProvider() = ReactModuleInfoProvider {
                    mapOf(NAME to ReactModuleInfo(NAME, AgendaFixtureHost::class.java.name, false, false, false, true))
                }
            }
            val host = DefaultReactHost.getDefaultReactHost(app, packages, "index", "index.android.bundle", useDevSupport = false,
                exceptionHandler = { throw AssertionError("Fixture RN fatal error", it) })
            field.set(RnHost, host)
            return AutoCloseable {
                host.destroy("agenda instrumentation finished", null).waitForCompletion()
                field.set(RnHost, null)
                defaultField.set(DefaultReactHost, null)
            }
        }
    }
    internal class FixtureData(empty: Boolean) {
        private val now = System.currentTimeMillis()
        private val agenda = MemoryAgendaStore(if (empty) emptyList() else listOf(
            AgendaItem("fixture-ready", "synthetic-thread", title = "合成待用餐券", createdAtMs = now,
                businessKind = AgendaBusinessKind.ORDER, status = AgendaStatus.READY_TO_USE,
                expiresAtMs = now - 1, syncState = AgendaSyncState.CONFLICT)))
        private var triggers = if (empty) emptyList() else listOf(TriggerDefinition("fixture-reminder", "synthetic-thread",
            "合成本地提醒", nextAtMs = now + 3600000, reminderText = "合成本地提醒"))
        val plans = RnPlans(read = { TriggerSnapshot(triggers, emptyList()) }, exact = { true }, agenda = agenda,
            changeEnabled = { id, on -> calls.add("enabled:$id:$on"); triggers = triggers.map { if (it.id == id) it.copy(enabled = on) else it } },
            delete = { id -> triggers = triggers.filterNot { it.id == id } },
            changeTime = { id, at -> calls.add("time:$id"); triggers = triggers.map { if (it.id == id) it.copy(nextAtMs = at) else it } },
            executeNow = { error("Fixture refuses execution") })
    }
    private val plans get() = data.plans
    private val schemeListener: () -> Unit = { emitOnColorSchemeChange(RnBridge.scheme()) }

    override fun initialize() {
        super.initialize()
        RnBridge.addSchemeListener(schemeListener)
    }
    override fun invalidate() {
        RnBridge.removeSchemeListener(schemeListener)
        super.invalidate()
    }
    private fun result(p: Promise, block: () -> Any?) { try { p.resolve(block()) } catch (e: Exception) { p.reject("fixture_error", e.message, e) } }
    override fun getConfig(): WritableMap = Arguments.createMap().apply {
        putString("apiRoot", "https://fixture.invalid"); putString("huangerApi", "https://fixture.invalid/v1/huanger")
        putString("appVersion", "synthetic"); putString("buildType", "androidTest"); putString("packageName", reactApplicationContext.packageName)
    }
    override fun getColorScheme() = RnBridge.scheme()
    override fun getSession(): WritableMap = Arguments.createMap().apply { putBoolean("signedIn", false); putNull("accountId"); putNull("phoneMasked") }
    override fun getAccessToken(forceRefresh: Boolean, p: Promise) { p.resolve(null) }
    override fun getPoints(refresh: Boolean, p: Promise) { p.resolve(null) }
    override fun request(method: String, path: String, body: String?, p: Promise) {
        calls.add("http:$method:$path")
        check(method == "GET") { "Fixture refuses writes" }
        p.resolve(Arguments.createMap().apply { putInt("status", 200); putString("body", "{\"items\":[],\"nextCursor\":null}") })
    }
    override fun requestWithHeaders(method: String, path: String, body: String?, headers: String, p: Promise) = request(method, path, body, p)
    override fun requestImage(path: String, p: Promise) { p.resolve(Arguments.createMap().apply { putInt("status", 404); putString("body", "") }) }
    override fun cacheProfileCover(url: String, p: Promise) { p.resolve(null) }
    override fun getLocation(p: Promise) { p.resolve(null) }
    override fun pickImage(p: Promise) { p.resolve(null) }
    override fun takePhoto(p: Promise) { p.reject("fixture", "camera disabled") }
    override fun uploadImage(uri: String, purpose: String, p: Promise) { p.reject("fixture", "disabled") }
    override fun getTipSpot(p: Promise) { p.resolve(null) }
    override fun pickVideo(p: Promise) { p.resolve(null) }
    override fun uploadVideoPart(handle: String, partNumber: Double, partSize: Double, url: String, p: Promise) { p.reject("fixture", "disabled") }
    override fun memberAction(action: String) { error("disabled") }
    override fun chatCardEvent(token: String, event: String, value: Double) { calls.add("card:$event") }
    override fun openPage(page: String) { calls.add("page:$page") }
    override fun openRnPage(component: String, propsJson: String) { error("disabled") }
    override fun goBack() { calls.add("back") }
    override fun openHuanger() { calls.add("huanger") }
    override fun askHuanger(text: String) { calls.add("ask") }
    override fun sendToHuanger(text: String) { calls.add("send") }
    override fun openConversation(id: String) { calls.add("conversation:$id") }
    override fun openConversationAt(conversationId: String, focus: String) { openConversation(conversationId) }
    override fun openSettings() { calls.add("settings") }
    override fun openExternal(url: String) { error("Fixture refuses external URLs") }
    override fun toast(message: String) { calls.add("toast:$message") }
    override fun refreshUnread() { calls.add("unread") }
    override fun recordUiAction(event: String) { calls.add("uiAction:$event") }
    override fun getDeliveredReminders(p: Promise) { p.resolve("[]") }
    override fun readCache(key: String, p: Promise) { p.resolve(null) }
    override fun writeCache(key: String, json: String, p: Promise) { p.resolve(false) }
    override fun getPlans(p: Promise) {
        bridgeEvents.add("getPlans call module=$NAME package=${reactApplicationContext.packageName} context=${reactApplicationContext.javaClass.name}")
        try {
            val json = plans.snapshot().toString()
            p.resolve(json)
            bridgeEvents.add("getPlans resolved: $json")
            resolvedJson = json
        } catch (error: Throwable) {
            bridgeError = error
            bridgeEvents.add("getPlans error: ${error.stackTraceToString()}")
            try {
                p.reject("fixture_error", error.message, error)
                bridgeEvents.add("getPlans rejected: fixture_error")
            } catch (rejectError: Throwable) {
                bridgeEvents.add("getPlans rejection failed: ${rejectError.stackTraceToString()}")
                error.addSuppressed(rejectError)
                throw error
            }
        }
    }
    override fun setScheduleEnabled(id: String, enabled: Boolean, p: Promise) = result(p) { plans.setEnabled(id, enabled).toString() }
    override fun runScheduleNow(id: String, p: Promise) { p.reject("fixture", "execution disabled") }
    override fun removeSchedule(id: String, p: Promise) = result(p) { plans.remove(id).toString() }
    override fun removeScheduleGroup(group: String, p: Promise) = result(p) { plans.removeGroup(group).toString() }
    override fun previewScheduleTime(id: String, value: String, p: Promise) = result(p) { plans.preview(id, value).toString() }
    override fun rescheduleSchedule(id: String, value: String, p: Promise) = result(p) { plans.reschedule(id, value).toString() }
    override fun markAgendaDone(id: String, p: Promise) = result(p) { plans.markAgendaDone(id).toString() }
    override fun removeAgenda(id: String, p: Promise) = result(p) { calls.add("delete:$id"); plans.removeAgenda(id).toString() }
    override fun openExactAlarmSettings() { error("disabled") }
    override fun setPlanView(view: String) { calls.add("view:$view") }
}
