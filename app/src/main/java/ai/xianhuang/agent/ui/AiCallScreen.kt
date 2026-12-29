package ai.xianhuang.agent.ui

import android.Manifest
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.account.TtsVoice
import ai.xianhuang.agent.calls.CallAnswer
import ai.xianhuang.agent.calls.CallAudioFormat
import ai.xianhuang.agent.calls.CallLine
import ai.xianhuang.agent.calls.CallRecord
import ai.xianhuang.agent.calls.CallRuntime
import ai.xianhuang.agent.calls.CallSpeaker
import ai.xianhuang.agent.chat.AttachFilesProvider
import ai.xianhuang.agent.ui.components.AlertDialog
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.HuangerSwitch
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.components.ValueTone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设置 › AI 电话:总开关、准备清单(哪一项没好点一下去处理)、录音开关、中文和英语的音色(可试听)、通话记录。
 * 只有官网版有这一页;电话怎么打见 [CallRuntime]。
 */
@Composable
fun AiCallScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val calls = remember { (context.applicationContext as HuangerApp).calls }
    val scope = rememberCoroutineScope()
    val state by calls.settings.state.collectAsState()
    val live by calls.live.collectAsState()
    var checks by remember { mutableStateOf<List<CallRuntime.Check>?>(null) }
    var records by remember { mutableStateOf<List<CallRecord>>(emptyList()) }
    var opened by remember { mutableStateOf<CallRecord?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var voices by remember { mutableStateOf<List<TtsVoice>?>(null) }
    var picking by remember { mutableStateOf<String?>(null) }
    val askPhone = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }

    // 进页面、改了开关、打完一通、处理完一项之后重看一遍
    LaunchedEffect(refresh, state.enabled, live == null) {
        records = withContext(Dispatchers.IO) { calls.history.list() }
        checks = if (state.enabled) calls.checks() else null
    }

    // 音色表跟着后端的合成模型走;取不到时只显示「默认」
    LaunchedEffect(state.enabled) { if (state.enabled) voices = HuangerAccount.get(context).ttsVoices() }

    opened?.let { record ->
        CallDetailScreen(record, calls, onBack = { opened = null }, onDeleted = { opened = null; refresh++ })
        return
    }

    PageScaffold(stringResource(R.string.calls_title), onBack, Modifier.testTag("ai-call-page")) {
        FooterNote(stringResource(R.string.calls_intro))
        GroupCard {
            ListRow(null, stringResource(R.string.calls_enable), stringResource(R.string.calls_enable_sub), first = true) {
                HuangerSwitch(state.enabled, { on ->
                    calls.settings.setEnabled(on)
                    // 关掉时把电话伴侣登记和权限撤回去
                    if (!on) scope.launch { calls.rollbackCompanion() }
                }, Modifier.testTag("ai-call-enable"))
            }
            ListRow(null, stringResource(R.string.calls_record), stringResource(R.string.calls_record_sub)) {
                HuangerSwitch(state.record, calls.settings::setRecord, Modifier.testTag("ai-call-record"))
            }
        }
        if (state.enabled) {
            GroupLabel(stringResource(R.string.calls_checks))
            GroupCard {
                val list = checks
                if (list == null) ListRow(null, stringResource(R.string.calls_check_checking), first = true)
                else list.forEachIndexed { i, check ->
                    val fix: (() -> Unit)? = if (check.ok) null else when (check.id) {
                        "phone_permission" -> { { askPhone.launch(arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE)) } }
                        "notifications" -> { {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                            Unit
                        } }
                        "companion" -> if (check.detail == "companion_unsupported") null else { {
                            scope.launch {
                                val failed = calls.fixCompanion()
                                if (failed != null) notice = context.getString(R.string.calls_fix_failed, failed)
                                refresh++
                            }
                            Unit
                        } }
                        "voice" -> { {
                            runCatching { context.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            Unit
                        } }
                        else -> null
                    }
                    ListRow(null, checkTitle(check.id), if (check.ok) null else checkHint(check), first = i == 0, onClick = fix) {
                        if (check.ok) RowValue(stringResource(R.string.calls_check_ok))
                        else if (fix != null) { RowValue(stringResource(R.string.calls_check_fix), ValueTone.Link); RowChevron() }
                    }
                }
            }
        }
        if (state.enabled) {
            GroupLabel(stringResource(R.string.calls_voice))
            GroupCard {
                listOf("zh" to R.string.calls_voice_zh, "en" to R.string.calls_voice_en).forEachIndexed { i, (lang, title) ->
                    val chosen = voices.orEmpty().firstOrNull { it.lang == lang && it.id == state.voice(lang) }
                    ListRow(null, stringResource(title), first = i == 0, onClick = { picking = lang }) {
                        RowValue(chosen?.let { voiceLabel(it) } ?: stringResource(R.string.calls_voice_default))
                        RowChevron()
                    }
                }
            }
            FooterNote(stringResource(R.string.calls_voice_note))
        }
        GroupLabel(stringResource(R.string.calls_history))
        if (records.isEmpty()) FooterNote(stringResource(R.string.calls_history_empty))
        else GroupCard {
            records.forEachIndexed { i, r ->
                ListRow(null, CallRuntime.maskNumber(r.number), "${callTime(r.startedAt)} · ${r.goal.take(40)}", first = i == 0,
                    subtitleMaxLines = 1, onClick = { opened = r }) {
                    RowValue(calls.statusLabel(r.status))
                    RowChevron()
                }
            }
        }
    }
    notice?.let { text ->
        AlertDialog(onDismissRequest = { notice = null }, text = { Text(text) },
            confirmButton = { TextButton(onClick = { notice = null }) { Text(stringResource(R.string.ok_got_it)) } })
    }
    picking?.let { lang ->
        VoicePicker(lang, voices.orEmpty().filter { it.lang == lang }, state.voice(lang), calls,
            onPick = { calls.settings.setVoice(lang, it) }, onDismiss = { picking = null })
    }
}

