package ai.xianhuang.agent.routebook

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import ai.xianhuang.agent.R

/**
 * rec_kickoff(录制路书入口替用户发的第一句话)在 App 支持的每种语言下的原文。
 * 用户可能先用中文开了录制对话、后来又切了 App 语言，所以每种语言都要认得出(见 [ai.xianhuang.agent.core.routebook.RecordingKickoff])。
 */
object RecordingKickoffs {
    /** 和 res/values-* 里有 strings_record.xml 的语言一一对应；"" 是默认(英文)。 */
    private val TAGS = listOf("", "zh", "zh-Hant", "ar", "es", "in", "ja", "ko", "pt", "ru")

    @Volatile private var cached: Set<String>? = null

    fun all(context: Context): Set<String> = cached ?: TAGS.mapNotNull { tag ->
        runCatching {
            val locales = if (tag.isEmpty()) LocaleList.forLanguageTags("en") else LocaleList.forLanguageTags(tag)
            context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocales(locales) })
                .resources.getString(R.string.rec_kickoff)
        }.getOrNull()
    }.plus(context.resources.getString(R.string.rec_kickoff)).toSet().also { cached = it }
}
