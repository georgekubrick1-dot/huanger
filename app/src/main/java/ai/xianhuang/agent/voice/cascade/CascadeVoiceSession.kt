package ai.xianhuang.agent.voice.cascade

import ai.xianhuang.agent.calls.CallAudioFormat
import ai.xianhuang.agent.calls.CallBrainPort
import ai.xianhuang.agent.calls.CallMediaFailure
import ai.xianhuang.agent.calls.CallMsg
import ai.xianhuang.agent.calls.CallVoiceEvent
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.Pcm16
import ai.xianhuang.agent.voice.SentenceSplitter
import ai.xianhuang.agent.voice.SpeechEvent
import ai.xianhuang.agent.voice.SpeechFailure
import ai.xianhuang.agent.voice.SpeechSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** 一句话听成了什么。 */
private sealed interface Heard {
    data class Text(val text: String) : Heard
    data class Failed(val why: SpeechFailure?) : Heard
}

/**
 * 电话里的「听 → 想 → 说」(从 Mika 的同名类裁来,去掉了工具调用、计划器、后台消息和边合成边播):
 *
 * - 听:16 kHz 的下行声音按响度断句([UtteranceDetector]),每句话交给一个识别会话([FeedRecorder] 喂音频),静 [silenceMs] 算说完。
 * - 想:听完的句子按顺序交给 [brain];对方又开口时还没回的那句先留着,和下一句合在一起回,一个意思只回一次。
 * - 说:回复按句号、逗号切开,逐句合成后按 24 kHz PCM 送出,最多比实时提前 [aheadMs]。先合成好的句子([prepareSpeech],如开场白)播的时候直接取;
 *   给了 [speakStream] 时,没先合成好的句子边合成边播(第一块声音一到就送出去)。
 *
 * 对方插话([bargeIn])时正在说的停下;不许插话时,晃儿出声期间的输入不听。
 * [brain] 说该结束了(或 [sayAndFinish]),等这段话播完发 [CallVoiceEvent.Finished];[brain] 道别后先等对方回一句
 * ([byeGraceMs] 内开口就听完,只记不回),免得话音刚落就挂。
 * 听、想出了错没法继续时([giveUp]),先说一句 [faultBye] 再报 [CallVoiceEvent.Failed],对方不会说着说着突然断线;话已经说不出来才直接报。
 * 对方连着 [idleNudgeMs] 没声音时照 [nudgeLine] 催一句,催过 [maxNudges] 次还没声音就说 [silenceBye] 后结束。
 */
