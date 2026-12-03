package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.testing.TOOLS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 沙箱命令只读的判定:只认白名单,拿不准的一律按会改东西处理。 */
class ReadOnlyCommandTest {
    private fun sys(c: String) = "huanger phone system_command '{\"command\":\"$c\"}'"

    @Test fun readsAreRecognised() {
        for (c in listOf(
            sys("settings get system screen_off_timeout"), sys("settings list secure"), sys("getprop ro.product.model"),
            sys("dumpsys battery"), sys("pm list packages"), sys("cmd package resolve-activity --brief -a android.intent.action.VIEW"),
            sys("content query --uri content://settings/system"), sys("wm size"),
            sys("getprop ro.build.version.release") + " 2>&1 | head -5",
            "huanger phone query '{\"text\":\"设置\"}' 2>/dev/null | head -20",
            "huanger phone list_apps '{}' | grep -o 设置; echo ---",
            "echo check",
        )) assertTrue(c, ReadOnlyCommand.sandbox(c, TOOLS))
    }

    @Test fun anythingElseIsAWrite() {
        for (c in listOf(
            sys("settings put global adb_enabled 1"), sys("dumpsys battery set level 5"), sys("pm uninstall com.x"),
            sys("input tap 1 1"), sys("am start -a android.intent.action.SEND"), sys("rm /sdcard/a"), sys("getprop > /sdcard/a"),
            "huanger phone tap '{\"ref\":\"@e1\"}'", "huanger phone type_text '{\"text\":\"x\"}'",
            "echo x > /workspace/a", "sort -o /workspace/a b", "uniq a b", "curl https://example.com", "python3 -c 'print(1)'",
            "getprop ro.a \$(rm x)", "cat `ls`", "cat < /etc/passwd", "echo 'unterminated", "", "huanger phone",
        )) assertFalse(c, ReadOnlyCommand.sandbox(c, TOOLS))
    }

    @Test fun segmentsRespectQuotes() {
        assertEquals(listOf(listOf("echo", "a;b"), listOf("head")), ReadOnlyCommand.segments("echo 'a;b' | head"))
        assertEquals(listOf(listOf("grep", "x y")), ReadOnlyCommand.segments("grep \"x y\" 2>&1"))
        assertNull(ReadOnlyCommand.segments("echo a >> /tmp/x"))
    }

    @Test fun argsAreReadFromTheRecordedCall() {
        assertTrue(ReadOnlyCommand.argsReadOnly("""{"command":"echo ok","reason":"r"}""", TOOLS))
        assertFalse(ReadOnlyCommand.argsReadOnly(null, TOOLS))
        assertFalse(ReadOnlyCommand.argsReadOnly("***", TOOLS))
    }
}
