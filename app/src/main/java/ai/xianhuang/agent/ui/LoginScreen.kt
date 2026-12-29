package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.account.OneKeyLogin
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import android.widget.Toast
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.launch
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt

/**
 * 闲晃账号登录:手机号 + 短信验证码。登录后模型由闲晃提供,不用选模型、不用填 Key。
 * 视觉按 Figma「16 · 登录与首次使用」定稿(01 手机号登录),只有这一套配色([OnboardColors]),不跟随深色模式。
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun LoginScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    val account = remember { HuangerAccount.get(context) }
    val scope = rememberCoroutineScope()
    var phone by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var agreed by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    // 一键登录进行中(按钮上写「登录中…」)、和上一次没登成的说明(常驻在按钮下面,再点一键登录时清掉)
    var oneKeyBusy by remember { mutableStateOf(false) }
    var oneKeyNote by rememberSaveable { mutableStateOf<String?>(null) }
    // 提示(已发送不提示;错误、被挤下线等)统一用 toast,页面上不留提示位。
    // 未勾协议例外:只弹 toast 时一闪而过、部分机型压根不显示,点登录像没反应(0.6.14 OPPO A3x),
    // 所以同时抖一下协议那一行、在它下面写出原因,勾上就收起
    fun toast(msg: String?) { if (!msg.isNullOrBlank()) Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
    var agreeNudge by remember { mutableIntStateOf(0) }
    /**
     * 要登录、要发验证码了(都会把手机号交给服务端):没勾协议就提示并返回 false。
     * 勾了就在请求发出之前记下已同意隐私政策(官网包):从这一刻起请求才带安装标识、机型等设备信息,登录要用它绑定设备。
     */
    fun agreedOrNudge(): Boolean {
        val tip = LoginAgreement.proceed(agreed) { ai.xianhuang.agent.account.PrivacyGate.recordLoginAgreement(context) } ?: return true
        agreeNudge += 1
        toast(context.getString(tip))
        return false
    }
    // 被挤下线/登录过期回到这里:toast 一次原因,读过就清
    // 被挤下线的说明:登录页上常驻一行(不只 toast 一闪),打开 App 时也在;进了登录页算看过,清掉存下的
    val signedOut = androidx.compose.runtime.remember { account.signedOutNote.value }
    LaunchedEffect(Unit) { signedOut?.let { toast(it); account.signedOutNoteShown() } }
    // 邀请制:新账号登录(验证码、一键登录、微信)时服务端回 invite_required 和一张票,转到下一页填邀请码
    var ticket by rememberSaveable { mutableStateOf<String?>(null) }
    // 登录前预检(0.6.17):账号同时在线已满时服务端先回 kick_confirm,弹窗列出会下线的手机,确认后才登录
    var kick by remember { mutableStateOf<ai.xianhuang.agent.account.HuangerError?>(null) }
    var kickBusy by remember { mutableStateOf(false) }
    // 登录没成功的说明:常驻在登录按钮上面(toast 在部分机型一闪而过,点「继续登录」被拦下后像没反应),再次登录时清掉
    var loginNote by rememberSaveable { mutableStateOf<String?>(null) }
    fun onLoginError(e: Throwable) {
        val h = e as? ai.xianhuang.agent.account.HuangerError
        when {
            h?.needsInvite == true -> ticket = h.ticket
            h?.needsKickConfirm == true -> kick = h
            else -> { loginNote = LoginErrorCopy.note(e); toast(loginNote ?: e.message) }
        }
    }
    kick?.let { k ->
        KickConfirmDialog(
            k.kick!!, kickBusy,
            onConfirm = {
                kickBusy = true
                loginNote = null
                scope.launch {
                    account.confirmLogin(k.ticket!!, phone.takeIf { it.length == 11 })
                        .onSuccess { kick = null; onDone() }
                        .onFailure { e -> kick = null; onLoginError(e) }
                    kickBusy = false
                }
            },
            onCancel = { kick = null },
        )
    }
    ticket?.let { t ->
        InviteScreen(t, phone.takeIf { it.length == 11 }, onDone, onBack = { ticket = null; code = "" })
        return
    }
    var countdown by remember { mutableIntStateOf(0) }
    var sending by remember { mutableStateOf(false) }
    val codeFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val phoneFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(countdown) { if (countdown > 0) { delay(1000); countdown -= 1 } }
    val phoneOk = Regex("^1\\d{10}$").matches(phone)
    val codeOk = Regex("^\\d{4,6}$").matches(code)

    val look = OnboardColors
    // 矮屏(如 360×640)插画缩小,表单、登录按钮和协议勾选一屏放得下
    val shortScreen = LocalConfiguration.current.screenHeightDp < 700
    var wechat by remember { mutableStateOf(false) }
    // 应用商店精简包只留手机号验证码登录(见 docs/dev/store-build.md)
    LaunchedEffect(Unit) { if (!ai.xianhuang.agent.BuildConfig.STORE) wechat = ai.xianhuang.agent.account.WechatLogin.available(context) }
    val canSend = phoneOk && countdown == 0 && !busy && !sending
    val sendCode: () -> Unit = send@{
        // 发验证码这一下手机号就交给服务端了:和登录一样先要勾协议(0.7.3.5 真机回归 R5:没勾也能发码)。
        // 没勾时提示同一句、抖协议那一行,不发请求、不开始倒计时;勾上再点照常发
        if (!agreedOrNudge()) return@send
        // 点下立刻开始倒计时并把光标移到验证码框,不等服务端回话;发送失败再退回
        sending = true
        countdown = 60
        runCatching { codeFocus.requestFocus() }
        scope.launch {
            account.sendCode(phone).onFailure { countdown = 0; toast(it.message) }
            sending = false
        }
        Unit
    }

    // 定稿「16 · 登录与首次使用 / 01 手机号登录」(Figma 4055:1410):橙底格纹、标题贴纸、晃儿插画、
    // 米白表单卡、橙色登录按钮、「或」、深色一键登录胶囊、协议勾选。
    // 定稿左上的 App 图标和标题下的副标题已去掉(11-11 用户要求),标题贴纸直接接状态栏下的留白
    OnboardBackground(look) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars)
                .imePadding().verticalScroll(rememberScrollState()).padding(horizontal = OnboardMargin),
        ) {
            Image(
                painterResource(R.drawable.onboard_login_title), LOGIN_TITLE,
                Modifier.padding(start = 11.dp, top = if (shortScreen) 8.dp else 20.dp).size(260.dp, 76.dp), contentScale = ContentScale.Fit,
            )
            Image(
                painterResource(R.drawable.onboard_login_art), null,
                Modifier.padding(start = 22.dp, top = 4.dp).then(if (shortScreen) Modifier.size(220.dp, 115.dp) else Modifier.size(290.dp, 152.dp)),
                contentScale = ContentScale.Fit,
            )
            // 被挤下线 / 登录失效的说明:常驻一行(0.6.16.1 B5)
            signedOut?.let { Text(it, Modifier.padding(top = 12.dp).fillMaxWidth().testTag("login-signed-out"), style = OnboardType.Field, color = look.onPage) }
            loginNote?.let {
                Text(it, Modifier.padding(top = 12.dp).fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.testTag("login-note"),
                    style = OnboardType.Field, color = look.onPage)
            }
            // 表单卡:米白底、1.5 深色描边、圆角 16;两行之间一条浅灰线
            Column(
                Modifier.padding(top = 12.dp).fillMaxWidth().clip(FormShape).background(look.card).border(1.5.dp, look.cardEdge, FormShape)
                    .padding(horizontal = 12.dp),
            ) {
                FormRow(OnboardIcon.Phone, look) {
                    FormField(phone, { phone = it.filter(Char::isDigit).take(11) }, "请输入手机号", KeyboardType.Phone, "login-phone", look, phoneFocus)
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(look.cardRule))
                FormRow(OnboardIcon.Shield, look) {
                    Box(Modifier.weight(1f)) {
                        FormField(code, { code = it.filter(Char::isDigit).take(6) }, "验证码", KeyboardType.Number, "login-code", look, codeFocus)
                    }
                    Box(Modifier.padding(end = 22.dp).size(1.dp, 28.dp).background(look.placeholder))
                    Text(
                        if (countdown > 0) "${countdown}s 后重发" else "获取验证码",
                        Modifier.clickable(enabled = canSend, onClick = sendCode).padding(vertical = 10.dp).testTag("login-send"),
                        style = OnboardType.Field, color = if (canSend) look.accent else look.placeholder, maxLines = 1,
                    )
                }
            }
            OnboardOrangeButton(
                if (busy) "登录中…" else "验证码登录", look, {
                    if (!agreedOrNudge()) return@OnboardOrangeButton
                    loginNote = null
                    scope.launch {
                        busy = true
                        account.login(phone, code).onSuccess { onDone() }.onFailure(::onLoginError)
                        busy = false
                    }
                },
                Modifier.padding(top = 18.dp).fillMaxWidth().testTag("login-submit"),
                enabled = !busy && phoneOk && codeOk,
            )
            // 「或」:两条 126 宽的白线(70%)夹一个字
            if (!ai.xianhuang.agent.BuildConfig.STORE) Row(Modifier.fillMaxWidth().padding(top = 11.dp, start = 18.dp, end = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).height(1.dp).background(look.onPageSoft))
                Text("或", Modifier.padding(horizontal = 17.dp), style = OnboardType.Field, color = look.onPage)
                Box(Modifier.weight(1f).height(1.dp).background(look.onPageSoft))
            }
            // 本机号码一键登录:点了先查(后端开关、密钥、手机卡、移动数据、SDK 环境),能用就拉起运营商授权页,
            // 拿到 token 走后端 /auth/onekey,登录成功和验证码登录同一套处理;用不了或没登成按原因提示,焦点给验证码登录
            if (!ai.xianhuang.agent.BuildConfig.STORE) OnboardPill(
                if (oneKeyBusy) "登录中…" else "手机号授权一键登录", look, {
                    if (!agreedOrNudge()) return@OnboardPill
                    val activity = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
                        .filterIsInstance<android.app.Activity>().firstOrNull() ?: return@OnboardPill
                    scope.launch {
                        busy = true
                        oneKeyBusy = true
                        oneKeyNote = null
                        // 没登成的说明:服务端回了原因(如「一键登录凭证无效，请改用验证码登录」)就照原样给,
                        // 用不了一键登录就按原因给;邀请码、挤下线确认照旧转下一页
                        val note = OneKeyLogin.check(context)?.let(OneKeyLogin::tip) ?: when (val r = OneKeyLogin.authorize(activity)) {
                            is OneKeyLogin.Outcome.Token -> account.loginOneKey(r.token).fold(
                                onSuccess = { onDone(); null },
                                onFailure = { e ->
                                    if (OneKeyLogin.isDetour(e)) { onLoginError(e); null }
                                    else OneKeyLogin.serverNote(e) ?: OneKeyLogin.tip(OneKeyLogin.Reason.Failed)
                                },
                            )
                            is OneKeyLogin.Outcome.Fail -> OneKeyLogin.tip(r.reason)
                        }
                        busy = false
                        oneKeyBusy = false
                        if (note != null) {
                            // toast 在部分机型上一闪而过或不显示(0.7.0.0 F2 点了「像没反应」),按钮下面常驻一行,焦点给验证码登录
                            oneKeyNote = note
                            toast(note)
                            runCatching { (if (phoneOk) codeFocus else phoneFocus).requestFocus() }
                        }
                    }
                },
                Modifier.padding(top = 12.dp).fillMaxWidth().testTag("login-onekey"), enabled = !busy,
                icon = { OnboardIconImage(OnboardIcon.AuthShield, look.pillInk, look.pill) },
            )
            oneKeyNote?.let {
                Text(
                    it,
                    Modifier.fillMaxWidth().padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("login-onekey-note"),
                    style = OnboardType.Agreement, color = look.onPage, textAlign = TextAlign.Center,
                )
            }
            // 微信登录:定稿没画,服务端开通了移动应用、手机装了微信才显示,样式同一键登录
            if (wechat) {
                OnboardPill(
                    "微信登录", look, {
                        if (!agreedOrNudge()) return@OnboardPill
                        scope.launch {
                            busy = true
                            val wxCode = ai.xianhuang.agent.account.WechatLogin.authorize(context)
                            if (wxCode == null) toast("没有完成微信授权")
                            else account.loginWechat(wxCode).onSuccess { onDone() }.onFailure(::onLoginError)
                            busy = false
                        }
                    },
                    Modifier.padding(top = 12.dp).fillMaxWidth().testTag("login-wechat"), enabled = !busy,
                )
            }
            // 没勾协议点了登录:这一行左右抖一下(系统关了动画就不抖),下面出一句原因
            val shake = remember { Animatable(0f) }
            val reduceMotion = HuangerTheme.reduceMotion
            val agreeInView = remember { BringIntoViewRequester() }
            LaunchedEffect(agreeNudge) {
                if (agreeNudge == 0) return@LaunchedEffect
                runCatching { agreeInView.bringIntoView() }
                if (!reduceMotion) {
                    shake.snapTo(0f)
                    shake.animateTo(0f, keyframes {
                        durationMillis = LoginAgreement.SHAKE_MS
                        LoginAgreement.shakeKeyframes().forEach { (t, dx) -> dx at t }
                    })
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 18.dp).offset { IntOffset((shake.value * density).roundToInt(), 0) }
                    .bringIntoViewRequester(agreeInView),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
            ) {
                // 勾选框:18 圆、1.5 白描边;勾上后填白底、橙勾。勾用线画在圆的正中
                val box = look.onPage
                val tick = look.accent
                Box(
                    Modifier.size(18.dp).clip(CircleShape).clickable { agreed = !agreed }.then(
                        if (agreed) Modifier.background(box) else Modifier.border(1.5.dp, look.onPage, CircleShape),
                    ).testTag("login-agree"),
                ) {
                    if (agreed) androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
                        val w = size.width; val h = size.height
                        val path = androidx.compose.ui.graphics.Path().apply {
                            moveTo(w * 0.28f, h * 0.52f); lineTo(w * 0.44f, h * 0.67f); lineTo(w * 0.73f, h * 0.36f)
                        }
                        drawPath(path, tick, style = androidx.compose.ui.graphics.drawscope.Stroke(width = w * 0.11f,
                            cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                    }
                }
                Spacer(Modifier.size(8.dp))
                val link = OnboardType.Agreement.copy(textDecoration = TextDecoration.Underline)
                Text("我已阅读并同意", Modifier.clickable { agreed = !agreed }, style = OnboardType.Agreement, color = look.onPage)
                Text("《用户协议》", Modifier.clickable { openInBrowser(context, ai.xianhuang.agent.about.HuangerLinks.APP_TERMS) }, style = link, color = look.onPage)
                Spacer(Modifier.size(4.dp))
                Text("《隐私政策》", Modifier.clickable { openInBrowser(context, ai.xianhuang.agent.about.HuangerLinks.APP_PRIVACY) }, style = link, color = look.onPage)
            }
            if (agreeNudge > 0 && !agreed) {
                Text(
                    androidx.compose.ui.res.stringResource(R.string.login_agree_first),
                    Modifier.fillMaxWidth().padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("login-agree-tip"),
                    style = OnboardType.Agreement, color = look.onPage, textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(if (shortScreen) 16.dp else 32.dp))
        }
    }
}

