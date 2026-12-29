package ai.xianhuang.agent.calls

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.cap.sandbox.SandboxDirs
import ai.xianhuang.agent.core.action.CallNumbers
import ai.xianhuang.agent.core.cap.calls.PhoneCallTask
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.task.TaskService
import ai.xianhuang.agent.ui.MainActivity
import ai.xianhuang.agent.core.model.ModelRole
import ai.xianhuang.agent.core.model.ModelSession
import ai.xianhuang.agent.core.privacy.Pii
import ai.xianhuang.agent.device.DeviceProfiles
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.shell.IHuangerShell
import ai.xianhuang.agent.voice.HuangerAsr
import ai.xianhuang.agent.voice.HuangerStreamSpeech
import ai.xianhuang.agent.voice.cascade.CascadeVoiceSession
import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.telecom.Call
import android.telecom.DisconnectCause
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * AI 电话(外呼)的运行时:一次只打一通。
 *
 * 拨号走系统电话([TelecomManager.placeCall]),闲晃不当默认拨号器,只登记成电话伴侣([CallTelecomAccess]),
 * 由系统绑定 [HuangerInCallService] 看到这通电话、静音手机麦克风、挂断。通话的声音由内置助手打开
 * (`openCallAudio`,见 [ai.xianhuang.agent.cap.phone.shell.ShellCallAudio]),经两条管道接到
 * [CascadeVoiceSession](听:晃儿网关的流式识别;想:主模型;说:手机自带朗读)。
 * 挂断后整理结果、存通话记录([CallHistory])、把 Markdown 放进任务工作区。
 *
 * 状态都在主线程上改;InCallService 的回调本来就在主线程。
 */
class CallRuntime(private val app: HuangerApp) {
    val settings = CallSettings(app)
    internal val recordings = CallRecordings(app)
    val history = CallHistory(File(app.filesDir, "calls"), recordings)
    internal val access = CallTelecomAccess(app)

    enum class Phase { Dialing, Ringing, Active, Ending }

    /** 正在打的这一通(给通知和界面看);没有为 null。 */
    data class Live(val id: String, val phase: Phase, val number: String, val startedAt: Long, val connectedAt: Long?)

    private val _live = MutableStateFlow<Live?>(null)
    val live: StateFlow<Live?> = _live

    /** 正在打的这一通在对话里显示的内容(双方的话随说随到);没有电话为 null。 */
    private val _feed = MutableStateFlow<CallFeed?>(null)
    val feed: StateFlow<CallFeed?> = _feed

    /** 每存下一通记录加一:对话里画通话卡的地方按它重读记录。 */
    private val _saved = MutableStateFlow(0)
    val saved: StateFlow<Int> = _saved

    /** 准备清单的一项:[id] 见 [checks];[detail] 是没过时的原因码。 */
    data class Check(val id: String, val ok: Boolean, val detail: String = "")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val telecom get() = app.getSystemService(TelecomManager::class.java)
    private val audio get() = app.getSystemService(AudioManager::class.java)
    private val shell: IHuangerShell? get() = app.phone.hub.shell.value

    private class Tracked(val service: HuangerInCallService, val call: Call)

    /** 系统现在交给伴侣服务的电话;[tick] 在任何一通的状态、静音变了时加一,等状态的协程按它重看。 */
    private val tracked = mutableListOf<Tracked>()
    private val tick = MutableStateFlow(0L)

    private class Work(val id: String, val number: String, val task: PhoneCallTask, val conversationId: String?) {
        val startedAt = System.currentTimeMillis()
        var connectedAt: Long? = null
        var call: Tracked? = null
        val transcript = CallTranscript(CallHistory.MAX_LINES, CallHistory.MAX_LINE_LENGTH)
        val latencies = mutableListOf<Long>()
        /** 晃儿说话中途断开的每一段空白(毫秒):合成跟不上播放时才有。 */
        val gaps = mutableListOf<Long>()
        /** 机主或任务要它停:hangup / takeover / task_stopped。 */
        val stop = CompletableDeferred<String>()
        val audioOwner = Binder()
        var audioHelper: IHuangerShell? = null
        var mutedByUs = false
        var recordJob: Job? = null
        /** 这通电话的声音(后端合成,退回系统朗读);收尾时读它用了哪种。 */
        var speaker: CallSpeaker? = null
        val done = CompletableDeferred<CallRecord>()
    }

    @Volatile private var work: Work? = null
    @Volatile private var last: CallRecord? = null

    // ---- InCallService 回调(主线程) ----

    internal fun onCallAdded(service: HuangerInCallService, call: Call) {
        tracked += Tracked(service, call)
        tick.value++
    }

    internal fun onCallChanged(service: HuangerInCallService, call: Call) { tick.value++ }

    internal fun onCallRemoved(service: HuangerInCallService, call: Call) {
        tracked.removeAll { it.call === call }
        tick.value++
    }

    internal fun onTelecomMuteChanged(service: HuangerInCallService, muted: Boolean) { tick.value++ }

    // ---- 准备 ----

    private fun granted(permission: String) = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun notificationsOn(): Boolean =
        runCatching { app.getSystemService(NotificationManager::class.java).areNotificationsEnabled() }.getOrDefault(false)

