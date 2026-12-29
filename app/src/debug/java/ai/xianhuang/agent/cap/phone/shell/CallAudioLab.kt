package ai.xianhuang.agent.cap.phone.shell

import android.content.Context
import android.media.AudioManager
import android.os.Binder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import androidx.annotation.Keep
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.math.sqrt
import kotlin.system.exitProcess

/**
 * 只进 debug 包的真机验收工具:在被叫手机上扮演「接电话的人」。通话接通后以 shell 身份打开通话音频,
 * 把下行(对方的声音)录成 16k 单声道 PCM,并按「对方说完一段、静下来」的节奏依次把预先合成的回答(24k 单声道 WAV)注入上行。
 * 不拨号、不接听、不挂断,只碰这一通已经接通的电话的音频;结束时把麦克风静音还原成进来时的样子。
 *
 * adb shell 里跑:
 * CLASSPATH=<dev 包 base.apk> app_process /system/bin ai.xianhuang.agent.cap.phone.shell.CallAudioLab \
 *   [--mode 0|1|2] [--hello hello.wav] [--answers a1.wav,a2.wav] [--record down.pcm] [--seconds 240] [--gap-ms 1400]
 * 每个事件打一行「毫秒 事件」到标准输出(heard_start/heard_end/play_start/play_end),验收时据此算对方的应答时延。
 */
@Keep
object CallAudioLab {
    private const val RATE_IN = 16000
    private const val FRAME_BYTES = RATE_IN / 50 * 2 // 20ms
    private const val SPEECH_RMS = 0.012
    private const val SPEECH_MIN_MS = 400L

    private val t0 = SystemClock.elapsedRealtime()
    private fun log(event: String) {
        println("${SystemClock.elapsedRealtime() - t0} $event")
        System.out.flush()
    }