/** 标题贴纸的读屏文字。 */
internal const val LOGIN_TITLE = "嗨，我是晃儿"

/** 登录、发验证码前的协议勾选:没勾时给哪句提示、协议那一行怎么抖。纯逻辑,单测覆盖。 */
internal object LoginAgreement {
    /** 抖一次的总时长(毫秒)。 */
    const val SHAKE_MS = 360

    /** 没勾协议时要提示的文字;勾了返回 null,可以登录。 */
    fun blockTip(agreed: Boolean): Int? = if (agreed) null else R.string.login_agree_first

    /** 点了发码 / 登录:勾了先 [recordAgreement](记下已同意隐私政策)再放行、返回 null;没勾不记,返回提示。 */
    fun proceed(agreed: Boolean, recordAgreement: () -> Unit): Int? = blockTip(agreed) ?: run { recordAgreement(); null }

    /** 抖动关键帧:时刻(毫秒)到水平位移(dp),左右来回、幅度递减,从 0 起、回到 0 停。 */
    fun shakeKeyframes(): List<Pair<Int, Float>> =
        listOf(0 to 0f, 45 to -10f, 105 to 10f, 165 to -8f, 225 to 6f, 285 to -3f, SHAKE_MS to 0f)
}

private val FormShape = RoundedCornerShape(16.dp)

