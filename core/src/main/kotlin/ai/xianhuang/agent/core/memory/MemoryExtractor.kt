package ai.xianhuang.agent.core.memory

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelJson
import ai.xianhuang.agent.core.model.ModelJson.field
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.privacy.Pii
import ai.xianhuang.agent.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Suppress("EnumEntryName")
enum class NoteKind { added, updated, forgot, pending }

/**
 * 结果卡片下的一行。只带种类和编号,不带记忆内容:对话文件是明文,内容每次从加密的记忆里现取([text])。
 * [undoToken] 交给 [MemoryStore.undo];[pendingId] 是待批准的做法(「好」= approve,「不要」= 撤销或删除)。
 */
data class MemoryNote(val kind: NoteKind, val memoryId: String, val undoToken: String?, val pendingId: String?) {
    /** [item] 是 [memoryId] 此刻的那条;已经不在了(删掉、清空)时写「一条已删除的记忆」。 */
    fun text(item: MemoryItem?): String {
        val content = item?.content ?: DELETED
        return when (kind) {
            NoteKind.added -> "记住了:$content"
            NoteKind.updated -> "更新了:$content" + (item?.replaces?.let { "(原来:$it)" } ?: "")
            NoteKind.forgot -> if (item == null) "忘掉了一条记忆" else "忘掉了:$content"
            NoteKind.pending -> "要我以后都这样做吗?$content"
        }
    }

    companion object {
        const val DELETED = "一条已删除的记忆"
    }
}

/**
 * 任务结束后的一次单独调用(轻量模型,不带工具):只看用户本次说的话和相关的已有记忆,给出增改删。
 * 模型给的每一条都由代码再校验一遍;模型出错或回复不合格时什么也不做,不影响任务结局。
 */
