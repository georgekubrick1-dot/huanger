package ai.xianhuang.agent.ui.xh

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.unit.dp

// Figma FavoriteButton 卡片上默认态 4598:17861；心形原路径来自4598:17860，轮廓与实心共用几何。
private val favoriteHeart = PathParser().parsePathString("M5.8 10.4C4.25333 8.85489 0 6.15096 0 3.06075C0 -0.0294573 3.48 -1.18829 5.8 1.51565C8.12 -1.18829 11.6 -0.0294573 11.6 3.06075C11.6 6.15096 7.34667 8.85489 5.8 10.4Z").toPath()

/** FavoriteButton 的24dp图形槽；列表仅展示点赞数量，不增加收藏/点赞副作用。 */
@Composable
fun XhFavoriteGlyph(modifier: Modifier = Modifier) {
    val t = XhTokens.current
    Canvas(modifier.size(24.dp)) {
        scale(size.width / 24f, size.height / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            drawCircle(t.page, radius = 12f, center = androidx.compose.ui.geometry.Offset(12f, 12f))
            translate(6.4f, 6.4f) {
                drawPath(favoriteHeart, t.brand, style = Stroke(1.4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}
