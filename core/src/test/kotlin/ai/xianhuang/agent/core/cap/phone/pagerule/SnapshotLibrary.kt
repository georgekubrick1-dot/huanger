package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 一份界面快照在库里的登记(docs/dev/rule-standard.md「快照库」)。品牌、机型、版本、日期不知道就是 null,不许猜。
 * [card] 是人工标注:这张快照是哪张卡片;`"none"` 表示确认过不属于任何卡片;null 表示没标。
 */
data class SnapshotEntry(
    val id: String, val file: File, val format: String, val packageName: String?,
    val brand: String? = null, val model: String? = null, val sdk: Int? = null,
    val versionName: String? = null, val versionCode: Long? = null, val date: String? = null,
    val source: String? = null, val card: String? = null,
    /** popup 用:应该命中的清障规则和点中的按钮字。 */
    val rule: String? = null, val label: String? = null,
    /** uix 用:屏幕宽高(不写取根节点的外框)。 */
    val width: Int? = null, val height: Int? = null,
    /** 采集时的前台 Activity 类名(有的卡片靠它区分;没记就是 null,认页时按「不知道」处理,和真机上读不到时一样)。 */
    val activity: String? = null,
) {
    /** 认出率表里「版本」一列:有版本号用版本号,只有版本名用版本名,都没有是「?」。 */
    val versionKey: String get() = versionCode?.toString() ?: versionName ?: "?"
    val brandKey: String get() = brand ?: "?"
}

/** 只留弹窗那一块的样本(`dumps/`):根节点、网格宽。 */
class PopupSample(val root: FakeNode, val gridWidth: Int)

/**
 * 快照库的读取接口。校验工具和快照回归只认这个接口;随仓样本库([Manifest])和农场快照库各有一个实现。
 */
interface SnapshotLibrary {
    val name: String
    fun entries(): List<SnapshotEntry>
    /** 整屏快照(format 为 tree、uix、uix-full)。 */
    fun screen(e: SnapshotEntry): ScreenSnapshot
    fun popup(e: SnapshotEntry): PopupSample

    /**
     * 目录下有一份 `snapshots.json` 清单的库。随仓样本库 core/src/test/resources/page-rules/ 和农场快照库
     * (契约-快照库.md)都是这种;农场库清单里的编号不带前缀,[prefix] 传 `farm:`,规则文件里引用时也带这个前缀。
     */
    class Manifest(private val dir: File, private val prefix: String = "") : SnapshotLibrary {
        override val name: String get() = dir.path
        private val list: List<SnapshotEntry> by lazy { read() }
        override fun entries() = list

        private fun read(): List<SnapshotEntry> {
            // 手机上导出来的屏图原料(docs/dev/screen-trace.md)没有清单,只有 meta.jsonl(每次读屏一行,同一份骨架会出现多次):按编号去重
            val items = if (File(dir, MANIFEST).isFile) (Json.parseToJsonElement(File(dir, MANIFEST).readText()) as JsonObject)["snapshots"] as JsonArray
                else JsonArray(File(dir, META).readLines().filter { it.isNotBlank() }.map { Json.parseToJsonElement(it) as JsonObject }.distinctBy { it["id"] }.filter { File(dir, (it["file"] as JsonPrimitive).content).isFile })
            return items.map { it as JsonObject }.map { e ->
                fun s(k: String) = (e[k] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content
                fun n(k: String) = (e[k] as? JsonPrimitive)?.takeIf { it !is JsonNull && !it.isString }
                val id = requireNotNull(s("id")?.let { if (it.startsWith(prefix)) it else prefix + it }?.takeIf(Evidence.SNAPSHOT_ID::matches)) { "bad snapshot id in $MANIFEST: ${e["id"]}" }
                val format = requireNotNull(s("format")?.takeIf { it in FORMATS }) { "$id: bad format" }
                SnapshotEntry(id, File(dir, requireNotNull(s("file")) { "$id: missing file" }), format, s("package"),
                    s("brand"), s("model"), n("sdk")?.intOrNull, s("versionName"), n("versionCode")?.longOrNull, s("date"),
                    s("source"), s("card"), s("rule"), s("label"), n("width")?.intOrNull, n("height")?.intOrNull, s("activity"))
            }
        }

        override fun screen(e: SnapshotEntry): ScreenSnapshot = when (e.format) {
            "tree" -> Loaders.tree(e.file.readText())
            "uix" -> Loaders.uix(e.file.readBytes(), e.id, full = false, e.width, e.height)
            "uix-full" -> Loaders.uix(e.file.readBytes(), e.id, full = true, e.width, e.height)
            else -> error("${e.id}: ${e.format} is not a screen")
        }

        override fun popup(e: SnapshotEntry): PopupSample = Loaders.popup(e.file.readText())
    }

    companion object {
        const val MANIFEST = "snapshots.json"
        const val META = "meta.jsonl"
        val FORMATS = setOf("tree", "uix", "uix-full", "popup")

        /** 随仓样本库的位置(相对仓库根)。 */
        const val BUNDLED = "core/src/test/resources/page-rules"

        const val FARM_PREFIX = "farm:"

        /** 随仓样本库的编号不带前缀;其他库(农场快照库)的编号一律带 `farm:`。 */
        fun open(dir: File, bundled: Boolean = dir.canonicalPath.replace('\\', '/').endsWith(BUNDLED)): SnapshotLibrary {
            require(File(dir, MANIFEST).isFile || File(dir, META).isFile) { "no $MANIFEST or $META in $dir" }
            return Manifest(dir, if (bundled) "" else FARM_PREFIX)
        }
    }
}

/** 三种样本格式还原成引擎看的东西。和现有回放测试(S1PeriodTreeReplayTest、UiDumpReplay、S3ShopCardsTest、RecordedPopupDumpTest)同一套转换。 */
object Loaders {
    private val B = Regex("""\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)]""")

