package ai.xianhuang.agent.ui.components

import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/**
 * 让所在的对话框窗口能盖住状态栏、导航条和刘海:窗口位置按整屏算,而不是从状态栏下面开始。放在 Dialog 内容的第一行。
 *
 * 0.7.3.10:Compose 1.7 的 Dialog 在 usePlatformDefaultWidth = false 时按 Configuration.screenHeightDp 量内容、再把窗口设成内容那么高;
 * 窗口默认避开系统栏、从状态栏下沿开始。targetSdk 35 在 Android 15+ 上 screenHeightDp 含系统栏 = 整屏高,于是窗口下移一个状态栏高、
 * 底部伸出屏外被裁(升级浮层偏下、全屏看图底部被裁,API 36 模拟器实测都是 63px)。decorFitsSystemWindows = false 本身不改窗口位置。
 * 配 decorFitsSystemWindows = false 用:系统栏 insets 交给内容,顶栏、底部提示自己用 windowInsetsPadding 让开。
 * [lightSystemBars]:弹窗底色是浅色时传 true(状态栏、导航条用深色图标),黑底看图传 false;null 不改。
 * Android 14 及以下 screenHeightDp 不含系统栏,窗口矮一点,按默认的居中 gravity 在整屏里居中。
 */
@Composable
internal fun EdgeToEdgeDialogWindow(lightSystemBars: Boolean? = null) {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: return
    DisposableEffect(window, lightSystemBars) {
        val lp = window.attributes
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            lp.fitInsetsTypes = 0
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else {
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        window.attributes = lp
        // 窗口盖到了状态栏下面,状态栏图标颜色跟着这个窗口走:浅底弹窗要深色图标,不然白字白底看不清
        lightSystemBars?.let { light ->
            WindowCompat.getInsetsController(window, view).run { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light }
        }
        onDispose { }
    }
}
