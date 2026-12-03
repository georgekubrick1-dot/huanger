package ai.xianhuang.agent.cap.phone.shell

import java.io.File

/**
 * 被 Huanger 静音的 App → 静音前的 PLAY_AUDIO 模式,同时落在文件里:内置助手进程在静音中被杀、
 * 手机重启后,下次启动靠这份记录把声音还回去。静音时记、恢复成功后删;文件读写失败时退回只在内存里记。
 * 只有记录里的包会被恢复,别人设的值一概不碰。记录的键见 [AppAudioKey]:另一份用户里的那份单独一项。
 */
class AudioMuteLedger(private val file: File?) {
    private val modes = LinkedHashMap<String, String>()

    init {
        val text = runCatching { file?.takeIf { it.isFile }?.readText() }.getOrNull().orEmpty()
        modes.putAll(parse(text))
    }

    fun contains(packageName: String): Boolean = packageName in modes
    operator fun get(packageName: String): String? = modes[packageName]
    fun packages(): List<String> = modes.keys.toList()

    fun put(packageName: String, mode: String) {
        modes[packageName] = mode
        save()
    }

    fun remove(packageName: String) {
        if (modes.remove(packageName) != null) save()
    }

    /** 把记录里的每个包恢复成 [restoreMode];[write] 返回 true 才删记录,失败的留着下次再试。返回是否全部恢复。 */
    fun restoreAll(write: (packageName: String, mode: String) -> Boolean): Boolean {
        packages().forEach { pkg -> if (write(pkg, restoreMode(modes.getValue(pkg)))) remove(pkg) }
        return modes.isEmpty()
    }

    private fun save() {
        val f = file ?: return
        runCatching {
            if (modes.isEmpty()) {
                f.delete()
            } else {
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(format(modes))
                if (!tmp.renameTo(f)) error("rename failed")
            }
        }
    }

    companion object {
        /**
         * 静音时写的 PLAY_AUDIO 模式。deny(MODE_ERRORED)让 App 的音频起不来、不占音频焦点;
         * 0.7.0.x 及以前用 ignore,只把声音压掉,App 仍持有焦点,会打断或压低用户正在听的声音。
         * 旧版本静音中途升级的:记录里存的是静音前的原值(不是 ignore),新版本启动时照记录恢复;
         * 已在记录里的包再静音时不重读原值,不会把旧版本的 ignore 当成原值。
         */
        const val MUTED_MODE = "deny"

        /**
         * 只拦 PLAY_AUDIO 不够:App 起播前照样调 requestAudioFocus,系统照样把焦点给它,
         * 用户在主屏听的音乐收到 AUDIOFOCUS_LOSS 就暂停了(0.7.1 vivo V2357A 真机:i 音乐被抖音打断)。
         * 系统发焦点前看的是另一项 TAKE_AUDIO_FOCUS,不是 allow 就拒(AUDIOFOCUS_REQUEST_FAILED)。
         * 所以静音时这项一起设成 [FOCUS_MUTED_MODE],原值单独一份记录([FOCUS_OP] 的),恢复时一起还原。
         */
        const val FOCUS_OP = "TAKE_AUDIO_FOCUS"
        const val FOCUS_MUTED_MODE = "ignore"
        const val PLAY_OP = "PLAY_AUDIO"

        private val LINE = Regex("""([A-Za-z0-9_.]+(?:@[0-9]+)?) ([a-z_]+)""")

        /**
         * 恢复时写回的模式。原来明确是 allow/ignore/deny 等的照原样写回;没设置过(解析出 default)的写 allow:
         * 安卓里音频系统只认 PLAY_AUDIO 为 allow 才放声音,显式的 default 会让 App 一直没声音,
         * 而没设置过时系统取的默认值本来就是 allow,写 allow 后 `appops get` 也回到「没设置」。
         * 记录里出现 default 只有两种来源:静音前没设置过,或旧版本写坏后又被记下,两种改成 allow 都不会误伤。
         */
        fun restoreMode(prior: String?): String = if (prior.isNullOrEmpty() || prior == "default") "allow" else prior

        /** `appops get <pkg> PLAY_AUDIO` 的输出:"PLAY_AUDIO: deny; time=..." → "deny";"No operations." → null(没设置过)。 */
        fun parseSetMode(output: String, op: String = PLAY_OP): String? =
            output.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("$op:") }
                ?.let { MODE.find(it.substring(op.length + 1))?.groupValues?.get(1) }

        private val MODE = Regex("""^\s*([a-z_]+)""")

        internal fun format(modes: Map<String, String>): String = modes.entries.joinToString("") { "${it.key} ${it.value}\n" }

        internal fun parse(text: String): Map<String, String> =
            text.lineSequence().mapNotNull { LINE.matchEntire(it.trim())?.destructured }
                .associate { (pkg, mode) -> pkg to mode }
    }
}

/**
 * 一项静音的键。PLAY_AUDIO 按「包 + 用户」分开设:本来那份(Huanger 所在用户里的)就是包名,
 * 装在另一份用户里的那份(分身、工作资料)是「包名@用户编号」,两份各记各的原值、各自恢复。
 */
object AppAudioKey {
    private val KEY = Regex("""([A-Za-z0-9_.]+)(?:@([0-9]+))?""")

    /** [user] 为空是本来那份。 */
    fun of(packageName: String, user: Int?): String = if (user == null) packageName else "$packageName@$user"

    /** 拆回(包名, 用户);本来那份用户为空。不合格式的为 null。 */
    fun parse(key: String): Pair<String, Int?>? =
        KEY.matchEntire(key)?.destructured?.let { (pkg, user) -> pkg to user.takeIf { it.isNotEmpty() }?.toIntOrNull() }
}

/**
 * 静音时连带拦住音频焦点([AudioMuteLedger.FOCUS_OP]),不让被静音的 App 打断用户在主屏听的声音。
 * [appops] 对这一项执行一次 appops:mode 为 null 是 get,否则 set 成 mode;返回 (退出码, 输出)。
 */
object AudioFocusMute {
    /** 记下原值(只在第一次)后设成 [AudioMuteLedger.FOCUS_MUTED_MODE]。读不到原值就不改。返回是否已设上。 */
    fun mute(ledger: AudioMuteLedger, key: String, appops: (mode: String?) -> Pair<Int, String>): Boolean {
        if (!ledger.contains(key)) {
            val (code, out) = appops(null)
            if (code != 0) return false
            ledger.put(key, AudioMuteLedger.parseSetMode(out, AudioMuteLedger.FOCUS_OP) ?: "default")
        }
        return appops(AudioMuteLedger.FOCUS_MUTED_MODE).first == 0
    }

    /** 还原 [mute] 改过的;没记录的不碰(视为已还原)。失败的留在记录里。 */
    fun restore(ledger: AudioMuteLedger, key: String, appops: (mode: String?) -> Pair<Int, String>): Boolean {
        if (!ledger.contains(key)) return true
        if (appops(AudioMuteLedger.restoreMode(ledger[key])).first != 0) return false
        ledger.remove(key)
        return true
    }
}
