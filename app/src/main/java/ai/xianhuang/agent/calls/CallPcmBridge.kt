package ai.xianhuang.agent.calls

import ai.xianhuang.agent.voice.cascade.CascadeVoiceSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong

private const val PLAYBACK_PROGRESS_MS = 100L

/**
 * 电话音频和语音会话之间的桥:[capture] 是助手给的下行管道(16 kHz),[playback] 是上行管道(24 kHz),都是 PCM16 单声道。
 * 下行按帧喂给会话;会话要播的声音排队写进上行;对方插话时清掉已经排出去的([interruptPlayback])。
 * 只有开了录音的 [CallRecorder] 会把声音写到存储上。
 */
internal class CallPcmBridge(
    private val capture: InputStream,
    private val playback: OutputStream,
    private val interruptPlayback: suspend () -> Boolean,
) {
    /**
     * 一直跑到会话说该挂了(返回原因:done / silence / limit)。出错抛 [CallMediaFailure];通话断了、被取消时照常取消。
     * [playedFramesInEpoch]:上行播放轨在第 epoch 段(每次成对清空 +2)里真正播出去的帧数,段号对不上或播放头不新鲜为 null;
     * 用来告诉会话还有多少声音没播完(判断对方是不是在插话、道别播完没有)。
     */
    suspend fun run(
        session: CascadeVoiceSession,
        greeting: String,
        onEvent: (CallVoiceEvent) -> Unit,
        onInput: (ByteArray) -> Unit = {},
        playedFramesInEpoch: (suspend (epoch: Long) -> Long?)? = null,
        recorder: CallRecorder? = null,
    ): String = coroutineScope {
        val playbackQueue = CallPlaybackQueue()
        val writerLock = Mutex()
        val finished = CompletableDeferred<String>()
        val outputSent = AtomicLong()
        val outputEpoch = AtomicLong()
        var playedSinceFlush = false
        // 写上行单独一个协程:管道满了也不挡着收会话的事件
        val output = launch(Dispatchers.IO) {
            val pcm = ByteArray(CallPlaybackQueue.WRITE_BYTES)
            while (true) {
                val block = playbackQueue.take(pcm) ?: break
                try {
                    writerLock.withLock {
                        if (playbackQueue.isCurrent(block)) {
                            val at = if (recorder != null) android.os.SystemClock.elapsedRealtimeNanos() else 0L
                            callPipeIo { playback.write(pcm, 0, block.byteCount) }
                            recorder?.assistant(pcm, block.byteCount, at)
                        }
                    }
                } finally {
                    playbackQueue.release(block)
                }
            }
        }
        try {
            if (!session.setMuted(false) || (greeting.isNotBlank() && !session.sendGreeting(greeting))) {
                throw CallMediaFailure(CallMsg.GREETING_REJECTED())
            }
            val input = launch(Dispatchers.IO) {
                val inputPacer = CallInputPacer()
                val frame = ByteArray(CallAudioFormat.INPUT_CHUNK_BYTES)
                var position = 0
                while (true) {
                    val count = callPipeIo { capture.read(frame, position, frame.size - position) }
                    if (count < 0) throw CallMediaFailure(CallMsg.CARRIER_INPUT_DISCONNECTED())
                    if (count == 0) continue
                    position += count
                    if (position == frame.size) {
                        if (!inputPacer.send { session.sendPcm16(frame) }) throw CallMediaFailure(CallMsg.VOICE_INPUT_INTERRUPTED())
                        onInput(frame)
                        recorder?.caller(frame)
                        position = 0
                    }
                }
            }
            // 送出的声音还没播完时,每 100ms 把还剩多少没播告诉会话;播完一次就停,有新声音再接着报
            val progress = playedFramesInEpoch?.let { played ->
                launch {
                    var drained = 0L
                    while (true) {
                        delay(PLAYBACK_PROGRESS_MS)
                        val epoch = outputEpoch.get()
                        val sent = outputSent.get()
                        if (sent == 0L || sent == drained) continue
                        val frames = played(epoch) ?: continue
                        if (epoch != outputEpoch.get()) continue
                        val pending = (sent / 2L - frames).coerceAtLeast(0L)
                        session.playbackPending(pending * 1000L / CallAudioFormat.OUTPUT_RATE)
                        if (pending == 0L) drained = sent
                    }
                }
            }
            val eventReader = launch {
                try {
                    session.events.collect { event ->
                        when (event) {
                            is CallVoiceEvent.Audio -> {
                                playbackQueue.offer(event.pcm) ?: throw CallMediaFailure(CallMsg.PLAYBACK_BACKLOG())
                                playedSinceFlush = true
                                outputSent.addAndGet(event.pcm.size.toLong())
                            }
                            CallVoiceEvent.AssistantInterrupted -> {
                                if (playedSinceFlush) {
                                    playbackQueue.invalidate()
                                    // 先放开可能卡在满管道上的写协程,再在写锁里清一次,把抢在第一次清空前写进去的那块也清掉
                                    val cleared = interruptPlayback() && withTimeoutOrNull(750) {
                                        writerLock.withLock { interruptPlayback() }
                                    } == true
                                    if (!cleared) throw CallMediaFailure(CallMsg.AUDIO_STOP_FAILED())
                                    playedSinceFlush = false
                                    outputSent.set(0L)
                                    outputEpoch.addAndGet(2L)
                                }
                                onEvent(event)
                            }
                            is CallVoiceEvent.Finished -> finished.complete(event.reason)
                            is CallVoiceEvent.Failed -> throw event.error
                            CallVoiceEvent.Closed -> throw CallMediaFailure(CallMsg.SESSION_ENDED())
                            else -> onEvent(event)
                        }
                    }
                    throw CallMediaFailure(CallMsg.SESSION_ENDED())
                } finally {
                    input.cancel()
                }
            }
            try {
                val reason = finished.await()
                eventReader.cancelAndJoin()
                reason
            } finally {
                progress?.cancel()
                eventReader.cancel()
            }
        } finally {
            // 关掉两个描述符,卡在读写上的子协程才放得开
            playbackQueue.close()
            output.cancel()
            runCatching { capture.close() }
            runCatching { playback.close() }
        }
    }
}

