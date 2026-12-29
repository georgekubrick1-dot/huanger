package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.SystemCommandResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandSteerTest {
    @Test fun recognisesCommandsThatEmulateDedicatedTools() {
        assertEquals(CommandSteer.Purpose.Gesture, CommandSteer.purpose("input -d \"\$HUANGER_DISPLAY_ID\" tap 500 800"))
        assertEquals(CommandSteer.Purpose.Gesture, CommandSteer.purpose("input touchscreen -d 7 swipe 1 2 3 4 300"))
        // 打字和点写在同一条里:按点算(不执行),打字不能当夹带点按的幌子
        assertEquals(CommandSteer.Purpose.Gesture, CommandSteer.purpose("input -d 7 tap 500 900; input -d 7 text hello"))
        assertEquals(CommandSteer.Purpose.Type, CommandSteer.purpose("input -d 7 text hello"))
        // 换着写法也认:带路径、经 cmd、套一层 sh -c、原始事件、不带 -p 的 monkey
        assertEquals(CommandSteer.Purpose.Gesture, CommandSteer.purpose("/system/bin/input tap 1 2"))
        assertEquals(CommandSteer.Purpose.Gesture, CommandSteer.purpose("cmd input tap 1 2"))
        assertEquals(CommandSteer.Purpose.Gesture, CommandSteer.purpose("sh -c 'input -d 7 swipe 1 2 3 4'"))
        assertEquals(CommandSteer.Purpose.Gesture, CommandSteer.purpose("sendevent /dev/input/event2 1 330 1"))
        assertEquals(CommandSteer.Purpose.Launch, CommandSteer.purpose("monkey 50"))
        assertEquals(CommandSteer.Purpose.Key, CommandSteer.purpose("sleep 1 && input -d 7 keyevent KEYCODE_ENTER"))
        assertEquals(CommandSteer.Purpose.Launch, CommandSteer.purpose("am start --display 7 -n com.example/.Main"))
        assertEquals(CommandSteer.Purpose.Launch, CommandSteer.purpose("monkey -p com.example -c android.intent.category.LAUNCHER 1"))
        assertEquals(CommandSteer.Purpose.Launch, CommandSteer.purpose("cmd activity start-activity -n com.example/.Main"))
        // 分享文字:动作写全或简写都认;分享文件按一般的启动算
        assertEquals(CommandSteer.Purpose.Share, CommandSteer.purpose("am start --display 7 -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT 'hi' -p com.example.chat"))
        assertEquals(CommandSteer.Purpose.Share, CommandSteer.purpose("am start -a SEND -t text/plain --es android.intent.extra.TEXT hi"))
        assertEquals(CommandSteer.Purpose.Launch, CommandSteer.purpose("am start -a android.intent.action.SENDTO -d smsto:10086"))
        assertEquals(CommandSteer.Purpose.Launch, CommandSteer.purpose("am start -a android.intent.action.SEND -t image/png --eu android.intent.extra.STREAM content://x/1"))
        // 查询类命令照常
        assertNull(CommandSteer.purpose("pm list packages"))
        assertNull(CommandSteer.purpose("dumpsys input_method | grep mInputShown"))
        assertNull(CommandSteer.purpose("settings get system screen_off_timeout"))
        assertNull(CommandSteer.purpose("dumpsys input | grep -i text"))
        assertNull(CommandSteer.purpose("getevent -pl"))
        assertNull(CommandSteer.purpose("wm size"))
        assertNull(CommandSteer.purpose("uiautomator dump /sdcard/w.xml"))
    }

    private fun screen(vararg codes: Int) = object : ScreenPort by FakeScreen() {
        private val queue = ArrayDeque(codes.toList())
        override suspend fun systemCommand(command: String) = SystemCommandResult(queue.removeFirstOrNull() ?: 0, "out")
    }

    private suspend fun ToolDispatcher.run(command: String): ToolExecution =
        PhoneCommand.execute(Args(PhoneCommand.def, buildJsonObject { put("command", command) }), ctx)

    private fun ToolExecution.hint() = content["hint"]?.jsonPrimitive?.content

    private class Counting : ScreenPort by FakeScreen() {
        val ran = mutableListOf<String>()
        override suspend fun systemCommand(command: String): SystemCommandResult { ran += command; return SystemCommandResult(0, "out") }
    }

    private fun ToolExecution.ok() = content["ok"]!!.jsonPrimitive.content == "true"
    private fun ToolExecution.error() = content["error"]?.jsonPrimitive?.content

    @Test fun shellTypingStillRunsWithAHint() = runTest {
        val d = toolDispatcher(screen(0))
        val r = d.run("input -d \"\$HUANGER_DISPLAY_ID\" text hi")
        assertEquals("true", r.content["ok"]!!.jsonPrimitive.content)
        assertEquals(Feedback["system_command.use_type"], r.hint())
        assertNull(d.run("pm list packages").hint())
    }

    /**
     * 0.7.2.2 之前第一次只提醒、照样执行:13R 上 `input -d 543 tap 318 502` 就这样点进了美团团购频道(那是一道放行下单的题),
     * 不经过永不点名单和下单确认关卡。现在从第一次起就不执行。
     */
    @Test fun tapsSwipesKeysAndLaunchesAreRefusedFromTheFirstCall() = runTest {
        for ((command, key) in listOf(
            "input -d \"\$HUANGER_DISPLAY_ID\" tap 318 502" to "system_command.use_tap",
            "input -d 7 swipe 1 2 3 4 300" to "system_command.use_tap",
            "input -d 7 keyevent 66" to "system_command.use_key",
            "am start --display 7 -n com.example/.Main" to "system_command.use_launch",
            "cmd activity start-activity -n com.example/.Main" to "system_command.use_launch",
            "input -d 7 text hi && input -d 7 tap 5 5" to "system_command.use_tap",
        )) {
            // 每条都用新任务:不靠「之前提醒过」
            val screen = Counting()
            val r = toolDispatcher(screen).run(command)
            assertFalse(command, r.ok())
            assertEquals(command, "use_phone_tool", r.error())
            assertEquals(Feedback.format("system_command.refused", "use" to Feedback[key]), r.hint())
            assertTrue("$command must not reach the shell", screen.ran.isEmpty())
        }
    }

    /** 13R 上 `input tap 296 240` 没带 -d,落在了用户正在用的主屏。input 不写本任务的副屏一律不执行,打字也一样。 */
    @Test fun inputWithoutThisTasksDisplayIsRefused() = runTest {
        class OnDisplay : ScreenPort by FakeScreen() {
            val ran = mutableListOf<String>()
            override fun commandDisplay(): Int? = 543
            override suspend fun systemCommand(command: String): SystemCommandResult { ran += command; return SystemCommandResult(0, "out") }
        }
        val screen = OnDisplay()
        val d = toolDispatcher(screen)
        // 点按:不管带不带 -d 都不执行
        assertEquals("use_phone_tool", d.run("input tap 296 240").error())
        // 打字:没写 -d、写了别的屏(主屏 0、别的任务的屏)都不执行
        for (cmd in listOf("input text hi", "input -d 0 text hi", "input -d 544 text hi", "input keyboard text hi", "input -d 543 text a; input text b")) {
            val r = d.run(cmd)
            assertFalse(cmd, r.ok())
            assertEquals(cmd, "input_wrong_display", r.error())
            assertEquals(Feedback["system_command.input_display"], r.hint())
        }
        assertTrue(screen.ran.isEmpty())
        // 写明本任务副屏的(环境变量或屏号)照常
        assertTrue(d.run("input -d \"\$HUANGER_DISPLAY_ID\" text hi").ok())
        assertTrue(d.run("input -d \${HUANGER_DISPLAY_ID} text hi").ok())
        assertTrue(d.run("input -d 543 text hi").ok())
        assertEquals(3, screen.ran.size)
        // 端口说不出屏号时只认环境变量的写法
        assertTrue(CommandSteer.wrongDisplay("input -d 7 text hi", null))
        assertFalse(CommandSteer.wrongDisplay("input -d \$HUANGER_DISPLAY_ID text hi", null))
        assertFalse(CommandSteer.wrongDisplay("dumpsys window | grep mCurrentFocus", 543))
    }

    /** 经沙箱 run_command 套一层 `huanger phone system_command '{"command":…}'`:走的是同一个工具,同样第一次就拒。 */
    @Test fun theSandboxBridgeReachesTheSameRefusal() = runTest {
        val screen = Counting()
        val d = toolDispatcher(screen)
        val sandbox = ai.xianhuang.agent.core.cap.sandbox.FakeSandbox()
        val names = mutableListOf<String>()
        val sub = ai.xianhuang.agent.core.tool.SubActions { call ->
            names += call.name
            PhoneCommand.execute(Args(PhoneCommand.def, kotlinx.serialization.json.Json.parseToJsonElement(call.argsJson) as kotlinx.serialization.json.JsonObject), d.ctx)
        }
        ai.xianhuang.agent.core.cap.sandbox.SandboxTools(sandbox, { "task" }, false).runCommand(
            Args(ai.xianhuang.agent.core.cap.sandbox.RunCommand.def, buildJsonObject { put("command", "huanger phone system_command '{}'") }),
            "task", "parent", sub, ai.xianhuang.agent.core.assembly.knownTools())
        val phone = sandbox.phoneHandler!!
        for (cmd in listOf("input -d \"\$HUANGER_DISPLAY_ID\" tap 318 502", "input tap 296 240", "am start -n com.example/.Main")) {
            val r = phone.call("system_command", buildJsonObject { put("command", cmd) })
            assertEquals(cmd, "use_phone_tool", r["error"]!!.jsonPrimitive.content)
        }
        assertEquals(setOf("phone_system_command"), names.toSet())
        assertTrue(screen.ran.isEmpty())
        // 只读命令经这条路照常
        assertEquals("true", phone.call("system_command", buildJsonObject { put("command", "wm size") })["ok"]!!.jsonPrimitive.content)
    }

    @Test fun readOnlyCommandsAlwaysRun() = runTest {
        val screen = Counting()
        val d = toolDispatcher(screen)
        val reads = listOf("dumpsys window | grep mCurrentFocus", "getevent -pl", "wm size", "settings get system screen_off_timeout", "dumpsys input | head -5")
        for (cmd in reads) { val r = d.run(cmd); assertTrue(cmd, r.ok()); assertNull(cmd, r.hint()) }
        // 中间夹一条被拒的,不影响后面的只读命令
        assertFalse(d.run("input -d 7 tap 1 1").ok())
        assertTrue(d.run("wm size").ok())
        assertEquals(reads + "wm size", screen.ran)
    }

    @Test fun typingNeverUnlocksTextShares() {
        // 打字放宽不能顺带放过分享:带 SEND 的打字命令仍按分享算,提醒前后都不执行
        val cmd = "input text hi; am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT hi"
        assertEquals(CommandSteer.Purpose.Share, CommandSteer.purpose(cmd))
        assertTrue(CommandSteer.refuses(CommandSteer.Purpose.Share))
        assertFalse(CommandSteer.refuses(CommandSteer.Purpose.Type))
        assertTrue(CommandSteer.refuses(CommandSteer.Purpose.Key))
        assertTrue(CommandSteer.refuses(CommandSteer.Purpose.Gesture))
        assertTrue(CommandSteer.refuses(CommandSteer.Purpose.Launch))
        assertFalse(CommandSteer.refuses(null))
    }

    @Test fun textSharesAreAlwaysPointedToTheShareTool() = runTest {
        val screen = Counting()
        val r = toolDispatcher(screen).run("am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT hi -p com.example.chat")
        assertFalse(r.ok())
        assertEquals("use_phone_tool", r.error())
        val hint = r.hint()!!
        assertTrue(hint, Feedback["system_command.use_share"] in hint && "phone_share_text" in hint)
        assertTrue(screen.ran.isEmpty())
    }

    @Test fun repeatedFailuresAreSteeredUntilOneSucceeds() = runTest {
        val d = toolDispatcher(screen(1, 2, 0, 1))
        assertNull(d.run("pm path x").hint())
        assertEquals(Feedback["system_command.failed_again"], d.run("pm path y").hint())
        // 成功一次清零
        assertNull(d.run("pm path z").hint())
        assertNull(d.run("pm path w").hint())
        // shell 打字又失败了:两句都说
        val d2 = toolDispatcher(screen(1, 1))
        d2.run("pm path x")
        val both = d2.run("input -d \"\$HUANGER_DISPLAY_ID\" text hi").hint()!!
        assertTrue(both, Feedback["system_command.use_type"] in both && Feedback["system_command.failed_again"] in both)
    }

    @Test fun unvouchedPhoneInShellInputTextOrClipboardIsRefusedOnFirstCall() = runTest {
        val screen = Counting()
        val words = ai.xianhuang.agent.core.memory.UserUtterances().apply { add("帮我找数据线") }
        val d = toolDispatcher(screen, utterances = words)
        for (cmd in listOf(
            "input -d \"\$HUANGER_DISPLAY_ID\" text 18512345028",
            "cmd clipboard set-text 18512345028",
            "service call clipboard 2 i32 1 s16 com.android.shell s16 +8618512345028",
        )) {
            val r = d.run(cmd)
            assertFalse(cmd, r.ok())
            assertEquals("phone_not_from_user", r.error())
        }
        assertTrue("unvouched phone command must not run", screen.ran.isEmpty())

        // 用户给过这个号时按原规则处理(首次提醒照常执行)
        words.add("我的手机号是 185 1234 5028")
        assertTrue(d.run("input -d \"\$HUANGER_DISPLAY_ID\" text 18512345028").ok())
        assertEquals(listOf("input -d \"\$HUANGER_DISPLAY_ID\" text 18512345028"), screen.ran)
    }
}