class MemoryExtractor(private val model: ChatModel) {
    /**
     * [factsOnly]:只收关于用户本人的事实(邮箱、发票抬头、税号、收件人、地址这类个人资料),不记偏好、做法,也不删;
     * 用户自己停下的任务用它——停下不等于说错了自己的邮箱、抬头(0.6.14 开票任务停下后这些全丢了)。
     */
    suspend fun extract(utterances: List<String>, related: List<MemoryItem>, store: MemoryStore, source: (String) -> MemorySource, factsOnly: Boolean = false): List<Change> {
        if (utterances.none { it.isNotBlank() }) return emptyList()
        val labels = related.take(MAX_RELATED).mapIndexed { i, m -> "#${i + 1}" to m }.toMap()
        val ops = try {
            // 回复撞到输出上限被截断:整条作废,写完的那几条也不用(铺量 #43:订单明细把输出撑到上限)
            ModelJson.completeParsed(model, PROMPT, listOf(Message(Role.User, listOf(Part.Text(request(utterances, labels))), Author.Huanger)), dropTruncated = true, parse = ::parse)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return emptyList()
        val said = UserUtterances().apply { utterances.forEach(::add) }
        return ops.take(MAX_OPS).mapNotNull { apply(it, labels, said, store, source, factsOnly) }
    }

    private fun apply(o: JsonObject, labels: Map<String, MemoryItem>, said: UserUtterances, store: MemoryStore, source: (String) -> MemorySource, factsOnly: Boolean): Change? {
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
        val quote = str("quote")?.takeIf { said.contains(it) } ?: return null
        val keywords = (o["keywords"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content } ?: emptyList()
        val target = str("target")?.let { t -> labels[t] ?: labels["#$t"] }
        fun fromUser(content: String) = (listOf(content) + keywords).all { said.unsupportedSpecifics(it, quote).isEmpty() } && keepable(content)
        return when (str("op")) {
            "add" -> {
                val kind = MemoryKind.entries.find { it.name == str("kind") } ?: return null
                if (factsOnly && kind != MemoryKind.fact) return null
                // 这次任务的格式要求(「温度用摄氏度」「做成表」)没说以后,不是长期偏好(0.6.14 S3);个人资料是 fact,不受影响
                if (kind != MemoryKind.fact && oneOffFormat(quote)) return null
                val content = str("content")?.takeIf(::fromUser) ?: return null
                store.add(kind, content, keywords, source(quote), standing = isStanding(quote)).getOrNull()
            }
            "update" -> {
                val t = target ?: return null
                if (factsOnly && t.kind != MemoryKind.fact) return null
                // 一次性参数不能把长期偏好改掉
                if (ONE_OFF.containsMatchIn(quote)) return null
                if (t.kind != MemoryKind.fact && oneOffFormat(quote)) return null
                // 偏好、做法只有用户说了以后怎样或讲了习惯才改:「用高德打车去中山公园」只是这一次点名,不改「打车默认用滴滴」(XH2-001)
                if (t.kind != MemoryKind.fact && !changesHabit(quote)) return null
                val content = str("content")?.takeIf(::fromUser) ?: return null
                // 改成一模一样的(任务里刚用 memory_save 记下的那条又被原样提一遍):什么也不写,不出「更新了」
                val standing = isStanding(quote)
                val activates = standing && t.kind == MemoryKind.procedure && t.status == MemoryStatus.pending
                if (content == t.content && (keywords.isEmpty() || keywords == t.keywords) && !activates) return null
                store.update(t.id, content, keywords.takeIf { it.isNotEmpty() }, source(quote), standing = standing).getOrNull()
            }
            "forget" -> {
                val t = target ?: return null
                if (factsOnly || !FORGET.containsMatchIn(quote)) return null
                store.forget(t.id).getOrNull()
            }
            else -> null
        }
    }

    private fun request(utterances: List<String>, labels: Map<String, MemoryItem>) = buildString {
        appendLine("用户本次说的话:")
        utterances.filter { it.isNotBlank() }.forEachIndexed { i, u -> appendLine("${i + 1}. $u") }
        appendLine()
        if (labels.isEmpty()) append("已有的相关记忆:无")
        else {
            appendLine("已有的相关记忆:")
            labels.forEach { (label, m) -> appendLine("$label [${m.kind.name}] ${m.content}") }
        }
    }.trimEnd()

    companion object {
        const val MAX_OPS = 5
        const val MAX_RELATED = 10
        private val FORGET = Regex("忘|别记|删|不用记|forget", RegexOption.IGNORE_CASE)
        private val ONE_OFF = Regex("这次|这一次|今天先|this time", RegexOption.IGNORE_CASE)
        /**
         * 用户明说以后都这样:这种做法是用户原话,不用再批准(XH2-001:说了「打车默认用滴滴」却一直待批准、没进上下文)。
         * 「记住:我的待办都以「…」开头」这种明说要记、说「都…」的也算(eval0611 memory:存成待批准,下一题用不上)。
         */
        private val STANDING = Regex("以后|今后|往后|默认|每次|每回|一直|总是|一律|统统|不要再|别再|再也不|记住|记下|记着|都(?:以|用|按|要|写|带|加|放|选|给|先)|from now on|always|by default|every time|never again", RegexOption.IGNORE_CASE)
        /** 讲习惯、改口的说法:可以改已有的偏好,但不算「以后都这样」的明确要求。 */
        private val HABIT = Regex("一般|平时|通常|习惯|常用|还是用|换成|改成|改用|我喜欢|我不喜欢|我讨厌|usually|prefer", RegexOption.IGNORE_CASE)

        /**
         * 用户这次的话里给了长期个人资料:邮箱、手机号、发票抬头、税号、收件人、地址、开户行一类。
         * 用户自己停下的任务只在有这些时才去提取(只记事实,见 [extract] 的 factsOnly)。
         */
        private val PROFILE_FIELDS = setOf(Pii.Category.EMAIL, Pii.Category.PHONE_CN)
        private val PROFILE = Regex("抬头|税号|纳税人识别号|信用代码|收件人|收货人|联系人|地址|开户行|银行账号|公司名|单位名")

        fun mentionsProfile(utterances: List<String>): Boolean =
            utterances.any { PROFILE.containsMatchIn(it) || Pii.find(it, PROFILE_FIELDS).isNotEmpty() }

        /** 这句原话是不是明确的长期要求。 */
        fun isStanding(quote: String): Boolean = STANDING.containsMatchIn(quote)

        /**
         * 对这一次结果的格式要求(单位、表格、排序、小数位、语言、长短):说的是这次怎么给结果,
         * 没说「以后」「一直」「每次」这类话时不是长期偏好(0.6.14 S3:「温度用摄氏度」被记成长期偏好)。讲习惯的(「我一般看摄氏度」)不算。
         */
        private val FORMAT = Regex("摄氏|华氏|℃|°[CF]|单位|格式|表格|做成.{0,3}表|列成.{0,3}表|画成.{0,3}图|排序|从高到低|从低到高|小数|保留.{0,4}位|用(中文|英文|简体|繁体)|字数|简短|简单点|详细点|celsius|fahrenheit", RegexOption.IGNORE_CASE)

        fun oneOffFormat(quote: String): Boolean = FORMAT.containsMatchIn(quote) && !isStanding(quote) && !OWN_HABIT.containsMatchIn(quote)
        /** 讲自己习惯的说法(「换成」「改成」这种当下改口不算)。 */
        private val OWN_HABIT = Regex("一般|平时|通常|习惯|我喜欢|我更喜欢|我不喜欢|usually|prefer", RegexOption.IGNORE_CASE)

        /** 这句原话能不能改已有的偏好或做法(长期要求或讲习惯);一次性的点名(「用高德打车去…」)不能。 */
        internal fun changesHabit(quote: String): Boolean = isStanding(quote) || HABIT.containsMatchIn(quote)

        /**
         * 设备、设置此刻的状态(「默认浏览器设置为…」「设备名称为…」「触摸提示音 已关闭」):手机上随时会变,不是用户本人的事,
         * 下次读到旧状态反而误导(铺量 #34/#40)。
         */
        private val DEVICE_STATE = Regex("(开关|设置项|默认(浏览器|应用|输入法)|设备名称|蓝牙名称|设备名).{0,12}(已|为|是|改成|改为|设为|开启|关闭|打开|关掉)|已(被)?(开启|关闭|打开|关掉)")
        /** 订单、行程这类个人明细:一次查询读到的,不是长期信息(铺量 #43)。 */
        private val RECORD_DETAIL = Regex("订单号|订单(明细|金额|状态)|行程单|车次|航班号|取票号|座位号|运单号|快递单号")

        /** 代码再挡一层:提示词说了不记的两类,模型照样写出来时丢掉。 */
        internal fun keepable(content: String): Boolean = !DEVICE_STATE.containsMatchIn(content) && !RECORD_DETAIL.containsMatchIn(content)

        val PROMPT: String by lazy { Prompts.role("memory_extract") }

        /** 与这次说的话相关的已有记忆(待批准的也给,免得重复提出同一条做法)。 */
        fun related(utterances: List<String>, items: List<MemoryItem>): List<MemoryItem> =
            MemoryIndex(items).search(utterances.joinToString("\n"), MAX_RELATED, includePending = true).map { it.first }

        /**
         * 同一次运行里对同一条记忆的几次改动并成一条:任务中 memory_save 新记了、结束后提取又按原话改了一遍,
         * 用户看到的应是一行「记住了」,不是「记住了」+「更新了」两行同样的话(0.7.2.3 真机反馈)。
         * 新记后又改 → 一条新记(内容取最新,撤销用新记的令牌,整条删掉);新记后又忘 → 两条都不报。
         */
        internal fun merge(changes: List<Change>): List<Change> {
            val out = mutableListOf<Change?>()
            val at = HashMap<String, Int>()
            for (c in changes) {
                val id = when (c) { is Change.Added -> c.item.id; is Change.Updated -> c.item.id; is Change.Forgot -> c.before.id }
                val i = at[id]
                val prev = i?.let { out[it] }
                when {
                    prev is Change.Added && c is Change.Updated -> out[i] = Change.Added(c.item, prev.undoToken)
                    prev is Change.Added && c is Change.Forgot -> { out[i] = null; at.remove(id) }
                    else -> { at[id] = out.size; out += c }
                }
            }
            return out.filterNotNull()
        }

        /** 变更翻成结果卡片下的提示行(同一条记忆的几次改动先按 [merge] 并成一条)。 */
        fun notes(changes: List<Change>): List<MemoryNote> = merge(changes).map { c ->
            when (c) {
                is Change.Added ->
                    if (c.item.status == MemoryStatus.pending) MemoryNote(NoteKind.pending, c.item.id, c.undoToken, c.item.id)
                    else MemoryNote(NoteKind.added, c.item.id, c.undoToken, null)
                is Change.Updated ->
                    if (c.item.status == MemoryStatus.pending) MemoryNote(NoteKind.pending, c.item.id, c.undoToken, c.item.id)
                    else MemoryNote(NoteKind.updated, c.item.id, c.undoToken, null)
                is Change.Forgot -> MemoryNote(NoteKind.forgot, c.before.id, c.undoToken, null)
            }
        }

        /** 回复里第一个能读的 JSON 对象(见 [ModelJson]);不合格返回 null。 */
        internal fun parse(text: String): List<JsonObject>? {
            val obj = ModelJson.firstObject(text) ?: return null
            return (obj.field("ops", "operations") as? JsonArray)?.mapNotNull { it as? JsonObject }
        }
    }
}