    /** 不用等就看得出的「现在不能拨」;看不出问题为 null(真拨时还会再查音频、登记、模型)。 */
    internal fun unavailableNow(): CallText? = when {
        BuildConfig.STORE -> CallMsg.DISABLED()
        !settings.state.value.enabled -> CallMsg.DISABLED()
        !access.supported -> CallMsg.COMPANION_UNSUPPORTED()
        !access.hasPhonePermissions() -> CallMsg.ALLOW_PHONE_PERMISSION_SYSTEM()
        shell == null -> CallMsg.HELPER_NOT_CONNECTED()
        else -> null
    }

    /**
     * 准备清单,按界面上的顺序:phone_permission、notifications、helper、companion、voice、audio。
     * voice:登录且联网(用后端合成),或手机自带朗读有中文语音(后端用不了时退回它),有一样就行。
     * 只读,不改任何东西(伴侣登记要改的在 [prepareCompanion])。
     */
    suspend fun checks(): List<Check> {
        val helper = shell
        val probe = helper?.let { h -> withContext(Dispatchers.IO) { runCatching { h.probeCallAudio(AUDIO_MODE_AUTO) } } }
        val cloud = HuangerAccount.get(app).signedIn && HuangerAsr.isDeviceOnline(app)
        val voice = cloud || runCatching { CallTts.available(app) }.getOrDefault(false)
        return listOf(
            Check("phone_permission", access.hasPhonePermissions()),
            Check("notifications", notificationsOn()),
            Check("helper", helper != null),
            Check("companion", access.ready(), if (!access.supported) "companion_unsupported" else ""),
            Check("voice", voice, if (cloud) CallSpeaker.BACKEND else CallSpeaker.SYSTEM),
            Check("audio", probe?.getOrNull()?.getBoolean("ready") == true, when {
                helper == null -> "helper_not_connected"
                probe?.isFailure == true || probe?.getOrNull() == null -> "helper_outdated"
                else -> probe.getOrNull()?.getString("reason").orEmpty().take(160)
            }),
        )
    }

    /** 登记电话伴侣并拿到管理通话的权限(经内置助手);成功为 null。重启后系统会丢掉登记,拨号前会自动重做。 */
    internal suspend fun prepareCompanion(): CallText? {
        val helper = shell ?: return CallMsg.HELPER_NOT_CONNECTED()
        return withContext(Dispatchers.IO) { runCatching { access.prepare(helper) }.getOrElse { CallMsg.COMPANION_REJECTED() } }
    }

    /** 界面上点「修复」用:成功为 null,否则是原因码。 */
    suspend fun fixCompanion(): String? = prepareCompanion()?.code

    /** 撤回伴侣登记和权限(关掉总开关时)。 */
    suspend fun rollbackCompanion(): Boolean {
        val helper = shell
        return withContext(Dispatchers.IO) { runCatching { access.rollback(helper) }.getOrDefault(false) }
    }

    fun emergency(number: String): Boolean {
        val n = CallNumbers.normalize(number)
        if (n in CallNumbers.EMERGENCY) return true
        return runCatching { app.getSystemService(TelephonyManager::class.java)?.isEmergencyNumber(number) == true }.getOrDefault(false)
    }

    // ---- 对外:拨、查、挂、接管 ----

    /** 拨出一通;[wait] 时等到挂断并整理完。等的一方被取消(任务被停)时这通电话也挂断。 */
    suspend fun dial(number: String, task: PhoneCallTask, conversationId: String?, wait: Boolean, onPlaced: (String) -> Unit = {}): JsonObject =
        withContext(Dispatchers.Main.immediate) {
            if (work != null) return@withContext failure(CallMsg.AI_CALL_ACTIVE())
            unavailableNow()?.let { return@withContext failure(it) }
            val w = Work(newId(), number, task, conversationId)
            work = w
            onPlaced(w.id)
            _live.value = Live(w.id, Phase.Dialing, number, w.startedAt, null)
            publish(w, Phase.Dialing)
            scope.launch { runCall(w) }
            if (!wait) return@withContext buildJsonObject {
                put("ok", true); put("status", "dialing"); put("callId", w.id)
                put("message", "The call is being placed. Read phone_call_state for its progress and result.")
            }
            try {
                CallSummaries.result(w.done.await())
            } catch (e: CancellationException) {
                w.stop.complete("task_stopped")
                throw e
            }
        }

    /**
     * [own] 是问的这个任务自己拨过的通话;只带它拨的上一通的结果。别的任务、以前打的电话的结果不给:
     * 真机上模型在用户同意后先来查状态,拿到上一个任务那通的结果,就当成这一通打完了。
     */
    suspend fun state(own: List<String>): JsonObject = withContext(Dispatchers.Main.immediate) {
        val l = _live.value
        val blocked = unavailableNow()
        buildJsonObject {
            put("ok", true)
            put("phase", l?.phase?.name?.lowercase() ?: "idle")
            l?.connectedAt?.let { put("activeSec", (System.currentTimeMillis() - it) / 1000) }
            put("ready", blocked == null)
            blocked?.let { put("setup", it.model) }
            put("callsPlacedInThisTask", own.size)
            val mine = last?.takeIf { it.id in own }
            mine?.let { put("last", CallSummaries.result(it)) }
            if (own.isEmpty() && l == null) put("message", "This task has not placed a call yet. A user approval alone dials nothing: call phone_call_dial with the approved arguments to place it.")
        }
    }

    /** 挂断正在打的这一通,等它整理完。 */
    suspend fun hangup(): JsonObject = stopWith("hangup")

