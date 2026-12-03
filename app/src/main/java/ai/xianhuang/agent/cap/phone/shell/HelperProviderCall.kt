package ai.xianhuang.agent.cap.phone.shell

import android.content.AttributionSource
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.annotation.RequiresApi
import ai.xianhuang.agent.core.shell.HelperHandoff

/** IContentProvider.call 的系统签名;不改变接收端的 Binder uid、签名和 nonce 校验。 */
internal object HelperProviderCall {
    fun attach(provider: Any, authority: String, extras: Bundle): Bundle? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Api31.attach(provider, authority, extras)
        else {
            // Android 10: callingPackage, authority, method, arg, extras.
            // Android 11 adds the attributionTag after callingPackage.
            val args: Array<Any?> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                arrayOf(ShellContext.SHELL_PACKAGE, null, authority, HelperHandoff.METHOD_ATTACH, null, extras)
            else arrayOf(ShellContext.SHELL_PACKAGE, authority, HelperHandoff.METHOD_ATTACH, null, extras)
            provider.javaClass.methods.first {
                it.name == "call" && it.parameterTypes.size == args.size && it.parameterTypes[0] == String::class.java
            }.invoke(provider, *args) as Bundle?
        }

    @RequiresApi(Build.VERSION_CODES.S)
    private object Api31 {
        fun attach(provider: Any, authority: String, extras: Bundle): Bundle? {
            val call = provider.javaClass.methods.first {
                it.name == "call" && it.parameterTypes.size == 5 && it.parameterTypes[0] == AttributionSource::class.java
            }
            val caller = AttributionSource.Builder(Process.myUid()).setPackageName(ShellContext.SHELL_PACKAGE).build()
            return call.invoke(provider, caller, authority, HelperHandoff.METHOD_ATTACH, null, extras) as Bundle?
        }
    }
}
