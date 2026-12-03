package ai.xianhuang.agent.core.agent

import java.util.Locale

/**
 * 没有用户原话可照(定时任务、触发器、通知唤起的运行)时,写给用户用哪种语言:App 的界面语言,认不出时默认简体中文。
 * 结果是英文语言名(运行时状态是英文骨架),中文分简繁。
 */
object FallbackLanguage {
    const val DEFAULT = "Simplified Chinese"

    /** 语言标签(如 zh-Hans、zh-TW、ja、pt-BR)对应的英文语言名;空或认不出为 [DEFAULT]。 */
    fun nameOf(tag: String?): String {
        if (tag.isNullOrBlank()) return DEFAULT
        val locale = Locale.forLanguageTag(tag.trim())
        val lang = locale.language.ifEmpty { return DEFAULT }
        if (lang == "zh") {
            val traditional = locale.script.equals("Hant", true) ||
                (locale.script.isEmpty() && locale.country.uppercase() in setOf("TW", "HK", "MO"))
            return if (traditional) "Traditional Chinese" else DEFAULT
        }
        val name = locale.getDisplayLanguage(Locale.ENGLISH)
        return if (name.isBlank() || name.equals(lang, true)) DEFAULT else name
    }
}
