package ai.xianhuang.agent.calls

/**
 * 通话里一条固定的说明:[code] 是稳定的原因码(记进通话记录、给界面挑文字),[model] 是给模型和日志看的一句英文。
 * 这里不放 shell 输出、号码或对方说的话。
 */
internal class CallText(val code: String, val model: String) {
    override fun toString() = "$code: $model"
}

internal interface CallTextError { val text: CallText }

/** 准备、拨号、音频各步的固定说明。 */
internal object CallMsg {
    private fun t(code: String, model: String) = CallText(code, model)

    // 伴侣登记与权限
    fun COMPANION_UNSUPPORTED() = t("companion_unsupported", "This phone or user profile cannot register a call companion app (needs Android 12+, the main user and a SIM-capable device).")
    fun ALLOW_PHONE_PERMISSION_SYSTEM() = t("phone_permission_missing", "The phone permission is not granted yet; the user grants it in 设置 › AI 电话.")
    fun CANNOT_READ_PERMISSION() = t("appops_unreadable", "The helper could not read the call management permission state.")
    fun CANNOT_READ_DIALER() = t("dialer_unreadable", "The default phone app could not be read.")
    fun CANNOT_SAVE_PERMISSION_RESTORE() = t("journal_failed", "Could not save how to undo the call permission change.")
    fun CANNOT_SAVE_COMPANION_RESTORE() = t("journal_failed", "Could not save how to undo the companion registration.")
    fun CANNOT_SAVE_COMPANION() = t("journal_failed", "Could not save the companion registration.")
    fun SYSTEM_DISALLOWS_MANAGE() = t("manage_calls_denied", "The system does not let this app manage ongoing calls.")
    fun COMPANION_REJECTED() = t("companion_rejected", "The system rejected the call companion registration.")
    fun DIALER_CHANGED() = t("dialer_changed", "The default phone app changed during setup; nothing was kept.")
    fun DIRECT_GRANT_REJECTED() = t("manage_calls_denied", "The system rejected the call management permission grant.")
    fun ADB_APPOPS_DENIED() = t("appops_denied", "This phone does not let the helper change app permissions (on some phones a developer option for security settings has to be on).")
    fun MANAGE_NOT_GRANTED() = t("manage_calls_denied", "The call management permission was not granted.")
    fun READBACK_MISMATCH(mode: String) = t("manage_calls_denied", "The call management permission stayed at $mode.")
    fun READBACK_FAILED() = t("appops_unreadable", "The call management permission could not be read back.")
    fun TELECOM_NOT_GRANTED() = t("manage_calls_denied", "The phone system does not report the call management permission as granted.")

    // 拨号前
    fun DISABLED() = t("disabled", "AI phone calls are turned off in 设置 › AI 电话.")
    fun HELPER_NOT_CONNECTED() = t("helper_not_connected", "The built-in helper is not connected; the user reconnects it in 设置 (wireless debugging).")
    fun HELPER_OUTDATED() = t("helper_outdated", "The built-in helper is from an older version and has no call audio; it restarts by itself after the app is reopened.")
    fun AUDIO_UNAVAILABLE(reason: String) = t("audio_unavailable", "This phone cannot bridge call audio: ${reason.take(200)}")
    fun NO_VOICE() = t("no_voice", "No voice is available for this call: the cloud voice could not be reached and this phone's text-to-speech has no voice for the call's language.")
    fun NO_MODEL() = t("no_model", "No main model is configured.")
    fun NOT_SIGNED_IN() = t("not_signed_in", "Speech recognition needs the user to be signed in to 闲晃.")
    fun OFFLINE() = t("offline", "The phone is offline.")
    fun BUSY() = t("busy", "Another phone call is in progress.")
    fun AI_CALL_ACTIVE() = t("ai_call_active", "An AI phone call is already in progress.")
    fun DIAL_REJECTED() = t("dial_rejected", "The phone system rejected the dial request.")
    fun CALL_NOT_SEEN() = t("call_not_seen", "The dial request was sent but the system never showed the call to 闲晃; the call was ended.")
    fun NOTIFICATION_UNAVAILABLE() = t("notification_unavailable", "The ongoing-call notification could not be shown (notification permission).")

