package ai.xianhuang.agent.ui

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 对话流里一张「没有执行层来回记录」的可交互卡(换任务、断点继续、暂停、密码箱)发出过一次的记录:
 * 第一次出现的时刻([at],决定它在对话流里的位置,之后不变)和结局([picked] 选了第几项 / [outcome] 点了什么)。
 * 提问、花钱确认、接管、先问用户这几种由执行层的 [ai.xianhuang.agent.core.agent.Interaction] 记着,不走这里。
 */
@Serializable
data class CardRecord(
    val id: String,
    val conversationId: String,
    /** switch / recover / paused / vault。 */
    val kind: String,
    val at: Long,
    val question: String = "",
    val detail: String? = null,
    val options: List<String> = emptyList(),
    /** 选中的选项下标;没选(超时、任务先停了、被别的话顶掉)为 null。 */
    val picked: Int? = null,
    /** 不是选项的结局(暂停卡上点的「继续」「取消任务」);没有为 null。 */
    val outcome: String? = null,
    /** 已经有了结局(点过了,或这张卡已经不再等你):只读。 */
    val closed: Boolean = false,
    /**
     * 关上的时刻(毫秒);没关或 0.6.18 之前记下的为 0。
     * 收成一行的那几种(接管交回后的「你已交回，晃儿继续」)按它排进对话流:那一行说的是交回那一刻的事,
     * 之后晃儿的回复、卡片都排在它下面(0.6.18.1:原来挂在一轮末尾,一直停在最底下)。
     */
    val closedAt: Long = 0L,
)

/**
 * 这类卡共用的一层(纯逻辑,单测见 CardLedgerTest):[open] 第一次出现时记下时刻,之后同一个 id 再 open 不改时刻也不改结局;
 * [decide] 记下结局并关上;[close] 只关上(卡已经不在等你,没作答)。关上了的不会被 [open] 重新打开,也不会被再 [decide]。
 * 按对话存一份小 JSON([dir] 为 null 时只在内存,用于测试和预览),杀进程重开还在;只存本机,不进云同步、不给模型。
 */
class CardLedger(private val dir: File?, private val clock: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _records = MutableStateFlow<Map<String, List<CardRecord>>>(emptyMap())
    val records: StateFlow<Map<String, List<CardRecord>>> = _records.asStateFlow()

    fun of(conversationId: String): List<CardRecord> = _records.value[conversationId] ?: load(conversationId)

    @Synchronized fun open(
        conversationId: String, id: String, kind: String,
        question: String = "", detail: String? = null, options: List<String> = emptyList(),
    ): CardRecord {
        val list = of(conversationId)
        list.firstOrNull { it.id == id }?.let { return it }
        val r = CardRecord(id, conversationId, kind, clock(), question, detail, options)
        save(conversationId, list + r)
        return r
    }

    /** 记下结局;卡已经关上(或从没出现过)时不算数,返回 false。 */
    @Synchronized fun decide(conversationId: String, id: String, picked: Int? = null, outcome: String? = null): Boolean {
        val list = of(conversationId)
        val i = list.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return false
        if (list[i].closed) return false
        save(conversationId, list.toMutableList().also { it[i] = it[i].copy(picked = picked, outcome = outcome, closed = true, closedAt = clock()) })
        return true
    }

    /** 这张卡已经不在等你了(没作答):关上;已关上的不动。 */
    @Synchronized fun close(conversationId: String, id: String) {
        val list = of(conversationId)
        val i = list.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        if (list[i].closed) return
        save(conversationId, list.toMutableList().also { it[i] = it[i].copy(closed = true, closedAt = clock()) })
    }

    /** 账本的「此刻」(和 [CardRecord.at]、[CardRecord.closedAt] 同一个钟)。 */
    fun now(): Long = clock()

    /**
     * 把刚关上的卡重新打开(结局清掉,出现时刻不变)。只给 [TakeoverPause] 用:交回那一下状态来回抖了一次时,
     * 认作同一次接管,不多出一行「已交回」。别的卡关上就是关上了。
     */
    @Synchronized internal fun reopen(conversationId: String, id: String): Boolean {
        val list = of(conversationId)
        val i = list.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return false
        if (!list[i].closed) return false
        save(conversationId, list.toMutableList().also { it[i] = it[i].copy(picked = null, outcome = null, closed = false, closedAt = 0L) })
        return true
    }

    private fun file(conversationId: String): File? = dir?.let { File(it, conversationId.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".json") }

    private fun load(conversationId: String): List<CardRecord> {
        val list = file(conversationId)?.takeIf { it.isFile }?.let { f ->
            runCatching { json.decodeFromString(ListSerializer(CardRecord.serializer()), f.readText()) }.getOrNull()
        }.orEmpty()
        _records.update { it + (conversationId to list) }
        return list
    }

    private fun save(conversationId: String, list: List<CardRecord>) {
        _records.update { it + (conversationId to list) }
        file(conversationId)?.let { f ->
            runCatching {
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(json.encodeToString(ListSerializer(CardRecord.serializer()), list))
                if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            }
        }
    }

    companion object {
        @Volatile private var instance: CardLedger? = null

        fun get(context: Context): CardLedger = instance ?: synchronized(this) {
            instance ?: CardLedger(File(context.applicationContext.filesDir, "card-ledger")).also { instance = it }
        }
    }
}
