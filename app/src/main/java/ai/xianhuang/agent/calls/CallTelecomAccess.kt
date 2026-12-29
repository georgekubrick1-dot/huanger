package ai.xianhuang.agent.calls

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.telecom.TelecomManager
import ai.xianhuang.agent.shell.IHuangerShell

/** 闲晃自己的电话伴侣登记和「管理进行中的通话」权限:经内置助手用命令行办,做过什么记在本机,能原样撤回。重启后系统会丢掉登记,要重做。 */
internal class CallTelecomAccess(private val phone: Phone, private val journal: SharedPreferences) {
    constructor(context: Context) : this(AndroidPhone(context), context.getSharedPreferences("huanger_call_access", Context.MODE_PRIVATE))

    /** 登记要看的系统状态;单测换成假的。 */
    interface Phone {
        val supported: Boolean
        val packageName: String
        val user: Int
        /** 这是第几次开机;读不到为 null。 */
        val boot: String?
        val defaultDialer: String?
        fun hasPhonePermissions(): Boolean
        /** 系统认不认闲晃能管进行中的通话。 */
        fun managesOngoingCalls(): Boolean
        fun packageManagePermission(): Boolean
    }

    private class AndroidPhone(private val context: Context) : Phone {
        private val telecom get() = context.getSystemService(TelecomManager::class.java)
        override val packageName: String = context.packageName
        override val user = Process.myUid() / 100_000
        override val boot: String? get() = Settings.Global.getString(context.contentResolver, Settings.Global.BOOT_COUNT)
        override val supported: Boolean
            get() = Build.VERSION.SDK_INT >= 31 && user == 0 &&
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
        override val defaultDialer: String? get() = runCatching { telecom?.defaultDialerPackage }.getOrNull()
        override fun hasPhonePermissions(): Boolean = listOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.CALL_PHONE)
            .all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        override fun managesOngoingCalls(): Boolean = Build.VERSION.SDK_INT >= 31 &&
            runCatching { telecom?.hasManageOngoingCallsPermission() == true }.getOrDefault(false)
        override fun packageManagePermission(): Boolean =
            context.checkSelfPermission(Manifest.permission.MANAGE_ONGOING_CALLS) == PackageManager.PERMISSION_GRANTED
    }

    /** 经内置助手跑一条命令:退出码和输出;跑不了为 null。 */
    private fun interface Shell { fun run(command: String): Pair<Int, String>? }
    private fun shell(helper: IHuangerShell) = Shell { c ->
        runCatching { helper.runCommand(c) }.getOrNull()?.let { it.getInt("exitCode", -1) to it.getString("output").orEmpty() }
    }

    private val pkg = phone.packageName.also { check(it.matches(Regex("[A-Za-z0-9_.]+"))) }
    private val user get() = phone.user
    private val boot get() = phone.boot
    @Volatile private var currentBootPrepared = false

    val supported: Boolean get() = phone.supported

    fun hasPhonePermissions(): Boolean = phone.hasPhonePermissions()

    fun ready(): Boolean {
        if (!supported || !hasPhonePermissions()) return false
        val preparedHere = currentBootPrepared || boot?.let { it == journal.getString(PREPARED, null) } == true
        return preparedHere && managePermission()
    }

    /** 这次开机里登记过、系统却没把电话交过来:登记已经丢了,下一次拨号前重做(见 [CallRuntime])。 */
    fun forgetRegistration() {
        currentBootPrepared = false
        journal.edit().remove(PREPARED).commit()
    }

    private fun managePermission(): Boolean = phone.managesOngoingCalls()

    private fun packageManagePermission(): Boolean = phone.packageManagePermission()

    fun prepare(helper: IHuangerShell): CallText? = prepare(shell(helper))
    fun rollback(helper: IHuangerShell?): Boolean = rollback(helper?.let(::shell))

    internal fun prepareWith(run: (String) -> Pair<Int, String>?): CallText? = prepare(Shell(run))

    private fun prepare(shell: Shell): CallText? {
        if (!supported) return CallMsg.COMPANION_UNSUPPORTED()
        if (!hasPhonePermissions()) return CallMsg.ALLOW_PHONE_PERMISSION_SYSTEM()
        val original = readOp(shell) ?: return CallMsg.CANNOT_READ_PERMISSION()
        val systemDialer = phone.defaultDialer
            ?: return CallMsg.CANNOT_READ_DIALER()
        val restoreOp = journal.getString(PREVIOUS_OP, null)
        if (original != "allow") {
            if (!journal.edit().putString(PREVIOUS_OP, original).commit()) return CallMsg.CANNOT_SAVE_PERMISSION_RESTORE()
            val change = command(shell, "cmd appops set --user $user $pkg MANAGE_ONGOING_CALLS allow")
            val readBack = if (change == CallTelecomCommandOutcome.OK) readOp(shell) else null
            val failure = if (original == "default" && readBack == "default") {
                prepareDefaultPermission(shell)
            } else {
                change.verificationFailure(readBack, readBack == "allow" && managePermission())
            }
            if (failure != null) {
                rollback(shell)
                return failure
            }
        } else if (!managePermission()) {
            return CallMsg.SYSTEM_DISALLOWS_MANAGE()
        }
        // No public API lists this test override. Reuse external setup when the allow was
        // already granted independently; only remove a registration made by this runtime.
        if (original != "allow" || restoreOp != null || journal.getBoolean(COMPANION, false)) {
            if (!journal.edit().putBoolean(COMPANION, true).commit()) {
                rollback(shell)
                return CallMsg.CANNOT_SAVE_COMPANION_RESTORE()
            }
            if (command(shell, "cmd telecom add-or-remove-call-companion-app $pkg 1") != CallTelecomCommandOutcome.OK) {
                rollback(shell)
                return CallMsg.COMPANION_REJECTED()
            }
        }
        if (phone.defaultDialer != systemDialer) {
            rollback(shell)
            return CallMsg.DIALER_CHANGED()
        }
        if (!journal.edit().putString(PREPARED, boot).commit()) {
            rollback(shell)
            return CallMsg.CANNOT_SAVE_COMPANION()
        }
        currentBootPrepared = true
        return null
    }

    private fun prepareDefaultPermission(shell: Shell): CallText? {
        // In default mode Android can use the package's grant. Some builds keep the app-op
        // at default after appops set while accepting the grant through Package Manager.
        if (!packageManagePermission()) {
            if (!journal.edit().putBoolean(OWNS_PACKAGE_PERMISSION, true).commit()) return CallMsg.CANNOT_SAVE_PERMISSION_RESTORE()
            if (command(shell, "pm grant --user $user $pkg ${Manifest.permission.MANAGE_ONGOING_CALLS}") !=
                CallTelecomCommandOutcome.OK
            ) return CallMsg.DIRECT_GRANT_REJECTED()
        }
        return CallTelecomCommandOutcome.OK.verificationFailure("default", managePermission())
    }

    private fun rollback(shell: Shell?): Boolean {
        currentBootPrepared = false
        val disabled = journal.edit().remove(PREPARED).commit()
        val ownsPackagePermission = journal.getBoolean(OWNS_PACKAGE_PERMISSION, false)
        if (!journal.getBoolean(COMPANION, false) && !journal.contains(PREVIOUS_OP) && !ownsPackagePermission) return disabled
        if (shell == null) return false
        var restored = disabled
        if (journal.getBoolean(COMPANION, false)) {
            if (command(shell, "cmd telecom add-or-remove-call-companion-app $pkg 0") == CallTelecomCommandOutcome.OK) {
                if (!journal.edit().remove(COMPANION).commit()) restored = false
            } else restored = false
        }
        val original = journal.getString(PREVIOUS_OP, null)
        if (original != null) {
            val current = readOp(shell)
            val normalized = if (original == "errored") "deny" else original
            // If the user changed the mode themselves after prepare, keep that newer choice.
            val reverted = current != null && (current != "allow" ||
                (command(shell, "cmd appops set --user $user $pkg MANAGE_ONGOING_CALLS $normalized") == CallTelecomCommandOutcome.OK &&
                    readOp(shell) == original))
            if (reverted) {
                if (!journal.edit().remove(PREVIOUS_OP).commit()) restored = false
            } else restored = false
        }
        if (ownsPackagePermission) {
            val revoked = !packageManagePermission() ||
                (command(shell, "pm revoke --user $user $pkg ${Manifest.permission.MANAGE_ONGOING_CALLS}") ==
                    CallTelecomCommandOutcome.OK && !packageManagePermission())
            if (!revoked || !journal.edit().remove(OWNS_PACKAGE_PERMISSION).commit()) restored = false
        }
        return restored
    }

    private fun readOp(shell: Shell): String? =
        shell.run("cmd appops get --user $user $pkg MANAGE_ONGOING_CALLS")?.takeIf { it.first == 0 }?.second?.let(CallAppOps::previousMode)

    private fun command(shell: Shell, command: String): CallTelecomCommandOutcome {
        val (code, output) = shell.run(command) ?: return CallTelecomCommandOutcome.FAILED
        return CallTelecomCommandOutcome.classify(code, output)
    }

    private companion object {
        const val PREPARED = "prepared_boot"
        const val PREVIOUS_OP = "previous_call_op"
        const val COMPANION = "owns_companion"
        const val OWNS_PACKAGE_PERMISSION = "owns_package_call_permission"
    }
}

