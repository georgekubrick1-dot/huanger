package ai.xianhuang.agent.spike

import ai.xianhuang.agent.cap.phone.a11y.AndroidScreen
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport
import ai.xianhuang.agent.cap.phone.display.AgentDisplay
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * XH2-013 spike:3 块虚拟屏同时各开一个真实 App(只浏览:启动 + 上下滑),看出帧、读屏、输入、内存。
 * 不点任何按钮、不登录、不下单。包名用 -e spikeApps a,b,c 指定。
 */
@RunWith(AndroidJUnit4::class)
class MultiDisplaySpikeDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dm get() = context.getSystemService(DisplayManager::class.java)
    private val out = File(context.getExternalFilesDir(null), "spike").apply { mkdirs() }
    private fun log(s: String) { println("SPIKE $s"); File(out, "log.txt").appendText("${SystemClock.uptimeMillis()} $s\n") }
    private fun memAvailMb() = DeviceSupport.sh("cat /proc/meminfo").lines().first { it.startsWith("MemAvailable") }
        .filter(Char::isDigit).toLong() / 1024
    private fun pss(pkg: String) = Regex("TOTAL PSS:\\s+(\\d+)").find(DeviceSupport.sh("dumpsys meminfo $pkg"))?.groupValues?.get(1)?.toLong()?.div(1024)

    @Test fun threeRealAppsOnThreeDisplays() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val apps = (args.getString("spikeApps") ?: "com.xunmeng.pinduoduo,com.sdu.didi.psnger,xianhuang.mobile").split(',')
        File(out, "log.txt").delete()
        val shell = DeviceSupport.shell()
        val displays = mutableListOf<AgentDisplay>()
        log("start memAvail=${memAvailMb()}MB apps=$apps")
        try {
            val t0 = SystemClock.uptimeMillis()
            repeat(apps.size) { displays += AgentDisplay(shell, 720, 1600, 320, dm, { n, f -> log("lifecycle $n $f") }, "spike") }
            log("created displays=${displays.map { it.displayId }} in ${SystemClock.uptimeMillis() - t0}ms memAvail=${memAvailMb()}MB")
            // 每块屏的出帧计数
            val frameCounts = IntArray(apps.size)
            val counters = displays.mapIndexed { i, d -> launch(Dispatchers.Default) { d.frames.collect { if (it != null) frameCounts[i]++ } } }
            // 同时启动
            val t1 = SystemClock.uptimeMillis()
            val starts = displays.zip(apps).map { (d, p) -> async(Dispatchers.IO) { p to shell.startApp(d.displayId, p) } }.awaitAll()
            log("startApp results=$starts in ${SystemClock.uptimeMillis() - t1}ms")
            val firstFrame = displays.map { d -> async(Dispatchers.IO) {
                val s = SystemClock.uptimeMillis(); d.awaitFrameReady(15_000).name + "@" + (SystemClock.uptimeMillis() - s) + "ms" } }.awaitAll()
            log("frameReady=$firstFrame")
            delay(8000) // 冷启动、开屏广告
            displays.forEachIndexed { i, d ->
                val top = shell.topTaskId(d.displayId)
                log("display ${d.displayId} app=${apps[i]} topTask=$top pkg=${runCatching { shell.packageOfTask(top) }.getOrNull()} " +
                    "topActivity=${runCatching { shell.topActivity(d.displayId) }.getOrNull()} frames=${frameCounts[i]}")
            }
            apps.forEach { log("pss $it=${pss(it)}MB") }
            log("after launch memAvail=${memAvailMb()}MB")
            displays.forEachIndexed { i, d -> save(d, "${i}_${apps[i]}_launched") }
            // 读屏:三块屏同时 snapshot
            val screens = displays.map { AndroidScreen(DeviceSupport.service(), shell, DeviceSupport.ready(it)) }
            val snaps = screens.mapIndexed { i, s -> async(Dispatchers.IO) {
                val st = SystemClock.uptimeMillis()
                val snap = runCatching { s.snapshot() }
                "${apps[i]}: ${snap.map { "elements=${it.elements.size} pkg=${it.packageName}" }.getOrElse { "ERR ${it.javaClass.simpleName} ${it.message}" }} ${SystemClock.uptimeMillis() - st}ms"
            } }.awaitAll()
            log("snapshots=$snaps")
            // 同时上滑两次再下滑一次(只浏览);记录每次滑动耗时与结果
            DeviceSupport.sh("dumpsys gfxinfo ${apps[0]} reset"); apps.drop(1).forEach { DeviceSupport.sh("dumpsys gfxinfo $it reset") }
            val before = frameCounts.copyOf()
            val swipes = screens.mapIndexed { i, s -> async(Dispatchers.IO) {
                val r = mutableListOf<String>()
                repeat(2) { val st = SystemClock.uptimeMillis(); r += "${s.swipe(360, 1200, 360, 500, 300)}/${SystemClock.uptimeMillis() - st}ms"; delay(1200) }
                val st = SystemClock.uptimeMillis(); r += "${s.swipe(360, 600, 360, 1200, 300)}/${SystemClock.uptimeMillis() - st}ms"
                apps[i] to r
            } }.awaitAll()
            delay(2000)
            log("swipes=$swipes framesDuringSwipe=${frameCounts.indices.map { frameCounts[it] - before[it] }}")
            apps.forEach { p ->
                val g = DeviceSupport.sh("dumpsys gfxinfo $p")
                val total = Regex("Total frames rendered: (\\d+)").find(g)?.groupValues?.get(1)
                val jank = Regex("Janky frames: (\\d+) \\(([\\d.]+)%\\)").find(g)?.let { "${it.groupValues[1]} (${it.groupValues[2]}%)" }
                val p90 = Regex("90th percentile: (\\d+)ms").find(g)?.groupValues?.get(1)
                log("gfx $p total=$total janky=$jank p90=${p90}ms")
            }
            displays.forEachIndexed { i, d -> save(d, "${i}_${apps[i]}_scrolled") }
            log("end memAvail=${memAvailMb()}MB loadavg=${DeviceSupport.sh("cat /proc/loadavg").trim()}")
            counters.forEach { it.cancel() }
        } finally {
            val ids = displays.map { it.displayId }
            File(out, "activities_before_release.txt").writeText(DeviceSupport.sh("dumpsys activity activities"))
            displays.asReversed().forEach { it.release() }
            delay(3000)
            val after = DeviceSupport.sh("dumpsys activity activities")
            File(out, "activities_after_release.txt").writeText(after)
            // 已删除的屏还挂着任务:dumpsys 里还有 "Display #<id>" 段,或任务记录里的 displayId=<id>
            ids.forEach { id ->
                val section = Regex("Display #$id\\b").containsMatchIn(after)
                val taskLines = after.lines().filter { Regex("(mDisplayId|displayId)=$id\\b").containsMatchIn(it) }
                log("RESIDUE display=$id sectionPresent=$section taskLines=${taskLines.size} ${taskLines.take(3).map(String::trim)}")
            }
            apps.forEach { p -> log("after release $p taskRecords=${after.lines().count { it.contains("Task{") && it.contains(p) }}") }
            log("after release memAvail=${memAvailMb()}MB")
        }
    }

    private fun save(d: AgentDisplay, name: String) {
        val b = d.latestFrameBitmap() ?: run { log("no frame for $name"); return }
        File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        b.recycle()
    }
}