    /** 晃儿退出,电话留给机主。 */
    suspend fun takeover(): JsonObject = stopWith("takeover")

    private suspend fun stopWith(how: String): JsonObject = withContext(Dispatchers.Main.immediate) {
        val w = work ?: return@withContext buildJsonObject {
            put("ok", false); put("error", "no_call"); put("message", "No AI phone call is in progress.")
        }
        w.stop.complete(how)
        val record = withTimeoutOrNull(STOP_WAIT_MS) { w.done.await() }
        record?.let(CallSummaries::result) ?: buildJsonObject {
            put("ok", true); put("status", "ending"); put("message", "The call is ending; read phone_call_state for the result.")
        }
    }

    /** 通知上的按钮:不等结果。 */
    fun requestStop(how: String) { work?.stop?.complete(how) }

    private fun failure(text: CallText): JsonObject = buildJsonObject {
        put("ok", false); put("error", text.code); put("message", text.model); put("recoverable", true)
    }

    // ---- 一通电话 ----

    private suspend fun runCall(w: Work) {
        var status = CallRecord.FAILED
        var reason = ""
        var session: CascadeVoiceSession? = null
        var returnJob: Job? = null
        val language = w.task.language
        val english = language == PhoneCallTask.LANG_EN
        val speaker = speakerFor(w.task)
        w.speaker = speaker
        val wake = runCatching {
            app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "huanger:ai-call")
                .apply { setReferenceCounted(false); acquire(MAX_CALL_MS + 120_000L) }
        }.getOrNull()
        try {
            CallService.start(app)
            val helper = shell ?: throw CallProblem(CallMsg.HELPER_NOT_CONNECTED())
            // 助手是旧版本起的(没有通话音频的方法)时调用会抛:按「助手太旧」报
            val probe = withContext(Dispatchers.IO) { runCatching { helper.probeCallAudio(AUDIO_MODE_AUTO) }.getOrNull() }
                ?: throw CallProblem(CallMsg.HELPER_OUTDATED())
            if (!probe.getBoolean("ready")) throw CallProblem(CallMsg.AUDIO_UNAVAILABLE(probe.getString("reason").orEmpty()))
            if (!access.ready()) prepareCompanion()?.let { throw CallProblem(it) }
            if (!notificationsOn()) throw CallProblem(CallMsg.NOTIFICATION_UNAVAILABLE())
            if (!HuangerAccount.get(app).signedIn) throw CallProblem(CallMsg.NOT_SIGNED_IN())
            if (!HuangerAsr.isDeviceOnline(app)) throw CallProblem(CallMsg.OFFLINE())
            val model = app.providers.modelFor(ModelRole.Main, w.conversationId?.let(ModelSession::of) ?: ModelSession.fresh())
                ?: throw CallProblem(CallMsg.NO_MODEL())
            if (!speaker.open()) throw CallProblem(CallMsg.NO_VOICE())
            log("voice ready lang=$language backend=${speaker.backendVoice.ifBlank { "-" }} problem=${speaker.problem.ifBlank { "-" }}")
            if (runCatching { telecom?.isInCall == true }.getOrDefault(false) || tracked.isNotEmpty()) throw CallProblem(CallMsg.BUSY())

            val greeting = greeting(w.task)
            val voice = voiceSession(w.task, model, speaker)
            session = voice
            // 开场白趁响铃先合成好,对方一接就能说
            voice.prepareSpeech(greeting)

            if (w.stop.isCompleted) { status = CallRecord.HUNG_UP_BY_USER; reason = w.stop.await(); return }
            try {
                telecom.placeCall(Uri.fromParts("tel", w.number, null), Bundle())
            } catch (e: SecurityException) {
                throw CallProblem(CallMsg.DIAL_REJECTED())
            }
            log("placed")
            val t = withTimeoutOrNull(CALL_SEEN_MS) { awaitTick { ours(w.number) } }
            if (t == null) {
                // 系统没把这通交给伴侣服务(登记没生效):电话可能已经在拨,经助手按挂断键收掉,不留一通没人管的电话
                endByKey(helper)
                access.forgetRegistration()
                throw CallProblem(CallMsg.CALL_NOT_SEEN())
            }
            w.call = t
            _live.value = _live.value?.copy(phase = Phase.Ringing)
            publish(w, Phase.Ringing)
            returnJob = scope.launch { returnToChat(w, helper) }

            val answered = withTimeoutOrNull(RING_TIMEOUT_MS) {
                select<String> {
                    async { awaitTick { stateOf(t.call).takeIf { it == Call.STATE_ACTIVE || it == Call.STATE_DISCONNECTED } } }
                        .onAwait { if (it == Call.STATE_ACTIVE) "active" else "ended" }
                    w.stop.onAwait { it }
                }.also { coroutineContext.cancelChildren() }
            }
            when (answered) {
                null -> { status = CallRecord.NO_ANSWER; reason = "ring_timeout"; return }
                "ended" -> { status = CallRecord.NO_ANSWER; reason = causeOf(t.call); return }
                "active" -> Unit
                // 还在响铃就被接管:电话留着继续响,等对方接了由机主自己说
                else -> { val e = CallEnd.of(answered); status = e.status; reason = e.reason; return }
            }
            w.connectedAt = System.currentTimeMillis()
            _live.value = _live.value?.copy(phase = Phase.Active, connectedAt = w.connectedAt)
            publish(w, Phase.Active)
            log("active")

            val end = try {
                media(w, t, helper, voice, greeting)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 刚接通、还在准备通话音频时机主点了接管或挂断,准备会中途停下报错:照机主的意思收,不能当成出错把电话挂掉
                if (w.stop.isCompleted) w.stop.await()
                // 对方挂断时音频先断:等一下看电话是不是已经结束,是就按对方挂断算
                else if (withTimeoutOrNull(1_500) { awaitTick { (stateOf(t.call) == Call.STATE_DISCONNECTED || tracked.none { it === t }).takeIf { it } } } == true) "remote"
                else {
                    reason = (e as? CallTextError)?.text?.code ?: "error"
                    Log.w(TAG, "call media failed: $reason")
                    "failed"
                }
            }
            log("end=$end")
            if (end == "failed") status = CallRecord.FAILED else { val e = CallEnd.of(end); status = e.status; reason = e.reason }
        } catch (e: CancellationException) {
            status = CallRecord.FAILED; reason = "cancelled"
            throw e
        } catch (e: Exception) {
            status = CallRecord.FAILED
            reason = (e as? CallTextError)?.text?.code ?: "error"
            Log.w(TAG, "call failed: $reason (${e.javaClass.simpleName})")
        } finally {
            withContext(NonCancellable) {
                returnJob?.cancel()
                _live.value = _live.value?.copy(phase = Phase.Ending)
                publish(w, Phase.Ending)
                release(w, session, speaker, keepLine = status == CallRecord.TAKEN_OVER)
                runCatching { wake?.release() }
                finish(w, status, reason)
            }
        }
    }

    /**
     * 通话界面盖上来后,把发起这通电话的对话带回前台(见 [CallForeground]):拨出后一次,接通后系统又把通话界面顶上来时再一次,
     * 不来回抢。先自己启动;系统不让后台启动页面时经内置助手启动。锁屏、息屏时不动。
     */
    private suspend fun returnToChat(w: Work, helper: IHuangerShell) {
        suspend fun once(tag: String) {
            delay(CallForeground.AFTER_DIALER_MS)
            val power = app.getSystemService(android.os.PowerManager::class.java)
            val keyguard = app.getSystemService(android.app.KeyguardManager::class.java)
            fun wanted() = CallForeground.shouldReturn(MainActivity.foreground, power?.isInteractive == true, keyguard?.isKeyguardLocked == true)
            if (!wanted()) return
            runCatching { app.startActivity(TaskService.openAppIntent(app, w.conversationId)) }
            delay(CallForeground.SETTLE_MS)
            if (!wanted()) { log("front $tag=self"); return }
            val command = CallForeground.command(app.packageName, MainActivity::class.java.name, MainActivity.EXTRA_OPEN_CONVERSATION, w.conversationId)
            val code = withContext(Dispatchers.IO) { runCatching { helper.runCommand(command)?.getInt("exitCode", -1) }.getOrNull() }
            log("front $tag=helper code=$code")
        }
        once("dialing")
        // 接通时个别机型会把通话界面再顶上来一次
        withTimeoutOrNull(RING_TIMEOUT_MS) { awaitTick { (w.call?.let { stateOf(it.call) } == Call.STATE_ACTIVE).takeIf { it } } } ?: return
        once("active")
    }

    /** 接通后的这一段:静音手机麦克风、开通话音频、听想说,直到一方结束。返回怎么结束的。 */
    private suspend fun media(w: Work, t: Tracked, helper: IHuangerShell, voice: CascadeVoiceSession, greeting: String): String {
        fun current() = stateOf(t.call) == Call.STATE_ACTIVE && tracked.any { it === t } && !w.stop.isCompleted
        withTimeoutOrNull(1_500) { while (audio.mode != AudioManager.MODE_IN_CALL) delay(25) }
        // 手机麦克风静音:晃儿说话时不把机主身边的声音带进电话;助手也要求静音后才往上行送声音(个别机型例外)
        if (!DeviceProfiles.family.callMuteSilencesInjectedUplink && !audio.isMicrophoneMute) {
            w.mutedByUs = true
            if (!t.service.requestMute(t.call, true)) throw CallProblem(CallMsg.MUTE_REJECTED())
            withTimeoutOrNull(MUTE_ACK_MS) { awaitTick { (t.service.telecomMuted == true && audio.isMicrophoneMute).takeIf { it } } }
                ?: throw CallProblem(CallMsg.MUTE_NOT_STABLE())
        }
        w.audioHelper = helper
        var capture: ParcelFileDescriptor.AutoCloseInputStream? = null
        var playback: ParcelFileDescriptor.AutoCloseOutputStream? = null
        val bridge = awaitCallAudioOpen(isCurrent = ::current, nowMs = SystemClock::elapsedRealtime) {
            withContext(NonCancellable + Dispatchers.IO) {
                val result = helper.openCallAudio(AUDIO_MODE_AUTO, w.audioOwner)
                if (result?.getBoolean("ready") != true) {
                    if (result?.getString("errorCode") == "cellular_audio_not_ready") return@withContext null
                    throw CallProblem(CallMsg.AUDIO_UNAVAILABLE(result?.getString("reason").orEmpty()))
                }
                val down = fd(result, "downlink")
                val up = fd(result, "uplink")
                if (down == null || up == null || result.getInt("captureRate") != CallAudioFormat.INPUT_RATE ||
                    result.getInt("playRate") != CallAudioFormat.OUTPUT_RATE) {
                    runCatching { down?.close() }
                    runCatching { up?.close() }
                    throw CallProblem(CallMsg.AUDIO_FORMAT_INCOMPATIBLE())
                }
                log("audio mode=${result.getInt("mode")}")
                val input = ParcelFileDescriptor.AutoCloseInputStream(down).also { capture = it }
                val output = ParcelFileDescriptor.AutoCloseOutputStream(up).also { playback = it }
                CallPcmBridge(input, output) {
                    withContext(Dispatchers.IO) { runCatching { helper.flushCallAudio(w.audioOwner) }.getOrDefault(false) }
                }
            }
        }
        val recorder = if (settings.state.value.record) {
            CallRecorder(recordings, w.id, CallAudioFormat.INPUT_RATE, CallAudioFormat.OUTPUT_RATE).also { r ->
                w.recordJob = scope.launch(Dispatchers.IO) { r.record() }.also { it.invokeOnCompletion { r.releaseRecording() } }
            }
        } else null
        val activeAt = SystemClock.elapsedRealtime()
        try {
            return coroutineScope {
                val watchdog = launch {
                    var lastBytes = -1L
                    var stalled = 0
                    var flowing = false
                    while (true) {
                        delay(1_500)
                        val stats = withContext(Dispatchers.IO) { runCatching { helper.callAudioStats(w.audioOwner) }.getOrNull() }
                        if (stats?.getBoolean("active") != true) {
                            throw CallMediaFailure(shellAudioStopDiagnostic(stats?.getString("reason")) ?: CallMsg.DEVICE_STOPPED_AUDIO())
                        }
                        val bytes = stats.getLong("downBytes")
                        if (!flowing) {
                            if (bytes > 0) flowing = true
                            else if (SystemClock.elapsedRealtime() - activeAt >= 7_000) { voice.giveUp(CallMediaFailure(CallMsg.BRIDGE_TIMEOUT())); return@launch }
                        } else {
                            stalled = if (lastBytes == bytes) stalled + 1 else 0
                            // 只是听不到对方了,往外说的那路还通着:道别再挂(见 giveUp)
                            if (stalled >= 4) { voice.giveUp(CallMediaFailure(CallMsg.CARRIER_INPUT_STALLED())); return@launch }
                        }
                        lastBytes = bytes
                    }
                }
                // 到时长上限前让晃儿先道别
                val limit = launch {
                    delay(MAX_CALL_MS - CLOSING_LEAD_MS)
                    voice.sayAndFinish(tr(if (w.task.language == PhoneCallTask.LANG_EN) R.string.calls_line_closing_en else R.string.calls_line_closing), "limit")
                }
                val talk = async {
                    bridge.run(
                        voice, greeting,
                        onEvent = { event -> onVoiceEvent(w, event) },
                        playedFramesInEpoch = { epoch ->
                            withContext(Dispatchers.IO) {
                                val stats = runCatching { helper.callAudioStats(w.audioOwner) }.getOrNull()
                                if (stats?.getBoolean("upPlaybackHeadFresh") == true && stats.getBoolean("upPlaybackRouteReady") &&
                                    stats.getLong("upPlaybackEpoch", -1L) == epoch) {
                                    (stats.getLong("upPlaybackHeadFrames") - stats.getLong("upPlaybackPrimeFrames"))
                                        .coerceIn(0L, stats.getLong("upPlaybackEpochDataBytes") / 2L)
                                } else null
                            }
                        },
                        recorder = recorder,
                    )
                }
                val gone = async { awaitTick { (stateOf(t.call) == Call.STATE_DISCONNECTED || tracked.none { it === t }).takeIf { it } }; "remote" }
                val end = select<String> {
                    talk.onAwait { it }
                    gone.onAwait { it }
                    w.stop.onAwait { it }
                }
                watchdog.cancel(); limit.cancel(); talk.cancel(); gone.cancel()
                end
            }
        } finally {
            recorder?.finish()
            runCatching { capture?.close() }
            runCatching { playback?.close() }
        }
    }

    private fun onVoiceEvent(w: Work, event: CallVoiceEvent) {
        when (event) {
            is CallVoiceEvent.UserPartial -> synchronized(w.transcript) { w.transcript.partial(event.text) }
            is CallVoiceEvent.UserTranscript -> said(CallLine.OTHER, synchronized(w.transcript) { w.transcript.heard(event.text) })
            CallVoiceEvent.AssistantAudioStarted -> synchronized(w.transcript) { w.transcript.aiTurn() }
            is CallVoiceEvent.AssistantTranscript -> said(CallLine.AI, synchronized(w.transcript) { w.transcript.said(event.text) })
            is CallVoiceEvent.TurnLatency -> {
                synchronized(w.transcript) { w.latencies += event.ms }
                log("latency ms=${event.ms} asr=${event.heardMs}")
            }
            is CallVoiceEvent.SpeechGap -> {
                synchronized(w.transcript) { w.gaps += event.ms }
                log("speech_gap ms=${event.ms} within=${event.withinSentence}")
            }
            CallVoiceEvent.UserSpeaking -> log("other_start")
            CallVoiceEvent.UserSpeechEnded -> log("other_end")
            CallVoiceEvent.AssistantInterrupted -> log("interrupted")
            CallVoiceEvent.UserTranscriptionEmpty -> {
                synchronized(w.transcript) { w.transcript.partial("") }
                log("heard_nothing")
            }
            else -> return
        }
        publish(w)
    }

    /** 说了什么只在调试包里进 logcat;正式包只记长度。 */
    private fun said(role: String, clean: String?) {
        if (clean != null) log(if (BuildConfig.DEBUG) "say $role: $clean" else "say $role len=${clean.length}")
    }

    /** 把这一通此刻的样子(阶段、双方的话)发给对话里的通话卡。 */
    private fun publish(w: Work, phase: Phase? = null) {
        val old = _feed.value?.takeIf { it.id == w.id }
        _feed.value = CallFeed(
            w.id, w.conversationId, w.task.language, phase ?: old?.phase ?: Phase.Dialing, w.startedAt, w.connectedAt,
            synchronized(w.transcript) { w.transcript.feed() },
        )
    }

    /** 收尾:关语音会话和通话音频;不是接管就把电话挂了,是接管就把麦克风还给机主。 */
    private suspend fun release(w: Work, session: CascadeVoiceSession?, speaker: CallSpeaker, keepLine: Boolean) {
        runCatching { session?.close() }
        w.audioHelper?.let { h -> withContext(Dispatchers.IO) { runCatching { h.stopCallAudio(w.audioOwner) } } }
        speaker.close()
        val t = w.call
        if (t != null && tracked.any { it === t } && stateOf(t.call) != Call.STATE_DISCONNECTED) {
            if (keepLine) {
                if (w.mutedByUs) unmute(t)
            } else {
                runCatching { t.call.disconnect() }
                val ended = withTimeoutOrNull(HANGUP_WAIT_MS) {
                    awaitTick { (stateOf(t.call) == Call.STATE_DISCONNECTED || tracked.none { it === t }).takeIf { it } }
                } == true
                if (!ended) shell?.let { endByKey(it) }
            }
        }
        withTimeoutOrNull(RECORD_SAVE_MS) { w.recordJob?.join() }
    }

    /** 接管时把麦克风还给机主,等系统确认已经取消静音;没等到再要一次(不然机主接着说,对方听不见)。 */
    private suspend fun unmute(t: Tracked) {
        repeat(2) {
            runCatching { t.service.requestMute(t.call, false) }
            val open = withTimeoutOrNull(MUTE_ACK_MS) { awaitTick { (t.service.telecomMuted == false || !audio.isMicrophoneMute).takeIf { it } } } == true
            log("takeover unmuted=$open")
            if (open) return
        }
    }

    /** 整理、存记录、交结果。 */
    private suspend fun finish(w: Work, status0: String, reason: String) {
        val endedAt = System.currentTimeMillis()
        val lines = synchronized(w.transcript) { w.transcript.lines() }
        val latencies = synchronized(w.transcript) { w.latencies.toList() }
        val heardOther = lines.any { it.role == CallLine.OTHER }
        var status = status0
        val summary = when {
            // 还没问到就被接管(响铃时、刚接通时):电话还在,不说「没接通」「没听到对方」
            status == CallRecord.TAKEN_OVER && !heardOther -> CallSummaries.unconfirmed(w.task.questions,
                fixed(R.string.calls_note_taken_over, R.string.calls_note_taken_over_en), statusLabel(status))
            w.connectedAt == null -> CallSummaries.unconfirmed(w.task.questions, fixed(R.string.calls_note_not_connected, R.string.calls_note_not_connected_en),
                if (status == CallRecord.NO_ANSWER) fixed(R.string.calls_conclusion_no_answer, R.string.calls_conclusion_no_answer_en)
                else fixed(R.string.calls_conclusion_not_placed, R.string.calls_conclusion_not_placed_en))
            !heardOther -> CallSummaries.unconfirmed(w.task.questions, fixed(R.string.calls_note_not_asked, R.string.calls_note_not_asked_en),
                fixed(R.string.calls_conclusion_nothing_heard, R.string.calls_conclusion_nothing_heard_en))
            else -> {
                val model = runCatching { app.providers.modelFor(ModelRole.Main, ModelSession.fresh()) }.getOrNull()
                val made = model?.let { CallSummaries.make(it, w.task, lines, resultWords(), assistantName(w.task.language)) }
                if (made == null) CallSummaries.unconfirmed(w.task.questions, fixed(R.string.calls_note_summary_failed, R.string.calls_note_summary_failed_en),
                    fixed(R.string.calls_conclusion_summary_failed, R.string.calls_conclusion_summary_failed_en))
                else {
                    // 正常说完的按模型看的结果分「问完」和「对方不便」;对方先挂的,模型看着是问完了也算问完
                    if (status == CallRecord.COMPLETED || (status == CallRecord.CUT_OFF && reason == "remote_hangup")) status = made.result
                    made.summary
                }
            }
        }
        var record = CallRecord(
            id = w.id, number = w.number, conversationId = w.conversationId, startedAt = w.startedAt, connectedAt = w.connectedAt,
            endedAt = endedAt, status = status, reason = reason, goal = w.task.goal, questions = w.task.questions, context = w.task.context,
            transcript = lines, summary = summary, recording = recordings.exists(w.id), latencyMs = latencies,
            language = w.task.language, voice = w.speaker?.engine.orEmpty(),
            voiceModel = w.speaker?.backendVoice.orEmpty().takeIf { (w.speaker?.backendSentences ?: 0) > 0 }.orEmpty(),
            voiceBackendSentences = w.speaker?.backendSentences ?: 0, voiceSystemSentences = w.speaker?.systemSentences ?: 0,
            voiceGapsMs = synchronized(w.transcript) { w.gaps.toList() },
        )
        record = record.copy(summaryFile = withContext(Dispatchers.IO) { writeMarkdown(record) })
        withContext(Dispatchers.IO) { runCatching { history.save(record) } }
        last = record
        work = null
        _live.value = null
        _saved.value++
        _feed.value = null
        w.done.complete(record)
        w.speaker?.let { v ->
            val gaps = synchronized(w.transcript) { w.gaps.toList() }
            log("voice engine=${v.engine.ifBlank { "-" }} model=${v.backendVoice.ifBlank { "-" }} backend=${v.backendSentences} system=${v.systemSentences} " +
                "cut=${v.cutSentences} gaps=${gaps.size} gap_max_ms=${gaps.maxOrNull() ?: 0} problem=${v.problem.ifBlank { "-" }}")
        }
        log("finished status=$status reason=$reason lines=${lines.size}")
    }

    /** 把整理结果放进这个对话的工作区,模型按 /workspace/calls/… 读得到;没有对话或写不了为 null。 */
    private fun writeMarkdown(r: CallRecord): String? {
        val conversation = r.conversationId ?: return null
        return runCatching {
            val dir = File(SandboxDirs(app).workspace(conversation), "calls")
            dir.mkdirs()
            val name = "call-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(r.startedAt)) + ".md"
            File(dir, name).writeText(CallSummaries.markdown(r, maskNumber(r.number), statusLabel(r.status), resultWords(), assistantName(r.language)))
            "/workspace/calls/$name"
        }.getOrNull()
    }

    /** 给机主看的整理结果用哪种语言:跟界面语言(中文界面用中文,其余英语)。 */
    private fun resultWords(): CallSummaries.Words =
        CallSummaries.Words.of(ai.xianhuang.agent.i18n.AppLanguage.resources(app).configuration.locales[0]?.language)

    /** 整理结果里的固定说法:中文界面取 [zh],其余取 [en]。 */
    private fun fixed(zh: Int, en: Int): String = tr(if (resultWords() === CallSummaries.Words.ZH) zh else en)

    /** 助手在电话里的名字(提示词里的自称、中文开场白里报的名字):按通话语言取字符串资源,换品牌时覆盖那两条。 */
    internal fun assistantName(language: String): String =
        tr(if (language == PhoneCallTask.LANG_EN) R.string.calls_assistant_name_en else R.string.calls_assistant_name)

    fun statusLabel(status: String): String = tr(when (status) {
        CallRecord.COMPLETED -> R.string.calls_status_completed
        CallRecord.INCONVENIENT -> R.string.calls_status_inconvenient
        CallRecord.CUT_OFF -> R.string.calls_status_cut_off
        CallRecord.NO_ANSWER -> R.string.calls_status_no_answer
        CallRecord.HUNG_UP_BY_USER -> R.string.calls_status_hung_up
        CallRecord.TAKEN_OVER -> R.string.calls_status_taken_over
        else -> R.string.calls_status_failed
    })

    /** 解密出一份 WAV 放到缓存目录(播放、导出用);没有录音为 null。缓存里同一时间只留一份明文。 */
    suspend fun exportRecording(id: String): File? = withContext(Dispatchers.IO) {
        runCatching {
            // attach/viewing/ 是 AttachFilesProvider 对外只读分享的目录;自己用一个子目录,每次导出前清掉上一份
            val dir = File(app.cacheDir, "attach/viewing/call-export").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            recordings.decryptTo(id, File(dir, "call-$id.wav"))
        }.getOrNull()
    }

    /** 这通电话的语音会话:听(后端流式识别)、想([CallBrain])、说([speaker]),参数按通话语言定。真机通话和 debug 包的离线仿真共用。 */
    internal fun voiceSession(task: PhoneCallTask, model: ChatModel, speaker: CallSpeaker): CascadeVoiceSession {
        val english = task.language == PhoneCallTask.LANG_EN
        return CascadeVoiceSession(
            brain = CallBrain(model, task, assistantName(task.language)),
            listen = { feed -> HuangerStreamSpeech.create(app, feed, lang = if (english) "en" else null, finalWaitMs = HuangerStreamSpeech.CALL_FINAL_WAIT_MS) },
            speak = speaker::synthesize,
            speakStream = speaker::stream,
            minClause = if (english) CascadeVoiceSession.ENGLISH_MIN_CLAUSE else 8,
            byeGraceMs = CascadeVoiceSession.PHONE_BYE_GRACE_MS,
            silenceMs = CascadeVoiceSession.PHONE_SILENCE_MS,
            bargeIn = true,
            echoTailMs = CascadeVoiceSession.PHONE_ECHO_TAIL_MS,
            strictTailMs = CascadeVoiceSession.PHONE_STRICT_TAIL_MS,
            listenLevels = CascadeVoiceSession.PHONE_LEVELS,
            idleNudgeMs = IDLE_NUDGE_MS,
            nudgeLine = tr(if (english) R.string.calls_line_nudge_en else R.string.calls_line_nudge),
            silenceBye = tr(if (english) R.string.calls_line_silence_bye_en else R.string.calls_line_silence_bye),
            faultBye = tr(if (english) R.string.calls_line_fault_bye_en else R.string.calls_line_fault_bye),
        )
    }

    /** 这通电话的声音:后端合成(音色按设置)加系统朗读后备;[backend] 为 false 时只用系统朗读(仿真回退用)。 */
    internal fun speakerFor(task: PhoneCallTask, backend: Boolean = true): CallSpeaker = CallSpeaker(
        if (backend) HuangerTtsStream.create(app, task.language, settings.state.value.voice(task.language)) else null,
        CallTts(app), CallTts.localeOf(task.language), log = ::log,
    )

    internal fun greeting(task: PhoneCallTask): String {
        val english = task.language == PhoneCallTask.LANG_EN
        val clause = task.opening.trim().trimEnd('，', '。', ',', '.', '；', '！', '!', '？', '?')
            .ifBlank { tr(if (english) R.string.calls_greeting_default_clause_en else R.string.calls_greeting_default_clause) }
        return tr(if (english) R.string.calls_greeting_en else R.string.calls_greeting, clause, assistantName(task.language))
    }

    /** 设置里试听一个音色:后端合成一句样例,返回 PCM(24 kHz 单声道);没登录、连不上、合成失败为 null。 */
    suspend fun voiceSample(language: String, voice: String): ByteArray? {
        val stream = HuangerTtsStream.create(app, language, voice) ?: return null
        return try {
            val out = java.io.ByteArrayOutputStream()
            stream.say(tr(if (language == PhoneCallTask.LANG_EN) R.string.calls_voice_sample_en else R.string.calls_voice_sample_zh, assistantName(language))) { out.write(it) }
            out.toByteArray()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            stream.close()
        }
    }

    // ---- 小工具 ----

    /** 等到 [pick] 给出非空值;每次电话状态变了重看一次。 */
    private suspend fun <T : Any> awaitTick(pick: () -> T?): T {
        pick()?.let { return it }
        var found: T? = null
        tick.first { pick()?.also { found = it } != null }
        return found!!
    }

    /** 刚拨出去的那一通:往外打的、号码对得上、还没结束。 */
    private fun ours(number: String): Tracked? = tracked.firstOrNull { t ->
        val handle = t.call.details?.handle?.schemeSpecificPart.orEmpty()
        stateOf(t.call) != Call.STATE_DISCONNECTED && CallNumbers.same(handle, number) &&
            (Build.VERSION.SDK_INT < 29 || t.call.details?.callDirection != Call.Details.DIRECTION_INCOMING)
    }

    @Suppress("DEPRECATION")
    private fun stateOf(call: Call): Int = if (Build.VERSION.SDK_INT >= 31) call.details?.state ?: call.state else call.state

    private fun causeOf(call: Call): String = when (call.details?.disconnectCause?.code) {
        DisconnectCause.BUSY -> "busy"
        DisconnectCause.REJECTED -> "rejected"
        DisconnectCause.REMOTE -> "remote_ended"
        DisconnectCause.LOCAL -> "local_ended"
        DisconnectCause.MISSED, DisconnectCause.CANCELED -> "canceled"
        DisconnectCause.RESTRICTED -> "restricted"
        DisconnectCause.ERROR -> "network_error"
        else -> "not_answered"
    }

    private suspend fun endByKey(helper: IHuangerShell) {
        withContext(Dispatchers.IO) { runCatching { helper.runCommand("input keyevent KEYCODE_ENDCALL") } }
    }

    @Suppress("DEPRECATION")
    private fun fd(bundle: Bundle, key: String): ParcelFileDescriptor? =
        if (Build.VERSION.SDK_INT >= 33) bundle.getParcelable(key, ParcelFileDescriptor::class.java) else bundle.getParcelable(key)

    private fun newId() = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + "-" + UUID.randomUUID().toString().take(6)

    private fun log(message: String) { Log.i(TAG, "${SystemClock.elapsedRealtime()} $message") }

    companion object {
        private const val TAG = "HgrCall"
        private const val AUDIO_MODE_AUTO = 0
        /** 一通电话最长 6 分钟(到点前 [CLOSING_LEAD_MS] 晃儿先道别)。 */
        const val MAX_CALL_MS = 6 * 60_000L
        private const val CLOSING_LEAD_MS = 15_000L
        /** 响铃这么久没人接就挂(运营商自己一般 50–60 秒断)。 */
        private const val RING_TIMEOUT_MS = 45_000L
        private const val CALL_SEEN_MS = 12_000L
        private const val MUTE_ACK_MS = 2_500L
        private const val HANGUP_WAIT_MS = 4_000L
        private const val RECORD_SAVE_MS = 20_000L
        private const val STOP_WAIT_MS = 120_000L
        /** 对方这么久没声音就催一句。 */
        private const val IDLE_NUDGE_MS = 8_000L

        /** 号码打码(界面、Markdown、通知上都用它):手机号按统一规则,别的号码留头三尾二。 */
        fun maskNumber(number: String): String {
            val masked = Pii.maskPhones(number)
            if (masked != number) return masked
            val digits = number.filter { it.isDigit() }
            return if (digits.length <= 5) "*".repeat(digits.length) else digits.take(3) + "*".repeat(digits.length - 5) + digits.takeLast(2)
        }
    }
}
