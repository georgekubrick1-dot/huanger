package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.routebook.DraftTree
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 服务端去隐私规则的对照(后端仓库 apps/api/src/modules/huanger/routebook/routebook-scrub.ts,测试服 d043e5b425):
 * - premask:用户输入 userTexts = args 里键名命中 INPUT_KEYS 的字符串值、target.value、输入框没带值时的 target.name、
 *   input/chat/notification/list 节点文字;≥2 个字、不是 ▢、不是纯 `{n}` 才算。
 * - leaks:去隐私后的 task 和路线里仍出现任何 userText → rule_leak。
 * - 检查模型(CHECK_PROMPT)要求结果里不再有「搜索词、填写的文字、选中的商品」:App 端把这些词在公开文字里换成 ▢,
 *   这里按「公开文字(task、段原话、控件名、屏上文字)里不出现任何 userText」核对,比服务端规则更严。
 * 返回仍留着的 userText(空 = 通过)。
 */
object ServerScrubRules {
    private val INPUT_KEYS = Regex("^(text|query|value|content|input|keyword|keywords|message)$", RegexOption.IGNORE_CASE)
    private val SLOT_ONLY = Regex("^(\\s*\\{\\d+\\}\\s*)+$")
    private val CONTENT_KINDS = setOf("input", "chat", "notification", "list")
    private const val MASK = "▢"

    fun userTexts(tree: DraftTree): List<String> {
        val user = LinkedHashSet<String>()
        fun add(s: String?) {
            val t = s?.trim().orEmpty()
            if (t.codePointCount(0, t.length) >= 2 && t != MASK && !SLOT_ONLY.matches(t)) user += t
        }
        for (s in tree.steps) {
            s.args.forEach { (k, v) -> if (INPUT_KEYS.matches(k)) add((v as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull) }
            add(s.target?.value)
            if (s.target?.editable == true && (s.target.value == null || s.target.value.trim() == s.target.name.trim())) add(s.target.name)
            (s.before.nodes + s.after.nodes).filter { it.kind in CONTENT_KINDS }.forEach { add(it.text) }
        }
        return user.sortedByDescending { it.length }
    }

    fun leaks(task: String, tree: DraftTree, segmentGoals: List<String>): List<String> {
        val public = buildString {
            appendLine(task)
            segmentGoals.forEach { appendLine(it) }
            tree.steps.forEach { st ->
                // 输入框的名字就是值时服务端整段遮(premask isUser),不算公开文字
                if (st.target != null && !(st.target.editable && st.target.value != null && st.target.value.trim() == st.target.name.trim())) appendLine(st.target.name)
                (st.before.nodes + st.after.nodes).filter { it.kind !in CONTENT_KINDS }.forEach { appendLine(it.text) }
            }
        }
        return userTexts(tree).filter { it in public }
    }
}