/** 表单一行:左边线条图标(24 宽居中)、竖分隔(1×18)、输入。行高 59(定稿 124 高的卡分两行)。 */
@Composable
private fun FormRow(icon: OnboardIcon, look: OnboardLook, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().height(61.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.padding(start = 9.dp).size(24.dp), contentAlignment = Alignment.Center) {
            OnboardIconImage(icon, look.cardInk, look.card, Modifier.scale(0.9f))
        }
        Box(Modifier.padding(start = 17.dp, end = 17.dp).size(1.dp, 18.dp).background(look.cardInk))
        content()
    }
}

@Composable
private fun FormField(value: String, onChange: (String) -> Unit, placeholder: String, keyboard: KeyboardType, tag: String, look: OnboardLook,
                      focus: androidx.compose.ui.focus.FocusRequester? = null) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        if (value.isEmpty()) Text(placeholder, style = OnboardType.Field, color = look.placeholder, maxLines = 1)
        BasicTextField(
            value, onChange,
            Modifier.fillMaxWidth().testTag(tag).then(if (focus != null) Modifier.focusRequester(focus) else Modifier),
            singleLine = true,
            textStyle = OnboardType.Field.copy(color = look.cardInk, letterSpacing = 0.5.sp),
            cursorBrush = SolidColor(look.accent), keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        )
    }
}
