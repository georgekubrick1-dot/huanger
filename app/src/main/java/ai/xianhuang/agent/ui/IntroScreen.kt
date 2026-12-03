package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign

/** 欢迎页的一步:晃儿说的话(标题 + 几段),一个显得勇敢的主按钮,一个显得怂的退出按钮。 */
internal data class IntroPage(val title: String, val body: List<String>, val brave: String, val chicken: String)

internal object IntroCopy {
    /** 每一步右上角的晃儿插画;定稿只画了三张(预防针、隐私、用户协议),路书两步借用「举手机」那张,精简包第二页借用「用户协议」那张。 */
    fun art(i: Int): Int = when (pages[i].title) {
        "关于你的隐私" -> R.drawable.onboard_intro_art_2
        "我知道你没看用户协议", "陪你聊点啥" -> R.drawable.onboard_intro_art_3
        else -> R.drawable.onboard_intro_art_1
    }

    /** 这个包给的欢迎页:应用商店精简包只聊天,只讲隐私和能做什么两页([storePages]);完整包五页([fullPages])。 */
    val pages: List<IntroPage> get() = if (ai.xianhuang.agent.BuildConfig.STORE) storePages else fullPages

    /** 应用商店精简包(只聊天):隐私与记忆、能做什么不能做什么。不提无线调试、路书、开路人、操作别的 App。 */
    val storePages = listOf(
        IntroPage(
            "关于你的隐私",
            listOf(
                "嗨，我是晃儿。先说说你的隐私：你跟我说的话，会直接发给大模型厂商（比如千问、DeepSeek）去理解和回答，闲晃自己不存档。",
                "为了「越用越懂你」，我会记住一些你亲口告诉我的事：习惯、偏好、喜欢什么……不是我偷偷猜的。",
                "密码、验证码、证件号我一概不记。记住了什么，你随时可以在侧栏「记忆」里查看、删掉。",
            ),
            brave = "记吧，我没什么见不得人的",
            chicken = "不行，我要保护隐私，退出",
        ),
        IntroPage(
            "陪你聊点啥",
            listOf(
                "这个版本的晃儿专心陪你聊天：问问题、出主意、写段文字、查查最新的消息，都可以找我。",
                "我不会碰你手机上的其他 App，也不会替你下单、付款或发消息，钱包和隐私都在你自己手里。",
                "我的回答由 AI 生成，可能会出错；涉及健康、钱和法律的大事，记得再找专业的人确认一下。",
            ),
            brave = "好，开聊吧",
            chicken = "算了，我先退出",
        ),
    )

    val fullPages = listOf(
        IntroPage(
            "先打个预防针",
            listOf(
                "嗨，我是晃儿。在帮你干活之前，得先把丑话说在前头。",
                "第一次配置可能有点繁琐：要开无线调试、配对、给几个权限，步骤不少。",
                "而且不是每台手机都吃这一套，你的手机也可能不支持，配到一半失败也是有可能的。到时候别怪我没提醒你。",
            ),
            brave = "不怕，我徒手搓过小龙虾",
            chicken = "怕了，立即退出",
        ),
        IntroPage(
            "关于你的隐私",
            listOf(
                "你的隐私我们不留。我看到、听到的东西，会直接发给大模型厂商（比如千问、DeepSeek）去理解和处理，闲晃自己不存档。",
                "但为了「越用越懂你」，我会记住一些关于你的事：你的经验、习惯、偏好……这些全部来自你亲口（亲手）告诉我的话，不是我偷偷猜的。",
                "密码、验证码、证件号我一概不记。记住了什么，你随时可以在侧栏「记忆」里查看、删掉。",
            ),
            brave = "记吧，我没什么见不得人的",
            chicken = "不行，我要保护隐私，退出",
        ),
        IntroPage(
            "晃儿越用越快",
            listOf(
                "说实话，第一次用某个 App，我也得到处摸索，绕点弯路、多花点数在所难免。",
                "不过晃友们办成过的事，会留下一本「路书」：在哪一页、点哪个按钮。下次我先翻一翻，抄近道。",
                "放心，抄也不是照抄。每一步我还是盯着屏幕自己判断，App 改版了也不会瞎点。",
            ),
            brave = "那还等什么，带我抄近道",
            chicken = "我宁愿慢慢绕，退出",
        ),
        IntroPage(
            // 标题限宽 190dp,28sp 粗体一行只放得下 6 个字;7 个字会把「人」单独挤到第二行,这里手动断成 4 + 3
            "敢不敢当\n开路人",
            listOf(
                "路书总得有人先走第一遍。你办成的事，可以分享成路书，名字就挂在「开路人」那一栏。",
                "只带步骤，不带你说的话、填的内容和截图；分享前给你过目，不满意随时撤回。",
                "办成了分享出来计开路人积分；卡住了也能分享，计修路人积分，帮后来的人绕开坑。",
            ),
            brave = "这条路，我先开",
            chicken = "我就喜欢跟在后面，退出",
        ),
        IntroPage(
            "我知道你没看用户协议",
            listOf(
                "刚才那个勾，你是不是看都没看就勾上了？没关系，我挑重点跟你说。",
                "干活的时候，我可能会在后台打开、操作你手机上的任何应用：点外卖、查行程、回消息……",
                "不过别怕：我没有你的指纹、人脸，也不知道你的密码。所有付款都要你本人确认，我自己一分钱也花不出去。",
            ),
            brave = "放手干吧，我罩着你",
            chicken = "太吓人了，我还是退出吧",
        ),
    )
}

