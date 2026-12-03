package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.account.SignupGrant
import ai.xianhuang.agent.account.SignupWelcomeGate
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.i18n.uiLocale
import ai.xianhuang.agent.ui.components.HuangerLogo
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle as DateTextStyle

/** 注册送会员「已到账」弹窗的文案(纯计算,单测见 SignupWelcomeGateTest)。 */
internal object SignupWelcomeCopy {
    private val BEIJING: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 「已送你 30 天轻享会员」;不是 lite 档时不写档名。 */
    fun name(g: SignupGrant): String =
        if (g.tier == "lite") tr(R.string.signup_welcome_name_lite, g.days) else tr(R.string.signup_welcome_name_member, g.days)

    /** 到期日(北京日期),「2026 年 12 月 13 日」:优先后端的 memberEndDay,没有按到期时刻推;都没有为 null。 */
    fun untilDate(g: SignupGrant): String? {
        val d = g.untilDay?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
            ?: Instant.ofEpochMilli(g.until ?: return null).atZone(BEIJING).toLocalDate()
        return tr(R.string.date_year_month_day, d.year, d.monthValue, d.month.getDisplayName(DateTextStyle.SHORT, uiLocale()), d.dayOfMonth)
    }

    /** 名称下面的说明:「有效期至 …」+ 换行 + 一句权益说明;没有到期日只写权益说明。 */
    fun description(g: SignupGrant): String =
        listOfNotNull(untilDate(g)?.let { tr(R.string.signup_welcome_until, it) }, tr(R.string.signup_welcome_hint)).joinToString("\n")
}

/**
 * 注册送会员「已到账」提醒(0.6.16,挂在对话页):后端开户时自动发放,App 登录后第一次进对话页弹一次,
 * 只有「知道了」和「去看看会员权益」([onOpenBenefits])。
 * 弹不弹以服务端为准(`/me.signupNotice` / `showNotice`),弹出即调 notice-shown;同一次启动里每个账号只问一次
 * ([HuangerAccount.signupWelcome])。老后端没有这些字段时按本机记录只弹一次。取失败不记,下次进对话页再问。
 * 数据经 [HuangerAccount.signupGrants] 取,后端字段换了只换那一层。
 */
@Composable
internal fun SignupWelcomePrompt(onOpenBenefits: () -> Unit) {
    val context = LocalContext.current
    val account = remember { HuangerAccount.get(context) }
    val user by account.user.collectAsState()
    var grant by remember { mutableStateOf<SignupGrant?>(null) }

    LaunchedEffect(user?.accountId) {
        grant = null
        val id = user?.accountId ?: return@LaunchedEffect
        if (account.ownModels.value) return@LaunchedEffect
        // 先刷一次 /me:新后端的 signupNotice 在里面,老后端的到期日也优先用 membership.endsAt
        account.refreshPoints()
        val got = account.signupWelcome.enter(id, account.signupGrants, System.currentTimeMillis(),
            stillSame = { account.user.value?.accountId == id }) ?: return@LaunchedEffect
        grant = got
        // 领取制老后端上替用户领到的:刷新点数与会员,侧栏和账号页马上看得到
        if (!got.serverTracked) account.refreshPoints()
    }

    val g = grant ?: return
    SignupWelcomeDialog(g, onDismiss = { grant = null }, onOpenBenefits = { grant = null; onOpenBenefits() })
}

@Composable
internal fun SignupWelcomeDialog(g: SignupGrant, onDismiss: () -> Unit, onOpenBenefits: () -> Unit) {
    RewardDialog(
        eyebrow = tr(R.string.signup_welcome_eyebrow), title = tr(R.string.signup_welcome_title),
        name = SignupWelcomeCopy.name(g), description = SignupWelcomeCopy.description(g),
        secondary = tr(R.string.signup_welcome_ok), primary = tr(R.string.signup_welcome_benefits),
        onDismiss = onDismiss, onPrimary = onOpenBenefits, modifier = Modifier.testTag("signup-welcome"),
    ) { shine -> MemberCardArt(g, shine) }
}

