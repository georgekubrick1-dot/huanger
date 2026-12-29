package ai.xianhuang.agent.ui.xh

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.dp

/** 03·Icons, read 2026-11-18: native 16px viewport, 1px round stroke. */
internal enum class MemorySkillsGlyph(val lightNode: String, val darkNode: String) {
    Plus("4460:2704", "4541:6211"),
    Close("5567:15193", "5567:15196"),
    Chevron("4460:2719", "4541:6227"),
}

@Composable
internal fun MemorySkillsIcon(glyph: MemorySkillsGlyph, tint: Color) {
    Canvas(Modifier.size(16.dp)) {
        scale(size.width / 16f, size.height / 16f, pivot = Offset.Zero) {
            val path = Path().apply {
                when (glyph) {
                    MemorySkillsGlyph.Plus -> {
                        moveTo(8f, 3f); lineTo(8f, 13f)
                        moveTo(3f, 8f); lineTo(13f, 8f)
                    }
                    MemorySkillsGlyph.Close -> {
                        moveTo(4.5f, 4.5f); lineTo(11.5f, 11.5f)
                        moveTo(11.5f, 4.5f); lineTo(4.5f, 11.5f)
                    }
                    MemorySkillsGlyph.Chevron -> {
                        moveTo(6f, 4f); lineTo(10f, 8f); lineTo(6f, 12f)
                    }
                }
            }
            drawPath(path, tint, style = Stroke(1f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** Local treatment: current token sheet replaces obsolete icon/tag-bg with bg/tag. */
@Composable
internal fun MemoryActionIcon(destructive: Boolean = false) {
    val t = XhTokens.current
    Box(
        Modifier.size(28.dp).then(
            if (destructive) Modifier else Modifier.background(t.tag, RoundedCornerShape(8.dp)),
        ),
        contentAlignment = Alignment.Center,
    ) {
        MemorySkillsIcon(
            if (destructive) MemorySkillsGlyph.Close else MemorySkillsGlyph.Plus,
            if (destructive) t.badgeRed else t.brand,
        )
    }
}
