package ai.xianhuang.agent.core.guard

import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** 读屏、看图、诊断屏幕一类:守卫按工具计重复,不按参数。 */
internal val DIAGNOSTIC_VERBS = setOf(Verb.Observe, Verb.ListElements, Verb.Screenshot, Verb.Describe, Verb.Diagnose, Verb.ViewPastScreens)
/** 只读不动的看页面一类:页面没变时反复用它们读,由 [OperationGuards.read] 管。 */
internal val PAGE_READ_VERBS = DIAGNOSTIC_VERBS + setOf(Verb.ReadPage, Verb.EvaluateJs, Verb.SiteCommand)

/** 工具结果的指纹(不含每次都换的读屏编号)。 */
internal fun resultFingerprint(content: JsonObject): Long {
    val text = JsonObject(content - "snapshotId" - "guard" - "advice").toString()
    var h = -0x340d631b7bdddcdbL
    for (b in text.toByteArray(Charsets.UTF_8)) h = (h xor (b.toLong() and 0xff)) * 0x100000001b3L
    return h
}

/** 数值类的字:数字、中文数字、星期、上下午、今明后天。[shapeHash] 把它们抹掉,只剩这一屏的样子。 */
private val VALUE_WORDS = Regex("周[一二三四五六日天]|星期[一二三四五六日天]|上午|下午|今天|明天|后天|昨天|(?i)\\b(?:am|pm)\\b|[0-9〇零一二三四五六七八九十百廿卅初]+")

/**
 * 画面的样子:和 [elementsHash] 一样,但名字里的数值(见 [VALUE_WORDS])抹成 #。两屏样子相同、指纹不同 = 只有数值变了
 * (拨了一格滚轮、点了一下步进)。
 */
internal fun shapeHash(elements: JsonArray?): Long? {
    elements ?: return null
    val masked = JsonArray(elements.map { e ->
        (e as? JsonObject)?.let { o ->
            val name = (o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            JsonObject((o - "ref").let { m -> if (name != null) m + ("name" to kotlinx.serialization.json.JsonPrimitive(VALUE_WORDS.replace(name, "#"))) else m })
        } ?: e
    })
    var h = -0x340d631b7bdddcdbL
    for (b in masked.toString().toByteArray(Charsets.UTF_8)) h = (h xor (b.toLong() and 0xff)) * 0x100000001b3L
    return h
}

/** 画面指纹:元素列表文本的 64 位 FNV-1a。纯文本模型没有截图,也能判断「画面没变」。 */
internal fun elementsHash(elements: JsonArray?): Long? {
    elements ?: return null
    // 不含编号:稳定编号开着时同一屏里重复的同名元素每次读都换新编号,不该被当成换了一屏
    val text = JsonArray(elements.map { e -> (e as? JsonObject)?.let { JsonObject(it - "ref") } ?: e }).toString()
    var h = -0x340d631b7bdddcdbL
    for (b in text.toByteArray(Charsets.UTF_8)) {
        h = (h xor (b.toLong() and 0xff)) * 0x100000001b3L
    }
    return h
}
