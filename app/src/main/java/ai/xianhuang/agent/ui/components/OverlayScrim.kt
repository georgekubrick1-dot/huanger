package ai.xianhuang.agent.ui.components

import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

/**
 * 全 App 浮层共用一层蒙层(0.6.18):弹窗、底部面板、对话框不管叠几层,屏幕只暗一层,深度永不叠加。
 * 每个浮层打开时在 [OverlayScrim] 里登记;最早登记的那个(还开着的)画蒙层,后面叠上来的蒙层透明。
 * 上面那层关掉,下面那层照旧是唯一一层;下面那层先关、上面那层还开着时,蒙层交给它,深度不变。
 *
 * 这里的 [AlertDialog]、[ModalBottomSheet]、[Dialog] 和 Material3 / ui.window 同名同参数,页面里只换 import 即可;
 * 不要在页面里直接用 androidx 的那三个(OverlayScrimUsageTest 检查)。纯逻辑部分单测见 OverlayScrimTest。
 */
object OverlayScrim {
    private val open = mutableStateListOf<Any>()

    fun register(token: Any) { if (token !in open) open.add(token) }
    fun unregister(token: Any) { open.remove(token) }
    /** [token] 现在是否负责画蒙层:还开着的浮层里最早打开的那个。 */
    fun owns(token: Any): Boolean = open.firstOrNull() === token
    val depth: Int get() = open.size
    internal fun reset() = open.clear()
}

/** 登记这一层浮层,返回它此刻是否该画蒙层。 */
@Composable
fun rememberScrimOwner(): Boolean {
    val token = remember { Any() }
    // 组合时就登记(不等 effect),第一帧就知道自己是不是叠在上面的那层,不会先闪一下双层
    OverlayScrim.register(token)
    DisposableEffect(token) { onDispose { OverlayScrim.unregister(token) } }
    return OverlayScrim.owns(token)
}

/** 对话框窗口自己的变暗(FLAG_DIM_BEHIND):叠在上面的那层设为 0,只留最底下那层的暗。 */
@Composable
private fun DialogDim(owner: Boolean, amount: Float = DIALOG_DIM) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    SideEffect { window?.setDimAmount(if (owner) amount else 0f) }
}

/** 系统对话框默认的变暗程度(Material 主题 backgroundDimAmount)。 */
internal const val DIALOG_DIM = 0.32f

@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    shape: Shape = AlertDialogDefaults.shape,
    containerColor: Color = AlertDialogDefaults.containerColor,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    tonalElevation: Dp = AlertDialogDefaults.TonalElevation,
    properties: DialogProperties = DialogProperties(),
    scrimColor: Color? = null,
) {
    val owner = rememberScrimOwner()
    val xh = ai.xianhuang.agent.ui.xh.LocalXhTokens.current
    if (scrimColor != null) {
        androidx.compose.ui.window.Dialog(onDismissRequest, properties = DialogProperties(
            dismissOnBackPress = properties.dismissOnBackPress,
            dismissOnClickOutside = properties.dismissOnClickOutside,
            securePolicy = properties.securePolicy,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = properties.decorFitsSystemWindows,
        )) {
            DialogDim(owner, 0f)
            androidx.compose.foundation.layout.Box(
                Modifier.fillMaxSize().background(if (owner) scrimColor else Color.Transparent)
                    .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {
                        if (properties.dismissOnClickOutside) onDismissRequest()
                    },
                contentAlignment = androidx.compose.ui.Alignment.Center,
            ) {
                androidx.compose.material3.Surface(
                    modifier.widthIn(max = 560.dp).padding(horizontal = 28.dp).border(0.5.dp, HuangerTheme.colors.edge, shape)
                        .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {},
                    shape = shape, color = containerColor, tonalElevation = tonalElevation,
                ) {
                    androidx.compose.foundation.layout.Column(Modifier.padding(24.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp)) {
                        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides titleContentColor) { title?.invoke() }
                        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides textContentColor) { text?.invoke() }
                        dismissButton?.invoke()
                        confirmButton()
                    }
                }
            }
        }
        return
    }
    val xhShape = if (xh != null && shape == AlertDialogDefaults.shape) androidx.compose.foundation.shape.RoundedCornerShape(16.dp) else shape
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = { DialogDim(owner); confirmButton() },
        modifier = modifier.border(0.5.dp, HuangerTheme.colors.edge, xhShape), dismissButton = dismissButton, icon = icon,
        title = if (xh != null && title != null) ({
            androidx.compose.material3.ProvideTextStyle(ai.xianhuang.agent.ui.xh.XhType.Title14) { title() }
        }) else title,
        text = if (xh != null && text != null) ({
            androidx.compose.material3.ProvideTextStyle(ai.xianhuang.agent.ui.xh.XhType.Body13) { text() }
        }) else text,
        shape = xhShape,
        containerColor = if (xh != null && containerColor == AlertDialogDefaults.containerColor) (if (xh.page == ai.xianhuang.agent.ui.xh.XhTokens.Dark.page) xh.card else xh.drawerCard) else containerColor,
        iconContentColor = iconContentColor,
        titleContentColor = if (xh != null && titleContentColor == AlertDialogDefaults.titleContentColor) xh.textPrimary else titleContentColor,
        textContentColor = if (xh != null && textContentColor == AlertDialogDefaults.textContentColor) xh.textSecondary else textContentColor,
        tonalElevation = if (xh != null) 0.dp else tonalElevation, properties = properties,
    )
}

@Composable
fun Dialog(onDismissRequest: () -> Unit, properties: DialogProperties = DialogProperties(), content: @Composable () -> Unit) {
    val owner = rememberScrimOwner()
    androidx.compose.ui.window.Dialog(onDismissRequest, properties) { DialogDim(owner); content() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(),
    sheetMaxWidth: Dp = BottomSheetDefaults.SheetMaxWidth,
    shape: Shape = BottomSheetDefaults.ExpandedShape,
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    contentColor: Color = contentColorFor(containerColor),
    tonalElevation: Dp = Dp(0f),
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    dragHandle: @Composable (() -> Unit)? = { BottomSheetDefaults.DragHandle() },
    contentWindowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.windowInsets },
    properties: ModalBottomSheetProperties = androidx.compose.material3.ModalBottomSheetDefaults.properties,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val owner = rememberScrimOwner()
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismissRequest, modifier = modifier, sheetState = sheetState, sheetMaxWidth = sheetMaxWidth,
        shape = shape, containerColor = containerColor, contentColor = contentColor, tonalElevation = tonalElevation,
        scrimColor = if (owner) scrimColor else Color.Transparent,
        dragHandle = dragHandle, contentWindowInsets = contentWindowInsets, properties = properties, content = content,
    )
}

