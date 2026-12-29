package ai.xianhuang.agent.cap.phone.a11y

import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.xianhuang.agent.cap.phone.display.AgentDisplay
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 手机操作层的命令台:不经模型,直接在 Agent 屏上按脚本做动作,把每一步的结果、耗时、控件树写成一份文本。
 * 查「某台手机、某个 App 上这个动作为什么不行」用;平时不跑(没给 `-e bench` 就跳过)。
 *
 * `-e bench "launch com.x;wait 3000;snap;hold 250 219 800;snap"`,坐标是千分位。结果在 App 外部文件目录 `bench/<-e benchName>/`。
 */
@RunWith(AndroidJUnit4::class)
class PhoneBenchTest {
    private val args = InstrumentationRegistry.getArguments()

    @Test
    fun run() = runBlocking<Unit> {
        val script = args.getString("bench")
        assumeTrue("no -e bench", script != null)
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "bench/${args.getString("benchName") ?: "last"}")
        dir.deleteRecursively(); dir.mkdirs()
        val out = File(dir, "out.txt")
        fun log(s: String) { Log.i("PhoneBench", s.take(3000)); out.appendText(s + "\n") }
        val shell = DeviceSupport.shell()
        val dm = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(android.hardware.display.DisplayManager::class.java)
        val d = AgentDisplay(shell, 720, 1612, 320, dm)
        val screen = AndroidScreen(DeviceSupport.service(), shell, DeviceSupport.ready(d))
        val w = d.width; val h = d.height
        fun px(s: String) = s.toInt() * w / 1000
        fun py(s: String) = s.toInt() * h / 1000
        var last: ScreenSnapshot? = null
        try {
            for ((n, line) in script!!.split(';').map(String::trim).filter(String::isNotEmpty).withIndex()) {
                val a = line.split(' ')
                val t0 = SystemClock.uptimeMillis()
                val r: Any? = try {
                    when (a[0]) {
                        "launch" -> screen.openApp(a[1], a.getOrNull(2) == "cold")
                        "link" -> screen.openLink(null, a[1], a.getOrNull(2))
                        "wait" -> { Thread.sleep(a[1].toLong()); "ok" }
                        "snap", "peek" -> (if (a[0] == "snap") screen.snapshot() else screen.peek()).also { last = it }.let { s ->
                            "pkg=${s.packageName} n=${s.elements.size} cut=${s.readCut} blind=${s.accessibilityBlind} win=${s.windows.map { "${it.id}/${it.type}/${it.layer}/${it.packageName}/${it.title}" }}" +
                                if (a[0] == "peek" || a.getOrNull(1) == "q") "" else s.elements.joinToString("\n", "\n") { e ->
                                    "  ${e.ref} ${e.role} ${e.bounds} ${if (e.clickable) "c" else "-"}${if (e.scrollable) "s" else "-"}${if (e.editable) "e" else "-"} ${e.states} ${e.scroll?.let { f -> (if (f.sideways) "横 " else "") + (if (f.behind) "被压着 " else "") }.orEmpty()}${e.name.take(60).replace('\n', ' ')}"
                                }
                        }
                        "tap" -> screen.tapRef(a[1], last!!.snapshotId)
                        // 按名字点:最近一屏里第一个名字含这段字的元素
                        "tapname" -> last!!.elements.first { a[1] in it.name }.let { "${it.ref} ${it.bounds} " + screen.tapRef(it.ref, last!!.snapshotId) }
                        "tapxy" -> screen.tapXY(px(a[1]), py(a[2]))
                        "hold" -> screen.swipe(px(a[1]), py(a[2]), px(a[1]), py(a[2]), a[3].toLong())
                        "swipe" -> screen.swipe(px(a[1]), py(a[2]), px(a[3]), py(a[4]), a[5].toLong())
                        "scroll" -> screen.scroll(a.getOrNull(2)?.takeIf { it.isNotEmpty() }, a.getOrNull(2)?.let { last!!.snapshotId }, a[1] == "down")
                        // phone_scroll 带幅度(或带坐标)时的走法:在挑中的那一块里用手指滑;报挑了哪块、起止点、滑完那一块动没动
                        "span" -> span(screen, a[1] == "down", a.getOrNull(2)?.toInt() ?: 5, a.getOrNull(3)?.toInt(), a.getOrNull(4)?.toInt(), h)
                        "type" -> screen.typeAt(px(a[1]), py(a[2]), a.drop(3).joinToString(" "))
                        "typefocused" -> screen.typeText(null, null, a.drop(1).joinToString(" "))
                        // 打完字按回车,和 phone_type_text 的 pressEnter 同一个次序
                        "enter" -> screen.imeEnter() ?: screen.pressKey(android.view.KeyEvent.KEYCODE_ENTER)
                        // 按住的同时在这块屏上打开另一个 App:「换成别的 App 就停手」的反例
                        "holdover" -> {
                            val t = Thread { Thread.sleep(400); DeviceSupport.sh("am start --display ${d.displayId} -a android.settings.SETTINGS") }.apply { start() }
                            try { screen.swipe(px(a[1]), py(a[2]), px(a[1]), py(a[2]), a[3].toLong()) } finally { t.join() }
                        }
                        "typeref" -> screen.typeText(a[1], last!!.snapshotId, a.drop(2).joinToString(" "))
                        "back" -> screen.back()
                        "shot" -> screen.screenshotPng()?.let { File(dir, "$n-${a.getOrNull(1) ?: "shot"}.png").writeBytes(it); "saved ${it.size}" }
                        "ocr" -> screen.readVisibleText()?.joinToString("\n", "\n") { "  $it" }
                        "sh" -> DeviceSupport.sh(line.removePrefix("sh ").replace("\$DISPLAY", "${d.displayId}")).take(6000)
                        // 这块屏上的任务:最上面是哪个、它的包和页面,以及 dumpsys 里这块屏那一段的任务和页面
                        "task" -> shell.topTaskId(d.contentDisplayId).let { t -> "top=$t pkg=${shell.packageOfTask(t)} activity=${shell.topActivity(d.contentDisplayId)} all=${shell.tasksOnDisplay(d.contentDisplayId)?.toList()}" } +
                            DeviceSupport.sh("dumpsys window displays").lineSequence().dropWhile { "mDisplayId=${d.contentDisplayId}" !in it }.drop(1)
                                .takeWhile { "mDisplayId=" !in it }.filter { "mFocusedApp" in it || "mCurrentFocus" in it }.joinToString("\n", "\n") { it.take(180) } +
                            DeviceSupport.sh("am stack list").lineSequence().filter { "displayId=${d.contentDisplayId}" in it || it.startsWith("  taskId") }.joinToString("\n", "\n") { it.take(200) } +
                            DeviceSupport.sh("dumpsys activity activities").lineSequence().dropWhile { !it.startsWith("Display #${d.contentDisplayId} ") }.drop(1)
                                .takeWhile { !it.startsWith("Display #") }.filter { "* Task{" in it || "* Hist" in it || "ResumedActivity" in it || "packageName=" in it }
                                .joinToString("\n", "\n") { it.take(180) }
                        // 每 300 毫秒看一眼窗口列表:查冷启动时无障碍多久才看得到 App 的窗口
                        "watch" -> buildString {
                            val end = SystemClock.uptimeMillis() + a[1].toLong()
                            while (SystemClock.uptimeMillis() < end) {
                                val ws = screen.windows()
                                append("\n  +${SystemClock.uptimeMillis() - t0} task=${shell.packageOfTask(shell.topTaskId(d.contentDisplayId))} windows=${ws.map { "${it.type}/${it.root?.packageName}" }}")
                                Thread.sleep(300)
                            }
                        }
                        "times" -> (1..a[1].toInt()).map { val t = SystemClock.uptimeMillis(); val s = screen.peek(); "${SystemClock.uptimeMillis() - t}ms/${s.elements.size}${if (s.readCut) "cut" else ""}" }.toString()
                        "tree" -> tree(screen, w, h)
                        // 滚一下([a[1]] 次)、停稳后先照常读(可能用系统的节点缓存),再清掉缓存读一遍:两遍不同就是缓存没跟上
                        "stale" -> (1..(a.getOrNull(1)?.toInt() ?: 3)).map { i ->
                            val x = w / 2; val b0 = screen.peek()
                            val sw = screen.swipe(x, h * 7 / 10, x, h * 4 / 10, 400)
                            Thread.sleep(1500)
                            val t1 = SystemClock.uptimeMillis(); val cached = screen.peek()
                            val t2 = SystemClock.uptimeMillis(); DeviceSupport.service().clearCache(); val fresh = screen.peek(); val t3 = SystemClock.uptimeMillis()
                            fun sig(q: ScreenSnapshot) = q.elements.map { "${it.name.take(12)}@${it.bounds}" }.toSet()
                            val c = sig(cached); val f = sig(fresh); val b = sig(b0)
                            "  #$i ${(sw as? ai.xianhuang.agent.core.uistate.ActionResult.Ok)?.changed} before→cached ${(c - b).size} new, cached→fresh ${(f - c).size} new of ${f.size}; cached ${t2 - t1}ms fresh ${t3 - t2}ms ${(f - c).take(3)}"
                        }.joinToString("\n", "\n")
                        // 预取方式对整树遍历耗时的影响:每种走一遍(清掉缓存,最多 [a[1]] 毫秒),报耗时和节点数
                        "prefetch" -> prefetch(screen, a.getOrNull(1)?.toLong() ?: 8000L)
                        // 这一屏每个有名字的控件落指时会不会避开:列出被盖住一部分或整个被盖住的,和盖着它的是什么(见 AndroidScreen.aimOf)
                        "aims" -> aims(screen, w, h)
                        else -> "unknown"
                    }
                } catch (e: Throwable) { "THROW ${e.javaClass.simpleName}: ${e.message}" }
                log("#$n [${SystemClock.uptimeMillis() - t0}ms] $line -> $r")
            }
        } finally {
            d.release()
        }
    }

    private suspend fun span(screen: AndroidScreen, down: Boolean, amount: Int, x: Int?, y: Int?, h: Int): String {
        val before = screen.peek()
        val hit = ai.xianhuang.agent.core.uistate.ScrollSpan.pick(before.elements, true, x, y) ?: return "没有可滚的一块"
        val (from, to) = ai.xianhuang.agent.core.uistate.ScrollSpan.within(hit.bounds[1], hit.bounds[3], minOf(650, amount * 100), !down, y)
        val px = (x ?: ((hit.bounds[0] + hit.bounds[2]) / 2)) * before.width / 1000
        val r = screen.swipe(px, from * h / 1000, px, to * h / 1000, 400)
        Thread.sleep(1200)
        val d = ai.xianhuang.agent.core.uistate.InterfaceDiff.between(before, screen.peek())
        return "块 ${hit.role} ${hit.bounds} 手指 $from→$to changed=${(r as? ai.xianhuang.agent.core.uistate.ActionResult.Ok)?.changed} 增${d.added} 减${d.removed} 移${d.moved}"
    }

    private fun aims(screen: AndroidScreen, w: Int, h: Int): String {
        val m = AndroidScreen::class.java.getDeclaredMethod("coveredAim", AccessibilityNodeInfo::class.java).apply { isAccessible = true }
        val read = ScreenReader.read(screen.windows(), w, h, ReadBudget(SystemClock::uptimeMillis, SystemClock.uptimeMillis() + 8000))
        var n = 0
        val t0 = SystemClock.uptimeMillis()
        val hits = read.entries.filter { it.element.name.isNotBlank() }.mapNotNull { e ->
            n++
            val aim = m.invoke(screen, e.node) ?: return@mapNotNull "  ? ${e.element.name.take(16)} ${e.element.bounds} 算不出"
            val a = aim.javaClass.getDeclaredField("aim").apply { isAccessible = true }.get(aim)
            if (a is ai.xianhuang.agent.core.uistate.TapAim.Aim.Clear) null
            else "  ${e.element.name.take(16).replace('\n', ' ')} ${e.element.bounds} ${if (e.element.clickable) "c" else "-"} $a by ${aim.javaClass.getDeclaredField("coverName").apply { isAccessible = true }.get(aim)}"
        }
        return "n=$n ${(SystemClock.uptimeMillis() - t0) / maxOf(n, 1)}ms each, hits=${hits.size}\n" + hits.joinToString("\n")
    }

    private fun prefetch(screen: AndroidScreen, capMs: Long): String = buildString {
        val f = AccessibilityNodeInfo::class.java
        fun flag(n: String) = f.getField(n).getInt(null)
        val un = flag("FLAG_PREFETCH_UNINTERRUPTIBLE")
        val ways = listOf("default" to null, "hybrid" to flag("FLAG_PREFETCH_DESCENDANTS_HYBRID"), "breadth" to flag("FLAG_PREFETCH_DESCENDANTS_BREADTH_FIRST"),
            "depth+un" to (flag("FLAG_PREFETCH_DESCENDANTS_DEPTH_FIRST") or un), "hybrid+un" to (flag("FLAG_PREFETCH_DESCENDANTS_HYBRID") or un),
            "breadth+un" to (flag("FLAG_PREFETCH_DESCENDANTS_BREADTH_FIRST") or un))
        val rect = Rect()
        repeat(2) { round ->
            for ((name, how) in ways) {
                DeviceSupport.service().let { svc -> screen.windows().forEach { w -> w.root?.let { svc.clearCachedSubtree(it) } } }
                val t0 = SystemClock.uptimeMillis()
                var n = 0; var cut = false; var slowest = 0L
                fun visit(x: AccessibilityNodeInfo) {
                    n++; x.getBoundsInScreen(rect); x.text
                    for (i in 0 until x.childCount) {
                        if (SystemClock.uptimeMillis() - t0 > capMs) { cut = true; return }
                        val c0 = SystemClock.uptimeMillis()
                        val c = if (how == null) x.getChild(i) else x.getChild(i, how)
                        slowest = maxOf(slowest, SystemClock.uptimeMillis() - c0)
                        c?.let(::visit)
                    }
                }
                for (w in ScreenReader.contentWindows(screen.windows())) (if (how == null) w.root else w.getRoot(how))?.let(::visit)
                append("\n  r$round $name ${SystemClock.uptimeMillis() - t0}ms nodes=$n cut=$cut slowest=${slowest}ms")
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun tree(screen: AndroidScreen, w: Int, h: Int): String = buildString {
        val rect = Rect()
        var count = 0
        fun visit(n: AccessibilityNodeInfo, depth: Int) {
            if (count++ > 1500) return
            n.getBoundsInScreen(rect)
            append("\n").append(" ".repeat(depth)).append(n.className?.toString()?.substringAfterLast('.')).append(" #${n.drawingOrder}")
            append(" [${rect.left * 1000 / w},${rect.top * 1000 / h},${rect.right * 1000 / w},${rect.bottom * 1000 / h}]")
            append(if (n.isVisibleToUser) "" else " HIDDEN").append(if (n.isClickable) " click" else "").append(if (n.isLongClickable) " long" else "")
            append(if (n.isScrollable) " scroll${n.actionList.map { it.id }.filter { it in setOf(4096, 8192, 16908344, 16908345, 16908346, 16908347) }}" else "")
            append(if (n.isSelected) " SELECTED" else "").append(if (n.isChecked) " CHECKED" else "").append(if (n.isCheckable) " checkable" else "")
            n.stateDescription?.let { append(" state=$it") }
            n.collectionInfo?.let { append(" coll=${it.rowCount}x${it.columnCount}") }
            n.collectionItemInfo?.let { append(" item=${it.rowIndex},${it.columnIndex},sel=${it.isSelected}") }
            n.text?.let { append(" t=「${it.take(40)}」") }
            n.contentDescription?.let { append(" d=「${it.take(40)}」") }
            n.viewIdResourceName?.let { append(" id=${it.substringAfterLast('/')}") }
            for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, depth + 1) }
        }
        for (win in screen.windows()) {
            append("\nWINDOW ${win.id} type=${win.type} layer=${win.layer} title=${win.title} focused=${win.isFocused}")
            win.root?.let { visit(it, 1) } ?: append(" (no root)")
        }
    }
}
