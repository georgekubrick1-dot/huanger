package ai.xianhuang.agent.settings

import ai.xianhuang.agent.settings.ModelReadiness.UsageUnit
import ai.xianhuang.agent.ui.UsageLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 用量按点数还是 Token 显示(0.6.18.4 对话页吊顶对官方模型用户写了「消耗 94.3 万 Token」)。 */
class UsageUnitTest {
    @Test fun officialModelsShowPoints() {
        assertEquals(UsageUnit.Points, ModelReadiness.usageUnit(signedIn = true, ownModels = false, mainIsOfficial = true))
        // 主模型还没接上(刚登录、正在修)时也不退回 Token
        assertEquals(UsageUnit.Points, ModelReadiness.usageUnit(signedIn = true, ownModels = false, mainIsOfficial = false))
    }

    @Test fun ownModelsSwitchLeftOnButMainStillOfficialShowsPoints() {
        // 点过「使用自己的订阅或 Key」又没配就退出来:开关留着,模型仍是闲晃官方的,花的是点数
        assertEquals(UsageUnit.Points, ModelReadiness.usageUnit(signedIn = true, ownModels = true, mainIsOfficial = true))
    }

    @Test fun onlyReallyOwnModelsShowTokens() {
        assertEquals(UsageUnit.Tokens, ModelReadiness.usageUnit(signedIn = true, ownModels = true, mainIsOfficial = false))
        assertEquals(UsageUnit.Tokens, ModelReadiness.usageUnit(signedIn = false, ownModels = true, mainIsOfficial = false))
    }

    @Test fun signedOutOfficialShowsNothing() {
        assertEquals(UsageUnit.Hidden, ModelReadiness.usageUnit(signedIn = false, ownModels = false, mainIsOfficial = false))
        assertEquals(UsageUnit.Hidden, ModelReadiness.usageUnit(signedIn = false, ownModels = true, mainIsOfficial = true))
    }

    @Test fun pointsNotYetFetchedNeverFallsBackToTokens() {
        val tokens = { "94.3 万 Token" }
        assertNull(UsageLabel.of(UsageUnit.Points, points = { null }, tokens = tokens))
        assertEquals("12 点", UsageLabel.of(UsageUnit.Points, points = { "12 点" }, tokens = tokens))
        assertNull(UsageLabel.of(UsageUnit.Hidden, points = { "12 点" }, tokens = tokens))
        assertEquals("94.3 万 Token", UsageLabel.of(UsageUnit.Tokens, points = { "12 点" }, tokens = tokens))
    }
}