internal class CascadeVoiceSession(
    private val brain: CallBrainPort,
    private val listen: (FeedRecorder) -> SpeechSession,
    private val speak: suspend (String) -> PcmAudioOut,
    silenceMs: Int,
    private val bargeIn: Boolean,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: () -> Long = System::currentTimeMillis,
    private val aheadMs: Long = 5_000,
    private val chunkMs: Int = 100,
    private val maxFailures: Int = 3,
    /** 线路回声晚到的量:晃儿的声音真正播完后这么久之内,听到的声音仍按「晃儿还在说」判断。 */
    private val echoTailMs: Long = 0L,
    /** 回声尾巴过后再这么久,只认更响、更长的声音。 */
    private val strictTailMs: Long = 0L,
    listenLevels: UtteranceDetector.Levels? = null,
    private val idleNudgeMs: Long = 0L,
    private val nudgeLine: String = "",
    private val silenceBye: String = "",
    private val maxNudges: Int = 2,
    /** 边合成边播:一句的声音一块块交给回调。为 null 时整句合成完再播([speak])。 */
    private val speakStream: (suspend (String, suspend (PcmAudioOut) -> Unit) -> Unit)? = null,
    /** 逗号处切开一段至少要这么多字;英语句子按字母算,要放大,免得一句话被切成几段各自合成、语气断开。 */
    private val minClause: Int = 8,
    /** 道别后等对方回话的时间;0 为不等。 */
    private val byeGraceMs: Long = 0L,
    /** 对方在道别后开口了,最多再听这么久。 */
    private val byeListenMs: Long = 5_000L,
    /** 出了错没法继续时说的道别;为空就不说,直接报失败。 */
    private val faultBye: String = "",
    /** 出错后的道别最多占这么久,到时没说完也报失败。 */
    private val faultByeMs: Long = 10_000L,
) {
    /** 合成出来的声音:[sampleRate] 的 16 位单声道 PCM。 */
    class PcmAudioOut(val pcm: ByteArray, val sampleRate: Int)

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val out = Channel<CallVoiceEvent>(Channel.UNLIMITED)
    val events: Flow<CallVoiceEvent> = out.receiveAsFlow()

    private val lock = Any()
    private val detector = if (listenLevels != null)
        UtteranceDetector(silenceMs, INPUT_RATE, minStart = listenLevels.start, minKeep = listenLevels.keep,
            relativeKeep = listenLevels.relativeKeep, minFloor = listenLevels.minFloor)
    else UtteranceDetector(silenceMs, INPUT_RATE)
    /** 先合成好的句子(按 [pieces] 切过),播的时候取走;合成失败的那句下次重来。 */
    private val prepared = ConcurrentHashMap<String, Deferred<PcmAudioOut>>()
    @Volatile private var closed = false
    @Volatile private var muted = false
    @Volatile private var finishing = false
    /** 晃儿已经道别,在等对方回一句:对方的话只记不回,也不催。 */
    @Volatile private var farewell = false

    // 听:都在 [lock] 里改
    private var recorder: FeedRecorder? = null
    private var speech: SpeechSession? = null
    private var turnSerial = 0
    private val turns = Channel<Pair<Int, CompletableDeferred<Heard>>>(Channel.UNLIMITED)
    private var held = ""
    private var unheard = 0

    // 说
    @Volatile private var reply: Job? = null
    /** 开场白这段:对方一接起来常先说一句「喂」,开场白还没出声时不被它打断;已经在播、对方插话才停。 */
    private var greeting: Job? = null
    private val replyJobs = mutableSetOf<Job>()
    @Volatile private var audibleUntil = 0L
    /** 连着几次没听成、没想出来、没说出来。分开数:中间听成了一句、催了一句,都不能把另一样的失败清掉。 */
    private val unheardInRow = AtomicInteger(0)
    private val unansweredInRow = AtomicInteger(0)
    private val unspokenInRow = AtomicInteger(0)
    /** 已经定了的失败:正在说 [faultBye],说完(或说不出来)报的是它。 */
    @Volatile private var fault: CallMediaFailure? = null
    /** 最近一次有动静(对方开口、说完,晃儿出声)的时刻;催一句按它算。 */
    @Volatile private var lastActivity = clock()
    private var nudges = 0
    /** 对方最近一句说完(断句)的时刻;这轮第一块声音送出时算时延。 */
    @Volatile private var speechEndedAt = 0L
    @Volatile private var heardAt = 0L

    init {
        scope.launch { thinkLoop() }
        if (idleNudgeMs > 0 && nudgeLine.isNotBlank()) scope.launch { idleLoop() }
    }

    /** 下行来的一帧(16 kHz PCM16);会话关了返回 false。 */
    fun sendPcm16(bytes: ByteArray, byteCount: Int = bytes.size): Boolean {
        if (closed) return false
        val samples = Pcm16.toSamples(bytes, byteCount)
        synchronized(lock) {
            if (muted || finishing) return true
            val audible = echoing()
            if (audible && !bargeIn) {
                if (detector.inSpeech) endUtterance(cancel = true)
                return true
            }
            val strict = audible || strictTailMs > 0L && audibleUntil > 0L && audibleUntil + echoTailMs + strictTailMs > clock()
            var at = 0
            while (at < samples.size) {
                val end = minOf(samples.size, at + FRAME)
                val frame = samples.copyOfRange(at, end)
                at = end
                when (detector.push(frame, strict = strict)) {
                    UtteranceDetector.Signal.Start -> startUtterance(detector.takePreroll())
                    UtteranceDetector.Signal.Speech -> recorder?.feed(frame)
                    UtteranceDetector.Signal.End -> endUtterance(cancel = false)
                    UtteranceDetector.Signal.None -> Unit
                }
            }
        }
        return true
    }

    fun sendGreeting(text: String): Boolean {
        if (closed || text.isBlank()) return false
        synchronized(lock) {
            startReply {
                brain.remember(text)
                it(text)
                false
            }
            greeting = reply
        }
        return true
    }

    /** 照 [text] 说完就结束通话(到时长上限前的道别);对方这时说的话不再听。 */
    fun sayAndFinish(text: String, reason: String): Boolean {
        if (closed) return false
        synchronized(lock) {
            if (finishing) return true
            finishing = true
            if (detector.inSpeech) endUtterance(cancel = true)
            startReply(finishReason = reason) {
                if (text.isNotBlank()) {
                    brain.remember(text)
                    it(text)
                }
                true
            }
        }
        return true
    }

    fun prepareSpeech(text: String) {
        if (closed || text.isBlank()) return
        pieces(text, minClause).forEach(::prepare)
    }

    private fun prepare(piece: String): Deferred<PcmAudioOut>? {
        val old = prepared[piece]
        if (old != null && !(old.isCompleted && (old.isCancelled || old.getCompletionExceptionOrNull() != null))) return null
        return scope.async { speak(piece) }.also { prepared[piece] = it }
    }

    fun setMuted(muted: Boolean): Boolean {
        if (closed) return false
        synchronized(lock) {
            this.muted = muted
            if (muted && detector.inSpeech) endUtterance(cancel = true)
            if (muted) detector.reset()
        }
        return true
    }

    fun close() {
        if (closed) return
        closed = true
        synchronized(lock) {
            speech?.cancel()
            recorder?.cancel()
            speech = null
            recorder = null
        }
        scope.cancel()
        out.trySend(CallVoiceEvent.Closed)
        out.close()
    }

    // ---- 听 ----

    private fun startUtterance(preroll: ShortArray) {
        interrupt(byUser = true)
        lastActivity = clock()
        nudges = 0
        emit(CallVoiceEvent.UserSpeaking)
        val feed = FeedRecorder()
        val heard = CompletableDeferred<Heard>()
        val session = try {
            listen(feed)
        } catch (e: Exception) {
            heard.complete(Heard.Failed(null))
            null
        }
        recorder = feed
        speech = session
        feed.feed(preroll)
        unheard++
        turns.trySend(++turnSerial to heard)
        if (session != null) scope.launch {
            try {
                session.events.collect { event ->
                    when (event) {
                        is SpeechEvent.Partial -> if (speech === session) partial(event.stable + event.tail)
                        is SpeechEvent.Final -> heard.complete(Heard.Text(event.text.trim()))
                        is SpeechEvent.Failed -> heard.complete(Heard.Failed(event.why))
                        else -> Unit
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                heard.complete(Heard.Failed(null))
            }
            heard.complete(Heard.Text(""))
        }
    }

    /** 对方正在说的这一句到目前为止的字(前面攒着没回的也带上),给界面实时显示。 */
    private fun partial(text: String) {
        emit(CallVoiceEvent.UserPartial(listOf(held, text.trim()).filter { it.isNotBlank() }.joinToString(" ")))
    }

    private fun endUtterance(cancel: Boolean) {
        val session = speech
        speech = null
        recorder = null
        if (cancel) {
            detector.reset()
            session?.cancel()
            partial("")
        } else {
            session?.release()
            speechEndedAt = clock()
            lastActivity = speechEndedAt
            emit(CallVoiceEvent.UserSpeechEnded)
        }
    }

    // ---- 想 ----

    private suspend fun thinkLoop() {
        for ((serial, heard) in turns) {
            val result = heard.await()
            val current = synchronized(lock) { serial == turnSerial && !detector.inSpeech }
            val stop = try {
                think(result, current)
            } finally {
                synchronized(lock) { unheard-- }
            }
            if (stop) return
        }
    }

    /** 回一句听完的话;失败到没法继续时返回 true。 */
    private fun think(result: Heard, current: Boolean): Boolean {
        when (result) {
            is Heard.Failed -> {
                emit(CallVoiceEvent.UserTranscriptionEmpty)
                // 已经在道别:这一句没听成不影响收尾
                if (finishing || farewell) return false
                return speechFailed(speechKind(result.why), unheardInRow)
            }
            is Heard.Text -> {
                unheardInRow.set(0)
                // 只有标点的识别结果(「。」)不算一句话
                val own = result.text.takeIf { t -> t.any(Char::isLetterOrDigit) }.orEmpty()
                val text = listOf(held, own).filter { it.isNotBlank() }.joinToString(" ")
                when {
                    text.isBlank() -> emit(CallVoiceEvent.UserTranscriptionEmpty)
                    !current -> held = text
                    finishing -> partial("")
                    // 道别之后对方说的(「好的,再见」):记进转写,不再回
                    farewell -> { held = ""; emit(CallVoiceEvent.UserTranscript(text)) }
                    else -> {
                        held = ""
                        heardAt = clock()
                        emit(CallVoiceEvent.UserTranscript(text))
                        startReply(measure = true) { say -> brain.reply(text, say) }
                    }
                }
                return false
            }
        }
    }

    private fun modelKind(e: Throwable): String = when (e) {
        is ModelError.Auth -> "auth"
        is ModelError.RateLimited -> "rate_limited"
        is ModelError.PolicyRefused -> if ("quota" in e.code || "credits" in e.code) "quota" else "refused"
        else -> "provider"
    }

    private fun speechKind(why: SpeechFailure?): String = when (why) {
        is SpeechFailure.Provider -> modelKind(why.error)
        SpeechFailure.Network -> "network"
        else -> "failed"
    }

    /** 记一次失败;认证、额度这类重试也没用的,或连着失败 [maxFailures] 次,通话就此失败,返回 true。 */
    private fun speechFailed(kind: String, inRow: AtomicInteger): Boolean {
        if (!hopeless(kind) && inRow.incrementAndGet() < maxFailures) return false
        giveUp(CallMediaFailure(CallMsg.SPEECH_FAILED(kind)), canSpeak = kind != "tts")
        return true
    }

    /** 重试也没用的失败:没登录、额度用完。 */
    private fun hopeless(kind: String) = kind == "auth" || kind == "quota"

    /** 没法继续了:说得出话就先道别再报失败。道别期间又出错(包括这句也没说成)报的仍是原来那个原因。 */
    fun giveUp(failure: CallMediaFailure, canSpeak: Boolean = true) {
        val report = synchronized(lock) {
            val earlier = fault
            if (earlier != null || finishing || farewell || !canSpeak || faultBye.isBlank()) return@synchronized earlier ?: failure
            fault = failure
            sayAndFinish(faultBye, "fault")
            null
        }
        if (report != null) { emit(CallVoiceEvent.Failed(report)); return }
        scope.launch {
            delay(faultByeMs)
            emit(CallVoiceEvent.Failed(failure))
        }
    }

    // ---- 催一句 ----

    private suspend fun idleLoop() {
        while (true) {
            delay(500)
            val due = synchronized(lock) {
                val quiet = !finishing && !farewell && !muted && !detector.inSpeech && unheard == 0 && reply?.isActive != true && !isAudible()
                if (!quiet) { if (isAudible() || reply?.isActive == true) lastActivity = clock(); false }
                else clock() - maxOf(lastActivity, audibleUntil) >= idleNudgeMs
            }
            if (!due) continue
            if (nudges >= maxNudges) {
                sayAndFinish(silenceBye, "silence")
                return
            }
            nudges++
            lastActivity = clock()
            startReply {
                brain.remember(nudgeLine)
                it(nudgeLine)
                false
            }
        }
    }

    // ---- 说 ----

    private fun isAudible(): Boolean = audibleUntil > clock()

    /** 输入判断用:还在出声,或刚播完 [echoTailMs] 之内。 */
    private fun echoing(): Boolean = audibleUntil > 0L && audibleUntil + echoTailMs > clock()

    /**
     * 播放端回报还有 [ms] 毫秒的声音没真正播出去:[audibleUntil] 按送出的时长估,排队、管道和电话播放轨都会让真实播放晚于它,
     * 按回报往后推。被打断(或还没出过声)时 [audibleUntil] 为 0,这时的回报来自清空前,不采信。
     */
    fun playbackPending(ms: Long) {
        synchronized(lock) {
            val until = audibleUntil
            if (until > 0L && ms > 0L) audibleUntil = maxOf(until, clock() + ms)
        }
    }

    /** 停下正在说的这段;桥收到 [CallVoiceEvent.AssistantInterrupted] 清掉已排出去的声音。在 [lock] 里调。 */
    private fun interrupt(byUser: Boolean) {
        if (finishing || farewell) return
        val opening = greeting?.takeIf { it.isActive }
        if (opening != null && (!byUser || !isAudible())) {
            reply?.takeIf { it !== opening }?.cancel()
            reply = opening
            return
        }
        // 开场白这段已经结束、送出去的声音还没播完:新回复接在后面说
        if (!byUser && reply != null && reply === greeting && isAudible()) return
        greeting = null
        opening?.cancel()
        val job = reply ?: return
        reply = null
        job.cancel()
        if (isAudible()) emit(CallVoiceEvent.AssistantInterrupted)
        audibleUntil = 0
    }

    /** [block] 返回 true(或给了 [finishReason]):这段播完就结束通话。 */
    private fun startReply(
        finishReason: String? = null,
        measure: Boolean = false,
        block: suspend (suspend (String) -> Unit) -> Boolean,
    ) {
        synchronized(lock) {
            if (finishReason == null) interrupt(byUser = false)
            val previous = replyJobs.toList()
            val next = scope.launch {
                previous.forEach { it.join() }
                try {
                    val end = speakReply(measure, block)
                    if (measure) unansweredInRow.set(0)
                    if (end && finishReason == null && byeGraceMs > 0L) awaitGoodbye()
                    if (end || finishReason != null) {
                        synchronized(lock) {
                            finishing = true
                            if (detector.inSpeech) endUtterance(cancel = true)
                        }
                        while (isAudible()) delay(chunkMs.toLong())
                        // 管道和播放轨里还有一小段,多等一下再挂
                        delay(FINISH_TAIL_MS)
                        emit(fault?.let(CallVoiceEvent::Failed) ?: CallVoiceEvent.Finished(finishReason ?: "done"))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 模型出错:说不了这一句;重试也没用的,或连着几轮都没回出话,就道别收场
                    if (hopeless(modelKind(e)) || unansweredInRow.incrementAndGet() >= maxFailures) giveUp(CallMediaFailure(CallMsg.MODEL_FAILED()))
                }
            }
            replyJobs += next
            next.invokeOnCompletion { synchronized(lock) { replyJobs.remove(next) } }
            reply = next
        }
    }

    /**
     * 晃儿道别了:等这句播完,再给对方 [byeGraceMs] 回一句;对方开了口就等他说完、识别完(最多 [byeListenMs])。
     * 对方道别时插话不打断晃儿(见 [interrupt])。
     */
    private suspend fun awaitGoodbye() {
        farewell = true
        while (isAudible()) delay(chunkMs.toLong())
        fun talking() = synchronized(lock) { detector.inSpeech || unheard > 0 }
        val startBy = clock() + echoTailMs + byeGraceMs
        while (clock() < startBy && !talking()) delay(chunkMs.toLong())
        val endBy = clock() + byeListenMs
        while (clock() < endBy && talking()) delay(chunkMs.toLong())
    }

    private suspend fun speakReply(measure: Boolean, block: suspend (suspend (String) -> Unit) -> Boolean): Boolean = coroutineScope {
        val pieces = Channel<String>(Channel.UNLIMITED)
        val splitter = SentenceSplitter(minClause)
        val player = launch { play(pieces, measure) }
        val mine = mutableListOf<Pair<String, Deferred<PcmAudioOut>>>()
        var first = true
        suspend fun enqueue(piece: String) {
            // 第一句留给播放协程直接合成,后面的句子一到就在后台先合成,轮到时已经好了
            if (!prepared.containsKey(piece)) {
                if (first) first = false else prepare(piece)?.let { mine += piece to it }
            }
            pieces.send(piece)
        }
        try {
            val end = try {
                block { delta -> splitter.push(delta).forEach { enqueue(it) } }
                    .also { splitter.flush()?.let { enqueue(it) } }
            } finally {
                pieces.close()
            }
            player.join()
            end
        } finally {
            mine.forEach { (piece, d) -> if (prepared.remove(piece, d)) d.cancel() }
        }
    }

    private suspend fun play(pieces: Channel<String>, measure: Boolean) {
        var started = false
        var announced: String? = null
        var spoke = false
        var spokePiece: String? = null
        suspend fun send(pcm: ByteArray, piece: String) {
            if (pcm.isEmpty()) return
            if (!started) {
                started = true
                if (measure && speechEndedAt > 0L) {
                    val now = clock()
                    emit(CallVoiceEvent.TurnLatency(now - speechEndedAt, (heardAt - speechEndedAt).coerceAtLeast(0)))
                }
                emit(CallVoiceEvent.AssistantAudioStarted)
            }
            // 边合成边播时一句分几块来,文字只报一次
            if (announced !== piece) { announced = piece; emit(CallVoiceEvent.AssistantTranscript(piece)) }
            val chunk = OUTPUT_RATE * 2 * chunkMs / 1000
            var at = 0
            while (at < pcm.size) {
                while (audibleUntil - clock() > aheadMs) delay(chunkMs.toLong())
                val end = minOf(pcm.size, at + chunk)
                val bytes = pcm.copyOfRange(at, end)
                at = end
                val now = clock()
                // 这段话已经出过声、送出去的却播完了:合成没跟上,对方会听到一段空白
                if (spoke && now - audibleUntil >= GAP_REPORT_MS) emit(CallVoiceEvent.SpeechGap(now - audibleUntil, withinSentence = spokePiece === piece))
                spoke = true
                spokePiece = piece
                audibleUntil = maxOf(audibleUntil, now) + bytes.size * 1000L / (OUTPUT_RATE * 2)
                lastActivity = now
                emit(CallVoiceEvent.Audio(bytes))
            }
        }
        for (piece in pieces) {
            try {
                val ready = preparedSpeech(piece)
                val stream = speakStream
                when {
                    ready != null -> send(toOutput(ready), piece)
                    stream != null -> stream(piece) { audio -> send(toOutput(audio), piece) }
                    else -> send(toOutput(speak(piece)), piece)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (speechFailed("tts", unspokenInRow)) return
                continue
            }
            unspokenInRow.set(0)
        }
        if (started) emit(CallVoiceEvent.AssistantAudioEnded)
    }

    /** 取走先合成好的这句;没有、被取消或合成失败为 null。 */
    private suspend fun preparedSpeech(piece: String): PcmAudioOut? {
        val d = prepared[piece] ?: return null
        return try {
            d.await().also { prepared.remove(piece, d) }
        } catch (e: CancellationException) {
            if (!d.isCancelled) throw e
            prepared.remove(piece, d)
            null
        } catch (_: Exception) {
            prepared.remove(piece, d)
            null
        }
    }

    private fun toOutput(audio: PcmAudioOut): ByteArray {
        if (audio.sampleRate == OUTPUT_RATE) return audio.pcm
        val samples = Pcm16.toSamples(audio.pcm)
        return Pcm16.toBytes(Pcm16.resample(samples, audio.sampleRate, OUTPUT_RATE))
    }

    private fun emit(event: CallVoiceEvent) {
        if (!closed) out.trySend(event)
    }

    companion object {
        const val INPUT_RATE = CallAudioFormat.INPUT_RATE
        const val OUTPUT_RATE = CallAudioFormat.OUTPUT_RATE
        private const val FRAME = INPUT_RATE / 50
        private const val FINISH_TAIL_MS = 600L
        /** 一段话中间的空白超过这么久才报(更短的听不出来)。 */
        private const val GAP_REPORT_MS = 60L

        /** 电话下行比手机麦克风小得多(对方说话常在 0.004–0.02),开口门槛放低;线路底噪高时自适应底噪照旧抬高门槛。 */
        val PHONE_LEVELS = UtteranceDetector.Levels(start = 0.0008f, keep = 0.00056f, relativeKeep = 0.05f, minFloor = 0.00002f)
        /** 电话断句:对方说完这么久就算一句。 */
        const val PHONE_SILENCE_MS = 700
        const val PHONE_ECHO_TAIL_MS = 600L
        const val PHONE_STRICT_TAIL_MS = 1_500L

        /** 一段话按朗读切成的句子;先合成好的缓存按它存取。[minClause] 要和会话用的一样,存的和取的才对得上。 */
        internal fun pieces(text: String, minClause: Int = 8): List<String> {
            val splitter = SentenceSplitter(minClause)
            return splitter.push(text) + listOfNotNull(splitter.flush())
        }

        /** 英语通话的分句长度:一句话里的逗号基本不切。 */
        const val ENGLISH_MIN_CLAUSE = 60
        /** 电话里道别后等对方回话的时间。 */
        const val PHONE_BYE_GRACE_MS = 2_500L
    }
}
