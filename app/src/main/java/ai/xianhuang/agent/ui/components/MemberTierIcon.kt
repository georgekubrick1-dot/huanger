package ai.xianhuang.agent.ui.components

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.HuangerPoints
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 三档付费会员(后端 ADR 0037 的 lite / plus / premium)对应的会员图标(0.7.0.0 定稿 v2 勋章款,
 * 矢量由 tools/icons/svg2vd.py 生成)。
 * 不是会员、会员过期、老后端没给档位、档位不认识时都没有图标([of] 为 null),界面保持原样。
 */
enum class MemberTier(val wire: String, @DrawableRes val full: Int, @DrawableRes val small: Int) {
    /** 轻享:铂银勋章 + 玫瑰金钻石。 */
    Lite("lite", R.drawable.ic_member_tier1, R.drawable.ic_member_tier1_small),

    /** 进阶:琥珀金勋章 + 金钻 + 月桂。 */
    Plus("plus", R.drawable.ic_member_tier2, R.drawable.ic_member_tier2_small),

    /** 畅享:黑金勋章 + 皇冠 + 冰钻 + 月桂。 */
    Premium("premium", R.drawable.ic_member_tier3, R.drawable.ic_member_tier3_small);

    /** 按显示尺寸选图:[SMALL_BELOW] 以下用简化版(只留外圈、底色、大块面钻石,畅享留皇冠),否则完整版。 */
    @DrawableRes
    fun icon(size: Dp): Int = if (size < SMALL_BELOW) small else full

    companion object {
        /** 小于这个尺寸用简化版:细描边、月桂、虚线在 20dp 上糊成一团。 */
        val SMALL_BELOW: Dp = 32.dp

        fun fromWire(tier: String?): MemberTier? = entries.firstOrNull { it.wire == tier }

        /** 当前有效会员的档位;不是会员(含过期)或档位未知为 null。 */
        fun of(p: HuangerPoints?): MemberTier? = if (p?.isMember == true) fromWire(p.memberTier) else null
    }
}

/** 会员图标在各处的尺寸(定稿 preview-v2:列表 44 完整版、侧栏标签 20 简化版)。 */
object MemberIconSize {
    /** 账号与会员页会员行、订阅卡当前状态的行首勋章。 */
    val Row: Dp = 44.dp

    /** 侧栏会员卡左上会员标签里的小图标。 */
    val Tag: Dp = 20.dp
}

/** 会员档位图标:[size] ≥ 32dp 画完整版勋章,< 32dp 画简化版。图标只作装饰,档位名由旁边的文字读出。 */
@Composable
fun MemberTierIcon(tier: MemberTier, size: Dp, modifier: Modifier = Modifier) {
    Image(
        painterResource(tier.icon(size)), null,
        modifier.size(size).testTag("member-tier-icon-${tier.wire}-${if (size < MemberTier.SMALL_BELOW) "small" else "full"}"),
    )
}