    // 通话中
    fun ENDED() = t("ended", "The call has ended.")
    fun MUTE_REJECTED() = t("mute_failed", "The handset microphone could not be muted, so the AI did not start speaking.")
    fun MUTE_NOT_STABLE() = t("mute_failed", "The call's mute state did not settle, so the AI did not start speaking.")
    fun IDENTITY_CHANGED_NO_AUDIO() = t("state_changed", "The call changed before audio was connected.")
    fun UNMUTED_BEFORE_TAKEOVER() = t("state_changed", "The microphone was unmuted before the AI took the call.")
    fun STATE_CHANGED_AUDIO_NOT_CONNECTED() = t("state_changed", "The call changed before audio was connected.")
    fun CARRIER_AUDIO_NOT_READY() = t("audio_not_ready", "The carrier call audio did not become ready.")
    fun NO_TWO_WAY_AUDIO() = t("audio_unavailable", "Two-way call audio could not be opened.")
    fun AUDIO_FORMAT_INCOMPATIBLE() = t("audio_unavailable", "The helper returned an unexpected audio format.")
    fun GREETING_REJECTED() = t("voice_failed", "The voice session did not accept the opening line.")
    fun CARRIER_INPUT_DISCONNECTED() = t("audio_stopped", "The other party's audio stream ended.")
    fun VOICE_INPUT_INTERRUPTED() = t("voice_failed", "The voice session stopped accepting audio.")
    fun PLAYBACK_BACKLOG() = t("audio_stopped", "Speech could not be played into the call fast enough.")
    fun AUDIO_STOP_FAILED() = t("audio_stopped", "Speech already queued could not be stopped.")
    fun SESSION_ENDED() = t("voice_failed", "The voice session ended.")
    fun DEVICE_STOPPED_AUDIO() = t("audio_stopped", "The phone stopped the call audio bridge.")
    fun BRIDGE_TIMEOUT() = t("audio_not_ready", "No audio flowed within 7 seconds of the call being answered.")
    fun CARRIER_INPUT_STALLED() = t("audio_stopped", "The other party's audio stopped arriving.")
    fun HANDSET_UNMUTED() = t("handset_unmuted", "The handset microphone was unmuted; the call is back with the user.")
    fun CELLULAR_AUDIO_ENDED() = t("ended", "The call audio ended.")
    fun DOWNLINK_BLOCKED() = t("audio_stopped", "Incoming audio was not being consumed.")
    fun CAPTURE_SILENCED() = t("capture_silenced", "Android silenced the call audio capture.")
    fun UPLINK_STALLED() = t("audio_stopped", "Outgoing audio stopped being accepted.")
    fun HELPER_RELEASED_AUDIO() = t("helper_lost", "The built-in helper went away during the call.")
    fun DOWNLINK_READ_FAILED() = t("audio_stopped", "Reading the other party's audio failed.")
    fun UPLINK_WRITE_FAILED() = t("audio_stopped", "Writing speech into the call failed.")
    fun UPLINK_FLUSH_FAILED() = t("audio_stopped", "Clearing queued speech failed.")
    fun UPLINK_NOT_ROUTED() = t("audio_unavailable", "Speech was not routed into the call on this phone.")
    fun DOWNLINK_NOT_ROUTED() = t("audio_unavailable", "The other party's audio was not routed from the call on this phone.")
    fun SPEECH_FAILED(kind: String) = t("speech_$kind", "Speech recognition or synthesis kept failing ($kind).")
    fun MODEL_FAILED() = t("model_failed", "The model did not answer.")
}

/** 通话音频这一段里出的问题;[text] 是固定说明。 */
internal class CallMediaFailure(override val text: CallText) : Exception(text.model), CallTextError

/** 准备、拨号时出的问题。 */
internal class CallProblem(override val text: CallText) : Exception(text.model), CallTextError

/** `cmd appops get … MANAGE_ONGOING_CALLS` 的输出里读出原来的模式;认不出的输出一律 null(不当成已授权)。 */
internal object CallAppOps {
    private val appOpMode = Regex("^\\s*(?:Uid mode: )?MANAGE_ONGOING_CALLS:\\s*(allow|ignore|deny|default|foreground|errored)(?:[;\\s].*)?$")

    fun previousMode(output: String): String? {
        val modes = output.lineSequence().mapNotNull { appOpMode.matchEntire(it)?.groupValues?.get(1) }.toList()
        // 有的系统在没有显式模式时多打一行默认值:只认这两种原样输出
        val baseline = output.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        val noOverride = baseline == listOf("No operations.") || baseline == listOf("No operations.", "Default mode: default")
        return modes.distinct().singleOrNull() ?: "default".takeIf { modes.isEmpty() && noOverride }
    }
}

/**
 * 一通电话怎么结束的,记成什么状态。机主点「接管」([TAKEOVER])在响铃时、刚接通时、说到一半时都一样:电话不挂,晃儿退出。
 * [CallRuntime] 只在状态是 [CallRecord.TAKEN_OVER] 时留着电话。
 */
internal data class CallEnd(val status: String, val reason: String) {
    companion object {
        const val TAKEOVER = "takeover"

        fun of(end: String): CallEnd = when (end) {
            TAKEOVER -> CallEnd(CallRecord.TAKEN_OVER, "")
            "hangup", "task_stopped" -> CallEnd(CallRecord.HUNG_UP_BY_USER, end)
            "remote" -> CallEnd(CallRecord.CUT_OFF, "remote_hangup")
            "silence", "limit" -> CallEnd(CallRecord.CUT_OFF, end)
            else -> CallEnd(CallRecord.COMPLETED, "")
        }
    }
}