/** Bounded by time at 24 kHz PCM16 mono, independent of cloud packet boundaries. */
internal class CallPlaybackQueue(capacityBytes: Int = MAX_PENDING_BYTES) {
    data class Block(val generation: Int, val byteCount: Int)

    private val lock = Any()
    private val pcm = ByteArray(capacityBytes)
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private var head = 0
    private var pending = 0
    private var writing = 0
    @Volatile private var generation = 0
    private var closed = false

    init { require(capacityBytes > 0 && capacityBytes % 2 == 0) }

    /** Returns occupied bytes, including the in-flight block; null means the packet did not fit. */
    fun offer(bytes: ByteArray): Int? = synchronized(lock) {
        if (closed || bytes.size % 2 != 0 || bytes.size > pcm.size - pending - writing) return null
        if (bytes.isEmpty()) return pending + writing
        val tail = (head + pending) % pcm.size
        val first = minOf(pcm.size - tail, bytes.size)
        bytes.copyInto(pcm, tail, 0, first)
        if (first < bytes.size) bytes.copyInto(pcm, 0, first)
        pending += bytes.size
        signal.trySend(Unit)
        pending + writing
    }

    /** One writer, at most one 20 ms block outside the ring. */
    suspend fun take(into: ByteArray): Block? {
        require(into.isNotEmpty() && into.size % 2 == 0)
        while (true) {
            synchronized(lock) {
                if (closed) return null
                check(writing == 0)
                if (pending > 0) {
                    val count = minOf(pending, into.size, WRITE_BYTES)
                    val first = minOf(pcm.size - head, count)
                    pcm.copyInto(into, 0, head, head + first)
                    if (first < count) pcm.copyInto(into, first, 0, count - first)
                    head = (head + count) % pcm.size
                    pending -= count
                    writing = count
                    return Block(generation, count)
                }
            }
            if (signal.receiveCatching().isClosed) return null
        }
    }

    fun isCurrent(block: Block): Boolean = generation == block.generation

    fun release(block: Block) = synchronized(lock) {
        if (isCurrent(block)) writing = 0
    }

    fun invalidate() = synchronized(lock) {
        generation++
        head = 0
        pending = 0
        writing = 0
    }

    fun close() = synchronized(lock) {
        closed = true
        invalidate()
        signal.close()
        Unit
    }

    companion object {
        private const val BYTES_PER_SECOND = CallAudioFormat.OUTPUT_RATE * 2
        const val WRITE_BYTES = BYTES_PER_SECOND / 50
        // 云端按 24kHz 实时生成，播放必须跟上。个别手机的电话 AudioTrack 会反复死/重建、
        // 播放线程欠载，消费阶段性落后于生成；8 秒太小，会把这可恢复的设备抖动升级成「积压超限」。
        // 放宽到 20 秒吸收累计缺口，同时保留硬上限：真卡死仍会交还系统，不会让音频无限延迟。
        const val MAX_PENDING_BYTES = BYTES_PER_SECOND * 20
    }
}

/**
 * 双向音频算建好了:收到了对方的声音,并且开场白已经送出去声音,或者已经听出对方说的话。
 * 对方一接起来就说话时开场白会晚出声,等一轮「听、想、说」常超过门狗的 7 秒;听得出对方的话就说明电话是通的。
 */
internal fun callAudioHasStarted(greeting: String, downBytes: Long, upBytes: Long, heardOther: Boolean = false): Boolean =
    downBytes > 0 && (greeting.isBlank() || upBytes > 0 || heardOther)

/** Closing a cancelled worker's pipe is expected; its IOException must not replace the cancellation. */
internal suspend inline fun <T> callPipeIo(action: () -> T): T {
    val context = currentCoroutineContext()
    context.ensureActive()
    val value = try {
        action()
    } catch (closed: IOException) {
        // Still surface real I/O faults while the call is active.
        context.ensureActive()
        throw closed
    }
    // A concurrently closed stream may report EOF instead of throwing.
    context.ensureActive()
    return value
}