@Composable
private fun voiceLabel(v: TtsVoice): String =
    v.name + " · " + stringResource(if (v.gender == "male") R.string.calls_voice_male else R.string.calls_voice_female)

/** 选音色:「默认」加后端给的几个,每个可以试听(后端合成一句样例,用媒体音量播)。 */
@Composable
private fun VoicePicker(
    lang: String, voices: List<TtsVoice>, current: String, calls: CallRuntime, onPick: (String) -> Unit, onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var playing by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var track by remember { mutableStateOf<AudioTrack?>(null) }
    fun stop() { runCatching { track?.release() }; track = null; playing = null }
    DisposableEffect(Unit) { onDispose { runCatching { track?.release() } } }
    AlertDialog(
        onDismissRequest = { stop(); onDismiss() },
        title = { Text(stringResource(if (lang == "en") R.string.calls_voice_en else R.string.calls_voice_zh)) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                // 空字符串 = 默认(后端这种语言的第一个)
                (listOf<TtsVoice?>(null) + voices).forEachIndexed { i, v ->
                    val id = v?.id.orEmpty()
                    ListRow(null, v?.let { voiceLabel(it) } ?: stringResource(R.string.calls_voice_default),
                        if (id == current) stringResource(R.string.calls_check_ok) else null, first = i == 0,
                        onClick = { onPick(id) }) {
                        TextButton(enabled = playing == null, onClick = {
                            failed = false
                            playing = id
                            scope.launch {
                                val pcm = calls.voiceSample(lang, id)
                                if (pcm == null || pcm.isEmpty()) { failed = true; playing = null; return@launch }
                                track = runCatching { playPcm(pcm) { stop() } }.getOrNull()
                                if (track == null) { failed = true; playing = null }
                            }
                        }, modifier = Modifier.testTag("ai-call-voice-preview-$i")) { Text(stringResource(R.string.calls_voice_preview)) }
                    }
                }
                if (failed) FooterNote(stringResource(R.string.calls_voice_preview_failed))
            }
        },
        confirmButton = { TextButton(onClick = { stop(); onDismiss() }) { Text(stringResource(R.string.ok_got_it)) } },
    )
}

