package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.task.ComparisonScreen
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 同时比价时的文字和选哪块屏(纯函数,不碰界面)。
 * 比价开了几块屏就给用户看几块:标题写「正在 N 个 App 同时比价」,小窗默认跟本任务自己的屏,点了哪块缩略图就看哪块。
 */
object ComparisonStripCopy {
    /** 少于两块屏不算同时比价,不出这一条。 */
    fun title(count: Int): String? = if (count >= 2) tr(R.string.comparison_strip_title, count) else null

    /** 小窗此刻跟哪块屏:选过的那块还在就跟它,否则跟第一块(本任务自己的屏);没有比价屏时为 null(照常用本任务的画面)。 */
    fun focused(displayIds: List<Int>, selected: Int?): Int? =
        if (displayIds.size < 2) null else selected?.takeIf { it in displayIds } ?: displayIds.first()

    /** 小窗显示哪一帧:跟着本任务自己的屏(或没在比价)时用本任务的画面,跟着额外屏时用那块屏的画面。 */
    fun <T> pick(own: T?, focusedId: Int?, firstId: Int?, screenFrame: (Int) -> T?): T? =
        if (focusedId == null || focusedId == firstId) own else screenFrame(focusedId)
}
