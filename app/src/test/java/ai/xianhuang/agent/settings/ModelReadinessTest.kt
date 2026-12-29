package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.core.model.ListedModel
import ai.xianhuang.agent.core.model.ModelRole
import ai.xianhuang.agent.settings.ModelReadiness.Action
import ai.xianhuang.agent.ui.Fix
import ai.xianhuang.agent.ui.StatusCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator

/** #24:发送前与设置页同一个判断;官方模型没接上时自己补、补不上按登录失效处理。 */
class ModelReadinessTest {
    @get:Rule val tmp = TemporaryFolder()

    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun store() = ProviderStore(tmp.root, AesGcmKeyCipher { key })

    private val ready = SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true)
    private val base = "https://api.test/v1/huanger/llm"
    private val window = 256_000
    private val header = "X-Huanger-Session"
    private val mainCaps = Capabilities(toolCalls = true, vision = true, contextTokens = window, reasoning = false)

    /** 和 HuangerAccount.connectModels 一样接上官方模型。 */
    private fun connectOfficial(s: ProviderStore): Provider {
        val p = s.connect("闲晃", ProviderConfig.Kind.OpenAiCompat, base, "", listOf(ListedModel("huanger-main")),
            sessionHeader = header, verified = setOf("huanger-main"))
        assertTrue(s.use(ModelRole.Main, p.id, "huanger-main", mainCaps))
        return p
    }

    private fun needsRepair(s: ProviderStore): Boolean {
        val p = s.providers.value.firstOrNull { it.name == "闲晃" && it.baseUrl == base }
        val main = s.configFor(ModelRole.Main)
        return ModelReadiness.officialNeedsRepair(p, p?.let { s.hasKey(it.id) } == true, main?.providerId, main?.capabilities, header, window)
    }

    @Test fun settingsAndSendShareOneVerdict() {
        val s = store()
        // 主模型没选:设置首页不再写死「一切就绪」,和发送前一样拦住
        assertFalse(ModelReadiness.hasMainModel(s.roles.value))
        val check = Prerequisites.check(ready, ModelReadiness.hasMainModel(s.roles.value))
        assertFalse(check.canStartTask)
        connectOfficial(s)
        assertTrue(Prerequisites.check(ready, ModelReadiness.hasMainModel(s.roles.value)).canStartTask)
    }

    @Test fun officialModeReportsRepairInsteadOfAddModel() {
        val c = Prerequisites.check(ready, hasMainModel = false, officialModels = true)
        assertEquals(listOf<Problem>(Problem.OfficialModelMissing), c.problems)
        assertFalse(c.canStartTask)
        assertEquals(Fix.RepairOfficialModel, StatusCopy.directFix(Problem.OfficialModelMissing))
        // 自己的 Key 模式仍然是去配模型
        assertEquals(listOf<Problem>(Problem.NoModel), Prerequisites.check(ready, hasMainModel = false).problems)
        assertEquals(Fix.AddModel, StatusCopy.directFix(Problem.NoModel))
    }

    @Test fun officialProviderRemovedOrMissingIsRepairedByReconnect() {
        val s = store()
        assertTrue(needsRepair(s))
        val p = connectOfficial(s)
        assertFalse(needsRepair(s))
        // 续期被拒 / 升级拦截时本机退出会删掉官方服务商:主模型跟着变成没选
        s.removeProvider(p.id)
        assertEquals(null, s.roles.value.main)
        assertTrue(needsRepair(s))
        connectOfficial(s)
        assertFalse(needsRepair(s))
        assertTrue(ModelReadiness.hasMainModel(s.roles.value))
    }

    @Test fun mainOnAnotherProviderOrStaleWindowNeedsRepair() {
        val s = store()
        connectOfficial(s)
        val other = s.connect("P", ProviderConfig.Kind.OpenAiCompat, "https://p.test/v1", "k", listOf(ListedModel("m")))
        assertTrue(s.use(ModelRole.Main, other.id, "m", mainCaps))
        // 切回官方时主模型还指着自己的那家:要重新接
        assertTrue(needsRepair(s))
        val official = s.providers.value.first { it.name == "闲晃" }
        assertTrue(ModelReadiness.officialNeedsRepair(official, false, official.id, mainCaps.copy(contextTokens = 64_000), header, window))
        assertTrue(ModelReadiness.officialNeedsRepair(official, true, official.id, mainCaps, header, window))
    }

    /**
     * 0.7.3.8 回归 N5:升级上来的机器上官方主模型那条配置不带「接受未声明的工具调用」:启动时按要修处理,
     * 重新接上后(能力换成这一版的)不再要修。
     */
    @Test fun mainWithoutUndeclaredToolCallsIsRepairedOnce() {
        val s = store()
        connectOfficial(s)
        val official = s.providers.value.first { it.name == "闲晃" }
        assertFalse(ModelReadiness.officialNeedsRepair(official, false, official.id, mainCaps, header, window))
        assertTrue(ModelReadiness.officialNeedsRepair(official, false, official.id, mainCaps, header, window, undeclaredToolCalls = true))
        assertFalse(ModelReadiness.officialNeedsRepair(official, false, official.id, mainCaps.copy(undeclaredToolCalls = true), header, window,
            undeclaredToolCalls = true))
        // 重新接上(和 HuangerAccount.connectModels 一样带 refreshCaps)后读回的配置不再要修,重启后也一样
        assertTrue(s.use(ModelRole.Main, official.id, "huanger-main", mainCaps.copy(undeclaredToolCalls = true), refreshCaps = true))
        val caps = store().configFor(ModelRole.Main)!!.capabilities
        assertFalse(ModelReadiness.officialNeedsRepair(official, false, official.id, caps, header, window, undeclaredToolCalls = true))
    }

    @Test fun ensureDecisions() {
        // 自己的 Key、没登录:不动
        assertEquals(Action.Nothing, ModelReadiness.ensure(ownModels = true, signedIn = true, hasTokens = true, needsRepair = true))
        assertEquals(Action.Nothing, ModelReadiness.ensure(ownModels = false, signedIn = false, hasTokens = false, needsRepair = true))
        // 刷新令牌后(或登录后)官方模型没接上:接上
        assertEquals(Action.Connect, ModelReadiness.ensure(ownModels = false, signedIn = true, hasTokens = true, needsRepair = true))
        assertEquals(Action.Nothing, ModelReadiness.ensure(ownModels = false, signedIn = true, hasTokens = true, needsRepair = false))
        // 账号还在、令牌没了(切换来源后重启才退回登录页的那种):立刻按登录失效退出,不再假装已登录
        assertEquals(Action.SignOut, ModelReadiness.ensure(ownModels = false, signedIn = true, hasTokens = false, needsRepair = true))
        assertEquals(Action.SignOut, ModelReadiness.ensure(ownModels = false, signedIn = true, hasTokens = false, needsRepair = false))
    }

    @Test fun loginFallsBackToOfficialWhenOwnModeHasNoMain() {
        assertTrue(ModelReadiness.fallBackToOfficial(ownModels = true, hasMainModel = false))
        assertFalse(ModelReadiness.fallBackToOfficial(ownModels = true, hasMainModel = true))
        assertFalse(ModelReadiness.fallBackToOfficial(ownModels = false, hasMainModel = false))
        assertTrue(ModelReadiness.official(signedIn = true, ownModels = false))
        assertFalse(ModelReadiness.official(signedIn = true, ownModels = true))
        assertFalse(ModelReadiness.official(signedIn = false, ownModels = false))
    }

    @Test fun leftoverOwnSwitchCountsAsOfficial() {
        assertTrue(ModelReadiness.leftoverOwn(ownModels = true, mainIsOfficial = true))
        assertFalse(ModelReadiness.leftoverOwn(ownModels = true, mainIsOfficial = false))
        assertFalse(ModelReadiness.leftoverOwn(ownModels = false, mainIsOfficial = true))
    }
}
