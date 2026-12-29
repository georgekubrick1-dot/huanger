package ai.xianhuang.agent.calls

import ai.xianhuang.agent.core.cap.calls.PhoneCallTask
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.prompt.Prompts
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 通话后的整理:让模型按转写逐题整理,再把结果做成给模型的 JSON 和给人看的 Markdown。 */
internal object CallSummaries {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val TIMEOUT_MS = 90_000L

    /** 模型整理出的结果;[result] 是 completed / inconvenient / cut_off。 */
    class Made(val result: String, val summary: CallSummary)

    /** 各题都按未确认记(没接通、没说上话、整理失败时用);[note] 写进每题的要点。 */
    fun unconfirmed(questions: List<String>, note: String, conclusion: String): CallSummary = CallSummary(
        answers = questions.map { CallAnswer(it, CallAnswer.UNCONFIRMED, note) },
        followUp = emptyList(), conclusion = conclusion, generated = false,
    )

    /**
     * 给机主看的整理结果用哪种语言写(跟界面语言:中文界面用中文,其余用英语)以及其中的固定说法。
     * 通话本身用什么语言是另一回事(见 [PhoneCallTask.language])。
     */
    class Words(
        val language: String, val locale: Locale,
        val title: String, val time: String, val number: String, val goal: String, val outcome: String, val duration: (Long) -> String,
        val englishCall: String, val conclusion: String, val answersHead: String, val answered: String, val unconfirmed: String,
        val calleeHead: String, val replied: String, val notReplied: String, val followHead: String, val transcriptHead: String,
        val other: String, val colon: String, val open: String, val close: String,
    ) {
        companion object {
            val ZH = Words(
                "中文", Locale.CHINA, "电话确认结果", "时间", "号码", "目的", "通话结果", { "通话 $it 秒" },
                "通话语言：英语（原话摘录和转写保留英语原文）", "结论",
                "## 逐题结果\n\n| 序号 | 问题 | 结果 | 回答要点 | 原话摘录 |", "已确认", "未确认",
                "对方的提问", "已答", "未答，待回复", "需要人工跟进", "通话转写", "对方", "：", "（", "）",
            )
            val EN = Words(
                "English", Locale.US, "Phone check result", "Time", "Number", "Purpose", "Outcome", { "$it s on the call" },
                "Call language: English", "Conclusion",
                "## Answers\n\n| # | Question | Result | Key points | Quote |", "Confirmed", "Not confirmed",
                "Questions from the other person", "answered", "not answered, needs a reply", "Needs follow-up", "Transcript", "Other person", ": ", " (", ")",
            )

            /** 界面语言是中文用中文,其余用英语。 */
            fun of(uiLanguage: String?): Words = if (uiLanguage == "zh") ZH else EN
        }
    }

    /** 让 [model] 整理,给机主看的部分用 [words] 的语言写;超时、出错、输出不是要的 JSON 时为 null。转写只当数据交给模型。 */
    suspend fun make(model: ChatModel, task: PhoneCallTask, transcript: List<CallLine>, words: Words = Words.ZH, assistant: String = "AI"): Made? {
        val input = buildString {
            append("【这通电话的目的】\n").append(task.goal).append("\n\n【要确认的事】\n")
            task.questions.forEachIndexed { i, q -> append(i + 1).append(". ").append(q).append('\n') }
            append("\n【通话转写】（「").append(assistant).append("」是 AI 助手，「对方」是接电话的人）\n")
            transcript.forEach { l -> append(if (l.role == CallLine.AI) "$assistant：" else "对方：").append(l.text).append('\n') }
        }
        val system = Prompts.fill(Prompts.role("call_summary"), mapOf("assistant" to assistant, "resultLanguage" to words.language))
        val text = withTimeoutOrNull(TIMEOUT_MS) {
            runCatching {
                model.complete(system, listOf(Message(Role.User, listOf(Part.Text(input)), Author.Huanger)), emptyList())
                    .parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
            }.getOrNull()
        } ?: return null
        return parse(text, task.questions)
    }

