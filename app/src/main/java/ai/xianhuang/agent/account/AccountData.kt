package ai.xianhuang.agent.account

import ai.xianhuang.agent.core.account.AccountStartup
import ai.xianhuang.agent.core.account.AccountVault
import ai.xianhuang.agent.settings.AesGcmKeyCipher
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * 按账号封存个人数据的 App 接线。
 *
 * - 每个账号的数据密钥(DEK)在服务端(`GET /me/data-key`);本机用 Keystore 钥 `huanger-acct-<账号哈希>` 包一层存在
 *   `no_backup/accounts/<哈希>/dek.bin`,离线也能用。
 * - 退出登录:记下待封存 → 重启进程 → [onProcessStart] 在任何存储读进内存之前封存、删本机包装钥、清缓存。
 * - 登录:取回 DEK → 这个账号有封存包就重启进程 → [onProcessStart] 解开还原。
 * - 封存/解开的任何失败都保留明文或封存包(0.6.10 的行为),见 [AccountVault]。
 */
object AccountData {
    private const val TAG = "AccountData"
    private const val ALIAS_PREFIX = "huanger-acct-"

    /** 按账号封存的个人数据(相对 dataDir;`*` 结尾按前缀匹配)。 */
    val SEALED: List<String> = listOf(
        // 对话与输入
        "files/conversations", "files/conversations-reactions", "files/chat_drafts", "files/sandbox/work",
        // 记忆、画像、技能、知识
        "files/memory", "files/memory_settings.json", "files/task_memory", "files/skills", "files/knowledge/app-drafts", "files/personal",
        // 定时任务、跟进、运行记录、Trace
        "files/triggers-v3.json*", "files/agenda.json*", "files/super-agenda-v1.json*", "files/follow-ups-v1.json*",
        "files/runs-v3.json*", "files/outbox-v3.json*", "files/children-v3.json*",
        "databases/remote-tasks.db*", "files/runs", "files/run-metrics.jsonl*", "no_backup/harness-traces",
        "files/biz/cards", "files/usage-v1.json*",
        // 路书
        "files/playways", "files/lushu/screens", "files/lushu/labels.json",
        // 密码箱、凭证、设置
        "no_backup/vault", "files/settings", "files/approvals.json*", "files/app-access.json*",
        "files/huanger/conversations-purged",
        // 网页(浏览记录、登录过的网站)
        "files/web",
        // SharedPreferences 里的个人项
        "shared_prefs/task_recovery.xml", "shared_prefs/lushu-prefs.xml", "shared_prefs/lushu-ask.xml",
        "shared_prefs/lushu-level.xml", "shared_prefs/lushu-consent.xml",
        "shared_prefs/record-cloud-v1.xml", "shared_prefs/record-cloud-fingerprints-v1.xml", "shared_prefs/record-cloud-pulled-v1.xml",
        "shared_prefs/onboarding.xml", "shared_prefs/dev_reports.xml",
    )

    /** 退出时清除的(可再生的缓存、临时文件)。 */
    val CLEARED: List<String> = listOf(
        "files/conversations/current", "files/sandbox/skills", "files/sandbox/skills.sha256",
        "cache/proot-tmp", "cache/webupload", "cache/attach", "cache/rn-picks", "cache/rn-cache",
        "shared_prefs/huanger_account.xml", "shared_prefs/membership.xml",
    )

    @Volatile private var vault: AccountVault? = null

    fun vault(context: Context): AccountVault = vault ?: synchronized(this) {
        vault ?: run {
            val root = File(context.applicationInfo.dataDir)
            AccountVault(root, File(context.noBackupFilesDir, "accounts"), KeystoreWrap, SEALED, CLEARED,
                log = { Log.w(TAG, it) }).also { vault = it }
        }
    }

    @Volatile private var startup: AccountStartup? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /**
     * 主进程刚起来、任何存储还没读进内存时调([ai.xianhuang.agent.HuangerApp.onCreate] 第一行)。
     *
     * 0.7.2.8 起:有封存/解开/删除要做时放到后台线程做(大封存包解开要几十秒,以前在主线程上做,
     * 冷启动 ANR、被系统杀,下次再来一遍)。做完之前 [ready] 为 false:App 其余的启动步骤、对话页、
     * 读个人数据的服务和广播都挂在 [whenReadyOnMain] / [await] 上,界面只显示「正在准备」,不会读到解到一半的文件。
     * 没有要做的事(绝大多数启动)时当场在调用线程做完,和以前一样。失败只写日志,不影响启动。
     */
    fun onProcessStart(context: Context, signedInAccount: () -> String?) {
        val v = runCatching { vault(context) }.getOrNull()
        val work = runCatching { v?.hasStartupWork() == true }.getOrDefault(false)
        val s = AccountStartup({
            val t0 = SystemClock.elapsedRealtime()
            val r = v?.onStartup { signedInAccount()?.let(AccountVault::hash) } ?: AccountVault.Startup.Nothing
            // 线程名写进日志:真机核对解包不在 main 上
            if (r !is AccountVault.Startup.Nothing || work) {
                Log.i(TAG, "startup: $r in ${SystemClock.elapsedRealtime() - t0}ms on ${Thread.currentThread().name}")
            }
            r
        }, log = { msg, e -> Log.e(TAG, msg, e) })
        startup = s
        if (work) {
            Log.i(TAG, "startup has seal/unseal work: running in background")
            s.start { r -> Thread(r, "account-data-startup").apply { priority = Thread.NORM_PRIORITY }.start() }
        } else {
            s.start { it.run() }
        }
    }

