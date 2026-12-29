package ai.xianhuang.agent.calls

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.core.cap.calls.PhoneCallTask
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.ModelRole
import ai.xianhuang.agent.core.model.ModelSession
import ai.xianhuang.agent.core.model.ToolSpec
import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong

/**
 * 只进 debug 包:不经电话把一通 AI 电话的「听 → 想 → 说」整条链路跑一遍(电话卡用不了、或只想验声音和对话逻辑时用)。
 *
 * 用的都是真东西:后端流式识别、任务用的主模型、后端合成(退回系统朗读)、[CallPcmBridge] 和
 * [ai.xianhuang.agent.voice.cascade.CascadeVoiceSession];只有电话线是假的——两根管道,一头按实时速度喂「对方」的录音,
 * 另一头按实时速度收晃儿的声音。对方的每段回答在晃儿说完、静了 gapMs 之后放出来(和真机验收用的 `CallAudioLab` 一个规矩)。
 *
 * 用法:把 task.json 和回答 WAV(16 位单声道)放进 `Android/data/<包名>/files/callsim/<名字>/`,然后
 * `adb shell am start -n <包名>/ai.xianhuang.agent.calls.CallSimActivity --es name <名字>`。
 * task.json:goal、questions、context、opening、language、answers(WAV 文件名数组);
 * 可选 gapMs(默认 1800)、tts(backend 默认 / system 只用系统朗读)、dropAtMs(开始后多久掐断一次后端合成的连接)、
 * bargeAt(第几段回答改成在晃儿说话中途插进去,从 0 数,默认不插)、failAt(对方第几句起模型一直出错,从 0 数,听道别再挂用)。
 * 结果写回同一个目录:result.json(转写、时延、声音来源、线上量到的空白 lineBreaksMs、整理结果)、ai.pcm(24 kHz)、callee.pcm(16 kHz)、log.txt。
 */
class CallSimActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var view: TextView
    private lateinit var dir: File
    private val t0 = System.currentTimeMillis()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = TextView(this).apply { textSize = 12f; setPadding(24, 96, 24, 24) }
        setContentView(ScrollView(this).apply { addView(view) })
        val name = intent.getStringExtra("name").orEmpty().filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        dir = File(getExternalFilesDir(null), "callsim/$name")
        if (name.isEmpty() || !File(dir, "task.json").isFile) { note("no task.json in $dir"); return }
        File(dir, "log.txt").delete()
        scope.launch {
            val result = runCatching { simulate() }.getOrElse { e -> buildJsonObject { put("ok", false); put("error", e.toString().take(300)) } }
            File(dir, "result.json").writeText(result.toString())
            note("done ok=${result["ok"]}")
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun note(line: String) {
        val text = "%7.2f %s".format((System.currentTimeMillis() - t0) / 1000.0, line)
        Log.i("HgrCallSim", text)
        runCatching { File(dir, "log.txt").appendText(text + "\n") }
        runOnUiThread { view.append(text + "\n") }
    }

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.list(k: String) = (this[k] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    private suspend fun simulate(): JsonObject {
        val app = application as HuangerApp
        val spec = Json.parseToJsonElement(File(dir, "task.json").readText()).jsonObject
        val questions = spec.list("questions")
        val task = PhoneCallTask(
            goal = spec.s("goal"), questions = questions, context = spec.s("context"), opening = spec.s("opening"),
            language = spec.s("language").ifBlank { PhoneCallTask.inferLanguage(spec.s("goal"), questions) },
        )
        val gapMs = spec.s("gapMs").toLongOrNull() ?: 1_800L
        val dropAtMs = spec.s("dropAtMs").toLongOrNull()
        val bargeAt = spec.s("bargeAt").toIntOrNull()
        val answers = spec.list("answers").map { to16k(File(dir, it)) }
        val model = app.providers.modelFor(ModelRole.Main, ModelSession.fresh()) ?: return fail("no_model")
        val speaker = app.calls.speakerFor(task, backend = spec.s("tts") != "system")
        if (!speaker.open()) return fail("no_voice")
        note("voice ready lang=${task.language} backend=${speaker.backendVoice.ifBlank { "-" }} problem=${speaker.problem.ifBlank { "-" }}")
        val failAt = spec.s("failAt").toIntOrNull()
        val session = app.calls.voiceSession(task, if (failAt == null) model else FailingModel(model, failAt), speaker)
        val greeting = app.calls.greeting(task)
        session.prepareSpeech(greeting)
        // 真机上开场白趁响铃合成;这里也留几秒
        delay(3_000)

        // 假电话线:下行 16 kHz(对方 → 晃儿),上行 24 kHz(晃儿 → 对方);上行管道留半秒,写满了会像真管道一样挡住
        val down = SimPipe(IN_RATE * 2)
        val up = SimPipe(OUT_RATE)
        val downSink = down.sink
        val flushed = AtomicLong()
        val bridge = CallPcmBridge(down.source, up.sink) {
            // 对方插话:清掉已经排进上行、还没播的声音
            flushed.addAndGet(up.clear().toLong())
            true
        }
        val aiOut = File(dir, "ai.pcm").outputStream().buffered()
        val calleeOut = File(dir, "callee.pcm").outputStream().buffered()
        val transcript = mutableListOf<CallLine>()
        val latencies = mutableListOf<Long>()
        val gaps = mutableListOf<Long>()
        val turns = mutableListOf<JsonObject>()
        var newAiLine = true
        var interrupted = 0
        val start = System.currentTimeMillis()
        fun at() = System.currentTimeMillis() - start

        // 晃儿的声音:按实时速度从上行取,没有就是静音;记下最近一次有声音的时刻和这一轮第一声的时刻
        val ai = AiLine()
        val line: Job = scope.launch(Dispatchers.IO) {
            val frame = ByteArray(OUT_RATE * 2 / 50)
            val silence = ByteArray(frame.size)
            var next = System.nanoTime()
            var silent = 100_000
            while (true) {
                if (up.take(frame)) {
                    aiOut.write(frame)
                    ai.lastAudio = at()
                    ai.spokeSinceAnswer = true
                    // 声音断了一小会儿又接上:一段话中间的空白(合成没跟上,或两句之间等下一句)
                    if (silent in 40..1_500) synchronized(ai.breaks) { ai.breaks += silent }
                    silent = 0
                    if (ai.firstAfterAnswer < 0) ai.firstAfterAnswer = ai.lastAudio
                } else {
                    aiOut.write(silence)
                    silent += 20
                }
                next += 20_000_000L
                val wait = (next - System.nanoTime()) / 1_000_000L
                if (wait > 0) delay(wait)
            }
        }
        // 对方的声音:按实时速度喂下行;晃儿说完静了 gapMs 就放下一段回答
        val callee: Job = scope.launch(Dispatchers.IO) {
            val frame = ByteArray(IN_RATE * 2 / 50)
            var index = 0
            var playing: ByteArray? = null
            var offset = 0
            var answeredAt = -1L
            var next = System.nanoTime()
            while (true) {
                val now = at()
                if (playing == null && index < answers.size && ai.spokeSinceAnswer) {
                    val barge = bargeAt == index && now - ai.lastAudio < 60 && ai.firstAfterAnswer >= 0 && now - ai.firstAfterAnswer > 1_500
                    if (barge || now - ai.lastAudio >= gapMs) {
                        playing = answers[index]; offset = 0
                        note("callee answer #$index starts${if (barge) " (barge-in)" else ""}")
                    }
                }
                val p = playing
                if (p != null) {
                    val n = minOf(frame.size, p.size - offset)
                    System.arraycopy(p, offset, frame, 0, n)
                    if (n < frame.size) frame.fill(0, n, frame.size)
                    offset += n
                    if (offset >= p.size) {
                        playing = null; index++
                        answeredAt = at(); ai.spokeSinceAnswer = false; ai.firstAfterAnswer = -1L
                        val mine = answeredAt
                        // 这一轮的真实等待:对方说完到晃儿的第一声(从假电话线上量,含断句等待)
                        scope.launch {
                            withTimeoutOrNull(15_000) { while (ai.firstAfterAnswer < 0) delay(20) }
                            val first = ai.firstAfterAnswer
                            if (first >= 0) synchronized(turns) { turns += buildJsonObject { put("answer", index - 1); put("endAtMs", mine); put("replyAfterMs", first - mine) } }
                        }
                    }
                } else frame.fill(0)
                downSink.write(frame)
                calleeOut.write(frame)
                next += 20_000_000L
                val wait = (next - System.nanoTime()) / 1_000_000L
                if (wait > 0) delay(wait)
            }
        }
        val dropper = dropAtMs?.let { ms -> scope.launch { delay(ms); note("dropping backend tts connection"); speaker.dropBackendConnection() } }

        val end = try {
            withTimeoutOrNull(MAX_MS) {
                runCatching {
                    bridge.run(session, greeting, onEvent = { event ->
                        when (event) {
                            is CallVoiceEvent.UserTranscript -> {
                                synchronized(transcript) { transcript += CallLine(CallLine.OTHER, event.text, at()) }
                                newAiLine = true
                                note("other: ${event.text}")
                            }
                            CallVoiceEvent.AssistantAudioStarted -> newAiLine = true
                            is CallVoiceEvent.AssistantTranscript -> synchronized(transcript) {
                                val last = transcript.lastOrNull()
                                if (!newAiLine && last?.role == CallLine.AI) transcript[transcript.lastIndex] = last.copy(text = last.text + " " + event.text)
                                else transcript += CallLine(CallLine.AI, event.text, at())
                                newAiLine = false
                                note("ai: ${event.text}")
                            }
                            is CallVoiceEvent.TurnLatency -> { synchronized(latencies) { latencies += event.ms }; note("latency ms=${event.ms} asr=${event.heardMs}") }
                            is CallVoiceEvent.SpeechGap -> { synchronized(gaps) { gaps += event.ms }; note("speech_gap ms=${event.ms} within=${event.withinSentence}") }
                            CallVoiceEvent.AssistantInterrupted -> { interrupted++; note("interrupted") }
                            else -> Unit
                        }
                    })
                }.getOrElse { e -> "error: ${e.toString().take(200)}" }
            } ?: "timeout"
        } finally {
            dropper?.cancel()
            // 道别后的尾巴也录进去
            delay(800)
            line.cancel(); callee.cancel()
            runCatching { session.close() }
            speaker.close()
            runCatching { aiOut.close() }; runCatching { calleeOut.close() }
        }
        note("end=$end voice engine=${speaker.engine} backend=${speaker.backendSentences} system=${speaker.systemSentences} cut=${speaker.cutSentences} gaps=${gaps.size}")
        val lines = synchronized(transcript) { transcript.toList() }
        val made = if (lines.any { it.role == CallLine.OTHER }) CallSummaries.make(model, task, lines) else null
        return buildJsonObject {
            put("ok", end == "done" || end == "silence" || end == "limit")
            put("end", end)
            put("language", task.language)
            put("durationMs", at())
            put("voice", speaker.engine)
            put("voiceModel", speaker.backendVoice)
            put("voiceBackendSentences", speaker.backendSentences)
            put("voiceSystemSentences", speaker.systemSentences)
            put("voiceCutSentences", speaker.cutSentences)
            put("voiceProblem", speaker.problem)
            put("interrupted", interrupted)
            put("flushedBytes", flushed.get())
            put("lineBreaksMs", buildJsonArray { synchronized(ai.breaks) { ai.breaks.toList() }.forEach { add(it) } })
            put("latencyMs", buildJsonArray { latencies.forEach { add(it) } })
            put("speechGapsMs", buildJsonArray { gaps.forEach { add(it) } })
            put("turns", buildJsonArray { synchronized(turns) { turns.sortedBy { it.s("answer").toInt() } }.forEach { add(it) } })
            put("transcript", buildJsonArray { lines.forEach { l -> add(buildJsonObject { put("role", l.role); put("atMs", l.at); put("text", l.text) }) } })
            put("summaryResult", made?.result.orEmpty())
            if (made != null) put("summary", Json.encodeToJsonElement(CallSummary.serializer(), made.summary))
        }
    }

    /**
     * 假电话线的一根管道:写满了挡住写的一方,读的一方没数据时等着。不用 java.io 的 Piped 流——它写满后每秒才醒一次,
     * 声音会断断续续。
     */
    private class SimPipe(capacity: Int) {
        private val buffer = ByteArray(capacity)
        private var head = 0
        private var size = 0
        private val lock = Object()

        val sink: OutputStream = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) = synchronized(lock) {
                var at = off
                while (at < off + len) {
                    while (size == buffer.size) lock.wait()
                    val tail = (head + size) % buffer.size
                    val n = minOf(off + len - at, buffer.size - size, buffer.size - tail)
                    System.arraycopy(b, at, buffer, tail, n)
                    size += n; at += n
                    lock.notifyAll()
                }
            }
        }
        val source: InputStream = object : InputStream() {
            override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff }
            override fun read(b: ByteArray, off: Int, len: Int): Int = synchronized(lock) {
                while (size == 0) lock.wait()
                pull(b, off, len)
            }
        }

        private fun pull(b: ByteArray, off: Int, len: Int): Int {
            val n = minOf(len, size, buffer.size - head)
            System.arraycopy(buffer, head, b, off, n)
            head = (head + n) % buffer.size; size -= n
            lock.notifyAll()
            return n
        }

        /** 有一整帧就取走并返回 true;不够一帧不取。 */
        fun take(frame: ByteArray): Boolean = synchronized(lock) {
            if (size < frame.size) return false
            var n = 0
            while (n < frame.size) n += pull(frame, n, frame.size - n)
            true
        }

        /** 丢掉里面所有还没读的;返回丢了多少字节。 */
        fun clear(): Int = synchronized(lock) { val n = size; head = 0; size = 0; lock.notifyAll(); n }
    }

    /** 假电话线上晃儿这一侧的状态(两个协程都看)。 */
    private class AiLine {
        @Volatile var lastAudio = 0L
        @Volatile var spokeSinceAnswer = false
        @Volatile var firstAfterAnswer = -1L
        /** 晃儿的声音中途断开又接上的每一段空白(毫秒,40–1500)。 */
        val breaks = mutableListOf<Int>()
    }

    /** 前 [after] 次照常答,之后每次都像断网一样出错。 */
    private class FailingModel(private val real: ChatModel, private val after: Int) : ChatModel by real {
        private var calls = 0
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
            if (calls++ < after) real.complete(system, messages, tools) else throw ModelError.Network(detail = "simulated")
    }

    private fun fail(error: String) = buildJsonObject { put("ok", false); put("error", error) }

    /** 读一个 16 位单声道 WAV,转成 16 kHz 的 PCM(线性插值;对方的声音在真电话里也是窄带的)。 */
    private fun to16k(file: File): ByteArray {
        val bytes = file.readBytes()
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var rate = 16_000
        var pos = 12
        var data = ByteArray(0)
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val size = b.getInt(pos + 4)
            if (id == "fmt ") rate = b.getInt(pos + 12)
            if (id == "data") { data = bytes.copyOfRange(pos + 8, minOf(bytes.size, pos + 8 + size)); break }
            pos += 8 + size + (size and 1)
        }
        val src = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val n = src.remaining()
        if (rate == IN_RATE || n == 0) return data
        val outN = (n.toLong() * IN_RATE / rate).toInt()
        val out = ByteBuffer.allocate(outN * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until outN) {
            val x = i.toDouble() * rate / IN_RATE
            val k = x.toInt().coerceAtMost(n - 1)
            val frac = x - k
            val a = src.get(k).toInt()
            val c = src.get(minOf(k + 1, n - 1)).toInt()
            out.putShort((a + (c - a) * frac).toInt().toShort())
        }
        return out.array()
    }

    private companion object {
        const val IN_RATE = CallAudioFormat.INPUT_RATE
        const val OUT_RATE = CallAudioFormat.OUTPUT_RATE
        const val MAX_MS = 8 * 60_000L
    }
}
