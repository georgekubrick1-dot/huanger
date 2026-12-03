package ai.xianhuang.agent.core.account

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * 按账号封存个人数据的状态机。
 *
 * 封存和解开都只在进程刚起来、任何存储还没读进内存时做([onStartup]):退出登录、登录后要解开时记下待办,
 * 由 App 重启一次进程来完成。这样不会有内存里的旧状态把文件写回去。
 *
 * - 本机明文属于谁记在 [State.plainOwner](账号哈希)。只有明文属于 X、且本机有 X 的包装钥时才为 X 封存;
 *   否则一律保持 0.6.10 的行为(明文留着,不删),绝不把别人的明文封进 X 的包。
 * - 封存失败(含打包后又被改动的文件)保留明文和包装钥,下次启动重试。
 * - 解开只在明文属于 X 或没有归属时做;解不开(DEK 不对、包坏了)保留封存包。
 * - 0.6.10 升级上来:已登录 → 明文归当前账号;没登录但本机有个人数据 → [State.legacy],第一次登录时问用户归入还是删除。
 */
class AccountVault(
    private val root: File,
    private val stateDir: File,
    private val wrap: KeyWrap,
    private val entries: List<String>,
    private val clearEntries: List<String>,
    private val log: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val sealer: AccountSeal = AccountSeal(root, clock = clock),
) {
    /** 本机包装 DEK 的钥匙(Android 上是每账号一把 Keystore 钥)。 */
    interface KeyWrap {
        fun wrap(account: String, dek: ByteArray): ByteArray
        fun unwrap(account: String, data: ByteArray): ByteArray
        /** 删掉这个账号的本机包装钥(Keystore 别名)。 */
        fun forget(account: String)
    }

    @Serializable
    data class State(
        val v: Int = 1,
        val plainOwner: String? = null,
        val legacy: Boolean = false,
        val pendingSeal: String? = null,
        val pendingUnseal: String? = null,
        /** 用户选了删除之前的记录:下次启动时删掉明文,归属给这个账号。 */
        val pendingDiscard: String? = null,
        /**
         * 防循环保险丝:开始封存/解开前记下账号,做完(成功或失败)清掉。启动时还在说明上次做到一半进程被杀了,
         * 就放弃这次待办(封存包、dek.bin、包装钥都留着),免得每次启动都从头再来、App 永远打不开。
         * 旧版本的状态里没有这两个字段,按 null(没有尝试标记)处理。
         */
        val sealing: String? = null,
        val unsealing: String? = null,
        /**
         * 这次待办已经开始过几次(0.7.2.8 起封存/解开在后台线程做,不再因主线程卡住被杀)。中途被杀(用户划掉、
         * 系统回收)时还没到 [MAX_ATTEMPTS] 就接着重做:封存包要解完才删、暂存目录每次重建、已放回的同内容文件跳过,
         * 重做无害;到了上限才按保险丝放弃待办。旧状态里没有这个字段,按 0 算。
         */
        val attempts: Int = 0,
    )

    sealed interface Startup {
        data object Nothing : Startup
        data class Sealed(val account: String, val files: Int, val ms: Long) : Startup
        data class Unsealed(val account: String, val files: Int, val conflicts: Int, val ms: Long) : Startup
        data class Failed(val account: String, val what: String, val reason: String) : Startup
    }

    /** 登录(拿到 DEK)之后该做什么。 */
    enum class AfterLogin { Nothing, Restart, AskClaim }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val stateFile = File(stateDir, "state.json")

    @Volatile private var cached: State? = null

    @Synchronized fun state(): State = cached ?: (runCatching { json.decodeFromString(State.serializer(), stateFile.readText()) }
        .getOrNull() ?: State()).also { cached = it }

    @Synchronized private fun save(s: State) {
        cached = s
        stateDir.mkdirs()
        val tmp = File(stateDir, "state.json.tmp")
        tmp.writeText(json.encodeToString(State.serializer(), s))
        if (!tmp.renameTo(stateFile)) { stateFile.writeText(tmp.readText()); tmp.delete() }
    }

    private fun dir(account: String) = File(stateDir, account)
    private fun wrapFile(account: String) = File(dir(account), "dek.bin")

    fun hasKey(account: String): Boolean = wrapFile(account).isFile
    fun hasBundles(account: String): Boolean = sealer.hasBundles(dir(account))

    /**
     * 进程刚起来时调(主进程、读任何存储之前)。[signedIn] 给出此刻已登录账号的哈希(没登录为 null);
     * 要解密账号文件,只在第一次运行或有待解开时才调。失败一律清掉待办(不会每次启动都重来),明文不动。
     */
    @Synchronized fun onStartup(signedIn: () -> String?): Startup {
        var s = if (stateFile.isFile) state() else firstRun(signedIn())
        // 上次封存/解开做到一半被杀:还没到上限就接着做(重做无害,见 [State.attempts]);到了上限按保险丝放弃
        val tries = if (s.sealing != null || s.unsealing != null) s.attempts else 0
        if ((s.sealing != null || s.unsealing != null) && tries < MAX_ATTEMPTS) {
            log("${if (s.sealing != null) "seal" else "unseal"} ${s.sealing ?: s.unsealing} was interrupted last start; resuming (attempt ${tries + 1})")
            s = s.copy(sealing = null, unsealing = null, attempts = 0)
        }
        // 保险丝:同一待办已被杀了 MAX_ATTEMPTS 次,这次不再重来;数据一律不删
        var interrupted: Startup? = null
        if (s.sealing != null || s.unsealing != null) {
            s.sealing?.let { x ->
                log("seal $x was interrupted last start; dropping pendingSeal, plaintext/bundles/key kept")
                interrupted = Startup.Failed(x, "seal", "interrupted last start")
            }
            s.unsealing?.let { x ->
                log("unseal $x was interrupted last start; dropping pendingUnseal, bundles/key kept")
                interrupted = Startup.Failed(x, "unseal", "interrupted last start")
            }
            s = s.copy(
                pendingSeal = if (s.sealing != null) null else s.pendingSeal,
                pendingUnseal = if (s.unsealing != null) null else s.pendingUnseal,
                sealing = null, unsealing = null, attempts = 0,
            )
            save(s)
        }
        s.pendingDiscard?.let { x ->
            sealer.delete(entries)
            sealer.delete(clearEntries)
            s = s.copy(pendingDiscard = null, legacy = false, plainOwner = x)
            save(s)
        }
        s.pendingSeal?.let { x ->
            val t0 = clock()
            if (s.plainOwner != null && s.plainOwner != x) {
                // 明文不是 X 的(X 的数据从没归属到本机明文),不能替它封别人的明文
                save(s.copy(pendingSeal = null)); sealer.delete(clearEntries)
                return Startup.Failed(x, "seal", "plaintext belongs to another account")
            }
            val dek = runCatching { wrap.unwrap(x, wrapFile(x).readBytes()) }.getOrNull()
            if (dek == null) {
                log("seal $x: no local key; keeping plaintext (0.6.10 behaviour)")
                save(s.copy(pendingSeal = null)); sealer.delete(clearEntries)
                return Startup.Failed(x, "seal", "no local key")
            }
            var files = 0
            var kept: List<String> = emptyList()
            // 下面每个出口都用 s.copy(...) 存盘,s 里没有 sealing,标记随之清掉
            save(s.copy(sealing = x, attempts = tries + 1))
            for (attempt in 0 until 2) {
                when (val r = sealer.seal(dek, x, entries, dir(x))) {
                    is AccountSeal.SealResult.Sealed -> { files += r.files; kept = r.kept }
                    is AccountSeal.SealResult.Failed -> {
                        log("seal $x failed: ${r.reason}")
                        save(s.copy(pendingSeal = null))
                        return Startup.Failed(x, "seal", r.reason)
                    }
                }
                if (kept.isEmpty()) break
            }
            if (kept.isNotEmpty()) {
                // 已封进包里的照常删了;还在变的几个留明文(下次退出时再封)。包装钥留着,这个账号的包还解得开
                save(s.copy(pendingSeal = null))
                return Startup.Failed(x, "seal", "files kept changing: ${kept.size}")
            }
            // 封存成功:删本机包装钥(没有服务端的 DEK 就解不开了),清掉可再生的缓存
            wrapFile(x).delete()
            runCatching { wrap.forget(x) }
            sealer.delete(clearEntries)
            s = s.copy(pendingSeal = null, plainOwner = null)
            save(s)
            return Startup.Sealed(x, files, clock() - t0)
        }
        s.pendingUnseal?.let { x ->
            val t0 = clock()
            // 待解开只在 X 登录后记下,退出登录([onSignedOut])会清掉;这里不再读账号文件(那会提前把设置读进内存)
            if (s.plainOwner != null && s.plainOwner != x) {
                save(s.copy(pendingUnseal = null))
                return Startup.Failed(x, "unseal", "not signed in as owner")
            }
            val dek = runCatching { wrap.unwrap(x, wrapFile(x).readBytes()) }.getOrNull()
                ?: return Startup.Failed(x, "unseal", "no local key").also { save(s.copy(pendingUnseal = null)) }
            // 下面每个出口都用 s.copy(...) 存盘,s 里没有 unsealing,标记随之清掉
            save(s.copy(unsealing = x, attempts = tries + 1))
            return when (val r = sealer.unseal(dek, x, dir(x))) {
                is AccountSeal.UnsealResult.Restored -> {
                    save(s.copy(pendingUnseal = null, plainOwner = x))
                    Startup.Unsealed(x, r.files, r.conflicts.size, clock() - t0)
                }
                AccountSeal.UnsealResult.Nothing -> { save(s.copy(pendingUnseal = null, plainOwner = x)); Startup.Nothing }
                is AccountSeal.UnsealResult.Failed -> {
                    log("unseal $x failed: ${r.reason}")
                    // 封存包留着;本机这份(可能是错的)DEK 包装删掉,下次登录重新向服务端取
                    wrapFile(x).delete()
                    save(s.copy(pendingUnseal = null))
                    Startup.Failed(x, "unseal", r.reason)
                }
            }
        }
        return interrupted ?: Startup.Nothing
    }

    private fun firstRun(signedIn: String?): State {
        val s = when {
            signedIn != null -> State(plainOwner = signedIn)
            sealer.anyFiles(entries) -> State(legacy = true)
            else -> State()
        }
        save(s)
        return s
    }

    /**
     * 登录成功、DEK 已到手后调(可以在后台线程)。保存本机包装,决定要不要重启解开或问用户。
     * [dek] 为 null 表示这次没取到(断网、老后端):什么都不改,下次启动再试。
     */
    @Synchronized fun onSignedIn(account: String, dek: ByteArray?): AfterLogin {
        if (dek != null && dek.size == AccountSeal.KEY_BYTES && !hasKey(account)) {
            dir(account).mkdirs()
            val tmp = File(dir(account), "dek.bin.tmp")
            tmp.writeBytes(wrap.wrap(account, dek))
            if (!tmp.renameTo(wrapFile(account))) { wrapFile(account).writeBytes(tmp.readBytes()); tmp.delete() }
        }
        val s = state()
        if (s.pendingSeal != null) return AfterLogin.Restart  // 上一个账号还没封好:重启先封,再接着登录这个
        if (s.legacy && s.plainOwner == null) return AfterLogin.AskClaim
        if (s.plainOwner != null && s.plainOwner != account) {
            // 上一个账号的明文没封成(它退出时本机没有包装钥,如登录时断网没取到 DEK):和 0.6.10 升级上来的旧记录一样
            // 问用户归入还是删除,不直接混进来;否则这个账号的定时任务、云同步会一直被「明文不是你的」挡掉(回归 0.6.11-18)
            save(s.copy(legacy = true, plainOwner = null))
            return AfterLogin.AskClaim
        }
        if (hasBundles(account) && hasKey(account)) {
            save(s.copy(pendingUnseal = account, plainOwner = s.plainOwner))
            return AfterLogin.Restart
        }
        if (s.plainOwner == null) save(s.copy(plainOwner = account))
        return AfterLogin.Nothing
    }

    /** 用户选了「归入这个账号」:明文归它;它自己还有封存包的话重启解开(同名文件两份都留)。 */
    @Synchronized fun claimLegacy(account: String): AfterLogin {
        val s = state().copy(legacy = false, plainOwner = account)
        return if (hasBundles(account) && hasKey(account)) { save(s.copy(pendingUnseal = account)); AfterLogin.Restart }
        else { save(s); AfterLogin.Nothing }
    }

    /** 用户选了「删除」:重启进程时删掉之前留下的个人数据(用户明确选择),然后归这个账号。 */
    @Synchronized fun discardLegacy(account: String): AfterLogin {
        val s = state()
        save(s.copy(legacy = false, pendingDiscard = account,
            pendingUnseal = if (hasBundles(account) && hasKey(account)) account else null))
        return AfterLogin.Restart
    }

    /** 退出登录时调:记下待封存,App 随后重启进程。明文不属于这个账号(兜底状态)时什么都不记。 */
    @Synchronized fun onSignedOut(account: String): Boolean {
        val s = state().copy(pendingUnseal = null).also(::save)
        if (s.plainOwner != account || !hasKey(account)) {
            // 明文不是它的,或没有本机包装钥(没取到 DEK):明文留着,即 0.6.10 的行为
            log("sign out $account: plaintext owner ${s.plainOwner}, key ${hasKey(account)}; not sealing")
            return false
        }
        save(s.copy(pendingSeal = account))
        return true
    }

    /** 有没有要重启进程才能完成的封存或解开。 */
    fun needsRestart(): Boolean = state().let { it.pendingSeal != null || it.pendingUnseal != null || it.pendingDiscard != null }

    /** 明文是不是这个账号的(定时任务、云同步执行前查)。没记过归属的老状态按是算。 */
    fun plainBelongsTo(account: String?): Boolean {
        val s = state()
        if (account == null) return false
        return s.plainOwner == null && !s.legacy || s.plainOwner == account
    }

    /**
     * 这次启动 [onStartup] 有没有要动文件的活(封存、解开、删除、首次运行认归属、上次没做完)。
     * 只读 state.json(几百字节);有活时 App 把 [onStartup] 放到后台线程做,主线程不等。
     */
    fun hasStartupWork(): Boolean {
        if (!stateFile.isFile) return true
        val s = state()
        return s.pendingSeal != null || s.pendingUnseal != null || s.pendingDiscard != null || s.sealing != null || s.unsealing != null
    }

    companion object {
        /** 同一封存/解开待办最多开始几次;第几次还被杀就按保险丝放弃(数据都留着)。 */
        const val MAX_ATTEMPTS = 2

        /** 账号 id → 目录名、Keystore 别名用的哈希(不在路径里露出账号 id)。 */
        fun hash(accountId: String): String =
            MessageDigest.getInstance("SHA-256").digest(("xh-acct:" + accountId).toByteArray())
                .take(12).joinToString("") { "%02x".format(it) }
    }
}
