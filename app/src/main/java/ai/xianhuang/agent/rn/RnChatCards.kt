package ai.xianhuang.agent.rn

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import ai.xianhuang.agent.ui.theme.HuangerTheme

/** 每张卡的回调只在组合期间存在；不借用业务页栈或覆盖全局导航。主线程访问。 */
internal object RnChatCards {
    private val listeners = mutableMapOf<String, (String, Double) -> Unit>()
    fun register(token: String, listener: (String, Double) -> Unit) { listeners[token] = listener }
    fun remove(token: String) { listeners.remove(token) }
    fun dispatch(token: String, event: String, value: Double) { listeners[token]?.invoke(event, value) }
}

/**
 * 聊天卡片共用的 RN 嵌入:跟随页面生命周期 resume/pause ReactHost、按深浅色建 surface、
 * 注册 [token] 回调(`height` 由这里处理,其余事件交给 [onEvent])、组合释放时注销并停止 surface。
 * [props] 变化会重建 surface;[initialHeight] 是 RN 回报高度前的占位高度。
 */
@Composable
internal fun RnChatCardSurface(
    component: String,
    token: String,
    props: Map<String, Any?>,
    width: Dp,
    initialHeight: Dp,
    onEvent: (event: String) -> Unit,
) {
    val context = LocalContext.current
    val activity = remember(context) {
        var current: android.content.Context? = context
        while (current is android.content.ContextWrapper && current !is android.app.Activity) current = current.baseContext
        current as? android.app.Activity
    }
    val host = remember { RnHost.get(context) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, activity, host) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> host.onHostResume(activity) { (activity as? androidx.activity.ComponentActivity)?.onBackPressedDispatcher?.onBackPressed() }
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> host.onHostPause(activity)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) host.onHostResume(activity) { (activity as? androidx.activity.ComponentActivity)?.onBackPressedDispatcher?.onBackPressed() }
        onDispose { lifecycle.removeObserver(observer) }
    }
    val handle by rememberUpdatedState(onEvent)
    var measuredHeight by remember(props, width) { mutableFloatStateOf(initialHeight.value.coerceAtLeast(1f)) }
    val dark = HuangerTheme.colors.isDark
    remember(dark) { RnBridge.setDark(dark); dark }
    val surface = remember(props, component) {
        val themed = android.view.ContextThemeWrapper(context,
            if (dark) androidx.appcompat.R.style.Theme_AppCompat_NoActionBar
            else androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar)
        host.createSurface(themed, component, RnProps.bundle(props))
    }
    DisposableEffect(surface, token) {
        RnChatCards.register(token) { event, value ->
            if (event == "height") { if (value.isFinite() && value > 0 && value < 4096) measuredHeight = value.toFloat() }
            else handle(event)
        }
        surface.start()
        onDispose { RnChatCards.remove(token); surface.stop() }
    }
    key(surface) {
        AndroidView(
            factory = { requireNotNull(surface.view).apply { setBackgroundColor(android.graphics.Color.TRANSPARENT) } },
            modifier = Modifier.width(width).height(measuredHeight.dp),
        )
    }
}
