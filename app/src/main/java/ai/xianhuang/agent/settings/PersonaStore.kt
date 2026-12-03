package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.prompt.PersonaPrompt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * 一份自己写的人格:名字和一段说话风格的正文。正文由 [PersonaPrompt.layer] 拼进系统提示词,固定头尾由代码写死;
 * 人格不带工具、权限、记忆或模型,也不参与它们的选择(参考上游 Mika 370ad6689)。
 */
@Serializable
data class CustomPersona(
    val id: String,
    val name: String,
    val prompt: String,
    val updatedAt: Long = 0,
)

@Serializable
private data class PersonaFile(
    val version: Int = 1,
    /** 新对话用哪个人格;默认 [PersonaPrompt.DEFAULT](现在的晃儿)。 */
    val defaultId: String = PersonaPrompt.DEFAULT,
    val custom: List<CustomPersona> = emptyList(),
)

/** 界面和任务认的人格:内置(默认、几种风格)和自己写的。[body] 为 null 是默认人格(不拼人格层)。 */
sealed interface PersonaChoice {
    val id: String
    data object Default : PersonaChoice { override val id = PersonaPrompt.DEFAULT }
    data class Preset(override val id: String) : PersonaChoice
    data class Custom(val persona: CustomPersona) : PersonaChoice { override val id get() = persona.id }
}

/**
 * 人格设置:`files/settings/personas.json`(只在本机,不上云;原子写,读不懂另存 `.bad-<时间>` 后当空)。
 * 对话绑定不在这里,见 [ai.xianhuang.agent.chat.ConversationStore.persona]。
 */
class PersonaStore(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val file = File(dir, "personas.json")
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
    private val _state = MutableStateFlow(load())

    /** 自己写的人格。 */
    val custom: StateFlow<List<CustomPersona>> get() = _custom
    private val _custom = MutableStateFlow(_state.value.custom)
    /** 新对话用的人格 id。 */
    val defaultId: StateFlow<String> get() = _default
    private val _default = MutableStateFlow(validDefault(_state.value))

    /** 内置(默认在前)加自己写的,界面列这个。 */
    fun all(): List<PersonaChoice> =
        listOf(PersonaChoice.Default) + PersonaPrompt.PRESETS.map { PersonaChoice.Preset(it) } + _custom.value.map { PersonaChoice.Custom(it) }

    /** 按 id 找;找不到(删了、旧数据)返回 null,调用方按默认跑。 */
    fun find(id: String?): PersonaChoice? = when {
        id == null -> null
        id == PersonaPrompt.DEFAULT -> PersonaChoice.Default
        id in PersonaPrompt.PRESETS -> PersonaChoice.Preset(id)
        else -> _custom.value.firstOrNull { it.id == id }?.let { PersonaChoice.Custom(it) }
    }

    /** 拼进系统提示词的那一层和运行记录里的标签;默认人格、找不到、正文为空都返回 null。 */
    fun layer(id: String?, presetName: (String) -> String = { it }): Pair<String, String>? = when (val p = find(id)) {
        null, PersonaChoice.Default -> null
        is PersonaChoice.Preset -> PersonaPrompt.layer(presetName(p.id), PersonaPrompt.preset(p.id).orEmpty())?.let { it to "preset:${p.id}" }
        is PersonaChoice.Custom -> PersonaPrompt.layer(p.persona.name, p.persona.prompt)?.let { it to "custom" }
    }

    @Synchronized fun setDefault(id: String) {
        require(find(id) != null) { "unknown persona" }
        save(_state.value.copy(defaultId = id))
    }

    @Synchronized fun add(name: String, prompt: String): Result<CustomPersona> = runCatching {
        val p = CustomPersona("c-" + UUID.randomUUID().toString().take(12), name.trim(), prompt.trim(), clock())
        validate(p)
        save(_state.value.copy(custom = _state.value.custom + p))
        p
    }

    @Synchronized fun update(id: String, name: String, prompt: String): Result<CustomPersona> = runCatching {
        val old = _state.value.custom.firstOrNull { it.id == id } ?: error("persona not found")
        val p = old.copy(name = name.trim(), prompt = prompt.trim(), updatedAt = clock())
        validate(p)
        save(_state.value.copy(custom = _state.value.custom.map { if (it.id == id) p else it }))
        p
    }

    /** 删一个自己写的;它是新对话默认时默认回到晃儿。绑着它的对话之后按默认跑。 */
    @Synchronized fun delete(id: String): Boolean {
        val s = _state.value
        if (s.custom.none { it.id == id }) return false
        save(s.copy(custom = s.custom.filterNot { it.id == id }, defaultId = if (s.defaultId == id) PersonaPrompt.DEFAULT else s.defaultId))
        return true
    }

    private fun validate(p: CustomPersona) {
        require(ID.matches(p.id)) { "invalid id" }
        require(p.name.isNotBlank()) { "name is required" }
        require(p.name.length <= PersonaPrompt.MAX_NAME) { "name is too long" }
        require(p.prompt.isNotBlank()) { "prompt is required" }
        require(p.prompt.length <= PersonaPrompt.MAX_PROMPT_CHARS) { "prompt is too long" }
        require(_state.value.custom.count { it.id != p.id } < MAX_CUSTOM) { "too many personas" }
    }

    private fun save(next: PersonaFile) {
        dir.mkdirs()
        val text = json.encodeToString(PersonaFile.serializer(), next)
        val tmp = File(dir, "${file.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) { file.writeText(text); tmp.delete() }
        _state.value = next
        _custom.value = next.custom
        _default.value = validDefault(next)
    }

    private fun validDefault(s: PersonaFile): String =
        s.defaultId.takeIf { id -> id == PersonaPrompt.DEFAULT || id in PersonaPrompt.PRESETS || s.custom.any { it.id == id } } ?: PersonaPrompt.DEFAULT

    private fun load(): PersonaFile {
        if (!file.isFile) return PersonaFile()
        return runCatching {
            json.decodeFromString(PersonaFile.serializer(), file.readText()).let { f -> f.copy(custom = f.custom.filter { ID.matches(it.id) }) }
        }.getOrElse {
            runCatching { file.renameTo(File(dir, "${file.name}.bad-${clock()}")) }
            PersonaFile()
        }
    }

    companion object {
        const val MAX_CUSTOM = 20
        private val ID = Regex("[A-Za-z0-9_-]{1,64}")
        fun isValidId(id: String?): Boolean = id != null && ID.matches(id)
    }
}