    /** 启动时的封存/解开做完了(或本来就没有要做的)。没调过 [onProcessStart] 的进程(跳板进程)按做完算。 */
    val ready: Boolean get() = startup?.let { it.ready && appContinued } ?: true

    /**
     * 应用自己依赖个人数据的那段初始化([appContinue])开始跑了没有。封存/解开在后台线程做完的那一刻,
     * 这段初始化还排在主线程队列里;只看后台做完就放行的话,界面会抢在它前面画(0.7.3.2 真机:全新安装首次启动必崩,
     * `UiText.source is not installed`)。所以 [ready] 要两样都满足。
     */
    @Volatile private var appContinued = false

    /** 只给 Application 用:封存/解开做完后在主线程接着做应用初始化(没活时当场做),并从这一刻起算 [ready]。 */
    fun continueAppOnMain(appContinue: () -> Unit) {
        val run = { appContinued = true; appContinue() }
        val s = startup ?: return run()
        if (s.ready && Looper.myLooper() == Looper.getMainLooper()) return run()
        s.whenReady { main.post(run) }
    }

    /** 做完后在主线程回调;已做完时当场回调。后台刚做完、应用初始化还在排队时,排到它后面再回调。 */
    fun whenReadyOnMain(callback: () -> Unit) {
        val s = startup ?: return callback()
        if (s.ready && Looper.myLooper() == Looper.getMainLooper()) {
            if (appContinued) callback() else main.post(callback)
            return
        }
        s.whenReady { main.post(callback) }
    }

    /** 后台线程里等做完,最多 [timeoutMs];做完返回 true。主线程上不要调。 */
    fun await(timeoutMs: Long): Boolean {
        val s = startup ?: return true
        return s.await(timeoutMs) != null
    }

    /** 当前登录账号能不能用本机明文(定时任务、云同步执行前查)。 */
    fun plainIsOurs(context: Context, accountId: String?): Boolean =
        accountId != null && runCatching { vault(context).plainBelongsTo(AccountVault.hash(accountId)) }.getOrDefault(true)

    /** 登录成功、DEK 已取回(或取不到为 null)后调,在后台线程。 */
    fun afterSignIn(context: Context, accountId: String, dek: ByteArray?): AccountVault.AfterLogin =
        runCatching { vault(context).onSignedIn(AccountVault.hash(accountId), dek) }
            .onFailure { Log.e(TAG, "after sign in failed", it) }.getOrDefault(AccountVault.AfterLogin.Nothing)

    /** 退出登录、本机账号文件删掉之后调。要封存就返回 true,调用方随后 [restart]。 */
    fun afterSignOut(context: Context, accountId: String): Boolean =
        runCatching { vault(context).onSignedOut(AccountVault.hash(accountId)) }
            .onFailure { Log.e(TAG, "after sign out failed", it) }.getOrDefault(false)

    fun claim(context: Context, accountId: String) = vault(context).claimLegacy(AccountVault.hash(accountId))
    fun discard(context: Context, accountId: String) = vault(context).discardLegacy(AccountVault.hash(accountId))

    /**
     * 重启进程完成封存或解开:交给跳板进程结束本进程、重新打开主界面。界面上表现为闪一下回到首页。
     * 调用前应已停掉任务、撤掉闹钟。
     */
    fun restart(context: Context) {
        val app = context.applicationContext
        // 跳板进程起来后杀掉本进程、再打开主界面;起不来(极少见)就只结束本进程,下次打开 App 时照样完成
        val ok = runCatching {
            app.startActivity(Intent(app, RestartActivity::class.java).putExtra(RestartActivity.EXTRA_PID, Process.myPid())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!ok) Process.killProcess(Process.myPid())
    }

    /** 每个账号一把 Keystore 钥包 DEK;退出时删掉它。 */
    private object KeystoreWrap : AccountVault.KeyWrap {
        private fun key(account: String, create: Boolean): SecretKey? {
            val alias = ALIAS_PREFIX + account
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(alias, null) as? SecretKey)?.let { return it }
            if (!create) return null
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build())
                generateKey()
            }
        }

        override fun wrap(account: String, dek: ByteArray): ByteArray = AesGcmKeyCipher { key(account, true)!! }.encrypt(dek)
        override fun unwrap(account: String, data: ByteArray): ByteArray =
            AesGcmKeyCipher { key(account, false) ?: error("no keystore key") }.decrypt(data)
        override fun forget(account: String) {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS_PREFIX + account)
        }
    }
}
