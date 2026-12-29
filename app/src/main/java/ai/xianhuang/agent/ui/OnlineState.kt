package ai.xianhuang.agent.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * 此刻有没有能上网的默认网络(顶栏晃儿的「没网」形象用)。只观察系统默认网络,不绑定、不改别的模块的网络。
 * 读不到(没有权限、系统不给)时当作有网,不误报。
 */
@Composable
internal fun rememberOnline(): State<Boolean> {
    val context = LocalContext.current.applicationContext
    val state = remember { mutableStateOf(onlineNow(context)) }
    DisposableEffect(context) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { state.value = onlineNow(context) }
            override fun onLost(network: Network) { state.value = onlineNow(context) }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { state.value = onlineNow(context) }
        }
        val registered = cm != null && runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
        state.value = onlineNow(context)
        onDispose { if (registered) runCatching { cm?.unregisterNetworkCallback(callback) } }
    }
    return state
}

private fun onlineNow(context: Context): Boolean = runCatching {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}.getOrDefault(true)
