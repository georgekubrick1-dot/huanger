package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.components.ModalBottomSheet
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import ai.xianhuang.agent.ui.xh.XhButton
import ai.xianhuang.agent.ui.xh.XhButtonKind
import ai.xianhuang.agent.ui.xh.XhButtonSize
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 侧栏「晃友群」底部浮层:群二维码大图 + 一句说明 + 主按钮「打开微信加群」+ 次按钮「保存二维码」。
 * 外观和版本更新浮层([ReleaseUpdateSheet])、收银台同一套:白底(深色下卡片底)、上圆角 20、左右 20 留白,
 * 按钮用设计库 2.0 的 [XhButton](大号 48)。二维码始终白底,深色模式下也扫得出。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HyGroupSheet(onDismiss: () -> Unit) {
    val c = HuangerTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 20.dp).testTag("hy-group-sheet"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            HyGroupSheetBody(
                onJoin = { scope.launch { HyGroupActions.join(context) } },
                onSave = { scope.launch { HyGroupActions.saveWithToast(context) } },
            )
        }
    }
}

/** 浮层内容(不含窗口),截图与界面测试直接画它。 */
@Composable
internal fun HyGroupSheetBody(onJoin: () -> Unit, onSave: () -> Unit) {
    val c = HuangerTheme.colors
    Text(stringResource(R.string.drawer_group), Modifier.testTag("hy-group-title"), style = HuangerType.Title, color = c.ink)
    Spacer(Modifier.height(16.dp))
    Image(
        painterResource(HyGroup.QR), stringResource(R.string.hy_group_qr_desc),
        Modifier.size(232.dp).clip(RoundedCornerShape(12.dp)).background(Color.White).padding(8.dp).testTag("hy-group-qr"),
    )
    Text(
        stringResource(R.string.hy_group_hint), Modifier.padding(top = 12.dp).testTag("hy-group-hint"),
        style = HuangerType.Caption, color = c.ink2, textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(20.dp))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        XhButton(stringResource(R.string.hy_group_open_wechat), onJoin, Modifier.fillMaxWidth().testTag("hy-group-join"), size = XhButtonSize.Large)
        XhButton(
            stringResource(R.string.hy_group_save_qr), onSave, Modifier.fillMaxWidth().testTag("hy-group-save"),
            kind = XhButtonKind.Secondary, size = XhButtonSize.Large,
        )
    }
}

/** 「打开微信加群」「保存二维码」的实际动作;拉起顺序和提示的取舍在 [HyGroup](有单测)。 */
internal object HyGroupActions {
    fun intent(context: Context, a: HyGroup.Attempt): Intent? = if (a.uri == null) {
        a.pkg?.let { context.packageManager.getLaunchIntentForPackage(it) }?.addFlags(a.flags)
    } else {
        Intent(a.action, Uri.parse(a.uri)).addCategory(a.category).apply { a.pkg?.let(::setPackage) }.addFlags(a.flags)
    }

    private fun installed(context: Context, pkg: String): Boolean =
        try {
            context.packageManager.getPackageInfo(pkg, 0); true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    private fun start(context: Context, a: HyGroup.Attempt): Boolean = try {
        val i = intent(context, a)
        if (i == null) false else { context.startActivity(i); true }
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    suspend fun join(context: Context) {
        val plan = HyGroup.plan { installed(context, it) }
        // 退到打开微信首页时要从扫一扫的相册选码:拉起前先把码存进相册
        var saved = false
        val opened = HyGroup.open(plan) { a ->
            if (a.kind == HyGroup.Kind.WechatApp) saved = save(context)
            start(context, a)
        }
        when (HyGroup.hint(opened)) {
            HyGroup.Hint.None -> Unit
            HyGroup.Hint.PickFromAlbum -> toast(context, if (saved) R.string.hy_group_pick_from_album else R.string.hy_group_screenshot_hint)
            HyGroup.Hint.ScreenshotToScan -> toast(context, R.string.hy_group_screenshot_hint)
        }
    }

    suspend fun saveWithToast(context: Context) {
        toast(context, if (save(context)) R.string.hy_group_saved else R.string.hy_group_save_failed)
    }

    /** 原图写进相册 Pictures/Xianhuang(minSdk 29,MediaStore 不用存储权限)。 */
    suspend fun save(context: Context): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, HyGroup.QR_FILE)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Xianhuang")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching false
            try {
                resolver.openOutputStream(uri)!!.use { out -> context.resources.openRawResource(HyGroup.QR).use { it.copyTo(out) } }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                true
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        }.getOrDefault(false)
    }

    private suspend fun toast(context: Context, res: Int) = withContext(Dispatchers.Main) {
        Toast.makeText(context, context.getString(res), Toast.LENGTH_LONG).show()
    }
}
