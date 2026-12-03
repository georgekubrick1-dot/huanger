package ai.xianhuang.agent.about

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.account.HuangerAccount
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * 包名迁移:0.5.0 起闲晃的包名是 xianhuang.mobile(ICP 备案的那个),旧包名 ai.xianhuang.agent 不再更新。
 * 两个包名签名不同、系统不允许互相覆盖,所以旧包里的「更新」是**另装一个新 App**:
 * - 旧包(过渡版):检查更新问新包名的版本,查到就提示「迁移到新版闲晃」;下载的安装包只认新包名 + 新签名证书。
 *   新版装好后提示打开新版、卸载旧版(本机的聊天记录不跟过去)。
 * - 新包:发现手机上还装着旧包时提示卸载它,免得两个闲晃同时抢无障碍和通知。
 */
object PackageMigration {
    val NEW_PACKAGE: String get() = BuildConfig.NEW_PACKAGE
    val LEGACY_PACKAGE: String get() = BuildConfig.LEGACY_PACKAGE
    /** 新包名发布签名证书的 SHA-256(小写十六进制,和 [ApkIntegrity.sha256] 同一写法)。 */
    val NEW_SIGNER: String get() = BuildConfig.NEW_PACKAGE_SIGNER.lowercase()

    /** 这个包是不是旧包名的过渡版(本地调试的 .dev 后缀不算)。 */
    fun isLegacy(packageName: String): Boolean = packageName == LEGACY_PACKAGE

    /**
     * 检查更新问的版本清单:新包和过渡版都问新包名的(`?pkg=xianhuang.mobile`)。
     * 不带参数的清单留给 0.4.x 及更早的旧包,它们据此先更新到过渡版。
     */
    @Suppress("UNUSED_PARAMETER")
    fun releaseApi(packageName: String, base: String = HuangerAccount.base()): String = "$base/app/latest?pkg=$NEW_PACKAGE"

    /** 另一个包装了的话它的 versionCode;没装为空。 */
    fun installedVersion(context: Context, pkg: String): Long? = try {
        context.packageManager.getPackageInfo(pkg, 0).longVersionCode
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** 另一个包装了的话它的 versionName;没装为空。 */
    fun installedVersionName(context: Context, pkg: String): String? = try {
        context.packageManager.getPackageInfo(pkg, 0).versionName
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    fun installed(context: Context, pkg: String): Boolean = installedVersion(context, pkg) != null

    /** 打开新版闲晃;没装或打不开为空。 */
    fun launchIntent(context: Context, pkg: String): Intent? =
        context.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** 系统卸载确认页(要用户点确定,不需要额外权限)。 */
    fun uninstallIntent(pkg: String): Intent =
        Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
