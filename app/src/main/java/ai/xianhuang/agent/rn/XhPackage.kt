package ai.xianhuang.agent.rn

import ai.xianhuang.agent.rn.spec.NativeXhHostSpec
import com.facebook.react.BaseReactPackage
import com.facebook.react.bridge.NativeModule
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.module.model.ReactModuleInfo
import com.facebook.react.module.model.ReactModuleInfoProvider
import com.facebook.react.modules.appearance.AppearanceModule
import com.facebook.react.uimanager.ViewManager
import ai.xianhuang.agent.rn.map.XhAmapViewManager

/**
 * 晃儿自己的 RN 原生包:宿主桥 [XhHostModule],以及覆盖 RN 自带的 Appearance 模块,
 * 让 RN 里的 `useColorScheme()` / `Appearance` 也跟随晃儿设置里的外观(而不只是系统),和 [RnBridge.dark] 一致。
 */
class XhPackage : BaseReactPackage() {
    /** 原生视图:高德路线地图 `XhAmapView`(路线详情页)。 */
    override fun createViewManagers(reactContext: ReactApplicationContext): List<ViewManager<in Nothing, in Nothing>> =
        listOf(XhAmapViewManager())

    override fun getModule(name: String, reactContext: ReactApplicationContext): NativeModule? = when (name) {
        NativeXhHostSpec.NAME -> XhHostModule(reactContext)
        AppearanceModule.NAME -> AppearanceModule(reactContext, HostColorScheme)
        else -> null
    }

    override fun getReactModuleInfoProvider(): ReactModuleInfoProvider = ReactModuleInfoProvider {
        mapOf(
            NativeXhHostSpec.NAME to ReactModuleInfo(
                NativeXhHostSpec.NAME, XhHostModule::class.java.name,
                canOverrideExistingModule = false, needsEagerInit = false, isCxxModule = false, isTurboModule = true,
            ),
            AppearanceModule.NAME to ReactModuleInfo(
                AppearanceModule.NAME, AppearanceModule::class.java.name,
                canOverrideExistingModule = true, needsEagerInit = false, isCxxModule = false, isTurboModule = true,
            ),
        )
    }

    /** Appearance 的深浅色取 [RnBridge] 的(宿主按 HuangerTheme 写进来),变化时通知它重发 appearanceChanged。 */
    private object HostColorScheme : AppearanceModule.OverrideColorScheme {
        override fun getScheme(): String = RnBridge.scheme()
        override fun addSchemeChangeListener(listener: () -> Unit) = RnBridge.addSchemeListener(listener)
        override fun removeSchemeChangeListener(listener: () -> Unit) = RnBridge.removeSchemeListener(listener)
    }
}
