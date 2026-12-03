package ai.xianhuang.agent.rn

import ai.xianhuang.agent.rn.spec.NativeXhHostSpec
import android.app.Application
import com.facebook.react.BaseReactPackage
import com.facebook.react.PackageList
import com.facebook.react.ReactNativeApplicationEntryPoint
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.NativeModule
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.WritableMap
import com.facebook.react.defaults.DefaultReactHost
import com.facebook.react.module.model.ReactModuleInfo
import com.facebook.react.module.model.ReactModuleInfoProvider

/**
 * 截勋章详情(`XhBadge`)用的测试桥:只答 `GET /v1/membership/me`(含开路人、修路人两条线的合成数据),
 * 其余读接口给空页;不登录、不连网、不写、不导航(导航只记下来)。照 [AgendaFixtureHost] 的装法换掉 RN host。
 */
internal class BadgeFixtureHost(context: ReactApplicationContext) : NativeXhHostSpec(context) {
    companion object {
        val calls = java.util.concurrent.CopyOnWriteArrayList<String>()

        const val MEMBERSHIP = """{"total":{"points":120,"level":3,"display":"LV3","nextGap":30,"thresholds":[10,50,100,150]},
"tracks":[{"code":"ROUTE_PIONEER","name":"开路人","points":31,"level":4,"active":true,"display":"LV4","nextGap":12,"thresholds":[1,5,15,30,43,80,120],"maxLevelAt":"2026-11-10T02:00:00Z"},
{"code":"ROUTE_FIXER","name":"修路人","points":2,"level":1,"active":true,"display":"LV1","nextGap":3,"thresholds":[1,5,15,30,50,80,120],"maxLevelAt":"2026-11-08T02:00:00Z"}],
"certifications":[],"featuredBadges":["ROUTE_PIONEER"],"featuredMode":"MANUAL"}"""

        /** `GET /v1/membership/me` 答的内容;默认 [MEMBERSHIP],截别的等级时在 [install] 之后换掉。 */
        @Volatile var membership: String = MEMBERSHIP

        fun install(app: Application): AutoCloseable {
            calls.clear()
            membership = MEMBERSHIP
            ReactNativeApplicationEntryPoint.loadReactNative(app)
            val field = RnHost::class.java.getDeclaredField("host").apply { isAccessible = true }
            check(field.get(RnHost) == null) { "RN host 已建好:每个方法要在新进程里跑" }
            val defaultField = DefaultReactHost::class.java.getDeclaredField("reactHost").apply { isAccessible = true }
            check(defaultField.get(DefaultReactHost) == null) { "默认 RN host 已建好:每个方法要在新进程里跑" }
            val packages = PackageList(app).packages.filterNot { it is XhPackage } + object : BaseReactPackage() {
                override fun getModule(name: String, context: ReactApplicationContext): NativeModule? =
                    if (name == NAME) BadgeFixtureHost(context) else null
                override fun getReactModuleInfoProvider() = ReactModuleInfoProvider {
                    mapOf(NAME to ReactModuleInfo(NAME, BadgeFixtureHost::class.java.name, false, false, false, true))
                }
            }
            val host = DefaultReactHost.getDefaultReactHost(app, packages, "index", "index.android.bundle", useDevSupport = false,
                exceptionHandler = { throw AssertionError("RN 致命错误", it) })
            field.set(RnHost, host)
            return AutoCloseable {
                host.destroy("badge shots finished", null).waitForCompletion()
                field.set(RnHost, null)
                defaultField.set(DefaultReactHost, null)
            }
        }
    }

    private val schemeListener: () -> Unit = { emitOnColorSchemeChange(RnBridge.scheme()) }

    override fun initialize() { super.initialize(); RnBridge.addSchemeListener(schemeListener) }
    override fun invalidate() { RnBridge.removeSchemeListener(schemeListener); super.invalidate() }

    private fun ok(p: Promise, body: String) = p.resolve(Arguments.createMap().apply { putInt("status", 200); putString("body", body) })

