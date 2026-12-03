package ai.xianhuang.agent.rn.map

import ai.xianhuang.agent.BuildConfig
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.LifecycleEventListener
import com.facebook.react.bridge.ReactContext
import com.facebook.react.bridge.ReadableArray
import com.facebook.react.bridge.WritableMap
import com.facebook.react.module.annotations.ReactModule
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.UIManagerHelper
import com.facebook.react.uimanager.ViewManagerDelegate
import com.facebook.react.uimanager.annotations.ReactProp
import com.facebook.react.uimanager.events.Event
import com.facebook.react.viewmanagers.XhAmapViewManagerDelegate
import com.facebook.react.viewmanagers.XhAmapViewManagerInterface

/**
 * RN 的 `XhAmapView`(合同在 rn/src/native/XhAmapViewNativeComponent.ts)。第一次建地图时做高德隐私合规调用、
 * 设 Key(构建时从 local.properties 的 AMAP_ANDROID_KEY 进 BuildConfig,不进仓库);跟着 RN 宿主的前后台暂停 / 恢复。
 */
@ReactModule(name = XhAmapViewManager.NAME)
class XhAmapViewManager : SimpleViewManager<XhAmapView>(), XhAmapViewManagerInterface<XhAmapView> {
    private val delegate = XhAmapViewManagerDelegate(this)

    override fun getDelegate(): ViewManagerDelegate<XhAmapView> = delegate

    override fun getName() = NAME

    override fun createViewInstance(context: ThemedReactContext): XhAmapView {
        XhAmapView.privacy(context.applicationContext)
        if (BuildConfig.AMAP_ANDROID_KEY.isNotEmpty()) {
            com.amap.api.maps.MapsInitializer.setApiKey(BuildConfig.AMAP_ANDROID_KEY)
        }
        val view = XhAmapView(context, Emitter(context))
        context.addLifecycleEventListener(object : LifecycleEventListener {
            override fun onHostResume() = view.resume()
            override fun onHostPause() = view.pause()
            override fun onHostDestroy() {
                context.removeLifecycleEventListener(this)
                view.destroy()
            }
        })
        return view
    }

    override fun onDropViewInstance(view: XhAmapView) {
        super.onDropViewInstance(view)
        view.destroy()
    }

    @ReactProp(name = "scene")
    override fun setScene(view: XhAmapView, value: String?) = view.setScene(value)

    @ReactProp(name = "fitPadding")
    override fun setFitPadding(view: XhAmapView, value: ReadableArray?) {
        val a = FloatArray(4)
        for (i in 0 until minOf(4, value?.size() ?: 0)) a[i] = value!!.getDouble(i).toFloat()
        view.setFitPadding(a)
    }

    @ReactProp(name = "fitKey")
    override fun setFitKey(view: XhAmapView, value: Int) = view.setFitKey(value)

    @ReactProp(name = "dark")
    override fun setDark(view: XhAmapView, value: Boolean) = view.setDark(value)

    @ReactProp(name = "interactive", defaultBoolean = true)
    override fun setInteractive(view: XhAmapView, value: Boolean) = view.setInteractive(value)

    override fun getExportedCustomDirectEventTypeConstants(): Map<String, Any> = mapOf(
        "topMarkerPress" to mapOf("registrationName" to "onMarkerPress"),
        "topRegionChange" to mapOf("registrationName" to "onRegionChange"),
        "topMapError" to mapOf("registrationName" to "onMapError"),
    )

    private class Emitter(private val context: ReactContext) : XhAmapView.Events {
        private fun send(view: XhAmapView, name: String, data: WritableMap) {
            val dispatcher = UIManagerHelper.getEventDispatcherForReactTag(context, view.id) ?: return
            dispatcher.dispatchEvent(MapEvent(UIManagerHelper.getSurfaceId(view), view.id, name, data))
        }

        override fun markerPress(view: XhAmapView, index: Int) =
            send(view, "topMarkerPress", Arguments.createMap().apply { putInt("index", index) })

        override fun regionChange(view: XhAmapView, zoom: Float) =
            send(view, "topRegionChange", Arguments.createMap().apply { putDouble("zoom", zoom.toDouble()) })

        override fun mapError(view: XhAmapView, message: String) =
            send(view, "topMapError", Arguments.createMap().apply { putString("message", message) })
    }

    private class MapEvent(surfaceId: Int, viewId: Int, private val name: String, private val data: WritableMap) :
        Event<MapEvent>(surfaceId, viewId) {
        override fun getEventName() = name
        override fun getEventData() = data
    }

    companion object {
        const val NAME = "XhAmapView"
    }
}