/** Only a fixed diagnostic leaves this classifier; shell output is never retained or displayed. */
internal enum class CallTelecomCommandOutcome {
    OK,
    FAILED,
    SHELL_APP_OPS_DENIED;

    val appOpsFailureMessage: CallText
        get() = when (this) {
            SHELL_APP_OPS_DENIED -> CallMsg.ADB_APPOPS_DENIED()
            else -> CallMsg.MANAGE_NOT_GRANTED()
        }

    /** Report the verified post-command state, never raw shell output or a guessed permission. */
    fun verificationFailure(readBack: String?, telecomGranted: Boolean): CallText? = when {
        this != OK -> appOpsFailureMessage
        readBack == "default" && telecomGranted -> null
        readBack in setOf("default", "ignore", "deny", "errored", "foreground") ->
            CallMsg.READBACK_MISMATCH(readBack.orEmpty())
        readBack != "allow" -> CallMsg.READBACK_FAILED()
        !telecomGranted -> CallMsg.TELECOM_NOT_GRANTED()
        else -> null
    }

    companion object {
        private val shellAppOpsDenied = Regex(
            """(?im)^\h*(?:java\.lang\.)?SecurityException:\h*uid\h+2000\h+does not have\h+android\.permission\.MANAGE_APP_OPS_MODES\b""",
        )
        private val commandError = Regex(
            """(?im)^\s*(unknown command|error[: ]|command\[.*]\s*:\s*error|exception|permission denial|securityexception)""",
        )

        fun classify(exitCode: Int, output: String): CallTelecomCommandOutcome = when {
            shellAppOpsDenied.containsMatchIn(output) -> SHELL_APP_OPS_DENIED
            exitCode != 0 || commandError.containsMatchIn(output) -> FAILED
            else -> OK
        }
    }
}