    /** 闲晃读屏树(评测落盘的 `screens/NNNN.tree.json`)。 */
    fun tree(text: String): ScreenSnapshot {
        val o = Json.parseToJsonElement(text) as JsonObject
        fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        fun JsonObject.b(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull == true
        fun JsonObject.bounds() = (this["bounds"] as? JsonArray).orEmpty().map { (it as JsonPrimitive).int }
        fun node(n: JsonObject): UiTreeNode = UiTreeNode(n.s("role") ?: "", n.bounds(), n.s("ref"), text = n.s("text"), description = n.s("desc"),
            resourceId = n.s("id"), clickable = n.b("clickable"), editable = n.b("editable"), scrollable = n.b("scrollable"), selected = n.b("selected"),
            children = (n["children"] as? JsonArray).orEmpty().map { node(it as JsonObject) })
        val els = (o["elements"] as? JsonArray).orEmpty().map { it as JsonObject }.map { e ->
            val b = e.bounds()
            UiElement(e.s("ref")!!, e.s("role") ?: "", e.s("name") ?: "", (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, e.s("id"), e.b("clickable"), e.b("editable"), e.b("scrollable"))
        }
        val wins = (o["windows"] as? JsonArray).orEmpty().map { it as JsonObject }.map { w ->
            UiWindowTree((w["id"] as JsonPrimitive).int, w.s("type") ?: "application", (w["layer"] as? JsonPrimitive)?.intOrNull ?: 0, w.s("title"), w.s("package"),
                w.b("active"), w.b("focused"), (w["nodes"] as? JsonArray).orEmpty().map { node(it as JsonObject) })
        }
        return ScreenSnapshot(o.s("snapshotId") ?: "snapshot", o.s("package"), els,
            (o["width"] as? JsonPrimitive)?.intOrNull ?: 1080, (o["height"] as? JsonPrimitive)?.intOrNull ?: 2400, windows = wins)
    }

    /**
     * `uiautomator dump` 的 xml。[full] 为假:有字、有描述、可点或可输入的节点才给编号(同 UiDumpReplay);为真:每个节点一个元素
     * (同 S3ShopCardsTest,名字先取描述)。屏幕宽高不给时取根节点的外框。
     */
    fun uix(xml: ByteArray, id: String, full: Boolean, width: Int? = null, height: Int? = null): ScreenSnapshot {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.inputStream())
        val els = mutableListOf<UiElement>()
        var pkg: String? = null
        var n = 0
        fun conv(e: Element): UiTreeNode {
            pkg = pkg ?: e.getAttribute("package").takeIf { it.isNotEmpty() }
            val b = B.find(e.getAttribute("bounds"))?.groupValues?.drop(1)?.map(String::toInt) ?: listOf(0, 0, 0, 0)
            val role = e.getAttribute("class").substringAfterLast('.')
            val text = e.getAttribute("text").takeIf { it.isNotEmpty() }
            val desc = e.getAttribute("content-desc").takeIf { it.isNotEmpty() }
            val rid = e.getAttribute("resource-id").takeIf { it.isNotEmpty() }
            val click = e.getAttribute("clickable") == "true"
            val edit = role == "EditText"
            val scroll = e.getAttribute("scrollable") == "true"
            val ref = if (full || text != null || desc != null || click || edit) "@e${++n}" else null
            if (ref != null) els += UiElement(ref, role, if (full) desc ?: text.orEmpty() else text ?: desc ?: "", (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, rid, click, edit, scroll)
            val kids = (0 until e.childNodes.length).map { e.childNodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == "node" }.map(::conv)
            return UiTreeNode(role, b, ref, text = text, description = desc, resourceId = rid, clickable = click, editable = edit,
                scrollable = scroll, selected = e.getAttribute("selected") == "true", children = kids)
        }
        val roots = (0 until doc.documentElement.childNodes.length).map { doc.documentElement.childNodes.item(it) }
            .filterIsInstance<Element>().filter { it.tagName == "node" }.map(::conv)
        val rb = roots.firstOrNull()?.bounds
        return ScreenSnapshot(id, pkg, els, width ?: rb?.getOrNull(2)?.takeIf { it > 0 } ?: 1080, height ?: rb?.getOrNull(3)?.takeIf { it > 0 } ?: 2400,
            windows = listOf(UiWindowTree(1, "application", 0, null, pkg, true, true, roots)))
    }

    /** `dumps/` 下只留弹窗那一块的 json。 */
    fun popup(text: String): PopupSample {
        val fx = Json.parseToJsonElement(text) as JsonObject
        fun build(o: JsonObject): FakeNode {
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            val kids = (o["kids"] as? JsonArray).orEmpty().map { build(it as JsonObject) }
            val b = (o["bounds"] as? JsonArray)?.map { (it as JsonPrimitive).int }?.toIntArray()
            return FakeNode(s("text"), s("desc"), s("vid"), s("cls"), (o["click"] as? JsonPrimitive)?.booleanOrNull ?: false, b, *kids.toTypedArray())
        }
        return PopupSample(build(fx["root"] as JsonObject), (fx["gridWidth"] as? JsonPrimitive)?.intOrNull ?: 1080)
    }
}