/** 用媒体音量播一段 24 kHz 单声道 PCM16;播完调 [onDone]。 */
private fun playPcm(pcm: ByteArray, onDone: () -> Unit): AudioTrack {
    val rate = CallAudioFormat.OUTPUT_RATE
    val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size).build()
    track.write(pcm, 0, pcm.size)
    track.notificationMarkerPosition = pcm.size / 2
    track.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
        override fun onMarkerReached(t: AudioTrack) = onDone()
        override fun onPeriodicNotification(t: AudioTrack) {}
    })
    track.play()
    return track
}

@Composable
private fun checkTitle(id: String): String = stringResource(when (id) {
    "phone_permission" -> R.string.calls_check_phone_permission
    "notifications" -> R.string.calls_check_notifications
    "helper" -> R.string.calls_check_helper
    "companion" -> R.string.calls_check_companion
    "voice" -> R.string.calls_check_voice
    else -> R.string.calls_check_audio
})

@Composable
private fun checkHint(check: CallRuntime.Check): String? = when (check.id) {
    "helper" -> stringResource(R.string.calls_check_helper_hint)
    "companion" -> stringResource(if (check.detail == "companion_unsupported") R.string.calls_check_companion_unsupported else R.string.calls_check_companion_hint)
    "voice" -> stringResource(R.string.calls_check_voice_hint)
    "audio" -> when (check.detail) {
        "helper_not_connected" -> stringResource(R.string.calls_check_helper_hint)
        "helper_outdated" -> stringResource(R.string.calls_check_audio_outdated)
        else -> stringResource(R.string.calls_check_audio_hint)
    }
    else -> null
}

private fun callTime(at: Long): String = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(at))