    @JvmStatic
    @Suppress("DEPRECATION")
    fun main(args: Array<String>) {
        if (Process.myUid() != ShellContext.SHELL_UID) {
            System.err.println("Run as Android shell UID 2000.")
            exitProcess(2)
        }
        val opt = HashMap<String, String>()
        var i = 0
        while (i + 1 < args.size) { opt[args[i].removePrefix("--")] = args[i + 1]; i += 2 }
        val mode = opt["mode"]?.toInt() ?: ShellCallAudio.AUTO
        val seconds = opt["seconds"]?.toLong() ?: 240L
        val gapMs = opt["gap-ms"]?.toLong() ?: 1400L
        val answers = opt["answers"]?.split(',')?.filter { it.isNotBlank() }?.map { readWavPcm(File(it)) } ?: emptyList()
        val hello = opt["hello"]?.let { readWavPcm(File(it)) }
        val record = opt["record"]?.let { FileOutputStream(it) }

        Looper.prepareMainLooper()
        val context = ShellContext.create()
        val manager = AudioManager::class.java.getConstructor(Context::class.java).newInstance(context)
        val waitUntil = SystemClock.elapsedRealtime() + 60_000
        while (manager.mode != AudioManager.MODE_IN_CALL && SystemClock.elapsedRealtime() < waitUntil) Thread.sleep(100)
        if (manager.mode != AudioManager.MODE_IN_CALL) { log("no_call"); exitProcess(3) }
        log("in_call")
        val wasMuted = manager.isMicrophoneMute
        // 通话音频要求手机麦克风静着(真实通话里由 Telecom 静音);这里没有 InCallService,验收工具自己静、结束时还原
        manager.isMicrophoneMute = true
        var code = 0
        val audio = ShellCallAudio(context)
        val owner = Binder()
        try {
            var opened = audio.open(mode, owner)
            var tries = 0
            while (!opened.getBoolean("ready") && opened.getString("errorCode") == "cellular_audio_not_ready" && tries++ < 20) {
                Thread.sleep(200); opened = audio.open(mode, owner)
            }
            if (!opened.getBoolean("ready")) {
                log("open_failed ${opened.getString("reason")}")
                code = 4
                return
            }
            log("opened mode=${opened.getInt("mode")}")
            val down = ParcelFileDescriptor.AutoCloseInputStream(opened.getParcelable<ParcelFileDescriptor>("downlink"))
            val up = ParcelFileDescriptor.AutoCloseOutputStream(opened.getParcelable<ParcelFileDescriptor>("uplink"))
            val endAt = SystemClock.elapsedRealtime() + seconds * 1000

            val deafUntil = java.util.concurrent.atomic.AtomicLong(0L)
            val queue = java.util.concurrent.LinkedBlockingQueue<Pair<String, ByteArray>>()
            val player = Thread {
                try {
                    while (true) {
                        val (name, pcm) = queue.take()
                        log("play_start $name")
                        val durMs = pcm.size / 2 * 1000L / 24000
                        val started = SystemClock.elapsedRealtime()
                        deafUntil.set(started + durMs + 600)
                        var off = 0
                        while (off < pcm.size) {
                            val n = minOf(960, pcm.size - off) // 20ms @24k
                            up.write(pcm, off, n); off += n
                            // 按实时节奏写,不让管道里堆太多
                            val ahead = off / 2 * 1000L / 24000 - (SystemClock.elapsedRealtime() - started)
                            if (ahead > 200) Thread.sleep(ahead - 200)
                        }
                        up.flush()
                        val left = durMs - (SystemClock.elapsedRealtime() - started)
                        if (left > 0) Thread.sleep(left)
                        log("play_end $name")
                    }
                } catch (_: InterruptedException) {
                } catch (e: Exception) { log("play_error ${e.message}") }
            }.apply { isDaemon = true; start() }
            hello?.let { queue.put("hello" to it) }

            val frame = ByteArray(FRAME_BYTES)
            var next = 0
            var speechMs = 0L
            var speaking = false
            var lastLoudAt = 0L
            var total = 0L
            while (SystemClock.elapsedRealtime() < endAt && manager.mode == AudioManager.MODE_IN_CALL) {
                var got = 0
                while (got < frame.size) {
                    val n = down.read(frame, got, frame.size - got)
                    if (n < 0) { got = -1; break }
                    got += n
                }
                if (got < 0) break
                record?.write(frame)
                total += frame.size
                val now = SystemClock.elapsedRealtime()
                if (now < deafUntil.get()) { speechMs = 0; speaking = false; continue }
                val loud = rms(frame) >= SPEECH_RMS
                if (loud) {
                    speechMs += 20; lastLoudAt = now
                    if (!speaking && speechMs >= SPEECH_MIN_MS) { speaking = true; log("heard_start") }
                } else if (!speaking && now - lastLoudAt > 300) {
                    speechMs = 0
                }
                if (speaking && now - lastLoudAt >= gapMs) {
                    speaking = false; speechMs = 0
                    log("heard_end")
                    if (next < answers.size) { queue.put("answer${next + 1}" to answers[next]); next++ }
                }
            }
            log("ended bytes=$total mode=${manager.mode}")
            val stats = runCatching { audio.stats(owner) }.getOrNull()
            stats?.keySet()?.sorted()?.forEach { k -> log("stat $k=${stats.get(k)}") }
            player.interrupt()
            runCatching { down.close() }; runCatching { up.close() }
        } catch (e: Throwable) {
            log("error ${e.javaClass.simpleName}: ${e.message}")
            code = 5
        } finally {
            runCatching { audio.stop(owner) }
            runCatching { manager.isMicrophoneMute = wasMuted }
            runCatching { record?.close() }
            exitProcess(code)
        }
    }

    private fun rms(frame: ByteArray): Double {
        var sum = 0.0
        var i = 0
        while (i + 1 < frame.size) {
            val s = ((frame[i + 1].toInt() shl 8) or (frame[i].toInt() and 0xff)).toShort() / 32768.0
            sum += s * s; i += 2
        }
        return sqrt(sum / (frame.size / 2))
    }

    /** 只认 24k 单声道 16 位的 WAV(Mac 上 afconvert -f WAVE -d LEI16@24000 -c 1 出的那种),取 data 块。 */
    private fun readWavPcm(file: File): ByteArray {
        val all = FileInputStream(file).use { it.readBytes() }
        var i = 12
        while (i + 8 <= all.size) {
            val id = String(all, i, 4, Charsets.US_ASCII)
            val size = (all[i + 4].toInt() and 0xff) or ((all[i + 5].toInt() and 0xff) shl 8) or
                ((all[i + 6].toInt() and 0xff) shl 16) or ((all[i + 7].toInt() and 0xff) shl 24)
            if (id == "data") return all.copyOfRange(i + 8, minOf(all.size, i + 8 + size))
            i += 8 + size + (size and 1)
        }
        error("no data chunk in ${file.name}")
    }
}
