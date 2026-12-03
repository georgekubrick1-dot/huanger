package ai.xianhuang.agent.ui

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.cap.phone.shell.adb.AndroidAdb
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Read only the isolated app's public ADB fingerprint; never export key material or approve a dialog. */
@RunWith(AndroidJUnit4::class)
class RealAdbKeyDeviceTest {
    @Test fun exportsExistingPublicKeyFingerprint() {
        val inst = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("realAdbKey") == "true")
        val context = inst.targetContext.applicationContext
        check(BuildConfig.DEV_INSTALL && context.packageName == "xianhuang.mobile.eval0612")
        check(File(context.noBackupFilesDir, "adb/adbkey.bin").isFile) { "Existing identity required" }
        val public = Base64.getDecoder().decode(AndroidAdb.identity(context).adbPublicKey.substringBefore(' '))
        fun fingerprint(algorithm: String) = MessageDigest.getInstance(algorithm).digest(public)
            .joinToString(":") { "%02X".format(it.toInt() and 0xff) }
        val result = org.json.JSONObject().apply {
            put("package", context.packageName)
            put("commit", BuildConfig.GIT_HASH)
            put("md5", fingerprint("MD5"))
            put("sha256", fingerprint("SHA-256"))
        }
        File(requireNotNull(context.getExternalFilesDir(null)), "adb-public-fingerprint.json").writeText(result.toString(2))
    }
}
