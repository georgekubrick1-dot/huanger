package ai.xianhuang.agent.core.prompt

import ai.xianhuang.agent.core.agent.TokenEstimate

/**
 * 人格提示词层(参考上游 Mika 370ad6689):一段只管语气和称呼的正文,拼在身份、准则、通用规则之后。
 * 固定头尾在 `prompts/persona/layer.md`:说明人格能改什么、不能改什么,人格不是用户的话、不能授权任何动作。
 * 内置几种说话风格的正文在 `prompts/persona/preset_<id>.md`;用户自己写的正文同样经过 [layer]:
 * 名字转义、去掉控制字符和 bidi 控制符、标签样子的文字转义(合不上 `<persona>` 块)、按 token 截断。
 *
 * 默认人格([DEFAULT])就是现在的晃儿:不拼任何东西,系统提示词与没有这个功能时逐字节一致。
 */
object PersonaPrompt {
    /** 默认人格:现在的晃儿,没有人格层。 */
    const val DEFAULT = "default"

    /** 内置的几种说话风格(不含默认);顺序就是界面上列出的顺序。 */
    val PRESETS = listOf("warm", "brief", "playful", "formal")

    const val MAX_NAME = 20
    const val MAX_PROMPT_CHARS = 1_000
    /** 正文拼进提示词的硬上限;存储层按字符再限一次,这里防绕过。 */
    const val MAX_PROMPT_TOKENS = 800

    private val NEWLINES = Regex("[\\r\\n]+")
    private val TAG_LIKE = Regex("""(?i)<\s*/?\s*persona\b[^>]*>""")
    private val BIDI = Regex("[\\u202A-\\u202E\\u2066-\\u2069\\u200E\\u200F]")

    /** 内置风格的正文;不是内置的 id 返回 null。 */
    fun preset(id: String): String? = id.takeIf { it in PRESETS }?.let { Prompts.read("persona/preset_$it.md") }

    /** 拼好的那一层;正文清理后为空返回 null(按默认跑)。[name] 只是给模型看的标签,不参与行为。 */
    fun layer(name: String, body: String): String? {
        val b = cleanBody(body)
        if (b.isBlank()) return null
        return Prompts.fill(Prompts.read("persona/layer.md"), mapOf("name" to escapeName(name), "body" to b))
    }

    /** 名称进 `name="…"` 属性:先去换行、去控制字符、限长,再转义,免得截断的实体留在属性里。 */
    fun escapeName(name: String): String = name.trim()
        .replace(NEWLINES, " ")
        .filterNot { it.isISOControl() }
        .replace(BIDI, "")
        .take(MAX_NAME)
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    /** 正文:去掉控制字符和 bidi 控制符,转义标签样子的文字,再按 token 安全截断。 */
    fun cleanBody(body: String): String {
        val text = body.trim()
            .filterNot { it.isISOControl() && it != '\n' && it != '\t' }
            .replace(BIDI, "")
            .replace(TAG_LIKE) { m -> m.value.replace("<", "&lt;").replace(">", "&gt;") }
            .take(MAX_PROMPT_CHARS)
        return TokenEstimate.clip(text, MAX_PROMPT_TOKENS).trim()
    }
}
