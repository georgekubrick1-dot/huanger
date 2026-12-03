package ai.xianhuang.agent.rn

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import ai.xianhuang.agent.ui.theme.HuangerTheme
import com.facebook.react.interfaces.fabric.ReactSurface
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * 在 Compose 里放一张 RN 业务页:[name] 是 `rn/src/pages/registry.ts` 里登记的名字,[props] 作为初始属性传给页面组件
 * (只支持 JSON 能表达的值:字符串、数字、布尔、null、列表、对象)。
 *
 * - 深浅色跟着 `HuangerTheme`(设置里的外观),写进 [RnBridge],页面经桥收到变化当场换,不重建;
 * - 返回键先给 RN(页面里用了 BackHandler 的由它处理),RN 不处理再调 [onBack];
 * - 跟着所在界面的生命周期通知 RN(前台、后台);离开组合时停掉这张页面。
 *
 * 页面换 [name] 或 [props] 时重建这张 RN 页。
 *
 * [active] 为 false 时页面留着不停(滚动位置、已加载的数据都在),只是不显示、不接返回键和前后台通知,
 * 用于被上一层盖住、返回时要原样露出来的页面(会员中心进勋章详情)。从 false 变回 true 时给页面补一个
 * 递增的 `resumed` 属性,页面据此在后台悄悄刷新,不重建、不回顶部。
 */
@Composable
fun RnPage(
    name: String,
    props: Map<String, Any?> = emptyMap(),
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = true,
) {
    val context = LocalContext.current
    // 先写深浅色再建页面:页面第一次同步取到的就是对的
    val dark = HuangerTheme.colors.isDark
    val background = RnPageColors.background(name, dark).toArgb()
    remember(dark) { RnBridge.setDark(dark); dark }
    val host = remember { RnHost.get(context) }
    val activity = remember(context) { context.findActivity() }
    val back by rememberUpdatedState(onBack)

    val surface: ReactSurface = remember(name, props) {
        // RN 的 Switch 是 SwitchCompat,要 AppCompat 主题才有轨道图;Activity 用的是系统 Material 主题,这里单独包一层
        val themed = android.view.ContextThemeWrapper(
            context,
            if (dark) androidx.appcompat.R.style.Theme_AppCompat_NoActionBar
            else androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar,
        )
        host.createSurface(themed, name, RnProps.bundle(props)).also { it.start() }
    }
    DisposableEffect(surface) {
        onDispose { surface.stop() }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // 被盖住后再露出来:补一次 resumed 属性,页面悄悄刷新(同一棵 React 树更新属性,不重挂)
    val resumed = remember(surface) { intArrayOf(0) }
    val wasActive = remember(surface) { booleanArrayOf(active) }
    androidx.compose.runtime.SideEffect {
        if (active && !wasActive[0]) {
            resumed[0] += 1
            (surface as? com.facebook.react.runtime.ReactSurfaceImpl)
                ?.updateInitProps(RnProps.bundle(props + ("resumed" to resumed[0])))
        }
        wasActive[0] = active
    }

    if (active) DisposableEffect(lifecycle, activity) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> host.onHostResume(activity) { back() }
                Lifecycle.Event.ON_PAUSE -> host.onHostPause(activity)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) host.onHostResume(activity) { back() }
        onDispose { lifecycle.removeObserver(observer) }
    }

    // RN 收到返回键时发给 JS;JS 不拦就回调 onHostResume 时给的默认处理(即 onBack)
    BackHandler(enabled = active) { if (!host.onBackPressed()) back() }

    // AndroidView 的 factory 只在首次组合时调用:不按 surface 分 key 的话,换页后仍挂着上一张(已停掉的)页面视图
    key(surface) {
        AndroidView(
            // Hermes / JS 首帧前就有实色底;主题更新只改底色,不重建 surface 或丢页面状态。
            factory = { requireNotNull(surface.view) { "ReactSurface 没有视图" }.apply { setBackgroundColor(background) } },
            update = {
                it.setBackgroundColor(background)
                it.visibility = if (active) android.view.View.VISIBLE else android.view.View.INVISIBLE
            },
            modifier = modifier.fillMaxSize().testTag("rn-page-$name"),
        )
    }
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Kotlin 值与 RN 初始属性之间的换算(纯逻辑部分单测覆盖)。 */
object RnProps {
    fun bundle(props: Map<String, Any?>): Bundle = Bundle().apply { props.forEach { (k, v) -> put(this, k, v) } }

    /** `openRnPage` 收到的 JSON 文本 → 属性;不是对象或解析失败时为空。 */
    fun fromJson(json: String): Map<String, Any?> =
        runCatching { (Json.parseToJsonElement(json) as? JsonObject)?.let(::toMap) }.getOrNull() ?: emptyMap()

    private fun toMap(o: JsonObject): Map<String, Any?> = o.mapValues { (_, v) -> plain(v) }

    private fun plain(v: JsonElement): Any? = when (v) {
        JsonNull -> null
        is JsonObject -> toMap(v)
        is JsonArray -> v.map(::plain)
        is JsonPrimitive -> if (v.isString) v.content else v.booleanOrNull ?: v.doubleOrNull ?: v.content
    }

    /** 列表里的对象也要是 Bundle,RN 才认得(Arguments.fromList)。 */
    @Suppress("UNCHECKED_CAST")
    private fun listItem(v: Any?): Any? = when (v) {
        is Map<*, *> -> bundle(v as Map<String, Any?>)
        is List<*> -> ArrayList(v.map(::listItem))
        is Int, is Long -> (v as Number).toDouble()
        else -> v
    }

    @Suppress("UNCHECKED_CAST")
    private fun put(b: Bundle, k: String, v: Any?) {
        when (v) {
            null -> b.putString(k, null)
            is String -> b.putString(k, v)
            is Boolean -> b.putBoolean(k, v)
            is Int -> b.putDouble(k, v.toDouble())
            is Long -> b.putDouble(k, v.toDouble())
            is Number -> b.putDouble(k, v.toDouble())
            is Map<*, *> -> b.putBundle(k, bundle(v as Map<String, Any?>))
            is List<*> -> b.putSerializable(k, ArrayList(v.map(::listItem)))
            else -> b.putString(k, v.toString())
        }
    }
}