/** 一通电话的详情:整理结果、转写、录音(播放、导出)、删除。 */
@Composable
private fun CallDetailScreen(record: CallRecord, calls: CallRuntime, onBack: () -> Unit, onDeleted: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var deleting by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { runCatching { player?.release() } } }

    PageScaffold(stringResource(R.string.calls_detail_title), onBack, Modifier.testTag("ai-call-detail")) {
        GroupCard {
            ListRow(null, CallRuntime.maskNumber(record.number), callTime(record.startedAt), first = true) {
                RowValue(calls.statusLabel(record.status) + if (record.connected) " · " + stringResource(R.string.calls_detail_duration, record.durationSec.toInt()) else "")
            }
            ListRow(null, stringResource(R.string.calls_detail_goal), record.goal)
            if (record.summary.conclusion.isNotBlank()) ListRow(null, stringResource(R.string.calls_detail_conclusion), record.summary.conclusion)
            ListRow(null, stringResource(R.string.calls_detail_language)) {
                RowValue(stringResource(if (record.language == "en") R.string.calls_lang_en else R.string.calls_lang_zh))
            }
            if (record.voice.isNotBlank()) ListRow(null, stringResource(R.string.calls_detail_voice), record.voiceModel.ifBlank { null }) {
                RowValue(stringResource(when (record.voice) {
                    CallSpeaker.BACKEND -> R.string.calls_voice_engine_backend
                    CallSpeaker.SYSTEM -> R.string.calls_voice_engine_system
                    else -> R.string.calls_voice_engine_mixed
                }))
            }
        }
        GroupLabel(stringResource(R.string.calls_detail_answers))
        GroupCard {
            record.summary.answers.forEachIndexed { i, a ->
                val body = listOf(a.points, a.quote.takeIf { it.isNotBlank() }?.let { "「$it」" }.orEmpty()).filter { it.isNotBlank() }.joinToString("\n")
                ListRow(null, "${i + 1}. ${a.question}", body.ifBlank { null }, first = i == 0) {
                    if (a.status == CallAnswer.ANSWERED) RowValue(stringResource(R.string.calls_detail_answered))
                    else RowValue(stringResource(R.string.calls_detail_unconfirmed), ValueTone.Warn)
                }
            }
        }
        if (record.summary.calleeQuestions.isNotEmpty()) {
            GroupLabel(stringResource(R.string.calls_detail_callee_questions))
            GroupCard {
                record.summary.calleeQuestions.forEachIndexed { i, q ->
                    ListRow(null, q.question, q.reply.ifBlank { null }, first = i == 0) {
                        RowValue(stringResource(if (q.answered) R.string.calls_detail_q_answered else R.string.calls_detail_q_pending))
                    }
                }
            }
        }
        if (record.summary.followUp.isNotEmpty()) {
            GroupLabel(stringResource(R.string.calls_detail_follow_up))
            GroupCard { record.summary.followUp.forEachIndexed { i, f -> ListRow(null, f, first = i == 0) } }
        }
        GroupLabel(stringResource(R.string.calls_detail_recording))
        if (!record.recording) FooterNote(stringResource(R.string.calls_detail_no_recording))
        else Column(Modifier.fillMaxWidth()) {
            HuangerButton(
                stringResource(if (player == null) R.string.calls_detail_play else R.string.calls_detail_stop),
                {
                    val playing = player
                    if (playing != null) {
                        runCatching { playing.release() }
                        player = null
                    } else scope.launch {
                        val file = calls.exportRecording(record.id) ?: return@launch
                        player = runCatching {
                            MediaPlayer().apply {
                                setDataSource(file.absolutePath)
                                setOnCompletionListener { runCatching { it.release() }; player = null }
                                prepare()
                                start()
                            }
                        }.getOrNull()
                    }
                },
                Modifier.fillMaxWidth().testTag("ai-call-play"), kind = ButtonKind.Secondary, size = ButtonSize.Large,
            )
            HuangerButton(
                stringResource(R.string.calls_detail_export),
                {
                    scope.launch {
                        val file = calls.exportRecording(record.id) ?: return@launch
                        runCatching {
                            val uri: Uri = FileProvider.getUriForFile(context, AttachFilesProvider.authority(context.packageName), file)
                            context.startActivity(Intent.createChooser(
                                Intent(Intent.ACTION_SEND).setType("audio/wav").putExtra(Intent.EXTRA_STREAM, uri)
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null,
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }
                },
                Modifier.fillMaxWidth().padding(top = 8.dp).testTag("ai-call-export"), kind = ButtonKind.Secondary, size = ButtonSize.Large,
            )
        }
        if (record.transcript.isNotEmpty()) {
            GroupLabel(stringResource(R.string.calls_detail_transcript))
            GroupCard {
                record.transcript.forEachIndexed { i, l ->
                    ListRow(null, stringResource(if (l.role == CallLine.AI) R.string.calls_detail_speaker_ai else R.string.calls_detail_speaker_other),
                        l.text, first = i == 0)
                }
            }
        }
        HuangerButton(
            stringResource(R.string.calls_detail_delete), { deleting = true },
            Modifier.fillMaxWidth().padding(top = 16.dp).testTag("ai-call-delete"), kind = ButtonKind.Secondary, size = ButtonSize.Large,
        )
    }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text(stringResource(R.string.calls_detail_delete)) },
        text = { Text(stringResource(R.string.calls_detail_delete_confirm)) },
        confirmButton = {
            TextButton(onClick = {
                deleting = false
                runCatching { player?.release() }
                scope.launch {
                    withContext(Dispatchers.IO) { calls.history.delete(record.id) }
                    onDeleted()
                }
            }) { Text(stringResource(R.string.calls_action_delete)) }
        },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
