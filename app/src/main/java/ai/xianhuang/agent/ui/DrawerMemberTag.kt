package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.components.MemberIconSize
import ai.xianhuang.agent.ui.components.MemberTier
import ai.xianhuang.agent.ui.components.MemberTierIcon
import ai.xianhuang.agent.ui.theme.HuangerShapes
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * 侧栏会员卡左上的会员标签(0.7.0.0 会员图标 v2):
 * 20dp 简化勋章 + 档位名,全圆角、左 4 右 10 上下 3;底色和字色按档位,深色下畅享黑底加一圈 #6B5020 细边,贴深色卡片分得清。
 * 单独放一个文件,侧栏(DrawerCards.kt)只多一处调用。
 */
@Composable
internal fun DrawerMemberTag(tier: MemberTier, name: String, dark: Boolean) {
    val look = DrawerMemberTagLook.of(tier, dark)
    Row(
        Modifier.clip(HuangerShapes.Pill).background(look.bg)
            .then(if (look.border != null) Modifier.border(1.dp, look.border, HuangerShapes.Pill) else Modifier)
            .padding(start = 4.dp, end = 10.dp, top = 3.dp, bottom = 3.dp)
            .testTag("drawer-member-tag-${tier.wire}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        MemberTierIcon(tier, MemberIconSize.Tag)
        Text(
            name, Modifier.testTag("drawer-user-membership"),
            style = HuangerType.Drawer.Tag.copy(fontWeight = FontWeight.SemiBold), color = look.text, maxLines = 1,
        )
    }
}

/** [DrawerMemberTag] 各档的底、字、边色(照 preview-v2 的浅 / 深两栏)。 */
internal data class DrawerMemberTagLook(val bg: Color, val text: Color, val border: Color? = null) {
    companion object {
        fun of(tier: MemberTier, dark: Boolean): DrawerMemberTagLook = when (tier) {
            MemberTier.Lite ->
                if (dark) DrawerMemberTagLook(Color(0xFF2B2E33), Color(0xFFD6DBE2))
                else DrawerMemberTagLook(Color(0xFFF1F3F6), Color(0xFF5B6472))
            MemberTier.Plus ->
                if (dark) DrawerMemberTagLook(Color(0xFF3D2A16), Color(0xFFFFC46B))
                else DrawerMemberTagLook(Color(0xFFFFF0DA), Color(0xFFB9620F))
            MemberTier.Premium ->
                if (dark) DrawerMemberTagLook(Color(0xFF000000), Color(0xFFF4C55A), Color(0xFF6B5020))
                else DrawerMemberTagLook(Color(0xFF1E1611), Color(0xFFF4C55A))
        }
    }
}
