package ai.xianhuang.agent.core.access

import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.6.14 A3x 复测 blk1:结束说明写成「设置 › 应用权限（Application access）」。给模型的提示词和工具返回里
 * 设置名统一用 App 里的正式叫法(中文「应用访问」,英文「App access」),并告诉模型照这个叫法、不中英混写。
 * 0.7.2.1 起位置是「安全中心 › 应用权限 › 应用访问」(英文 Safety center › App permissions › App access)。
 */
class AppAccessNamingTest {
    private val texts: Map<String, String> = mapOf(
        "capabilities/app-access.md" to Prompts.read("capabilities/app-access.md"),
        "feedback app_access_allowed" to Feedback.format("app_access_allowed", "app" to "com.jingdong.app.mall"),
        "feedback app_access_declined" to Feedback.format("app_access_declined", "app" to "com.jingdong.app.mall"),
    ) + listOf("app_blocked", "app_access_unavailable", "app_access_protected", "app_access_unverified")
        .associate { "AppAccessDenied $it" to AppAccessDenied(it, "com.jingdong.app.mall").message.orEmpty() }

    @Test fun noOtherNameForTheSetting() {
        for ((where, text) in texts) {
            assertFalse("$where still says Application access", "Application access" in text)
            // 只在完整路径「安全中心 › 应用权限 › 应用访问」(0.7.2.1 起的位置)和「不要只叫应用权限」的说明里出现
            val rest = text.replace("安全中心 › 应用权限 › 应用访问", "").replace("not just 应用权限", "").replace("never just 应用权限", "")
            assertFalse("$where calls it 应用权限", "应用权限" in rest)
            assertFalse("$where still points at the old place", "设置 › 应用访问" in text || "Settings › App access" in text)
        }
    }

    @Test fun toldToUseTheExactNameWhereTheUserIsToldAboutIt() {
        for (where in listOf("capabilities/app-access.md", "feedback app_access_declined", "AppAccessDenied app_blocked")) {
            assertTrue("$where must name 应用访问", "安全中心 › 应用权限 › 应用访问" in texts.getValue(where))
        }
    }
}