/**
 * 第一次登录成功后看一次的欢迎页:晃儿用轻松的语气交代几件事(配置可能失败、隐私与记忆、路书让晃儿越用越快、
 * 会操作手机上的应用但付款要本人确认;应用商店精简包只有隐私、能做什么两页)。每一步点主按钮往下,都点完 [onDone];任何一步点退出按钮 [onQuit](退出登录)。
 */
@Composable
fun IntroScreen(onDone: () -> Unit, onQuit: () -> Unit) {
    val look = OnboardColors
    var index by rememberSaveable { mutableIntStateOf(0) }
    // 返回键退到上一步;第一步再按返回不退出登录,也不跳过
    BackHandler(enabled = index > 0) { index -= 1 }
    BackHandler(enabled = index == 0) {}
    // 定稿「16 · 登录与首次使用 / 02–04 引导」(Figma 4055:1499、4055:1561、4055:1623):
    // 橙底格纹、App 图标、「1 / 3」、粗标题 + 手绘下划线、右上晃儿插画、便签纸正文(段落间橙线)、分页点、深色胶囊主按钮、白字退出
    OnboardBackground(look) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars)
                .testTag("intro"),
        ) {
            AnimatedContent(index, Modifier.weight(1f), label = "intro") { i ->
                val page = IntroCopy.pages[i]
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    Box(Modifier.fillMaxWidth().heightIn(min = 205.dp)) {
                        Image(
                            painterResource(IntroCopy.art(i)), null,
                            Modifier.align(Alignment.TopEnd).padding(top = 30.dp, end = 6.dp).size(186.dp, 156.dp), contentScale = ContentScale.Fit,
                        )
                        Column(Modifier.padding(start = 26.dp, top = 14.dp)) {
                            OnboardLogo(67.dp)
                            Text(
                                "${i + 1} / ${IntroCopy.pages.size}", Modifier.padding(start = 2.dp, top = 17.dp),
                                style = OnboardType.Step, color = look.onPage,
                            )
                            Text(
                                page.title, Modifier.padding(top = 4.dp).widthIn(max = 190.dp).testTag("intro-title"),
                                style = OnboardType.Title, color = look.onPage,
                            )
                            OnboardUnderline(look.onPage, Modifier.padding(start = 16.dp, top = 1.dp))
                        }
                    }
                    OnboardNote(look, Modifier.padding(start = 13.dp, end = 10.dp, bottom = 8.dp)) {
                        page.body.forEachIndexed { n, p ->
                            if (n > 0) Box(Modifier.padding(vertical = 18.dp).fillMaxWidth().height(1.dp).background(look.noteRule))
                            Text(p, style = OnboardType.Note, color = look.cardInk)
                        }
                    }
                }
            }
            OnboardDots(IntroCopy.pages.size, index, look, Modifier.padding(top = 8.dp, bottom = 18.dp))
            val page = IntroCopy.pages[index]
            OnboardPill(
                page.brave, look,
                { if (index < IntroCopy.pages.lastIndex) index += 1 else onDone() },
                Modifier.padding(horizontal = OnboardMargin).fillMaxWidth().testTag("intro-brave"),
            )
            Text(
                page.chicken,
                Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 16.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onQuit)
                    .padding(vertical = 9.dp).testTag("intro-quit"),
                style = OnboardType.Secondary, color = look.onPage, textAlign = TextAlign.Center,
            )
        }
    }
}
