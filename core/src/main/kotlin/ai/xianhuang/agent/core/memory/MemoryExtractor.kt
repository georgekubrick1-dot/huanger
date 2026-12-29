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
enum class NoteKind { added, updated, forgot, pending, repeated }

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
            NoteKind.repeated -> "你又说了一次,以后都按这个来:$content"
        }
    }

    companion object {
        const val DELETED = "一条已删除的记忆"
    }
}

/**
 * 任务结束后的一次单独调用(轻量模型,不带工具):只看用户本次说的话和相关的已有记忆,给出增改删。
 * 模型给的每一条都由代码再校验一遍;模型出错或回复不合格时什么也不做,不影响任务结局。
 *
 * 0.7.3.7 T2(R2-01,用户定):喜好、做法先由模型结合上下文判断是谁的(别人的不输出,见提示词)、是这一次还是长期的(scope)。
 * 长期的照记;只针对这一次的、拿不准的,不记也不问,放进本机候选 [candidates];同样的要求再出现一次
 * (模型标 repeat_of,或别的对话里一字不差)才记成长期,卡片下说一句([NoteKind.repeated])。没给候选存储时这一次的直接不记。
 */
class MemoryExtractor(private val model: ChatModel, private val candidates: MemoryCandidates? = null) {
    /**
     * [factsOnly]:只收关于用户本人的事实(邮箱、发票抬头、税号、地址这类个人资料),不记偏好、做法,也不删;
     * 用户自己停下的任务用它——停下不等于说错了自己的邮箱、抬头(0.6.14 开票任务停下后这些全丢了)。
     */
    suspend fun extract(utterances: List<String>, related: List<MemoryItem>, store: MemoryStore, source: (String) -> MemorySource, factsOnly: Boolean = false): List<Change> {
        if (utterances.none { it.isNotBlank() }) return emptyList()
        val labels = related.take(MAX_RELATED).mapIndexed { i, m -> "#${i + 1}" to m }.toMap()
        val here = source("").conversationId
        val live = if (factsOnly) emptyList() else candidates?.live().orEmpty()
        val once = relatedCandidates(utterances, live).mapIndexed { i, c -> "C${i + 1}" to c }.toMap()
        val ops = try {
            // 回复撞到输出上限被截断:整条作废,写完的那几条也不用(铺量 #43:订单明细把输出撑到上限)
            ModelJson.completeParsed(model, PROMPT, listOf(Message(Role.User, listOf(Part.Text(request(utterances, labels, once, here))), Author.Huanger)), dropTruncated = true, parse = ::parse)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return emptyList()
        val said = UserUtterances().apply { utterances.forEach(::add) }
        val ctx = Seen(labels, once, live, here, said)
        return ops.take(MAX_OPS).mapNotNull { apply(it, ctx, store, source, factsOnly) }
    }

    /** 这次提取看到的:已有记忆的编号、候选的编号、全部没过期的候选、这次的对话、用户原话。 */
    private class Seen(
        val labels: Map<String, MemoryItem>,
        val once: Map<String, MemoryCandidate>,
        val live: List<MemoryCandidate>,
        val here: String?,
        val said: UserUtterances,
    )

    private fun apply(o: JsonObject, seen: Seen, store: MemoryStore, source: (String) -> MemorySource, factsOnly: Boolean): Change? {
        val labels = seen.labels
        val said = seen.said
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
        // forget 没有新内容要核对,引文只用来确认用户明说了要忘:模型漏了引文时(F-09:只回了 op 和 target)用说了要忘的那句原话
        val quote = str("quote")?.takeIf { said.contains(it) }
            ?: said.all.firstOrNull { str("op") == "forget" && asksToForget(it) } ?: return null
        val keywords = (o["keywords"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content } ?: emptyList()
        val target = str("target")?.let { t -> labels[t] ?: labels["#$t"] }
        // 别人的联系方式(联系人、收件人的号码、住址)用户没明说「记住」就不记,提示词说了也照样挡(F-12,见 ThirdPartyContact)
        fun fromUser(content: String) = (listOf(content) + keywords).all { said.unsupportedSpecifics(it, quote).isEmpty() } && keepable(content) &&
            !ThirdPartyContact.blocked(content, keywords, quote, said)
        return when (str("op")) {
            "add" -> {
                val kind = MemoryKind.entries.find { it.name == str("kind") } ?: return null
                if (factsOnly && kind != MemoryKind.fact) return null
                val content = str("content")?.takeIf(::fromUser) ?: return null
                if (kind == MemoryKind.fact) return store.add(kind, content, keywords, source(quote), standing = isStanding(quote)).getOrNull()
                val long = longTerm(kind, str("scope"), quote)
                val repeat = repeatOf(str("repeat_of"), content, seen)
                if (!long && repeat == null) {
                    // 只这一次(「语气再活泼一点」「这次用系统日历」)或拿不准:不记、不问,本机留个底,再说一次才记
                    candidates?.add(kind, content, keywords, quote, seen.here)
                    return null
                }
                val added = store.add(kind, content, keywords, source(quote), standing = true).getOrNull() ?: return null
                repeat?.let { candidates?.remove(it.id) }
                if (long) added else added.copy(repeated = true)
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
                if (factsOnly || !asksToForget(quote)) return null
                store.forget(t.id).getOrNull()
            }
            else -> null
        }
    }

    /**
     * 模型标的 repeat_of 指向的候选;没标时,别的对话里说过一字不差的同一条也算(同一对话里再说一遍多半还是同一件事,交给模型判断)。
     */
    private fun repeatOf(label: String?, content: String, seen: Seen): MemoryCandidate? =
        label?.let { l -> seen.once[l] ?: seen.once["C$l"] }
            ?: seen.live.firstOrNull { it.content == content && it.conversationId != seen.here }

    private fun request(utterances: List<String>, labels: Map<String, MemoryItem>, once: Map<String, MemoryCandidate>, here: String?) = buildString {
        appendLine("用户本次说的话:")
        utterances.filter { it.isNotBlank() }.forEachIndexed { i, u -> appendLine("${i + 1}. $u") }
        appendLine()
        if (labels.isEmpty()) appendLine("已有的相关记忆:无")
        else {
            appendLine("已有的相关记忆:")
            labels.forEach { (label, m) -> appendLine("$label [${m.kind.name}] ${m.content}") }
        }
        if (once.isNotEmpty()) {
            appendLine()
            appendLine("之前只说过一次的要求(还没记成长期):")
            once.forEach { (label, c) -> appendLine("$label [${c.kind.name}] ${c.content}" + if (c.conversationId != null && c.conversationId == here) "(本对话里说的)" else "") }
        }
    }.trimEnd()

    companion object {
        const val MAX_OPS = 5
        const val MAX_RELATED = 10
        const val MAX_CANDIDATES = 5
        private val FORGET = Regex("忘|别记|删|不用记|forget", RegexOption.IGNORE_CASE)
        private val ONE_OFF = Regex("这次|这一次|今天先|this time", RegexOption.IGNORE_CASE)
        /** 用户这句话明说了要忘掉、别记、删掉(记忆提取的 forget 和任务里的 memory_forget 共用)。 */
        fun asksToForget(words: String): Boolean = FORGET.containsMatchIn(words)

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

        /**
         * 新的喜好、做法是不是长期的:模型给了 scope 就按它(它看得到上下文);没给时只认原话里明说的「以后、默认、每次」,
         * 别的都先当这一次(「她平时喜欢看小说」里的「平时」说的是别人,不能当成用户的习惯)。
         * 再挡两层(都是原有的判断):没说以后的格式要求、带「这次」的,只算这一次;做法要用户明说以后都这样才直接生效。
         */
        internal fun longTerm(kind: MemoryKind, scope: String?, quote: String): Boolean {
            val said = when (scope) {
                "long" -> true
                "once" -> false
                else -> isStanding(quote)
            }
            if (!said || oneOffFormat(quote)) return false
            if (ONE_OFF.containsMatchIn(quote) && !isStanding(quote)) return false
            return kind != MemoryKind.procedure || isStanding(quote)
        }

        /**
         * 给模型认「这是第二次说」的候选,最多 [MAX_CANDIDATES] 条:先放和这次说的话相关的,不够再补最近的
         * (同一个要求换了说法,词对不上也要让模型看得到;候选只给提取用,不进任务的提示词)。
         */
        internal fun relatedCandidates(utterances: List<String>, live: List<MemoryCandidate>): List<MemoryCandidate> {
            if (live.isEmpty()) return emptyList()
            val byId = live.associateBy { it.id }
            val asItems = live.map { MemoryItem(it.id, it.kind, it.content, it.keywords, MemorySource("candidate", it.quote, it.conversationId, it.atMs), MemoryStatus.active, createdAt = it.atMs, updatedAt = it.atMs) }
            val related = MemoryIndex(asItems).search(utterances.joinToString("\n"), MAX_CANDIDATES).mapNotNull { byId[it.first.id] }
            return (related + live.sortedByDescending { it.atMs }).distinctBy { it.id }.take(MAX_CANDIDATES)
        }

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
                    prev is Change.Added && c is Change.Updated -> out[i] = prev.copy(item = c.item)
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
                    else MemoryNote(if (c.repeated) NoteKind.repeated else NoteKind.added, c.item.id, c.undoToken, null)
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
