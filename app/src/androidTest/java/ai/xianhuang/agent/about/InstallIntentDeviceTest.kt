package ai.xianhuang.agent.about

import android.content.Intent
import android.os.Environment
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 真机:更新安装的请求直接落在系统安装器上,不弹「打开方式」。
 * 把自己的安装包拷进更新目录当作下好的更新包,照 [ApkUpdater.installIntent] 的样子发请求,看最上面是谁。
 * 只走到安装器的确认页,不点安装;看完按返回。
 */
class InstallIntentDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext

    private fun shell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(cmd)).bufferedReader().use { it.readText() }

    /** 当前拿着焦点的窗口(各安卓版本都有 mCurrentFocus 这一行)。 */
    private fun top(): String = shell("dumpsys window").lineSequence().firstOrNull { "mCurrentFocus" in it }.orEmpty().trim()

    private fun launch(action: String): String {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "updates").apply { mkdirs() }
        val apk = File(dir, "install-intent-test.apk")
        File(context.packageCodePath).copyTo(apk, overwrite = true)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updatefiles", apk)
        context.startActivity(
            Intent(action).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        Thread.sleep(4_000)
        val seen = top()
        android.util.Log.i("InstallIntentDeviceTest", "action=$action top=$seen")
        shell("input keyevent 4"); Thread.sleep(800); shell("input keyevent 4"); Thread.sleep(800)
        apk.delete()
        return seen
    }

    @Test fun installRequestLandsOnTheSystemInstaller() {
        @Suppress("DEPRECATION")
        val seen = launch(Intent.ACTION_INSTALL_PACKAGE)
        assertTrue("最上面不是系统安装器: $seen", "packageinstaller" in seen.lowercase())
    }

    /** 对照:通用的「打开文件」请求落在哪(只记日志,不判对错;装了应用宝一类的手机上是选择框)。 */
    @Test fun viewRequestForComparison() {
        launch(Intent.ACTION_VIEW)
    }
}
