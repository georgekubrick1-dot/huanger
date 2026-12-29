package ai.xianhuang.agent.settings

import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ListedModel
import ai.xianhuang.agent.core.model.ModelRole
import ai.xianhuang.agent.core.model.ModelsInUse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.KeyGenerator

/** [ProviderStore.modelsInUse]:按设置里的选择列出各用途的服务商名和模型名,不带 Key 和地址;闲晃官方那家标 official。 */
class ModelsInUseStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val caps = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
    private fun store() = ProviderStore(tmp.root, AesGcmKeyCipher { key }, userAgent = "Huanger/test")

    @Test fun customProviderIsListedWithoutKeyOrAddress() {
        val s = store()
        val secret = "sk-live-0123456789abcdef0123456789abcdef"
        val p = s.connect("DeepSeek", ProviderConfig.Kind.OpenAiCompat, "https://api.deepseek.com/v1", secret, listOf(ListedModel("deepseek-chat")))
        assertTrue(s.use(ModelRole.Main, p.id, "deepseek-chat", caps))
        val models = s.modelsInUse()
        // 看图默认不用;轻量默认用主模型
        assertEquals(listOf(ModelRole.Main, ModelRole.Light), models.map { it.role })
        assertTrue(models.all { !it.official && it.provider == "DeepSeek" && it.model == "deepseek-chat" })
        val note = ModelsInUse.note(models)!!
        assertTrue(note, note.contains("deepseek-chat, provider DeepSeek"))
        assertFalse(note, note.contains(secret))
        assertFalse(note, note.contains("sk-"))
        assertFalse(note, note.contains("https://"))
    }

    @Test fun officialProviderGivesNoNote() {
        val s = store()
        val p = s.connect(HuangerAccount.PROVIDER_NAME, ProviderConfig.Kind.OpenAiCompat, HuangerAccount.llmBase(), "", listOf(ListedModel("huanger-default")))
        assertTrue(s.use(ModelRole.Main, p.id, "huanger-default", caps))
        assertTrue(s.modelsInUse().all { it.official })
        assertNull(ModelsInUse.note(s.modelsInUse()))
    }

    @Test fun nothingChosenGivesNoNote() {
        assertTrue(store().modelsInUse().isEmpty())
        assertNull(ModelsInUse.note(store().modelsInUse()))
    }
}
