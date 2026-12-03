package ai.xianhuang.agent.voice

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.settings.Provider

/**
 * 设置 › 模型 里「语音转文字」用到的纯逻辑:选择页怎么给服务商分组、用途卡片右边写什么。
 * 不碰界面和网络,所以能直接单测。
 */
object SpeechOptions {
    /**
     * 选择页里的一组:[models] 只放像语音模型的。每组下面都另有一个手填入口(界面负责):
     * 服务商的模型列表常常不全,语音模型尤其容易漏掉,也可能根本不提供列表。
     */
    data class Group(val provider: Provider, val models: List<String>)

    /** 能做转写的服务商各一组;列表里只留像语音模型的。 */
    fun groups(providers: List<Provider>): List<Group> = providers.filter(Transcriber::supports).map { p ->
        Group(p, p.models.orEmpty().filter(Transcriber::looksLikeSpeech).map { it.id })
    }

    /** 卡片右边两行:[title] 是选了什么,[sub] 是补充(可能没有),[subOk] 为真时补充用「可用」的绿色。 */
    data class Summary(val title: String, val sub: String?, val subOk: Boolean)

    fun summary(
        choice: SpeechChoice,
        system: SystemCapability,
        providers: List<Provider>,
        official: Boolean = false,
        signedIn: Boolean = true,
    ): Summary {
        val unset = Summary(tr(R.string.settings_not_set), null, false)
        // 系统说有、试过却不响应
        val silent = Summary(tr(R.string.speech_system), tr(R.string.speech_system_silent), false)
        return when (choice) {
            SpeechChoice.Off -> Summary(tr(R.string.models_off), null, false)
            SpeechChoice.Huanger -> Summary(
                HUANGER_TITLE,
                when {
                    !signedIn -> HUANGER_SIGNED_OUT_SUB
                    official -> HUANGER_SUB
                    else -> HUANGER_CHOSEN_SUB
                },
                false,
            )
            is SpeechChoice.Doubao -> Summary(tr(R.string.speech_doubao_model), tr(R.string.speech_doubao_provider), false)
            SpeechChoice.Auto -> when {
                official -> Summary(HUANGER_TITLE, HUANGER_SUB, false)
                system.usable -> systemSummary(system)
                system.available -> silent
                else -> unset
            }
            SpeechChoice.System -> when {
                // 明确选了手机自带、现在却用不了:照实说,不悄悄换别的
                system.usable -> systemSummary(system)
                system.available -> silent
                else -> Summary(tr(R.string.speech_system), tr(R.string.speech_system_gone), false)
            }
            is SpeechChoice.Provider -> {
                val p = providers.firstOrNull { it.id == choice.providerId } ?: return unset
                Summary(choice.model, p.name, false)
            }
        }
    }

    const val HUANGER_TITLE = "闲晃云端语音"
    const val HUANGER_SUB = "边说边出字，自动整理口语（默认）"
    const val HUANGER_CHOSEN_SUB = "边说边出字，自动整理口语"
    const val HUANGER_SIGNED_OUT_SUB = "需登录闲晃账号"

    private fun systemSummary(system: SystemCapability) = Summary(
        tr(R.string.speech_system),
        tr(if (system.onDevice) R.string.speech_system_offline else R.string.speech_system_online),
        subOk = system.onDevice,
    )
}
