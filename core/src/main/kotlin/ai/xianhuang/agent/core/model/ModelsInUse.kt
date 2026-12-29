package ai.xianhuang.agent.core.model

import ai.xianhuang.agent.core.prompt.Prompts

/**
 * 一个用途实际用的模型:[provider] 是设置里看到的服务商名字,[model] 是模型名;
 * [official] 为真表示闲晃官方那家(名字不给模型看,维持官方口径)。[role] 没选(看图不用)时不进列表。
 */
data class RoleModel(val role: ModelRole, val provider: String, val model: String, val official: Boolean)

/**
 * 0.7.3.10:用户用自己配的服务商(自定义模型)时,告诉晃儿各用途用的是哪个模型(用户 12-14 真机:问「现在用的什么模型」
 * 三次都答「具体型号看不到、不便对外说明」——请求直连用户的服务商,系统提示词里本来就没有模型信息)。
 *
 * 只在至少一个用途用的是用户自己的服务商时给一段(prompts/system/models.md,拼在系统提示词身份与人格之后);
 * 全部是闲晃官方模型、或还没选模型时为 null,系统提示词与以前一字不差,官方口径不变。
 * 只写模型名和服务商名;API Key 本来就不在这里。服务商名是用户没起名时默认取的接口地址主机名,
 * 内网 / 本机地址、带端口、带路径的一律换成「自建服务」,像密钥的一串字也遮掉,不把私有地址或密钥写进提示词。
 */
object ModelsInUse {
    /** 系统提示词里的那一段;不需要时为 null。 */
    fun note(models: List<RoleModel>): String? {
        if (models.none { !it.official }) return null
        val lines = ModelRole.entries.mapNotNull { role -> models.firstOrNull { it.role == role }?.let { line(it) } }
        return Prompts.fill(Prompts.system("models"), mapOf("models" to lines.joinToString("\n")))
    }

    private fun label(role: ModelRole) = when (role) {
        ModelRole.Main -> "main model (thinking and tasks)"
        ModelRole.Vision -> "image model (looking at screenshots)"
        ModelRole.Light -> "light model (small checks and memory)"
    }

    private fun line(m: RoleModel): String =
        if (m.official) "- ${label(m.role)}: 闲晃's own default model"
        else "- ${label(m.role)}: ${safe(m.model).ifBlank { "unnamed" }}, provider ${safeProvider(m.provider)}"

    /** 服务商名:像地址的只留公网主机名;内网、本机、IP、带端口的换成 self-hosted。 */
    internal fun safeProvider(name: String): String {
        val raw = name.trim()
        if (raw.isEmpty()) return SELF_HOSTED
        val looksLikeAddress = "://" in raw || '/' in raw || (' ' !in raw && '.' in raw) || ':' in raw
        if (!looksLikeAddress) return safe(raw).ifBlank { SELF_HOSTED }
        val host = raw.substringAfter("://").substringBefore('/').substringBefore('?').substringAfterLast('@')
        if (host.isEmpty() || privateHost(host)) return SELF_HOSTED
        return safe(host).ifBlank { SELF_HOSTED }
    }

    private fun privateHost(host: String): Boolean {
        val h = host.lowercase()
        if (h.startsWith("[") || h.count { it == ':' } >= 1) return true          // IPv6 或带端口
        if (IPV4.matches(h)) return true
        if (h == "localhost" || '.' !in h) return true                             // 本机、内网短名
        return PRIVATE_SUFFIX.any { h.endsWith(it) }
    }

    /** 遮掉像密钥的一串(sk-…、很长的字母数字混排)。 */
    internal fun safe(text: String): String = KEY_LIKE.replace(text.trim()) { "…" }.trim()

    private const val SELF_HOSTED = "self-hosted"
    private val IPV4 = Regex("\\d{1,3}(\\.\\d{1,3}){3}")
    private val PRIVATE_SUFFIX = listOf(".local", ".lan", ".internal", ".intranet", ".home", ".corp", ".localdomain", ".localhost")
    private val KEY_LIKE = Regex("\\b(?:sk|pk|ak|rk|key|api[-_]?key)[-_][A-Za-z0-9_\\-]{8,}|(?=[A-Za-z0-9_\\-]*\\d)(?=[A-Za-z0-9_\\-]*[A-Za-z])[A-Za-z0-9_\\-]{32,}",
        RegexOption.IGNORE_CASE)
}
