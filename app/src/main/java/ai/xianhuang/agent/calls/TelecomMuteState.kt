package ai.xianhuang.agent.calls

/** 系统报的通话静音状态:Android 14 起绑定时先给一次旧的音频状态,之后有专门的静音回调,以后者为准。 */
internal class TelecomMuteState(private val dedicatedMuteCallback: Boolean) {
    enum class Source { LEGACY_AUDIO, MUTE_CALLBACK }
    enum class Update { CHANGED, DUPLICATE, IGNORED_LEGACY }

    var value: Boolean? = null
        private set

    fun update(source: Source, muted: Boolean): Update {
        // A later route/audio snapshot is not authoritative for mute on Android 14+.
        if (dedicatedMuteCallback && source == Source.LEGACY_AUDIO && value != null) return Update.IGNORED_LEGACY
        if (value == muted) return Update.DUPLICATE
        value = muted
        return Update.CHANGED
    }

    fun reset() {
        value = null
    }
}

/** 助手报的音频停止原因按白名单换成固定说明;shell 的原话不往外带。 */
internal fun shellAudioStopDiagnostic(reason: String?): CallText? = when (val code = reason?.trim()) {
    "Handset microphone was unmuted." -> CallMsg.HANDSET_UNMUTED()
    "Cellular audio mode ended.", "Cellular audio ended." -> CallMsg.CELLULAR_AUDIO_ENDED()
    "Downlink consumer stopped draining audio." -> CallMsg.DOWNLINK_BLOCKED()
    "Android silenced the cellular audio capture." -> CallMsg.CAPTURE_SILENCED()
    "Uplink playback stopped accepting audio." -> CallMsg.UPLINK_STALLED()
    "Helper released.", "Call audio owner died." -> CallMsg.HELPER_RELEASED_AUDIO()
    else -> when {
        code == null -> null
        code.startsWith("Downlink read failed (") -> CallMsg.DOWNLINK_READ_FAILED()
        code.startsWith("Uplink write failed (") -> CallMsg.UPLINK_WRITE_FAILED()
        code.startsWith("Uplink flush failed:") -> CallMsg.UPLINK_FLUSH_FAILED()
        code.startsWith("Uplink did not route to the telephony device (") ||
            code.startsWith("Uplink unexpectedly routed to device type ") -> CallMsg.UPLINK_NOT_ROUTED()
        code.startsWith("Downlink unexpectedly routed to device type ") -> CallMsg.DOWNLINK_NOT_ROUTED()
        else -> null
    }
}

/** 电话音频路由的数值摘要:后端、收音(rx)/发音(tx)设备类型码(AudioDeviceInfo.TYPE_*,-1 未知)、系统采集格式。 */
internal fun shellAudioRoute(mode: Int, rxDevice: Int, txDevice: Int, deviceRate: Int, deviceChannels: Int): String {
    val backend = when (mode) { 1 -> "direct"; 2 -> "redirect"; else -> "mode $mode" }
    val capture = if (deviceRate > 0) ", capture ${deviceRate}Hz/${deviceChannels}ch" else ""
    return "($backend, rx type $rxDevice, tx type $txDevice$capture)"
}
