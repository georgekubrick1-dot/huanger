package ai.xianhuang.agent.chat

import android.content.Context
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.memory.MemoryNote
import ai.xianhuang.agent.core.memory.NoteKind
import ai.xianhuang.agent.core.skills.SkillNote
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/** 每个对话一个小 JSON 文件,放在 App 私有目录;重启后仍在。 */
class ConversationStore(
    private val dir: File,
    private val readRunEvents: (String) -> List<ai.xianhuang.agent.core.record.RunEvent> = { emptyList() },
    private val owner: () -> String? = { null },
) {
    constructor(context: Context, owner: () -> String? = { null }) : this(
        File(context.filesDir, "conversations"),
        { id -> ai.xianhuang.agent.record.RunStore(context).events(id) }, owner,
    )

    @Synchronized fun newConversation(): String = UUID.randomUUID().toString().also { id ->
        owner()?.let { account -> dir.mkdirs(); File(dir, "$id.owner").writeText(account) }
    }

    @Synchronized fun belongsTo(id: String, account: String): Boolean =
        File(dir, "${safe(id)}.owner").takeIf { it.isFile }?.readText() == account

    /**
     * 当前登录的人能不能看到这个对话:没有归属的(登录前、旧版本留下的)谁都能看;归属了某个账号的,只有那个账号登录时能看。
     * 退出登录或换了账号后,上一个账号的对话不出现在列表里,也打不开。
     */
    @Synchronized fun visible(id: String): Boolean {
        val tag = runCatching { File(dir, "${safe(id)}.owner").takeIf { it.isFile }?.readText()?.trim() }.getOrNull()
        return tag.isNullOrEmpty() || tag == owner()
    }

    @Synchronized fun markRestoredOwner(id: String, account: String) {
        val file = File(dir, "${safe(id)}.owner")
        check(!file.exists() || file.readText() == account) { "对话属于其他账号" }
        dir.mkdirs(); file.writeText(account)
        summaryCache.remove(safe(id))
    }

    /** 认领一个没有归属的本机对话。 */
    @Synchronized fun claimLocal(id: String, account: String) {
        require(rawJson(id) != null) { "对话不存在" }
        markRestoredOwner(id, account)
    }

    /**
     * 开启云端同步时调用:本机没有归属任何账号的旧对话(登录前或旧版本留下的)归入 [account];
     * 已归属别的账号的不动。返回归入了几个。
     */
    @Synchronized fun claimUnowned(account: String): Int {
        val ids = list().map { it.id }
        var n = 0
        for (id in ids) {
            if (id in deleted || File(dir, "${safe(id)}.owner").exists()) continue
            if (runCatching { File(dir, "${safe(id)}.owner").writeText(account) }.isSuccess) n++
            summaryCache.remove(safe(id))
        }
        return n
    }

    private val _changes = MutableSharedFlow<String>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** 存储里这个对话改了:先丢掉它的列表摘要缓存,再发一次 [changes]。所有写入都经过这里。 */
    private fun changed(conversationId: String) {
        summaryCache.remove(safe(conversationId))
        _changes.tryEmit(conversationId)
    }

    /**
     * 对话列表的摘要缓存(0.7.0.0 侧栏性能):[list] 不再每次把每个对话文件整份读出来解析(200 个对话在 Note 13R 上
     * 主线程 100ms 以上),只在对话文件或它的旁文件变了时重读那一个。键是对话文件的修改时间、大小加上旁文件有哪些;
     * 经本存储写的都在 [changed] 里当场失效,别处改了文件(云恢复、测试里直接写)也因为键对不上而重读。
     */
    private class SummaryEntry(
        val mtime: Long,
        val length: Long,
        val files: Set<String>,
        /** 对话文件旁 `.owner` 里的账号;没有为 null。 */
        val ownerTag: String?,
        /** 列表里的样子;没有轮次(不列)为 null。 */
        val summary: ConversationSummary?,
    ) {
        /** [topics] 算过就记下;同一份文件下不变。 */
        var topics: List<Topic>? = null
    }

    private val summaryCache = HashMap<String, SummaryEntry>()

    /** 现在目录里每个对话(按编号)有哪些文件(后缀,`json`、`title`、`pin`……);只列一次目录,不读文件。 */
    private fun filesById(): Map<String, Set<String>> {
        val out = HashMap<String, MutableSet<String>>()
        for (name in dir.list().orEmpty()) {
            val dot = name.indexOf('.')
            if (dot <= 0) continue
            out.getOrPut(name.substring(0, dot)) { HashSet() } += name.substring(dot + 1)
        }
        return out
    }

    /** 这个对话的缓存条目;文件变了(或还没有)就重读。[files] 为 null 时现列一次目录。调用方持锁。 */
    private fun entry(id: String, files: Set<String>?): SummaryEntry? {
        val f = file(id)
        val names = files ?: filesById()[safe(id)].orEmpty()
        if ("json" !in names) { summaryCache.remove(safe(id)); return null }
        val mtime = f.lastModified()
        val length = f.length()
        summaryCache[safe(id)]?.let { if (it.mtime == mtime && it.length == length && it.files == names) return it }
        val tag = if ("owner" in names) runCatching { File(dir, "${safe(id)}.owner").readText().trim() }.getOrNull() else null
        val e = SummaryEntry(mtime, length, names, tag, readSummary(id, f))
        summaryCache[safe(id)] = e
        return e
    }

    /**
     * 后台把列表摘要和话题先读进缓存(App 启动时在 IO 线程调一次),打开侧栏、历史记录时直接用,不在主线程读盘。
     * 只读本账号看得见的。
     */
    @Synchronized
    fun warm() {
        for (s in list(includeArchived = true)) runCatching { topics(s.id) }
    }

    /** 执行层发布的不可变正文。runId 是生产者编号，不是运行记录目录。 */
    @Synchronized
    fun publishBody(event: ai.xianhuang.agent.core.record.RunEvent.BodyMessage): Boolean =
        appendBody(event.conversationId, listOf(BodyMessage.from(event)))

    /** 在 startTurn 之后标记执行层正文模式，不依赖首条正文到达时机。 */
    @Synchronized
    fun beginBodyRun(conversationId: String, runId: String): Boolean {
        if (safe(conversationId) in deleted || !visible(conversationId)) return false
        return bodyLedger(conversationId).beginRun(runId)
    }

    @Synchronized
    fun appendBody(conversationId: String, messages: List<BodyMessage>): Boolean {
        if (safe(conversationId) in deleted || !visible(conversationId)) return false
        require(messages.all { it.conversationId == conversationId })
        val changed = bodyLedger(conversationId).append(messages)
        if (changed) search.forget(conversationId)
        if (changed) changed(conversationId)
        return changed
    }

    @Synchronized
    fun bodyMessages(conversationId: String): List<BodyMessage> {
        if (safe(conversationId) in deleted || !visible(conversationId)) return emptyList()
        val ledger = bodyLedger(conversationId)
        val turns = all(conversationId).map { it.first }
        val recorded = turns.mapNotNull { it.runId }.distinct().flatMap { recordId ->
            readRunEvents(recordId).filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.BodyMessage>()
                .filter { it.conversationId == conversationId }.map(BodyMessage::from)
        }
        ledger.append(recorded)
        val published = ledger.publishedRuns()
        val migrated = turns.flatMap { turn ->
            legacyBodyMessages(conversationId, turn, turn.runKey in published)
        }
        ledger.append(migrated)
        return ledger.read()
    }

    /**
     * 只读正文账本里已经落盘的(去掉隐藏的),不回补运行记录、不迁移旧轮次:一个小文件,界面线程上可以直接读。
     * 运行中执行层刚发布的正文要和「撤掉实时文字」同一次界面更新显示出来时用(见 ChatViewModel.bodyHandoff)。
     */
    @Synchronized
    fun publishedBody(conversationId: String): List<BodyMessage> {
        if (safe(conversationId) in deleted || !visible(conversationId)) return emptyList()
        return bodyLedger(conversationId).read()
    }

    /**
     * 对话页显示的正文(和 [bodyMessages] 同一套合并:账本 + 运行记录 + 旧轮次迁移,去掉隐藏的),但只在内存里合,
     * 不往账本里写:历史记录搜索要扫所有对话,不能顺手把每个旧对话都迁移一遍。
     */
    @Synchronized
    fun shownBody(conversationId: String): List<BodyMessage> {
        if (safe(conversationId) in deleted || !visible(conversationId)) return emptyList()
        if (!file(conversationId).isFile) return emptyList()
        val ledger = bodyLedger(conversationId)
        val turns = all(conversationId).map { it.first }
        val recorded = turns.mapNotNull { it.runId }.distinct().flatMap { recordId ->
            readRunEvents(recordId).filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.BodyMessage>()
                .filter { it.conversationId == conversationId }.map(BodyMessage::from)
        }
        val published = ledger.publishedRuns() + recorded.filter { it.kind != "legacy" }.map { it.runId }
        val migrated = turns.flatMap { turn -> legacyBodyMessages(conversationId, turn, turn.runKey in published) }
        val hidden = ledger.hiddenIds()
        return (ledger.read() + recorded + migrated).distinctBy { it.eventId }
            .filterNot { it.eventId in hidden }.sortedWith(BodyMessage.ORDER)
    }

    /** 搜索缓存用的版本:对话文件和正文账本里较晚的修改时间;都没有为 0。 */
    fun bodyStamp(conversationId: String): Long =
        maxOf(file(conversationId).lastModified(), bodyFile(conversationId).lastModified())

    /**
     * 历史记录搜索用的正文索引:名字由调用方连同候选一起传进来,正文按 [bodyStamp] 缓存。
     * 移植自上游 Mika #459(那边叫侧栏搜索)。
     */
    val search: ConversationSearch by lazy { ConversationSearch(::bodyStamp, ::shownBody) }

    @Synchronized
    fun hiddenBodyIds(conversationId: String): Set<String> =
        if (safe(conversationId) in deleted || !visible(conversationId)) emptySet() else bodyLedger(conversationId).hiddenIds()

    /** 消费侧异步操作的账户边界；不包含凭据。 */
    internal fun bodyOwner(): String? = owner()

    @Synchronized
    internal fun hideBodyForOwner(conversationId: String, eventId: String, expectedOwner: String?): Boolean {
        if (owner() != expectedOwner) return false
        hideBody(conversationId, eventId)
        return eventId in hiddenBodyIds(conversationId)
    }

    /** 仅隐藏正文；任务原话、事件和交互卡片不变。未知 id 也可留墓碑，防迟到重放复活。 */
    @Synchronized
    fun hideBody(conversationId: String, eventId: String): Boolean {
        if (safe(conversationId) in deleted || !visible(conversationId)) return false
        val changed = bodyLedger(conversationId).hide(eventId)
        if (changed) search.forget(conversationId)
        if (changed) changed(conversationId)
        return changed
    }

    private fun bodyFile(id: String) = File(dir, "${safe(id)}.body")
    private fun bodyLedger(id: String) = BodyMessageLedger(bodyFile(id))

    /**
     * 写过的对话编号:存进一轮、改了某一轮、去掉记忆提示时各发一次,不管是谁写的(对话页、悬浮胶囊、定时任务)。
     * 对话页和侧栏据此重读,屏上的就是存下的那份。
     */
    val changes: SharedFlow<String> = _changes.asSharedFlow()

    private val _deletions = MutableSharedFlow<String>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** 删掉的对话编号:[delete] 时发一次([changes] 也照发)。悬浮胶囊据此拿掉这个对话刚结束的任务、卡片不再接着它。 */
    val deletions: SharedFlow<String> = _deletions.asSharedFlow()

    /**
     * 用户此刻在哪个对话,见 [CurrentChat]。存在对话目录里的 `current` 文件(不是 `.json`,不进 [list]);
     * 进程重启后照样读得回来,胶囊不必等对话文件写下来才知道新开的是哪个。
     */
    private val _current = MutableStateFlow(readCurrent())

    val current: StateFlow<CurrentChat?> = _current.asStateFlow()

    fun currentChat(): CurrentChat? = _current.value

    /** 换了账号(或退出登录)后调用:「当前对话」是别的账号的就清掉,回到新对话页。 */
    @Synchronized fun forgetForeignCurrent() {
        val c = _current.value
        if (c is CurrentChat.Open && !visible(c.id)) setCurrent(null)
    }

    /** 记下用户此刻在哪个对话;删掉的对话记不住。写进去了发一次 [current]。 */
    @Synchronized
    fun setCurrent(chat: CurrentChat?) {
        val target = when (chat) {
            is CurrentChat.Open -> if (safe(chat.id) in deleted) null else chat
            else -> chat
        }
        if (target == _current.value) return
        dir.mkdirs()
        runCatching {
            when (target) {
                null -> currentFile().delete()
                CurrentChat.Fresh -> currentFile().writeText(CURRENT_FRESH)
                is CurrentChat.Open -> currentFile().writeText(safe(target.id))
            }
        }
        _current.value = target
    }

    private fun readCurrent(): CurrentChat? {
        val f = currentFile().takeIf { it.isFile } ?: return null
        val text = runCatching { f.readText().trim() }.getOrNull().orEmpty()
        return when {
            text.isEmpty() -> null
            text == CURRENT_FRESH -> CurrentChat.Fresh
            else -> safe(text).takeIf(String::isNotEmpty)?.takeIf(::visible)?.let(CurrentChat::Open)
        }
    }

    /**
     * 对话列表,最近改过的在前;[ConversationSummary.title] 是标题(用户改的或起好的),没有时是第一句话;
     * [ConversationSummary.pinnedAt] 是置顶的时间;[ConversationSummary.page] 是从哪一页开始的;
     * [ConversationSummary.branchOf] 是从哪个对话的第几轮分出来的;[ConversationSummary.archivedAt] 是归档的时间(归档的默认不列,见 [includeArchived]);[ConversationSummary.running] 是最后一轮还在进行中(只有进行中那一轮的新对话也列)。没有内容的对话不列,别的账号的对话不列(见 [visible])。
     */
    @Synchronized
    fun list(includeArchived: Boolean = false): List<ConversationSummary> = summaries(onlyVisible = true, includeArchived = includeArchived)

    /** 本机所有账号的对话(不按登录的人过滤):只给清理磁盘(工作区归属)这类不展示给人看的地方用。 */
    @Synchronized
    fun listAll(): List<ConversationSummary> = summaries(onlyVisible = false, includeArchived = true)

    private fun summaries(onlyVisible: Boolean, includeArchived: Boolean): List<ConversationSummary> {
        val byId = filesById()
        // 没了的对话不再占缓存
        summaryCache.keys.retainAll { (byId[it]?.contains("json")) == true }
        val me = if (onlyVisible) owner() else null
        return byId.mapNotNull { (id, names) ->
            if ("json" !in names) return@mapNotNull null
            val e = entry(id, names) ?: return@mapNotNull null
            if (onlyVisible && !(e.ownerTag.isNullOrEmpty() || e.ownerTag == me)) return@mapNotNull null
            val s = e.summary ?: return@mapNotNull null
            if (!includeArchived && s.archivedAt != null) return@mapNotNull null
            s
        }.sortedByDescending { it.updatedAt }
    }

    /** 读一个对话的列表摘要(整份对话文件解析一遍);没有轮次为 null。 */
    private fun readSummary(id: String, f: File): ConversationSummary? {
        // 进行中的轮也算:新对话里第一个任务还在跑时就列出来(0.6.14 S12),标题先用起好的标题或第一句话,标上进行中
        val all = turns(id, includeRunning = true)
        val first = all.firstOrNull() ?: return null
        // 「最后聊到」取记录里最后一轮的时刻,不用文件修改时间:清除记忆(stripMemory)这类批量改写会把一批对话文件的
        // 修改时间刷成同一刻(0.6.18.3 真机:十几条历史全显示 10:07)。最后一轮没有时刻的旧记录才退回文件时间
        return ConversationSummary(id, title(id) ?: first.userText, lastActive(all, f), pinnedAt(id), pageOrigin(id), branchOrigin(id),
            elsewhere = all.last().takeIf { it.status == ai.xianhuang.agent.core.agent.Conversation.ELSEWHERE }?.let { it.elsewhere.orEmpty() },
            running = all.last().running, archivedAt = archivedAt(id), restoredAt = restoredAt(id))
    }

    /** 对话最后聊到的时刻:各轮里最晚的消息时刻([turnTimes]);最后一轮一个时刻都没有(旧记录)时取它和文件修改时间里较晚的。不会是 0。 */
    private fun lastActive(all: List<Turn>, f: File): Long {
        val recorded = all.flatMap(::turnTimes).maxOrNull()
        if (recorded != null && turnTimes(all.last()).isNotEmpty()) return recorded
        val mtime = f.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis()
        return maxOf(recorded ?: 0L, mtime)
    }

    /** 对话起好的标题(见 [ConversationTitler]);没有、读不到为 null。标题放在对话文件旁边的 `.title` 文件里,不动对话文件的格式。 */
    @Synchronized
    fun title(conversationId: String): String? =
        runCatching { titleFile(conversationId).takeIf { it.isFile }?.readText()?.trim() }.getOrNull()?.takeIf(String::isNotEmpty)

    /**
     * 删掉过的对话。删之后才到的「补写」(后台起好的标题、任务收尾后补的结局和交代)不再把它写回来;
     * 再往里存进一轮([append])就是重新开始用这个编号,从这里拿掉。只记在进程里;
     * 任务运行带代次的写回还要过 [append] 的 runEpoch 一关,过期的不算重新开始。
     */
    private val deleted = mutableSetOf<String>()

    // 只在本进程、这把锁内使用:自动归档挑出候选之后又有写入的对话不归档(移植上游 Mika 对话归档)
    private val archiveVersions = mutableMapOf<String, Long>()
    private fun bumpArchiveVersion(id: String) {
        val key = safe(id)
        archiveVersions[key] = (archiveVersions[key] ?: 0L) + 1L
    }

    /**
     * 这个对话的持久代次:每删一次加一,进程重启后照样读得到。
     * 任务创建/入队时记下当时的代次并随运行账本存下,收尾和恢复写回时带上(见 [append] 的 runEpoch);
     * 对不上就是那之后对话被删过,这次写回作废。从没删过(没有代次文件)为 0。
     */
    @Synchronized
    fun epoch(conversationId: String): Long = readEpoch(conversationId)

    private fun epochFile(id: String) = File(dir, "${safe(id)}.epoch")

    private fun readEpoch(conversationId: String): Long =
        runCatching { epochFile(conversationId).takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull() }.getOrNull() ?: 0L

    /** 把代次落盘(先写临时文件、同步后改名,断电也不会留下半个);落不了盘返回 false,调用方就不能接着删历史。 */
    private fun writeEpoch(conversationId: String, value: Long): Boolean = runCatching {
        dir.mkdirs()
        val target = epochFile(conversationId)
        val temp = File(dir, "${target.name}.tmp")
        FileOutputStream(temp).use { out -> out.write(value.toString().toByteArray()); out.fd.sync() }
        temp.renameTo(target)
    }.getOrDefault(false)

    /** [runEpoch] 非空(任务运行的写回)且和当前代次对不上:对话在运行中途被删过,这次写回作废。 */
    private fun staleRun(conversationId: String, runEpoch: Long?): Boolean =
        runEpoch != null && runEpoch != readEpoch(conversationId)

    /**
     * 删掉一个对话存下的一切:对话文件、标题、置顶、网页来源、分支来源,以及写到一半的临时文件和挪到一边的损坏文件。
     * 删之前先把代次持久加一(和写入同一把锁):旧任务随后收尾或恢复补写的那一轮,因代次过期被丢弃,不会把对话写回来。
     * 代次写不进去就不删,不会出现「历史删了、代次还是旧的」;代次文件本身不在删除范围里,删完仍然留着。
     * 删了什么都发一次 [changes] 和 [deletions]。
     * 对话的工作区、定时任务、在跑的任务不归这里管,见 [ConversationDeleter]。
     */
    @Synchronized
    fun delete(conversationId: String) {
        // 先推进代次再删文件(同一把锁内):反过来的顺序可能出现历史已经没了、代次还是旧的,旧任务的补写就能把对话写回来
        if (!writeEpoch(conversationId, readEpoch(conversationId) + 1)) {
            throw IOException("Cannot persist conversation epoch")
        }
        bumpArchiveVersion(conversationId)
        deleted += safe(conversationId)
        val main = file(conversationId).name
        dir.listFiles { f ->
            f.isFile && (f.name == main || f.name.startsWith("$main.") || f.name == titleFile(conversationId).name || f.name == pinFile(conversationId).name ||
                f.name == pageFile(conversationId).name || f.name == branchFile(conversationId).name || f.name == topicsFile(conversationId).name ||
                f.name == turnTopicsFile(conversationId).name ||
                f.name == archiveFile(conversationId).name || f.name == restoreFile(conversationId).name || f.name == personaFile(conversationId).name ||
                f.name == bodyFile(conversationId).name || f.name.startsWith("${bodyFile(conversationId).name}."))
        }
            .orEmpty().forEach { it.delete() }
        // 删掉的正是用户此刻在的那个:不再指着它,胶囊回落到最近那个
        if (_current.value == CurrentChat.Open(safe(conversationId))) setCurrent(null)
        changed(conversationId)
        _deletions.tryEmit(conversationId)
    }

    /**
     * 给对话记下起好的标题;已经有标题(起好的或用户改的)就不动(标题只起一次)。写进去了返回 true。
     * 所以后台起标题晚到时,用户先改的名字不会被盖掉。
     */
    @Synchronized
    fun setTitle(conversationId: String, title: String): Boolean {
        if (title(conversationId) != null) return false
        return writeTitle(conversationId, title)
    }

    /** 用户给对话改名:不管有没有标题都换成 [title];空的不改。写进去了返回 true。 */
    @Synchronized
    fun rename(conversationId: String, title: String): Boolean = writeTitle(conversationId, title)

    private fun writeTitle(conversationId: String, title: String): Boolean {
        val t = title.trim()
        if (t.isEmpty() || safe(conversationId) in deleted) return false
        dir.mkdirs()
        val ok = runCatching { titleFile(conversationId).writeText(t) }.isSuccess
        if (ok) changed(conversationId)
        return ok
    }

    /** 对话置顶的时间;没置顶、读不到为 null。放在对话文件旁边的 `.pin` 文件里。 */
    @Synchronized
    fun pinnedAt(conversationId: String): Long? =
        runCatching { pinFile(conversationId).takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull() }.getOrNull()

    /** 置顶([pinned] 为真,记下时间 [at])或取消置顶。删掉的对话不动。改了返回 true。 */
    @Synchronized
    fun setPinned(conversationId: String, pinned: Boolean, at: Long = System.currentTimeMillis()): Boolean {
        if (safe(conversationId) in deleted) return false
        bumpArchiveVersion(conversationId)
        val f = pinFile(conversationId)
        val ok = if (pinned) {
            dir.mkdirs()
            runCatching { f.writeText(at.toString()) }.isSuccess
        } else !f.exists() || f.delete()
        if (ok) changed(conversationId)
        return ok
    }

    /** 对话归档的时间;没归档、读不到为 null。放在对话文件旁边的 `.archive` 文件里。 */
    @Synchronized
    fun archivedAt(conversationId: String): Long? =
        runCatching { archiveFile(conversationId).takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull() }.getOrNull()

    /** 最近一次手动取消归档的时间(`.restored`):自动归档据此给手动恢复的对话一段宽限。没有为 null。 */
    @Synchronized
    fun restoredAt(conversationId: String): Long? =
        runCatching { restoreFile(conversationId).takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull() }.getOrNull()

    /** 归档([archived] 为真,记下时间 [at])或取消归档(另记下恢复时间)。删掉的对话不动。改了返回 true。 */
    @Synchronized
    fun setArchived(conversationId: String, archived: Boolean, at: Long = System.currentTimeMillis()): Boolean {
        if (safe(conversationId) in deleted) return false
        bumpArchiveVersion(conversationId)
        val f = archiveFile(conversationId)
        val ok = if (archived) {
            dir.mkdirs()
            runCatching { f.writeText(at.toString()) }.isSuccess
        } else {
            val removed = !f.exists() || f.delete()
            if (removed && dir.isDirectory) runCatching { restoreFile(conversationId).writeText(at.toString()) }
            removed
        }
        if (ok) changed(conversationId)
        return ok
    }

    internal data class ArchiveCandidate(val id: String, val version: Long)

    /** 自动归档的候选:本账号看得见的对话文件名和版本快照,不读正文。 */
    @Synchronized
    internal fun autoArchiveCandidates(): List<ArchiveCandidate> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty().map { it.name.removeSuffix(".json") }
            .filter(::visible).map { ArchiveCandidate(it, archiveVersions[it] ?: 0L) }

    /**
     * 候选还符合条件才归档:没在跑、挑出来之后没再写过、没置顶、没归档、最近没手动恢复、不是用户此刻在看的,
     * 最后一条消息早于 [cutoff](没有消息时间的旧记录用文件时间)。
     */
    @Synchronized
    internal fun archiveIfStillEligible(candidate: ArchiveCandidate, cutoff: Long, at: Long, isRunning: (String) -> Boolean = { false }): Boolean {
        val id = candidate.id
        val f = file(id)
        if (isRunning(id) || (archiveVersions[id] ?: 0L) != candidate.version || !f.isFile) return false
        if (pinnedAt(id) != null || archivedAt(id) != null || restoredAt(id)?.let { it >= cutoff } == true) return false
        if (_current.value == CurrentChat.Open(id)) return false
        val all = turns(id, includeRunning = true)
        if (all.isEmpty() || all.last().running) return false
        // 按记录里最后一条消息的时刻判断;文件时间会被整理、清理时的重写刷新,只在没有消息时间的旧记录上兜底
        val last = runCatching { (Json.parseToJsonElement(f.readText()) as? JsonArray)?.let(::lastMessageAt) }.getOrNull()
            ?: f.lastModified()
        if (last >= cutoff) return false
        return setArchived(id, archived = true, at = at)
    }

    /**
     * 对话是从哪一页开始的(用户在浏览器页上对着一页问 Huanger);不是、读不到为 null。
     * 放在对话文件旁边的 `.page` 文件里(JSON:url、host、title),不动对话文件的格式;旧对话没有这个文件。
     */
    @Synchronized
    fun pageOrigin(conversationId: String): PageOrigin? = runCatching {
        val f = pageFile(conversationId).takeIf { it.isFile } ?: return@runCatching null
        val o = Json.parseToJsonElement(f.readText()) as? JsonObject ?: return@runCatching null
        PageOrigin(str(o, "url") ?: return@runCatching null, str(o, "host") ?: return@runCatching null, str(o, "title").orEmpty())
    }.getOrNull()

    /** 记下对话从哪一页开始(之后在同一页上接着问时换成最新的那一页)。删掉的对话不动。写进去了返回 true。 */
    @Synchronized
    fun setPageOrigin(conversationId: String, origin: PageOrigin): Boolean {
        if (safe(conversationId) in deleted) return false
        dir.mkdirs()
        val json = buildJsonObject { put("url", origin.url); put("host", origin.host); put("title", origin.title) }
        val ok = runCatching { pageFile(conversationId).writeText(json.toString()) }.isSuccess
        if (ok) changed(conversationId)
        return ok
    }

    /**
     * 把 [sourceId] 的轮次复制成新对话 [targetId],复制到 [throughTurn](0 起,含在内)为止。
     * 源不存在、源文件损坏、[throughTurn] 越界、目标已有对话文件时返回 false,什么都不写。
     * [title] 非空白时写成新对话标题;[origin] 非空时写 `<targetId>.branch`。
     * 标题、网页来源、分支来源都是旁文件,写不进去不影响对话本身已复制好。
     */
    @Synchronized
    fun branch(
        sourceId: String,
        targetId: String,
        throughTurn: Int,
        title: String? = null,
        origin: BranchOrigin? = null,
    ): Boolean = copyBranch(sourceId, targetId, throughTurn, includeTurn = true, title, origin)

    /**
     * 把 [sourceId] 在 [beforeTurn] 之前的轮次(不含这一轮)复制成新对话 [targetId],给「从用户消息重新问」用。
     * [beforeTurn] 为 0 时新对话还没有轮次(和刚新开的对话一样,不进侧栏列表),第一句话存进来后才算这个对话的第一轮。
     * 其余条件同 [branch]。
     */
    @Synchronized
    fun branchBefore(
        sourceId: String,
        targetId: String,
        beforeTurn: Int,
        title: String? = null,
        origin: BranchOrigin? = null,
    ): Boolean = copyBranch(sourceId, targetId, beforeTurn, includeTurn = false, title, origin)

    /** [branch] 和 [branchBefore] 共用:复制 [sourceId] 的前 [turn] 轮([includeTurn] 时连这一轮),再写标题、网页来源、分支来源。 */
    private fun copyBranch(sourceId: String, targetId: String, turn: Int, includeTurn: Boolean, title: String?, origin: BranchOrigin?): Boolean {
        val source = file(sourceId)
        if (!source.isFile) return false
        // 进行中的轮不复制:轮次下标和界面一样只数已结束的
        val records = read(source)?.filterNot { it.first.running } ?: return false
        if (turn !in records.indices) return false
        if (file(targetId).exists()) return false
        deleted -= safe(targetId)
        write(targetId, records.take(if (includeTurn) turn + 1 else turn))
        val copiedRuns = records.take(if (includeTurn) turn + 1 else turn).mapNotNull { it.first.runKey ?: it.first.runId }.toSet()
        if (bodyFile(sourceId).isFile) {
            bodyLedger(sourceId).copyTo(bodyLedger(targetId), targetId, copiedRuns)
        }
        title?.let { writeTitle(targetId, it) }
        pageOrigin(sourceId)?.let { setPageOrigin(targetId, it) }
        // 分支沿用原对话的人格
        persona(sourceId)?.let { setPersona(targetId, it) }
        origin?.let { writeBranchOrigin(targetId, it) }
        return true
    }

    /** 分支来源:从哪个对话的第几轮分出来的;没有、读不到为 null。放在 `<id>.branch` 里。 */
    @Synchronized
    fun branchOrigin(conversationId: String): BranchOrigin? = runCatching {
        val f = branchFile(conversationId).takeIf { it.isFile } ?: return@runCatching null
        val o = Json.parseToJsonElement(f.readText()) as? JsonObject ?: return@runCatching null
        val parentId = str(o, "parent")?.takeIf(String::isNotEmpty) ?: return@runCatching null
        val parentTurn = (o["turn"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.takeIf { it >= 0 } ?: return@runCatching null
        val afterTurn = (o["after"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: return@runCatching null
        val at = (o["at"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: return@runCatching null
        BranchOrigin(parentId, parentTurn, afterTurn, at)
    }.getOrNull()

    /** 写分支来源;先写临时文件再改名,写到一半被杀不会留下半个文件。 */
    private fun writeBranchOrigin(conversationId: String, origin: BranchOrigin) {
        dir.mkdirs()
        val json = buildJsonObject {
            put("parent", origin.parentId); put("turn", origin.parentTurn); put("after", origin.afterTurn); put("at", origin.at)
        }
        val f = branchFile(conversationId)
        val tmp = File(dir, "${f.name}.tmp")
        runCatching {
            tmp.writeText(json.toString())
            if (!tmp.renameTo(f)) {
                f.writeText(json.toString())
                tmp.delete()
            }
        }
    }

    /**
     * 已结束的轮次;文件损坏时当作空对话,不让它挡住新任务。进行中的轮([Turn.running])不在里面:上文、界面、分享、标题
     * 只认结束了的,进行中的由任务自己实时显示。[includeRunning] 只给备份、找运行记录这类要看全的地方。
     */
    @Synchronized
    fun turns(conversationId: String, includeRunning: Boolean = false): List<Turn> =
        (if (includeRunning) all(conversationId) else records(conversationId)).map { it.first }

    /** 每一轮连同这一轮导出的文件(文件卡片);同 [turns],不含进行中的轮。 */
    @Synchronized
    fun records(conversationId: String): List<Pair<Turn, List<SharedFile>>> = all(conversationId).filterNot { it.first.running }

    /** 文件里的全部轮次,含进行中的。 */
    private fun all(conversationId: String): List<Pair<Turn, List<SharedFile>>> {
        val f = file(conversationId)
        if (!f.isFile) return emptyList()
        return read(f).orEmpty()
    }

    /** 读不懂(不是 JSON 数组)时返回 null。 */
    private fun read(f: File): List<Pair<Turn, List<SharedFile>>>? = try {
        (Json.parseToJsonElement(f.readText()) as? JsonArray)?.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun field(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            val turn = Turn(
                field("userText") ?: return@mapNotNull null, field("outcome").orEmpty(), field("status") ?: return@mapNotNull null, field("note"), field("runId"),
                memoryNotes = objects(o, "memoryNotes").mapNotNull { n ->
                    val kind = NoteKind.entries.find { it.name == str(n, "kind") } ?: return@mapNotNull null
                    MemoryNote(kind, str(n, "memoryId") ?: return@mapNotNull null, str(n, "undoToken"), str(n, "pendingId"))
                },
                usedMemory = (o["usedMemory"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                skillNotes = objects(o, "skillNotes").map { n -> SkillNote(str(n, "text").orEmpty(), str(n, "draftId"), str(n, "suspended")) },
                unconfirmed = (o["unconfirmed"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                result = field("result"),
                resultSeen = field("resultSeen") == "true",
                steers = (o["steers"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                interruptedReplies = (o["interruptedReplies"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() } ?: emptyList(),
                finishedReplies = (o["finishedReplies"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() } ?: emptyList(),
                groups = (o["groups"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                narrations = (o["narrations"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                narrationTimes = (o["narrationTimes"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L } ?: emptyList(),
                replies = (o["replies"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                replyTimes = (o["replyTimes"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L } ?: emptyList(),
                at = field("at")?.toLongOrNull() ?: 0L,
                endedAt = field("endedAt")?.toLongOrNull() ?: 0L,
                keptPage = field("keptPage"),
                keptPageClosed = field("keptPageClosed"),
                shareRoute = field("shareRoute"), shareState = field("shareState"), shareId = field("shareId"), shareRebate = field("shareRebate")?.toDoubleOrNull(), shareMatch = field("shareMatch"), shareAuto = field("shareAuto") == "true", shareOneStep = field("shareOneStep") == "true", shareBlock = field("shareBlock"), shareBlockApp = field("shareBlockApp"), shareGate = field("shareGate"), shareReject = field("shareReject"), shareRejectNote = field("shareRejectNote"), shareLifecycle = field("shareLifecycle"),
                runKey = field("runKey"),
                systemNote = field("systemNote"),
                card = field("card"), cardUseId = field("cardUseId"),
                parentRunKey = field("parentRunKey"),
                stageRuns = (o["stageRuns"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                elsewhere = field("elsewhere"),
                stop = field("stop"),
                scheduled = field("scheduled") == "true",
                safetyNotes = (o["safetyNotes"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                safetyCounts = (o["safetyCounts"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.let { k to it } }?.toMap() ?: emptyMap(),
                prices = (o["prices"] as? JsonArray)?.let { a ->
                    runCatching { Json.decodeFromJsonElement(kotlinx.serialization.builtins.ListSerializer(ai.xianhuang.agent.core.general.PriceQuote.serializer()), a) }.getOrNull()
                } ?: emptyList(),
                interactions = (o["interactions"] as? JsonArray)?.let { a ->
                    runCatching { Json.decodeFromJsonElement(kotlinx.serialization.builtins.ListSerializer(ai.xianhuang.agent.core.agent.Interaction.serializer()), a) }.getOrNull()
                } ?: emptyList(),
            )
            turn to (o["files"] as? JsonArray).orEmpty().mapNotNull(::fileOf)
        }
    } catch (e: SerializationException) {
        null
    }

    private fun fileOf(e: kotlinx.serialization.json.JsonElement): SharedFile? {
        val o = e as? JsonObject ?: return null
        fun field(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        return SharedFile(field("name") ?: return null, field("size")?.toLongOrNull() ?: 0, field("savedAs") ?: return null, field("uri") ?: return null)
    }

    /**
     * [runEpoch] 非空时是任务运行的写回:带着运行创建/入队时记下的对话代次,在这里(同一把锁内)和当前代次核对。
     * 对不上说明对话在运行中途被删过,静默丢弃这一轮,不解除墓碑,也不把对话文件重新写出来。
     * 删掉之后新触发的计划取到的是新代次,照旧写入;[runEpoch] 为空的是对话页、提醒等写入,不受影响。
     */
    @Synchronized
    fun append(conversationId: String, turn: Turn, files: List<SharedFile> = emptyList(), runEpoch: Long? = null) {
        if (staleRun(conversationId, runEpoch)) return
        bumpArchiveVersion(conversationId)
        deleted -= safe(conversationId)
        // 有新的一轮写进来:自动取消归档(先删再写,write 发出的 changes 里读到的就是取消归档后的状态)
        archiveFile(conversationId).delete()
        val f = file(conversationId)
        // 头一轮写进一个全新对话(例如电脑交来的任务、别处起的编号):记下当时登录的账号。已有内容的旧对话不在这里认领
        if (!f.exists()) {
            val ownerFile = File(dir, "${safe(conversationId)}.owner")
            if (!ownerFile.exists()) owner()?.let { dir.mkdirs(); runCatching { ownerFile.writeText(it) } }
        }
        val prior = if (f.isFile) read(f) else emptyList()
        if (prior == null) {
            // 损坏的文件挪到一边留着,不拿新内容覆盖掉
            f.renameTo(File(dir, "${f.name}.corrupt-${System.currentTimeMillis()}"))
        }
        write(conversationId, prior.orEmpty() + (turn to files))
    }

    /**
     * 用户发出这一轮时先存下([turn] 是 [Conversation.RUNNING] 状态、带着 [Turn.runKey]),进程被杀也留得住原话。
     * 同一个 [Turn.runKey] 已经有一条就不再加。[runEpoch] 见 [append]。
     */
    @Synchronized
    fun startTurn(conversationId: String, turn: Turn, runEpoch: Long? = null) {
        val key = requireNotNull(turn.runKey) { "进行中的轮要有运行账本编号" }
        if (staleRun(conversationId, runEpoch)) return
        if (all(conversationId).any { it.first.runKey == key }) return
        append(conversationId, turn, runEpoch = runEpoch)
    }

    /**
     * 改进行中、运行账本编号为 [runKey] 的那一轮(拿到运行记录编号、插话、问答时补上);已结束或找不到就不动。
     * 所以收尾之后才到的迟到更新盖不掉结局。改了返回 true。
     */
    @Synchronized
    fun updateRunning(conversationId: String, runKey: String, transform: (Turn) -> Turn): Boolean {
        val f = file(conversationId)
        if (!f.isFile) return false
        val records = read(f) ?: return false
        if (records.none { it.first.running && it.first.runKey == runKey }) return false
        write(conversationId, records.map { (t, fs) -> (if (t.running && t.runKey == runKey) transform(t).copy(runKey = runKey) else t) to fs })
        return true
    }

    /**
     * 任务结束:把运行账本编号为 [runKey] 的那一轮换成结局 [turn](同一条,位置不变)。先找进行中的那条;
     * 服务被销毁时善后可能抢先把它改成了中断,那就用任务自己的结局换掉那条中断(仍是一轮)。
     * 都没有(旧版本开始的任务、先存失败了、[runKey] 为 null)就照旧接在最后。
     * [runEpoch] 见 [append]:对话在运行中途被删过的,结局写不回来,也不把对话重新写出来。
     */
    @Synchronized
    fun finishTurn(conversationId: String, runKey: String?, turn: Turn, files: List<SharedFile> = emptyList(), runEpoch: Long? = null) {
        if (staleRun(conversationId, runEpoch)) return
        val f = file(conversationId)
        val records = if (runKey != null && f.isFile) read(f) else null
        val target = records?.indexOfLast { it.first.running && it.first.runKey == runKey }?.takeIf { it >= 0 }
            ?: records?.indexOfLast { it.first.runKey == runKey }?.takeIf { it >= 0 }
        if (records == null || target == null) {
            append(conversationId, turn.copy(runKey = runKey ?: turn.runKey), files, runEpoch)
            return
        }
        deleted -= safe(conversationId)
        // 跟进并进这一轮时记下的各段(stageRuns)不随结局换掉
        write(conversationId, records.mapIndexed { i, r ->
            // 卡片消息(开始时存下的)不随结局换掉
            if (i == target) turn.copy(runKey = runKey, stageRuns = (r.first.stageRuns + turn.stageRuns).distinct(),
                card = turn.card ?: r.first.card, cardUseId = turn.cardUseId ?: r.first.cardUseId) to files else r
        })
    }

    /** 去掉运行账本编号为 [runKey] 的那条进行中的轮(善后时已经有别的一轮记了它的结局)。去掉了返回 true。 */
    @Synchronized
    fun dropRunning(conversationId: String, runKey: String): Boolean {
        val f = file(conversationId)
        if (!f.isFile) return false
        val records = read(f) ?: return false
        val rest = records.filterNot { it.first.running && it.first.runKey == runKey }
        if (rest.size == records.size) return false
        write(conversationId, rest)
        return true
    }

    /**
     * 跟进的一段(条件检查、跟进那一轮)开了运行记录 [recordId]:记进它并进的那一轮([rootRunKey] 是那一轮的 [Turn.runKey])的
     * [Turn.stageRuns],「运行过程」据此把几段合成一个。找不到那一轮就不动;同一段只记一次。记了返回 true。
     */
    @Synchronized
    fun addStage(conversationId: String, rootRunKey: String, recordId: String): Boolean {
        val f = file(conversationId)
        if (!f.isFile) return false
        val records = read(f) ?: return false
        val target = records.indexOfLast { it.first.runKey == rootRunKey }.takeIf { it >= 0 } ?: return false
        val turn = records[target].first
        val next = ai.xianhuang.agent.core.followup.FollowupLink.withStage(turn.stageRuns, recordId)
        if (next == turn.stageRuns) return true
        write(conversationId, records.mapIndexed { i, r -> if (i == target) r.first.copy(stageRuns = next) to r.second else r })
        return true
    }

    /** 改运行编号为 [runId] 的那一轮(任务结束后补上判的结局、记忆与技能提示);找不到就不动。 */
    @Synchronized
    fun updateTurn(conversationId: String, runId: String, transform: (Turn) -> Turn) {
        val f = file(conversationId)
        if (!f.isFile) return
        val records = read(f) ?: return
        if (records.none { it.first.runId == runId }) return
        write(conversationId, records.map { (t, fs) -> (if (t.runId == runId) transform(t) else t) to fs })
    }

    /** 记忆删了或全部清除时:去掉指向这些条目的提示和「用到」记录;[ids] 为 null 时去掉全部。 */
    @Synchronized
    fun stripMemory(ids: Set<String>?) {
        dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty().forEach { f ->
            val records = read(f) ?: return@forEach
            fun keep(id: String) = ids != null && id !in ids
            val stripped = records.map { (t, fs) -> t.copy(memoryNotes = t.memoryNotes.filter { keep(it.memoryId) }, usedMemory = t.usedMemory.filter(::keep)) to fs }
            if (stripped != records) {
                // 去掉提示不算聊过:文件修改时间还原,没有消息时刻的旧记录在历史里的时间也不跳到此刻
                val mtime = f.lastModified()
                write(f.name.removeSuffix(".json"), stripped)
                if (mtime > 0) f.setLastModified(mtime)
            }
        }
    }

    private fun write(conversationId: String, all: List<Pair<Turn, List<SharedFile>>>) {
        dir.mkdirs()
        val json = JsonArray(all.map { (it, fs) ->
            buildJsonObject {
                put("userText", it.userText); put("outcome", it.outcome); put("status", it.status)
                it.systemNote?.let { n -> put("systemNote", n) }
                it.card?.let { c -> put("card", c) }; it.cardUseId?.let { u -> put("cardUseId", u) }
                it.note?.let { n -> put("note", n) }; it.runId?.let { r -> put("runId", r) }; it.result?.let { r -> put("result", r) }; if (it.resultSeen) put("resultSeen", true)
                it.runKey?.let { k -> put("runKey", k) }
                it.parentRunKey?.let { k -> put("parentRunKey", k) }
                if (it.stageRuns.isNotEmpty()) put("stageRuns", JsonArray(it.stageRuns.map(::JsonPrimitive)))
                it.elsewhere?.let { d -> put("elsewhere", d) }
                it.stop?.let { v -> put("stop", v) }
                if (it.scheduled) put("scheduled", true)
                if (it.safetyNotes.isNotEmpty()) put("safetyNotes", JsonArray(it.safetyNotes.map(::JsonPrimitive)))
                if (it.safetyCounts.isNotEmpty()) put("safetyCounts", JsonObject(it.safetyCounts.mapValues { (_, n) -> JsonPrimitive(n) }))
                // 只存种类和编号:记忆内容只在加密的记忆文件里,界面现取
                if (it.memoryNotes.isNotEmpty()) put("memoryNotes", JsonArray(it.memoryNotes.map { n ->
                    buildJsonObject {
                        put("kind", n.kind.name); put("memoryId", n.memoryId)
                        n.undoToken?.let { t -> put("undoToken", t) }; n.pendingId?.let { p -> put("pendingId", p) }
                    }
                }))
                if (it.usedMemory.isNotEmpty()) put("usedMemory", JsonArray(it.usedMemory.map(::JsonPrimitive)))
                if (it.unconfirmed.isNotEmpty()) put("unconfirmed", JsonArray(it.unconfirmed.map(::JsonPrimitive)))
                if (it.steers.isNotEmpty()) put("steers", JsonArray(it.steers.map(::JsonPrimitive)))
                if (it.interruptedReplies.any(String::isNotEmpty)) put("interruptedReplies", JsonArray(it.interruptedReplies.map(::JsonPrimitive)))
                if (it.finishedReplies.any(String::isNotEmpty)) put("finishedReplies", JsonArray(it.finishedReplies.map(::JsonPrimitive)))
                if (it.groups.isNotEmpty()) put("groups", JsonArray(it.groups.map(::JsonPrimitive)))
                if (it.narrations.isNotEmpty()) put("narrations", JsonArray(it.narrations.map(::JsonPrimitive)))
                if (it.narrationTimes.isNotEmpty()) put("narrationTimes", JsonArray(it.narrationTimes.map(::JsonPrimitive)))
                if (it.replies.isNotEmpty()) put("replies", JsonArray(it.replies.map(::JsonPrimitive)))
                if (it.replyTimes.isNotEmpty()) put("replyTimes", JsonArray(it.replyTimes.map(::JsonPrimitive)))
                if (it.at > 0) put("at", it.at)
                if (it.endedAt > 0) put("endedAt", it.endedAt)
                it.keptPage?.let { h -> put("keptPage", h) }; it.keptPageClosed?.let { r -> put("keptPageClosed", r) }
                it.shareRoute?.let { r -> put("shareRoute", r) }; it.shareState?.let { s -> put("shareState", s) }; it.shareId?.let { s -> put("shareId", s) }; it.shareRebate?.let { p -> put("shareRebate", p) }; it.shareMatch?.let { m -> put("shareMatch", m) }; if (it.shareAuto) put("shareAuto", true); if (it.shareOneStep) put("shareOneStep", true); it.shareBlock?.let { v -> put("shareBlock", v) }; it.shareBlockApp?.let { v -> put("shareBlockApp", v) }; it.shareGate?.let { v -> put("shareGate", v) }; it.shareReject?.let { v -> put("shareReject", v) }; it.shareRejectNote?.let { v -> put("shareRejectNote", v) }; it.shareLifecycle?.let { v -> put("shareLifecycle", v) }
                if (it.prices.isNotEmpty()) put("prices",
                    Json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(ai.xianhuang.agent.core.general.PriceQuote.serializer()), it.prices))
                if (it.interactions.isNotEmpty()) put("interactions",
                    Json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(ai.xianhuang.agent.core.agent.Interaction.serializer()), it.interactions))
                if (it.skillNotes.isNotEmpty()) put("skillNotes", JsonArray(it.skillNotes.map { n ->
                    buildJsonObject { put("text", n.text); n.draftId?.let { d -> put("draftId", d) }; n.suspended?.let { x -> put("suspended", x) } }
                }))
                if (fs.isNotEmpty()) put("files", JsonArray(fs.map { f ->
                    buildJsonObject { put("name", f.name); put("size", f.size); put("savedAs", f.savedAs); put("uri", f.uri) }
                }))
            }
        })
        // 先写临时文件再改名,写到一半被杀不会留下半个文件
        val tmp = File(dir, "${file(conversationId).name}.tmp")
        tmp.writeText(json.toString())
        if (!tmp.renameTo(file(conversationId))) {
            file(conversationId).writeText(json.toString())
            tmp.delete()
        }
        bodyLedger(conversationId).append(all.flatMap { (turn, _) ->
            legacyBodyMessages(conversationId, turn, hasPublishedBody = true).filter { it.author == "user" || it.author == FOLLOWUP_AUTHOR }
        })
        changed(conversationId)
    }

    private fun objects(o: JsonObject, k: String) = (o[k] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
    private fun str(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.contentOrNull

    companion object {
        /** App 进程里共用的那一份(读写都在它的锁里串行)。 */
        fun shared(context: Context): ConversationStore = (context.applicationContext as ai.xianhuang.agent.HuangerApp).conversations

        /** `current` 文件里表示「新开还没说话的对话」的那个值(对话编号只会是字母数字、`-`、`_`,不会撞上)。 */
        private const val CURRENT_FRESH = "fresh"

        /**
         * 对话记录里最后一条消息的时刻(毫秒):各轮的开始/结束、途中说明与回复、来回问答的时刻里最晚的;一个都没有为 null。
         * 云同步拉下来的对话按它显示时间(0.6.14 真机:拉下来的旧对话全显示成登录那一刻)。
         */
        fun lastMessageAt(turns: JsonArray): Long? {
            fun JsonElement?.long(): Long? = (this as? JsonPrimitive)?.longOrNull ?: (this as? JsonPrimitive)?.doubleOrNull?.toLong()
            fun JsonElement?.longs(): List<Long> = (this as? JsonArray)?.mapNotNull { it.long() }.orEmpty()
            return turns.flatMap { t ->
                val o = t as? JsonObject ?: return@flatMap emptyList()
                listOfNotNull(o["at"].long(), o["endedAt"].long()) + o["narrationTimes"].longs() + o["replyTimes"].longs() +
                    (o["interactions"] as? JsonArray)?.flatMap { i -> (i as? JsonObject)?.let { listOfNotNull(it["at"].long(), it["answeredAt"].long()) }.orEmpty() }.orEmpty()
            }.filter { it > 0 }.maxOrNull()
        }

        /** 一轮里记下的消息时刻(和 [lastMessageAt] 同一套:开始/结束、途中说明与回复、来回问答),只留大于 0 的。 */
        internal fun turnTimes(t: Turn): List<Long> =
            (listOf(t.at, t.endedAt) + t.narrationTimes + t.replyTimes + t.interactions.flatMap { listOf(it.at, it.answeredAt ?: 0L) }).filter { it > 0 }

        /** 随对话一起备份的旁文件种类。 */
        val SIDECARS = listOf("pin", "page", "branch", "topics", "body", "archive", "turn-topics")
    }

    // id 来自 newConversation 或外部传入,只留安全字符,免得拼出目录外的路径
    /** 云同步用:对话文件原文(JSON 数组)与修改时间;没有为 null。 */
    @Synchronized
    fun rawJson(conversationId: String): Pair<String, Long>? {
        val f = file(conversationId)
        return if (f.isFile) runCatching { f.readText() to f.lastModified() }.getOrNull() else null
    }

    /**
     * 云同步用:把服务器上的对话写回本机(读得懂才写),标题一起;写了发一次 [changes]。
     * 对话文件的修改时间(历史列表的时间、排序)设成原对话最后一条消息的时刻([lastMessageAt]),不是拉取的时刻;
     * 记录里没有时刻(很旧的记录)时用 [fallbackAt](服务端这份备份的时间),本机已有这个对话时不早于本机原来的时间。
     */
    @Synchronized
    fun importRaw(conversationId: String, json: String, title: String?, fallbackAt: Long): Boolean {
        if (safe(conversationId) in deleted) return false
        val parsed = runCatching { Json.parseToJsonElement(json) as? JsonArray }.getOrNull() ?: return false
        if (parsed.isEmpty()) return false
        dir.mkdirs()
        val f = file(conversationId)
        val before = if (f.isFile) f.lastModified() else 0L
        val tmp = File(dir, "${f.name}.sync")
        tmp.writeText(json)
        if (!tmp.renameTo(f)) { f.writeText(json); tmp.delete() }
        val at = (lastMessageAt(parsed) ?: fallbackAt.takeIf { it > 0 } ?: before.takeIf { it > 0 } ?: System.currentTimeMillis())
        f.setLastModified(maxOf(at, before))
        if (!title.isNullOrBlank()) runCatching { titleFile(conversationId).writeText(title) }
        changed(conversationId)
        return true
    }

    /** 云备份用:置顶、网页来源、分支来源、话题这几个旁文件的原文(有才给)。键是 pin/page/branch/topics。 */
    @Synchronized
    fun sidecars(conversationId: String): Map<String, String> = SIDECARS.filter { it != "body" || visible(conversationId) }.mapNotNull { kind ->
        val f = sidecarFile(conversationId, kind)
        if (f.isFile) runCatching { kind to f.readText() }.getOrNull() else null
    }.toMap()

    /**
     * 云恢复用:写回旁文件。只认 [SIDECARS] 里的种类,内容读得懂才写;本机已有的不覆盖,
     * 除非 [replace](对话正文刚被更新的远端版本替换时,话题起点跟着正文走)。写了返回写了几个。
     */
    @Synchronized
    fun importSidecars(conversationId: String, values: Map<String, String>, replace: Boolean = false): Int {
        if (safe(conversationId) in deleted) return 0
        var n = 0
        for ((kind, text) in values) {
            if (kind !in SIDECARS || text.length > 256 * 1024) continue
            if (kind == "body") {
                if (visible(conversationId) && runCatching { bodyLedger(conversationId).import(text, conversationId) }.getOrDefault(false)) n++
                continue
            }
            val valid = when (kind) {
                "pin", "archive" -> text.trim().toLongOrNull() != null
                else -> runCatching { Json.parseToJsonElement(text).let { if (kind == "topics") it is JsonArray else it is JsonObject } }.getOrDefault(false)
            }
            if (!valid) continue
            val f = sidecarFile(conversationId, kind)
            if (f.exists() && !(replace && (kind == "topics" || kind == "turn-topics"))) continue
            dir.mkdirs()
            if (runCatching { f.writeText(text) }.isSuccess) n++
        }
        if (n > 0) changed(conversationId)
        return n
    }

    private fun sidecarFile(id: String, kind: String) = when (kind) {
        "pin" -> pinFile(id); "page" -> pageFile(id); "branch" -> branchFile(id); "body" -> bodyFile(id); "archive" -> archiveFile(id)
        "turn-topics" -> turnTopicsFile(id); else -> topicsFile(id)
    }

    private fun file(id: String) = File(dir, "${safe(id)}.json")
    private fun titleFile(id: String) = File(dir, "${safe(id)}.title")
    private fun pinFile(id: String) = File(dir, "${safe(id)}.pin")
    private fun pageFile(id: String) = File(dir, "${safe(id)}.page")
    private fun branchFile(id: String) = File(dir, "${safe(id)}.branch")
    private fun topicsFile(id: String) = File(dir, "${safe(id)}.topics")
    private fun turnTopicsFile(id: String) = File(dir, "${safe(id)}.turn-topics")
    private fun archiveFile(id: String) = File(dir, "${safe(id)}.archive")
    private fun restoreFile(id: String) = File(dir, "${safe(id)}.restored")
    private fun personaFile(id: String) = File(dir, "${safe(id)}.persona")

    /**
     * 这个对话绑定的人格 id(`<id>.persona`,只在本机,不进云备份);没绑过、读不到为 null(按新对话默认人格算由调用方决定)。
     * 参考上游 Mika 370ad6689 的对话旁文件;我们只存一个 id,不存历史。
     */
    @Synchronized
    fun persona(conversationId: String): String? =
        runCatching { personaFile(conversationId).takeIf { it.isFile }?.readText()?.trim() }.getOrNull()
            ?.takeIf { ai.xianhuang.agent.settings.PersonaStore.isValidId(it) }

    /** 给对话绑定人格;删掉的对话不写。写进去了返回 true。 */
    @Synchronized
    fun setPersona(conversationId: String, personaId: String): Boolean {
        if (safe(conversationId) in deleted || !ai.xianhuang.agent.settings.PersonaStore.isValidId(personaId)) return false
        dir.mkdirs()
        return runCatching { personaFile(conversationId).writeText(personaId) }.isSuccess
    }

    /**
     * 对话里的话题:第一个话题从第 0 轮开始、标题就是对话标题;之后在同一个对话里聊到完全不同的事时,
     * 从那一轮起记一个新话题([addTopic])。历史记录里列的是话题,不是对话。
     */
    @Synchronized
    fun topics(conversationId: String): List<Topic> {
        // 列表刚读过时条目已在:对话文件没再改过就直接用(旁文件经本存储改时 [changed] 已丢掉条目),不再列目录
        val cached = summaryCache[safe(conversationId)]?.takeIf { val f = file(conversationId); it.mtime == f.lastModified() && it.length == f.length() }
        val e = cached ?: entry(conversationId, null)
        e?.topics?.let { return it }
        return readTopics(conversationId).also { if (e != null) e.topics = it }
    }

    private fun readTopics(conversationId: String): List<Topic> {
        val first = Topic(0, title(conversationId) ?: turns(conversationId).firstOrNull()?.userText.orEmpty(), 0L)
        val extra = runCatching {
            val f = topicsFile(conversationId).takeIf { it.isFile } ?: return@runCatching emptyList()
            (Json.parseToJsonElement(f.readText()) as JsonArray).mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val start = (o["start"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return@mapNotNull null
                Topic(start, str(o, "title").orEmpty(), (o["at"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L)
            }
        }.getOrDefault(emptyList()).filter { it.start > 0 }.sortedBy { it.start }.distinctBy { it.start }
        return listOf(first) + extra
    }

    /** 从第 [start] 轮(0 起)起是一个新话题 [title];已经有从这一轮起的话题就不动。删掉的对话不记。 */
    @Synchronized
    fun addTopic(conversationId: String, start: Int, title: String, at: Long = System.currentTimeMillis()): Boolean {
        if (start <= 0 || safe(conversationId) in deleted || title.isBlank()) return false
        val now = topics(conversationId).drop(1)
        if (now.any { it.start == start }) return false
        val all = (now + Topic(start, title.trim(), at)).sortedBy { it.start }
        dir.mkdirs()
        topicsFile(conversationId).writeText(JsonArray(all.map { t ->
            buildJsonObject { put("start", t.start); put("title", t.title); put("at", t.at) }
        }).toString())
        changed(conversationId)
        return true
    }

    /** 记下的「第 i 轮属于哪个话题(起始轮号)」(`<id>.turn-topics`,JSON 对象 轮号→起始轮号);没记的轮不在里面。 */
    @Synchronized
    fun turnTopics(conversationId: String): Map<Int, Int> = runCatching {
        val f = turnTopicsFile(conversationId).takeIf { it.isFile } ?: return@runCatching emptyMap()
        (Json.parseToJsonElement(f.readText()) as JsonObject).mapNotNull { (k, v) ->
            val i = k.toIntOrNull() ?: return@mapNotNull null
            val s = (v as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return@mapNotNull null
            if (i < 0 || s < 0 || s > i) null else i to s
        }.toMap()
    }.getOrDefault(emptyMap())

    /** 第 [turnIndex] 轮属于从第 [start] 轮起的话题。删掉的对话不记。 */
    @Synchronized
    fun setTurnTopic(conversationId: String, turnIndex: Int, start: Int): Boolean {
        if (turnIndex < 0 || start < 0 || start > turnIndex || safe(conversationId) in deleted) return false
        val now = turnTopics(conversationId)
        if (now[turnIndex] == start) return false
        writeTurnTopics(conversationId, now + (turnIndex to start))
        changed(conversationId)
        return true
    }

    /** 前 [turnCount] 轮每一轮属于哪个话题(起始轮号):记下的用记下的,没记的按话题区间推出(旧数据)。 */
    @Synchronized
    fun owners(conversationId: String, turnCount: Int): List<Int> =
        ai.xianhuang.agent.core.agent.TopicScope.owners(turnCount, topics(conversationId).map { ai.xianhuang.agent.core.agent.TopicScope.Topic(it.start, it.title) }, turnTopics(conversationId))

    /**
     * 每个话题(起始轮号)最后一轮的时间(结束时间,没有用开始时间):回到过的旧话题按它最近那一轮算(历史记录排序和显示用)。
     * 没记过归属(没有回到过旧话题)时为空,调用方照旧按下一个话题开始的时间推。
     */
    @Synchronized
    fun topicActive(conversationId: String): Map<Int, Long> {
        if (turnTopics(conversationId).isEmpty()) return emptyMap()
        val turns = turns(conversationId)
        val owner = owners(conversationId, turns.size)
        val out = HashMap<Int, Long>()
        turns.forEachIndexed { i, t -> val at = maxOf(t.endedAt, t.at); if (at > (out[owner[i]] ?: 0L)) out[owner[i]] = at }
        return out
    }

    private fun writeTurnTopics(conversationId: String, map: Map<Int, Int>) {
        dir.mkdirs()
        val f = turnTopicsFile(conversationId)
        if (map.isEmpty()) { f.delete(); return }
        f.writeText(JsonObject(map.toSortedMap().entries.associate { (k, v) -> k.toString() to JsonPrimitive(v) }).toString())
    }

    /**
     * 只删对话里的一个话题(属于从第 [start] 轮起的那个话题的各轮,回到它的轮次也算;没记归属的旧数据就是到下一个话题之前的那几轮),
     * 对话的其余部分和别的话题留着,后面各轮和话题的起点前移。
     * 第一个话题([start] 为 0)不在这里删,那是删整个对话。只改本机:对话记录不上云。删了几轮就返回几。
     */
    @Synchronized
    fun deleteTopic(conversationId: String, start: Int): Int {
        if (start <= 0 || safe(conversationId) in deleted) return 0
        val topics = topics(conversationId)
        if (topics.none { it.start == start }) return 0
        // 话题起点按已结束的轮数;进行中的轮留着不删
        val all = all(conversationId)
        val finished = all.indices.filterNot { all[it].first.running }
        val owner = owners(conversationId, finished.size)
        val goneTurns = finished.indices.filter { owner[it] == start }.toSet()
        if (goneTurns.isEmpty()) return 0
        val shift = { k: Int -> k - goneTurns.count { it < k } }
        val rest = topics.drop(1).filter { it.start != start }.map { it.copy(start = shift(it.start)) }
        topicsFile(conversationId).writeText(JsonArray(rest.map { t ->
            buildJsonObject { put("start", t.start); put("title", t.title); put("at", t.at) }
        }).toString())
        writeTurnTopics(conversationId, finished.indices.filter { it !in goneTurns }.associate { shift(it) to shift(owner[it]) })
        val gone = goneTurns.map { finished[it] }.toSet()
        val goneRuns = all.filterIndexed { idx, _ -> idx in gone }.mapNotNull { it.first.runKey ?: it.first.runId }.toSet()
        bodyLedger(conversationId).removeRuns(goneRuns)
        write(conversationId, all.filterIndexed { idx, _ -> idx !in gone })
        return goneTurns.size
    }

    /** 用户此刻在哪个对话,见 [CurrentChat];不是 `.json`,不进 [list]。 */
    private fun currentFile() = File(dir, "current")
    private fun safe(id: String) = id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
}

data class ConversationSummary(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val pinnedAt: Long? = null,
    val page: PageOrigin? = null,
    val branchOf: BranchOrigin? = null,
    /**
     * 最后一轮是同一账号另一台设备上的、还没结局的([ai.xianhuang.agent.core.agent.Conversation.ELSEWHERE]):那台设备的名字
     * (不知道为空串)。侧栏据此写「在另一台设备上运行」,不列进「进行中」。否则为 null。
     */
    val elsewhere: String? = null,
    /** 最后一轮还在进行中(本机发出、还没结局):历史记录和侧栏标「进行中」。 */
    val running: Boolean = false,
    /** 归档的时间;没归档为 null。 */
    val archivedAt: Long? = null,
    /** 最近一次手动取消归档的时间;自动归档据此给一段宽限。 */
    val restoredAt: Long? = null,
)

/** 对话里的一个话题:从第 [start] 轮(0 起)开始;[at] 记下的时间(第一个话题为 0,用对话的时间)。 */
data class Topic(val start: Int, val title: String, val at: Long)

/** 分支来源:从 [parentId] 的第 [parentTurn] 轮(0 起)分出来的;[afterTurn] 为 false 时是复制到这一轮之前(第 2 阶段从用户消息重新问)。 */
data class BranchOrigin(val parentId: String, val parentTurn: Int, val afterTurn: Boolean, val at: Long)

/**
 * 用户此刻在哪个对话:App 里新开、还没说过话的是 [Fresh],正在看的是 [Open];没有记录(没进过 Huanger、旧版本)为 null。
 * 悬浮胶囊据此接着该接的那个,而不是按「哪个对话文件最后被写过」去猜——新开的对话还没有文件,猜出来的会是上一个。
 */
sealed interface CurrentChat {
    data object Fresh : CurrentChat

    data class Open(val id: String) : CurrentChat
}

/** 对话从哪一页开始:网址、主机名、页面标题(没有为空串)。 */
data class PageOrigin(val url: String, val host: String, val title: String = "")
