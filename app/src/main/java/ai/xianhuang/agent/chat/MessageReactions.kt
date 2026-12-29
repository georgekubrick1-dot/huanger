package ai.xianhuang.agent.chat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 晃儿给用户每句话点的表情(0.7.2.12,见 [ai.xianhuang.agent.core.react.MessageReaction])。
 * 按对话、按这句话的原文(去掉首尾空白)记;同一对话里一字不差的两句话共用一个表情。
 */
interface MessageReactions {
    /** 对话 id → (原文 → 表情)。只含已 [ensure] 过、或这次进程里点过表情的对话。 */
    val all: StateFlow<Map<String, Map<String, String>>>

    /** 打开对话时读一次落盘的表情。 */
    fun ensure(conversationId: String)

    /** 用户在 [conversationId] 里说了 [text]:挑一个表情记下(已有就不再挑;开关关着时不挑)。 */
    fun react(conversationId: String, text: String)

    /** 删对话时一起删掉它的表情(内存和文件)。 */
    fun forget(conversationId: String) {}

    /** 设置里「晃儿给我的话回表情」;关着时不挑新的,界面也不画角标。 */
    val enabled: StateFlow<Boolean>
}

/** 不点表情(测试、没注入时)。 */
object NoReactions : MessageReactions {
    override val all: StateFlow<Map<String, Map<String, String>>> = MutableStateFlow(emptyMap())
    override val enabled: StateFlow<Boolean> = MutableStateFlow(false)
    override fun ensure(conversationId: String) {}
    override fun react(conversationId: String, text: String) {}
}

/** 每个对话一个小 JSON 文件(`<dir>/<对话>.json`)。挑表情、读写文件都在 [scope] 里做,不挡界面。 */
class ReactionBook(
    private val dir: File,
    private val scope: CoroutineScope,
    private val pick: suspend (conversationId: String, text: String) -> String,
    initiallyEnabled: Boolean = true,
    /** 开关改了存到哪儿(设置项)。 */
    private val saveEnabled: (Boolean) -> Unit = {},
) : MessageReactions {
    private val on = MutableStateFlow(initiallyEnabled)
    override val enabled: StateFlow<Boolean> = on.asStateFlow()

    fun setEnabled(value: Boolean) {
        on.value = value
        saveEnabled(value)
    }

    private val state = MutableStateFlow<Map<String, Map<String, String>>>(emptyMap())
    override val all: StateFlow<Map<String, Map<String, String>>> = state.asStateFlow()
    private val loaded = HashSet<String>()
    private val pending = HashSet<String>()

    override fun ensure(conversationId: String) {
        if (!claim(loaded, conversationId)) return
        scope.launch {
            val saved = read(conversationId)
            if (saved.isNotEmpty()) state.update { it + (conversationId to (saved + it[conversationId].orEmpty())) }
        }
    }

    override fun react(conversationId: String, text: String) {
        if (!on.value) return
        val key = key(text)
        if (key.isEmpty() || state.value[conversationId]?.containsKey(key) == true) return
        if (!claim(pending, "$conversationId\u0000$key")) return
        ensure(conversationId)
        scope.launch {
            try {
                val emoji = pick(conversationId, key)
                if (synchronized(gone) { conversationId in gone }) return@launch
                state.update { it + (conversationId to (it[conversationId].orEmpty() + (key to emoji))) }
                write(conversationId, state.value[conversationId].orEmpty())
            } finally {
                synchronized(pending) { pending.remove("$conversationId\u0000$key") }
            }
        }
    }

    override fun forget(conversationId: String) {
        synchronized(gone) { gone += conversationId }
        state.update { it - conversationId }
        scope.launch { deleteFile(conversationId) }
    }

    /** 删掉了的对话:之后迟到的挑选结果不再写回来。 */
    private val gone = HashSet<String>()

    @Synchronized
    private fun deleteFile(conversationId: String) {
        runCatching { file(conversationId).delete() }
    }

    private fun claim(set: HashSet<String>, k: String) = synchronized(set) { set.add(k) }

    private fun file(conversationId: String) = File(dir, conversationId.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json")

    private fun read(conversationId: String): Map<String, String> = runCatching {
        file(conversationId).takeIf { it.isFile }?.readText()?.let { JSON.decodeFromString(SER, it) }
    }.getOrNull().orEmpty()

    @Synchronized
    private fun write(conversationId: String, map: Map<String, String>) {
        runCatching {
            dir.mkdirs()
            val f = file(conversationId)
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeText(JSON.encodeToString(SER, map))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    companion object {
        fun key(text: String) = text.trim()
        private val JSON = Json { ignoreUnknownKeys = true }
        private val SER = MapSerializer(String.serializer(), String.serializer())
    }
}
