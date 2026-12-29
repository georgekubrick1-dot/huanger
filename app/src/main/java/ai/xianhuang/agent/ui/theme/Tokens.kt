package ai.xianhuang.agent.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 字号与字重。只定大小、字重、行高,颜色由用的地方给。 */
object HuangerType {
    /** 大标题:空状态、欢迎页。 */
    val LargeTitle = TextStyle(fontSize = 28.sp, lineHeight = 35.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp)
    /** 页面标题:顶栏。 */
    val Title = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
    /** 正文、行标题。 */
    val Body = TextStyle(fontSize = 15.5.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal)
    /** 卡片标题等需要强调的正文。 */
    val BodyStrong = TextStyle(fontSize = 15.5.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    /** 说明文字。 */
    val Caption = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal)
    /** 分组小标题。 */
    val Label = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
    /** 提示、页脚。 */
    val Hint = TextStyle(fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Normal)
    /** 行尾的值。 */
    val Value = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal)

    /**
     * 侧栏的字号档。设计稿按 375 宽小程序做,照搬在系统字体「标准」下比 App 其他页面小 1~2sp、看着吃力,
     * 这里对齐上面的全站档(昵称同 [Title],菜单、对话标题同 [Body],说明同 [Caption]);
     * 都是 sp,跟着系统字体大小缩放。不留字体内边距,行高就是设计稿的行距。
     */
    object Drawer {
        private fun s(size: Float, line: Float, w: FontWeight) = TextStyle(
            fontSize = size.sp, lineHeight = line.sp, fontWeight = w,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
        )
        /** 昵称、余量大数字(稿 16)。 */
        val Name = s(17f, 23f, FontWeight.SemiBold)
        /** 会员卡上的可用点数(稿 16 粗)。 */
        val Amount = s(17f, 23f, FontWeight.Bold)
        /** 菜单行(稿 14)。 */
        val Menu = s(15.5f, 22f, FontWeight.Normal)
        /** 路书、记忆插画大卡的标题(稿 16 粗)。 */
        val CardTitle = s(17f, 23f, FontWeight.Bold)
        /** 「去准备」(稿 12 粗)。 */
        val Action = s(13f, 18f, FontWeight.SemiBold)
        /** 说明:查看个人主页、到期、点可用、设置、提示行(稿 12)。 */
        val Caption = s(13f, 18f, FontWeight.Normal)
        /** 会员标签(稿 4534:3739 / 4534:3817「标签文字」10/14 中粗,照稿不放大:标签是 56×22 的固定小块)。 */
        val Tag = s(10f, 14f, FontWeight.Medium)
        /** 插画大卡的说明(稿 11)。 */
        val Small = s(12f, 16f, FontWeight.Normal)
        /** 对话分段标题「置顶」「最近」(原 12.5)。 */
        val Section = s(13f, 18f, FontWeight.Medium)
        /** 对话标题(原 14.5)。 */
        val ConversationTitle = s(15.5f, 22f, FontWeight.Medium)
        /** 对话的时间和副标题(原 12.5)。 */
        val ConversationMeta = s(13f, 18f, FontWeight.Normal)
        /** 对话标题后的「网页」小标签(原 10.5)。 */
        val ConversationTag = s(11f, 16f, FontWeight.Medium)
    }
}

/** 间距。页面左右留 [Page]。 */
object HuangerSpace {
    val S4 = 4.dp
    val S8 = 8.dp
    val S12 = 12.dp
    val S16 = 16.dp
    val S20 = 20.dp
    val S24 = 24.dp
    val Page = 16.dp
}

/** 各类元素的尺寸。 */
object HuangerSize {
    val TopBar = 56.dp
    val IconButton = 40.dp
    val RowMin = 52.dp
    val Button = 52.dp
    val Composer = 52.dp
    val Icon = 22.dp
    /** 列表行左边的图标块,里面的图形是 [TileIcon]。 */
    val Tile = 30.dp
    val TileIcon = 18.dp
    /** 行尾箭头等小图标。 */
    val SmallIcon = 16.dp
    const val IconStroke = 1.7f
}

/** 圆角。 */
object HuangerRadius {
    // HeroUI 的圆角档:large 14、medium 12、small 8;卡片取 large 再大一点
    val Card = 16.dp
    val Bubble = 20.dp
    val BubbleTail = 6.dp
    val Button = 14.dp
    val Tile = 10.dp
    /** 侧栏活动横幅、导航行(稿 radius/12)。 */
    val Banner = 12.dp
    /** 会员标签这类小标签(稿 radius/4)。 */
    val Tag = 4.dp
}

/** 常用形状;顶层常量,重组时不新建。 */
object HuangerShapes {
    val Card = RoundedCornerShape(HuangerRadius.Card)
    /** 用户消息气泡:右下角是尾角。 */
    val UserBubble = RoundedCornerShape(HuangerRadius.Bubble, HuangerRadius.Bubble, HuangerRadius.BubbleTail, HuangerRadius.Bubble)
    /** Huanger 的回答:左下角是尾角,和用户气泡对称。 */
    val AnswerBubble = RoundedCornerShape(HuangerRadius.Bubble, HuangerRadius.Bubble, HuangerRadius.Bubble, HuangerRadius.BubbleTail)
    val Button = RoundedCornerShape(HuangerRadius.Button)
    val Tile = RoundedCornerShape(HuangerRadius.Tile)
    val Banner = RoundedCornerShape(HuangerRadius.Banner)
    val Tag = RoundedCornerShape(HuangerRadius.Tag)
    val Pill = CircleShape
}
