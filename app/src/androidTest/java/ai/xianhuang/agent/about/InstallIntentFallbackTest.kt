package ai.xianhuang.agent.about

import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 更新安装先发系统的「安装这个包」请求(三星 Fold 上通用的「打开文件」弹出 8 个候选的「打开方式」);
 * 没人接时退回「打开文件」,包、类型、读权限都不变。
 */
class InstallIntentFallbackTest {
    @Test fun fallbackKeepsTheSamePackageFileAndReadGrant() {
        val uri = Uri.parse("content://xianhuang.mobile.updatefiles/updates/a.apk")
        @Suppress("DEPRECATION")
        val install = Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val view = installViewFallback(install)
        assertEquals(Intent.ACTION_VIEW, view.action)
        assertEquals(uri, view.data)
        assertEquals("application/vnd.android.package-archive", view.type)
        assertTrue(view.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        @Suppress("DEPRECATION")
        assertEquals(Intent.ACTION_INSTALL_PACKAGE, install.action)
    }
}