    /** 从模型的输出里取出 JSON 对象并按问题顺序对齐;每个问题都有一项,模型漏掉的记未确认。 */
    fun parse(text: String, questions: List<String>): Made? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val o = runCatching { json.parseToJsonElement(text.substring(start, end + 1)).jsonObject }.getOrNull() ?: return null
        fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        fun JsonObject.arr(k: String) = (this[k] as? JsonArray).orEmpty()
        val given = o.arr("answers").mapNotNull { it as? JsonObject }
        val answers = questions.mapIndexed { i, q ->
            val a = given.getOrNull(i)
            val status = if (a?.s("status") == CallAnswer.ANSWERED) CallAnswer.ANSWERED else CallAnswer.UNCONFIRMED
            CallAnswer(q, status, a?.s("points").orEmpty().take(400), a?.s("quote").orEmpty().take(200))
        }
        val asked = o.arr("callee_questions").mapNotNull { it as? JsonObject }.take(10).map {
            CalleeQuestion(it.s("question").take(200), (it["answered"] as? JsonPrimitive)?.booleanOrNull == true, it.s("reply").take(300))
        }.filter { it.question.isNotBlank() }
        val follow = o.arr("follow_up").mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.take(200) }.filter { it.isNotBlank() }.take(10)
        val result = when (o.s("result")) {
            CallRecord.COMPLETED -> CallRecord.COMPLETED
            CallRecord.INCONVENIENT -> CallRecord.INCONVENIENT
            else -> CallRecord.CUT_OFF
        }
        return Made(result, CallSummary(answers, asked, follow, o.s("conclusion").take(300), generated = true))
    }

    /** 工具结果:给模型看的 JSON,不带号码。 */
    fun result(r: CallRecord): JsonObject = buildJsonObject {
        put("ok", r.status != CallRecord.FAILED)
        put("status", r.status)
        if (r.reason.isNotBlank()) put("reason", r.reason)
        put("connected", r.connected)
        put("durationSec", r.durationSec)
        // 接管后电话还在机主手里(可能还在响铃):只写 taken_over,模型会说成「没接通、通话已结束」(0.7.3.20 真机)
        if (r.status == CallRecord.TAKEN_OVER) put("message", TAKEN_OVER_NOTE)
        putJsonArray("answers") {
            r.summary.answers.forEach { a ->
                add(buildJsonObject {
                    put("question", a.question); put("status", a.status)
                    if (a.points.isNotBlank()) put("points", a.points)
                    if (a.quote.isNotBlank()) put("quote", a.quote)
                })
            }
        }
        if (r.summary.calleeQuestions.isNotEmpty()) put("calleeQuestions", buildJsonArray {
            r.summary.calleeQuestions.forEach { q ->
                add(buildJsonObject { put("question", q.question); put("answered", q.answered); if (q.reply.isNotBlank()) put("reply", q.reply) })
            }
        })
        if (r.summary.followUp.isNotEmpty()) put("followUp", buildJsonArray { r.summary.followUp.forEach { add(JsonPrimitive(it)) } })
        put("conclusion", r.summary.conclusion)
        put("language", r.language)
        if (!r.summary.generated && r.connected) put("summaryNote", "The call was not organized by the model; answers are marked unconfirmed. The transcript is in the call record.")
        r.summaryFile?.let { put("summaryFile", it) }
        put("recordingSaved", r.recording)
        put("callId", r.id)
    }

    private const val TAKEN_OVER_NOTE = "The user took this call over. It was not hung up: the user is on the line now, or it is still ringing and they will talk once it is answered. " +
        "`connected` and `durationSec` are as of that moment, and an idle phase only means 晃儿 is out of the call. Tell the user the call is theirs, plus what had been answered before that; there is nothing to redial."

    /** 给人看的整理结果,固定说法按 [words] 的语言;[number] 传打过码的号码,[assistant] 是转写里 AI 这一方的称呼。 */
    fun markdown(r: CallRecord, number: String, statusLabel: String, words: Words = Words.ZH, assistant: String = "AI"): String = buildString {
        val w = words
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm", w.locale).format(Date(r.startedAt))
        append("# ").append(w.title).append("\n\n")
        append("- ").append(w.time).append(w.colon).append(time).append('\n')
        append("- ").append(w.number).append(w.colon).append(number).append('\n')
        append("- ").append(w.goal).append(w.colon).append(r.goal).append('\n')
        append("- ").append(w.outcome).append(w.colon).append(statusLabel)
        if (r.connected) append(w.open).append(w.duration(r.durationSec)).append(w.close)
        append('\n')
        if (r.language == PhoneCallTask.LANG_EN) append("- ").append(w.englishCall).append('\n')
        if (r.summary.conclusion.isNotBlank()) append("- ").append(w.conclusion).append(w.colon).append(r.summary.conclusion).append('\n')
        append('\n').append(w.answersHead).append("\n|---|---|---|---|---|\n")
        r.summary.answers.forEachIndexed { i, a ->
            append("| ").append(i + 1).append(" | ").append(cell(a.question)).append(" | ")
                .append(if (a.status == CallAnswer.ANSWERED) w.answered else w.unconfirmed).append(" | ")
                .append(cell(a.points)).append(" | ").append(cell(a.quote)).append(" |\n")
        }
        if (r.summary.calleeQuestions.isNotEmpty()) {
            append("\n## ").append(w.calleeHead).append("\n\n")
            r.summary.calleeQuestions.forEach { q ->
                append("- ").append(q.question).append(w.colon).append(if (q.answered) w.replied else w.notReplied)
                if (q.reply.isNotBlank()) append(w.open).append(q.reply).append(w.close)
                append('\n')
            }
        }
        if (r.summary.followUp.isNotEmpty()) {
            append("\n## ").append(w.followHead).append("\n\n")
            r.summary.followUp.forEach { append("- ").append(it).append('\n') }
        }
        if (r.transcript.isNotEmpty()) {
            append("\n## ").append(w.transcriptHead).append("\n\n")
            r.transcript.forEach { l -> append(if (l.role == CallLine.AI) assistant else w.other).append(w.colon).append(l.text).append("\n\n") }
        }
    }

    private fun cell(s: String) = s.replace("|", "／").replace("\n", " ").ifBlank { "—" }
}
