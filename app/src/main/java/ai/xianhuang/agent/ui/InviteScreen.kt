package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.GrabResult
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.account.HuangerError
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 登录后的邀请码页(邀请制内测,新账号才会到这里)。验证码、一键登录、微信登录都已经过了,[ticket] 带着这次登录,
 * 填码点「进入闲晃」即完成注册;没填码进不了主页面。「抢一个」凭票据向服务端领一个当批的码;这一批抢完时弹出浮层,
 * 只告诉用户下一次发放的时间(北京时间),不说发多少个。「返回登录页」/ 系统返回 [onBack] 重新登录。
 * 视觉按定稿「05 填写邀请码」(375×812):橙底格纹、App 图标、「填个码，开晃」+ 手绘下划线、两行说明、晃儿举码插画、
 * 米白输入卡(右侧竖线 +「抢一个」)、深色「进入闲晃」胶囊、白字「返回登录页」;和登录页同一套 [OnboardColors],不跟随深色模式。
 */
@Composable
fun InviteScreen(ticket: String, phone: String?, onDone: () -> Unit, onBack: () -> Unit) =
    OnboardBackground(OnboardColors) { InviteBody(ticket, phone, onDone, onBack) }

@Composable
private fun InviteBody(ticket: String, phone: String?, onDone: () -> Unit, onBack: () -> Unit) {
    val look = OnboardColors
    val context = LocalContext.current
    val account = remember { HuangerAccount.get(context) }
    val scope = rememberCoroutineScope()
    var invite by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    // 提示统一 toast,页面上不留提示位
    fun toast(msg: String?) { if (!msg.isNullOrBlank()) android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show() }
    var soldOut by remember { mutableStateOf<GrabResult.SoldOut?>(null) }
    BackHandler(onBack = onBack)
    // 矮屏(如 360×640)插画缩小,输入卡和按钮一屏放得下
    val shortScreen = LocalConfiguration.current.screenHeightDp < 700
    val canGrab = !busy

    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars)
            .imePadding().verticalScroll(rememberScrollState()).padding(horizontal = OnboardMargin),
    ) {
        // 定稿:图标 59 方、左 29.5;标题左 25、字顶 138;下划线 40,168;说明 14/20 两行;插画 244×191 于 64,242(卡片矢量层伸到 x=302)
        OnboardLogo(59.dp, Modifier.padding(start = 11.dp, top = 6.dp))
        Text("填个码，开晃", Modifier.padding(start = 7.dp, top = if (shortScreen) 14.dp else 22.dp), style = OnboardType.Title, color = look.onPage)
        OnboardUnderline(look.onPage, Modifier.padding(start = 21.dp))
        Text(
            "闲晃正在邀请制内测。\n填个邀请码，和有趣的人一起出发。",
            Modifier.padding(start = 9.dp, top = 14.dp),
            fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, color = look.onPage,
        )
        Image(
            painterResource(R.drawable.onboard_invite_art), null,
            Modifier.align(Alignment.CenterHorizontally).padding(top = 5.dp)
                .then(if (shortScreen) Modifier.size(182.dp, 142.dp) else Modifier.size(244.dp, 191.dp)),
            contentScale = ContentScale.Fit,
        )
        // 输入卡:米白底、1.5 深色描边、圆角 15.25,高 58.5;右边 1×28 灰竖线 +「抢一个」
        Row(
            Modifier.padding(top = 18.dp).fillMaxWidth().height(58.dp).clip(InviteCardShape).background(look.card)
                .border(1.5.dp, look.cardEdge, InviteCardShape).padding(start = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (invite.isEmpty()) Text("请输入邀请码", fontSize = 16.sp, color = look.placeholder, maxLines = 1)
                BasicTextField(
                    invite, { invite = it.filter(Char::isLetterOrDigit).take(12).uppercase() },
                    Modifier.fillMaxWidth().testTag("invite-code"), singleLine = true,
                    textStyle = OnboardType.Field.copy(color = look.cardInk, letterSpacing = 1.sp),
                    cursorBrush = SolidColor(look.accent),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, capitalization = KeyboardCapitalization.Characters),
                )
            }
            Box(Modifier.padding(start = 12.dp).size(1.dp, 28.dp).background(look.placeholder))
            Text(
                "抢一个",
                Modifier.clickable(enabled = canGrab) {
                    scope.launch {
                        busy = true
                        account.grabInvite(ticket)
                            .onSuccess { r ->
                                when (r) {
                                    is GrabResult.Got -> { invite = r.code; toast("抢到了，点「进入闲晃」就行") }
                                    is GrabResult.SoldOut -> soldOut = r
                                }
                            }
                            .onFailure { toast(it.message) }
                        busy = false
                    }
                }.padding(start = 20.dp, end = 34.dp, top = 16.dp, bottom = 16.dp).testTag("invite-grab"),
                style = OnboardType.Field, color = if (canGrab) look.accent else look.placeholder, maxLines = 1,
            )
        }
        // 没填码进不了主页面:码不到 4 位时按钮置灰不可点
        OnboardPill(
            if (busy) "请稍候…" else "进入闲晃", look, {
                scope.launch {
                    busy = true
                    account.redeemInvite(ticket, invite, phone)
                        .onSuccess { onDone() }
                        .onFailure { e ->
                            // 票据过期(10 分钟):回登录页重新登录
                            if ((e as? HuangerError)?.code == "ticket_expired") onBack() else toast(e.message)
                        }
                    busy = false
                }
            },
            Modifier.padding(top = 26.dp).fillMaxWidth().testTag("invite-submit"),
            enabled = !busy && invite.trim().length >= 4,
        )
        Text(
            "返回登录页",
            Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp).clip(CircleShape)
                .clickable(enabled = !busy, role = Role.Button, onClick = onBack).padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("invite-back"),
            style = OnboardType.Secondary, color = look.onPage,
        )
        Spacer(Modifier.height(if (shortScreen) 16.dp else 32.dp))
    }

    soldOut?.let { s ->
        AlertDialog(
            onDismissRequest = { soldOut = null },
            title = { Text("这一批抢完了") },
            text = {
                Text(
                    if (s.nextReleaseAt > 0) "下一次发放时间：${nextReleaseText(s.nextReleaseAt)}（北京时间），到时再来抢。"
                    else s.message,
                    Modifier.testTag("invite-next-release"),
                )
            },
            confirmButton = { TextButton({ soldOut = null }) { Text("知道了") } },
        )
    }
}

private val InviteCardShape = RoundedCornerShape(15.25.dp)

/** 下一次发放时间:北京时间「11月8日 00:00」;是今天、明天时写「今天 / 明天 00:00」。 */
internal fun nextReleaseText(at: Long, now: Long = System.currentTimeMillis()): String {
    val tz = TimeZone.getTimeZone("Asia/Shanghai")
    val day = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).apply { timeZone = tz }
    val time = SimpleDateFormat("HH:mm", Locale.CHINA).apply { timeZone = tz }.format(Date(at))
    val target = day.format(Date(at))
    return when (target) {
        day.format(Date(now)) -> "今天 $time"
        day.format(Date(now + 86_400_000L)) -> "明天 $time"
        else -> SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).apply { timeZone = tz }.format(Date(at))
    }
}