/** [RewardCard] 版本,截图测试用。 */
@Composable
internal fun SignupWelcomeCard(g: SignupGrant, animate: Boolean, modifier: Modifier = Modifier) {
    RewardCard(
        eyebrow = tr(R.string.signup_welcome_eyebrow), title = tr(R.string.signup_welcome_title),
        name = SignupWelcomeCopy.name(g), description = SignupWelcomeCopy.description(g),
        secondary = tr(R.string.signup_welcome_ok), primary = tr(R.string.signup_welcome_benefits),
        onSecondary = {}, onPrimary = {}, modifier = modifier, animate = animate,
    ) { shine -> MemberCardArt(g, shine) }
}

/**
 * 主视觉:一张轻享会员卡(稿上没有,自己做的,见报告):品牌橙 → 金的斜向渐变,左上闲晃标、右上档名,
 * 左下金色大号天数,右下一枚金色芯片;微微右倾 -6°,外面一圈金色描边,高光由 [shine] 扫过。
 */
@Composable
private fun MemberCardArt(g: SignupGrant, shine: Float) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier
            .size(width = 196.dp, height = 124.dp)
            .rotate(-6f)
            .shadow(14.dp, shape, ambientColor = Color(0x66FD6715), spotColor = Color(0x80B8560F))
            .clip(shape)
            .background(Brush.linearGradient(listOf(Color(0xFFFF8A3D), Color(0xFFFD6715), Color(0xFFE9A23B), Color(0xFFF6CF7A)),
                start = Offset.Zero, end = Offset(560f, 420f)))
            .border(1.2.dp, Brush.linearGradient(listOf(Color(0xFFFFF1C9), Color(0x66FFFFFF), Color(0xFFFFE08A))), shape)
            .testTag("signup-welcome-card"),
    ) {
        // 底纹:右下两道同心弧
        Canvas(Modifier.matchParentSize()) {
            val c = Offset(size.width * 1.02f, size.height * 1.1f)
            drawCircle(Color.White.copy(alpha = 0.10f), size.height * 0.95f, c)
            drawCircle(Color.White.copy(alpha = 0.08f), size.height * 0.62f, c)
        }
        Column(Modifier.matchParentSize().padding(14.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HuangerLogo(20.dp)
                Spacer(Modifier.width(6.dp))
                Text(tr(R.string.app_name), style = TextStyle(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, color = Color.White))
                Spacer(Modifier.weight(1f))
                Text(
                    if (g.tier == "lite") tr(R.string.signup_welcome_card_tier_lite) else "VIP",
                    Modifier.clip(RoundedCornerShape(50)).background(Color(0x33FFFFFF)).padding(horizontal = 8.dp, vertical = 2.dp),
                    style = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Text(tr(R.string.signup_welcome_card_days, g.days), style = TextStyle(fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.Black,
                    brush = Brush.verticalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFFFF0C4)))))
                Spacer(Modifier.weight(1f))
                // 芯片
                Box(Modifier.size(width = 30.dp, height = 22.dp).clip(RoundedCornerShape(5.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFFFFE7A3), Color(0xFFD9A441), Color(0xFFFFE7A3))))) {
                    Canvas(Modifier.matchParentSize()) {
                        val line = Color(0x66A0701F)
                        drawLine(line, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx())
                        drawLine(line, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), 1.dp.toPx())
                    }
                }
            }
        }
        Canvas(Modifier.matchParentSize()) { drawShine(shine) }
    }
}

/** 截图测试 / 预览用的到账数据。 */
internal fun sampleGrant(now: Long): SignupGrant {
    val until = now + 30 * SignupWelcomeGate.DAY_MS
    // 新后端 /me.signupNotice 的样子:memberEndDay 是北京日期,不带发放时刻
    val day = Instant.ofEpochMilli(until).atZone(ZoneId.of("Asia/Shanghai")).toLocalDate().toString()
    return SignupGrant(days = 30, tier = "lite", grantedAt = null, until = until, untilDay = day, serverTracked = true)
}
