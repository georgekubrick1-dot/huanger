package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatBackdropDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun backdropSwitchesBetweenLightAndDarkImages() {
        var dark by mutableStateOf(false)
        compose.setContent { HuangerTheme(dark = dark) { ChatBackdrop() } }
        compose.onNodeWithTag("chat-thread-background-light").assertExists()
        val lightLuminance = averageLuminance()
        compose.runOnIdle { dark = true }
        compose.onNodeWithTag("chat-thread-background-light").assertDoesNotExist()
        compose.onNodeWithTag("chat-thread-background-dark").assertExists()
        val darkLuminance = averageLuminance()
        assertTrue("夜间窗影应显著暗于浅色窗影", darkLuminance < lightLuminance * 0.5f)
        compose.runOnIdle { dark = false }
        compose.onNodeWithTag("chat-thread-background-dark").assertDoesNotExist()
        compose.onNodeWithTag("chat-thread-background-light").assertExists()
    }

    @Test fun contactCardFollowsThemeAndKeepsNavigation() {
        var dark by mutableStateOf(false)
        var opened = 0
        val card = ai.xianhuang.agent.im.ChatContactCard("theme-test", "名片主题测试", null, "一起出去走走")
        compose.setContent {
            HuangerTheme(dark = dark) {
                ContactCardBubble(card, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { opened++ }
            }
        }
        val light = contactCardLuminance()
        compose.runOnIdle { dark = true }
        val night = contactCardLuminance()
        assertTrue("深色名片不应保留白底", night < light * 0.5f)
        compose.onNodeWithText("名片主题测试").assertExists()
        compose.onNodeWithText("一起出去走走").assertExists()
        compose.onNodeWithTag("chat-contact-card").performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals(1, opened); dark = false }
        assertTrue("切回浅色应恢复原有表面", kotlin.math.abs(contactCardLuminance() - light) < 0.02f)
    }

    @Test fun unavailableContactCardCannotOpenProfile() {
        val card = ai.xianhuang.agent.im.ChatContactCard("theme-test", "旧昵称", null, null, available = false)
        compose.setContent {
            HuangerTheme(dark = true) {
                ContactCardBubble(card, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { error("注销名片不可打开") }
            }
        }
        compose.onNodeWithText("该用户已注销").assertExists()
        compose.onNodeWithTag("chat-contact-card").assertHasNoClickAction()
    }

    private fun contactCardLuminance(): Float {
        val pixels = compose.onNodeWithTag("chat-contact-card").captureToImage().toPixelMap()
        return pixels[pixels.width - 3, pixels.height / 2].luminance()
    }

    private fun averageLuminance(): Float {
        val pixels = compose.onNodeWithTag("chat-thread-backdrop").captureToImage().toPixelMap()
        val samples = (1..9).flatMap { x ->
            (1..9).map { y -> pixels[pixels.width * x / 10, pixels.height * y / 10].luminance() }
        }
        assertTrue("背景应有图案而非纯色", samples.max() - samples.min() > 0.02f)
        return samples.average().toFloat()
    }
}