    override fun getConfig(): WritableMap = Arguments.createMap().apply {
        putString("apiRoot", "https://fixture.invalid"); putString("huangerApi", "https://fixture.invalid/v1/huanger")
        putString("appVersion", "synthetic"); putString("buildType", "androidTest"); putString("packageName", reactApplicationContext.packageName)
    }
    override fun getColorScheme() = RnBridge.scheme()
    override fun getSession(): WritableMap = Arguments.createMap().apply { putBoolean("signedIn", true); putString("accountId", "fixture"); putNull("phoneMasked") }
    override fun getAccessToken(forceRefresh: Boolean, p: Promise) { p.resolve(null) }
    override fun getPoints(refresh: Boolean, p: Promise) { p.resolve(null) }
    override fun request(method: String, path: String, body: String?, p: Promise) {
        calls.add("http:$method:${path.substringBefore('?')}")
        if (method != "GET") return p.reject("fixture", "writes disabled")
        if (path.substringBefore('?') == "/v1/membership/me") ok(p, membership) else ok(p, """{"items":[],"nextCursor":null}""")
    }
    override fun requestWithHeaders(method: String, path: String, body: String?, headersJson: String, p: Promise) = request(method, path, body, p)
    override fun requestImage(path: String, p: Promise) { p.resolve(Arguments.createMap().apply { putInt("status", 404); putString("body", "") }) }
    override fun cacheProfileCover(url: String, p: Promise) { p.resolve(null) }
    override fun getLocation(p: Promise) { p.resolve(null) }
    override fun pickImage(p: Promise) { p.resolve(null) }
    override fun takePhoto(p: Promise) { p.reject("fixture", "disabled") }
    override fun uploadImage(uri: String, purpose: String, p: Promise) { p.reject("fixture", "disabled") }
    override fun getTipSpot(p: Promise) { p.resolve(null) }
    override fun pickVideo(p: Promise) { p.resolve(null) }
    override fun uploadVideoPart(handle: String, partNumber: Double, partSize: Double, url: String, p: Promise) { p.reject("fixture", "disabled") }
    override fun memberAction(action: String) { calls.add("member:$action") }
    override fun chatCardEvent(token: String, event: String, value: Double) {}
    override fun openPage(page: String) { calls.add("page:$page") }
    override fun openRnPage(component: String, propsJson: String) { calls.add("rn:$component") }
    override fun goBack() { calls.add("back") }
    override fun openHuanger() {}
    override fun askHuanger(text: String) {}
    override fun sendToHuanger(text: String) {}
    override fun openConversation(conversationId: String) {}
    override fun openConversationAt(conversationId: String, focus: String) {}
    override fun openSettings() {}
    override fun openExternal(url: String) {}
    override fun toast(message: String) { calls.add("toast:$message") }
    override fun refreshUnread() { calls.add("unread") }
    override fun recordUiAction(event: String) { calls.add("uiAction:$event") }
    override fun getDeliveredReminders(p: Promise) { p.resolve("[]") }
    override fun readCache(key: String, p: Promise) { p.resolve(null) }
    override fun writeCache(key: String, json: String, p: Promise) { p.resolve(false) }
    override fun getPlans(p: Promise) { p.resolve("{}") }
    override fun setScheduleEnabled(id: String, enabled: Boolean, p: Promise) { p.reject("fixture", "disabled") }
    override fun runScheduleNow(id: String, p: Promise) { p.reject("fixture", "disabled") }
    override fun removeSchedule(id: String, p: Promise) { p.reject("fixture", "disabled") }
    override fun removeScheduleGroup(group: String, p: Promise) { p.reject("fixture", "disabled") }
    override fun previewScheduleTime(id: String, value: String, p: Promise) { p.reject("fixture", "disabled") }
    override fun rescheduleSchedule(id: String, value: String, p: Promise) { p.reject("fixture", "disabled") }
    override fun markAgendaDone(id: String, p: Promise) { p.reject("fixture", "disabled") }
    override fun removeAgenda(id: String, p: Promise) { p.reject("fixture", "disabled") }
    override fun openExactAlarmSettings() {}
    override fun setPlanView(view: String) {}
}
