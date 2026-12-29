package ai.xianhuang.agent.ui

import org.junit.Rule
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ListedModel
import ai.xianhuang.agent.core.model.ModelRole
import ai.xianhuang.agent.settings.Provider
import ai.xianhuang.agent.settings.ProviderConfig
import ai.xianhuang.agent.settings.ProviderPresets
import ai.xianhuang.agent.settings.RoleChoice
import ai.xianhuang.agent.settings.RoleChoices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 模型页的文字:用途卡、服务商一行、删除提示,以及列表排序。 */
class ModelsCopyTest {
    @get:Rule val texts = ChineseTexts()

    private val caps = Capabilities(toolCalls = true, vision = false, contextTokens = 64_000, reasoning = false)
    private val ds = Provider("p1", "DeepSeek", ProviderConfig.Kind.OpenAiCompat, "https://api.deepseek.com",
        listOf(ListedModel("deepseek-chat"), ListedModel("deepseek-reasoner"), ListedModel("deepseek-coder")))
    private val qw = Provider("p2", "通义千问", ProviderConfig.Kind.OpenAiCompat, "https://dashscope.aliyuncs.com/compatible-mode/v1",
        listOf(ListedModel("qwen-vl", vision = true)))
    private val main = ProviderConfig("c1", ds.kind, ds.baseUrl, "deepseek-reasoner", caps, ds.name, ds.id)
    private val vl = ProviderConfig("c2", qw.kind, qw.baseUrl, "qwen-vl", caps, qw.name, qw.id)

    private fun ui(roles: RoleChoices, providers: List<Provider> = listOf(ds, qw), configs: List<ProviderConfig> = listOf(main, vl)) =
        ModelSetupUi(AddForm.of(ProviderPresets.all.first()), providers = providers, configs = configs, roles = roles)

    @Test fun inUseModelsComeFirstAndPickedIgnoresSameAsMain() {
        val u = ui(RoleChoices(main = "c1", vision = RoleChoice.SameAsMain))
        assertEquals(listOf("deepseek-reasoner", "deepseek-chat", "deepseek-coder"), u.sortedOptions(ds).map { it.id })
        assertEquals(listOf(ModelRole.Main, ModelRole.Vision, ModelRole.Light), u.rolesOf(ds.id, "deepseek-reasoner"))
        assertTrue(u.picked(ModelRole.Main, ds.id, "deepseek-reasoner"))
        assertFalse("用主模型不算明确选了它", u.picked(ModelRole.Vision, ds.id, "deepseek-reasoner"))
    }

    @Test fun pickerFixedChoicesPerRole() {
        assertEquals(emptyList<RoleChoice>(), fixedChoices(ModelRole.Main))
        assertEquals(listOf(RoleChoice.SameAsMain, RoleChoice.Off), fixedChoices(ModelRole.Vision))
        assertEquals(listOf(RoleChoice.SameAsMain), fixedChoices(ModelRole.Light))
    }

    @Test fun speechLineShowsHuangerCloudSpeechOnCustomModels() {
        val u = ui(RoleChoices(main = "c1")).copy(speech = ai.xianhuang.agent.voice.SpeechChoice.Huanger)
        val signedInLine = ModelsCopy.speechLine(u, signedIn = true)
        assertEquals(ai.xianhuang.agent.voice.SpeechOptions.HUANGER_TITLE, signedInLine.title)
        assertEquals(ai.xianhuang.agent.voice.SpeechOptions.HUANGER_CHOSEN_SUB, signedInLine.subtitle)
        assertFalse(signedInLine.isModel)
        assertFalse(signedInLine.unset)

        val signedOutLine = ModelsCopy.speechLine(u, signedIn = false)
        assertEquals(ai.xianhuang.agent.voice.SpeechOptions.HUANGER_TITLE, signedOutLine.title)
        assertEquals(ai.xianhuang.agent.voice.SpeechOptions.HUANGER_SIGNED_OUT_SUB, signedOutLine.subtitle)
    }

    @Test fun officialWithoutAChoiceSaysHuangerSpeech() {
        val ui = ModelSetupUi(AddForm.of(ai.xianhuang.agent.settings.ProviderPresets.all.first()), official = true)
        assertEquals(ai.xianhuang.agent.voice.SpeechOptions.HUANGER_TITLE, ModelsCopy.speechLine(ui).title)
        assertEquals(ModelsCopy.UNSET, ModelsCopy.speechLine(ui.copy(official = false)).title)
    }
}
