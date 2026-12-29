package ai.xianhuang.agent.ui

import ai.xianhuang.agent.about.HuangerLinks
import ai.xianhuang.agent.i18n.ResFileTexts
import androidx.compose.ui.text.LinkAnnotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * 路书重新同意弹窗、设置页说明、开启确认框的授权文字。0.7.3.8(lushu-v4)起口语、只说要点(用户嫌「太复杂」「太技术化」),
 * 细节放到末尾「了解更多」打开的隐私政策第六部分;0.7.3.9 升到 lushu-v5:不设步数门槛,一步办成的也算路书、自动发到广场,
 * 分享的路书经我们验证后才用来改进晃儿(用户 12-13 定:成为 App 知识要我们验证)。
 */
class LushuReconsentCopyTest {
    private val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-ar", "values-es", "values-pt", "values-ru", "values-in")
    private fun strings(folder: String) = ResFileTexts(folder, Locale.ROOT).strings

    /** 精简后的上限:以后再往里加细节会先在这里卡住(细节该进政策)。 */
    private fun limit(folder: String) = when (folder) {
        "values-zh", "values-b+zh+Hant" -> 160
        "values-ja", "values-ko" -> 280
        else -> 600
    }

    @Test fun shortPlainTextInEveryLanguage() {
        for (f in folders) {
            val s = strings(f)
            val text = s.getValue("rb_reconsent_text")
            assertTrue("$f 最多两小段,不再分条", text.count { it == '\n' } <= 1)
            // 说点「暂不」会怎样,用的是按钮上真实的字
            assertTrue("$f 正文要提到「${s.getValue("rb_reconsent_later")}」按钮", s.getValue("rb_reconsent_later") in text)
            assertTrue("$f 正文 ${text.length} 字,超过 ${limit(f)}", text.length <= limit(f))
            val more = s.getValue("rb_reconsent_more")
            assertTrue(f, more.isNotBlank() && more.length <= 24)
            assertNotEquals(f, s.getValue("rb_reconsent_agree"), more)
            assertNotEquals(f, s.getValue("rb_reconsent_later"), more)
        }
        // 每种语言自己写的,不是把英文原样抄过去
        assertEquals(folders.size, folders.map { strings(it).getValue("rb_reconsent_text") }.toSet().size)
    }

    /** 弹窗里说的去哪关,和设置里真正的三级名字一致(设置 › 常用 › 路书分享)。 */
    @Test fun settingsPathMatchesTheRealLabels() {
        for (f in folders) {
            val s = strings(f)
            val path = listOf("settings_title", "settings_basic", "rb_settings_title").joinToString(" › ") { s.getValue(it) }
            assertTrue("$f 正文里的设置路径应是「$path」", path in s.getValue("rb_reconsent_text"))
        }
    }

    /**
     * 中文定稿(lushu-v5)合规上不能少的几样:在 App 里点过、输过,哪怕只有一步也算路书、会自动发到路书广场
     * (0.7.3.9 起不设步数门槛,不再说「步数少的不进广场」)、保存前去个人信息(去隐私在服务器上做,不能说成「分享前」)、
     * 只是「其他」聊天内容不带(这次的要求本身要发)、分享的路书要经我们验证才用来改进晃儿、去哪关、点「暂不」会怎样
     * (较短的不自动发,办成后在结果下面问)。用户嫌技术化:不出现「服务端」「上传」「素材」「知识」「积分」这类词。
     */
    @Test fun chineseKeepsWhatThePolicySays() {
        val text = strings("values-zh").getValue("rb_reconsent_text")
        for (must in listOf("在 App 里点过、输过", "哪怕只有一步", "自动发到路书广场", "保存前会去掉你的个人信息",
            "不带截图和其他聊天内容", "分享的路书经我们验证后", "让晃儿更会用各个 App", "设置 › 常用 › 路书分享",
            "点「暂不」，较短的路书就不自动发，办成后在结果下面问你")) {
            assertTrue("缺「$must」", must in text)
        }
        for (gone in listOf("步数少的", "一两步")) assertFalse("还有「$gone」", gone in text)
        for (jargon in listOf("服务端", "服务器", "上传", "素材", "知识", "积分")) assertFalse("有「$jargon」", jargon in text)
        assertEquals("路书分享有变化", strings("values-zh").getValue("rb_reconsent_title"))
        assertEquals("了解更多", strings("values-zh").getValue("rb_reconsent_more"))
    }

    /** 「了解更多」开隐私政策第六部分「路书」(0.7.3.9 起不再开第(十一)节短路线),跟着 APP_PRIVACY 走:官网版、全功能商店版各开各的政策页。 */
    @Test fun detailsLinkOpensTheLushuPart() {
        assertEquals(HuangerLinks.APP_PRIVACY + "#_28", HuangerLinks.LUSHU_RULES)
        var opened = 0
        val body = reconsentBody("正文。", "了解更多", null) { opened++ }
        assertEquals("正文。 了解更多", body.text)
        val link = body.getLinkAnnotations(0, body.length).single()
        assertEquals("了解更多", body.text.substring(link.start, link.end))
        val item = link.item as LinkAnnotation.Clickable
        assertEquals(RECONSENT_MORE_TAG, item.tag)
        item.linkInteractionListener!!.onClick(item)
        assertEquals(1, opened)
        val src = File("src/main/java/ai/xianhuang/agent/ui/LushuReconsentPrompt.kt").readText()
        assertTrue(src.contains("reconsentBody(stringResource(R.string.rb_reconsent_text), stringResource(R.string.rb_reconsent_more), links)"))
        assertTrue(src.contains("openInBrowser(context, HuangerLinks.LUSHU_RULES)"))
        assertTrue(src.contains("Text(body, Modifier.verticalScroll(rememberScrollState()).testTag(\"rb-reconsent-text\"))"))
    }

    /**
     * 设置页说明只留和弹窗同一口气的几句(0.7.3.8 起,用户嫌长、嫌技术化):0.7.3.9 起是一步办成的也自动发到广场、
     * 去掉个人信息、不带截图和聊天、分享的路书经我们验证后才用来改进晃儿,末尾「了解更多」;不带「在这里打开…后」这种条件
     * (任何入口打开都记当前版本)。打码、参考晃友的路书、撤回这些放政策或各自开关的说明里。说的开关名和设置里那一行一致。
     */
    @Test fun settingsNoteIsShortAndMatchesThePopup() {
        val zh = strings("values-zh")
        val note = zh.getValue("rb_settings_note")
        assertEquals("打开「自动发布路书」后，办成的事只要在 App 里点过、输过，哪怕只有一步，也会自动发到路书广场。" +
            "保存前会去掉你的个人信息，不带截图和其他聊天内容；分享的路书经我们验证后，也会用来让晃儿更会用各个 App。", note)
        for (gone in listOf("在这里", "___", "默认打开", "参考晃友", "撤回", "步数少的")) assertFalse("还有「$gone」", gone in note)
        for (jargon in listOf("服务端", "服务器", "上传", "素材", "知识", "积分")) assertFalse("有「$jargon」", jargon in note)
        for (f in folders) {
            val s = strings(f)
            val n = s.getValue("rb_settings_note")
            assertFalse(f, "___" in n)
            assertTrue("$f 说明里的开关名应是「${s.getValue("rbc_auto_publish")}」", s.getValue("rbc_auto_publish") in n)
            assertTrue("$f 说明 ${n.length} 字,超过 ${limit(f)}", n.length <= limit(f))
        }
        assertEquals(folders.size, folders.map { strings(it).getValue("rb_settings_note") }.toSet().size)
        val src = File("src/main/java/ai/xianhuang/agent/ui/LushuSettingsRows.kt").readText()
        assertTrue(src.contains("FooterNote(reconsentBody(stringResource(R.string.rb_settings_note), stringResource(R.string.rb_reconsent_more), links)"))
        assertTrue(src.contains("openInBrowser(context, ai.xianhuang.agent.about.HuangerLinks.LUSHU_RULES)"))
    }

    /**
     * 开启自动发布的确认框(设置、我的路书、结果下面三个入口共用)就是当前版本(0.7.3.9 起 lushu-v5)的授权文字:
     * 一步办成的也自动进广场、输入用 ___ 代替 + 设置页说明第一句之后那几句 + 去哪关,末尾「了解更多」;去哪关用设置里真实的名字。
     */
    @Test fun confirmDialogCarriesTheSameSentences() {
        for (f in folders) {
            val s = strings(f)
            val text = s.getValue("rb_auto_share_confirm_text")
            assertTrue(f, "___" in text)
            // 设置页说明第一句之后的部分(去个人信息、不带截图和聊天、经我们验证才用来改进晃儿)确认框里一字不差
            val note = s.getValue("rb_settings_note")
            val tail = note.substring(listOf("。", ". ").map { note.indexOf(it) }.filter { it >= 0 }.min() + 1).trim()
            assertTrue("$f 确认框要包含「$tail」", tail.length > 20 && tail in text)
            val path = listOf("settings_title", "settings_basic", "rb_settings_title").joinToString(" › ") { s.getValue(it) }
            assertTrue("$f 确认框里的设置路径应是「$path」", path in text)
        }
        val zh = strings("values-zh").getValue("rb_auto_share_confirm_text")
        assertTrue(zh, zh.contains("办成的事只要在 App 里点过、输过，哪怕只有一步，生成的路书都会自动发到路书广场，你输入的内容用 ___ 代替。" +
            "保存前会去掉你的个人信息，不带截图和其他聊天内容；分享的路书经我们验证后，也会用来让晃儿更会用各个 App。"))
        // 0.7.3.9 起不设步数门槛:所有语言的授权文字里都不再说「步数少的不进广场」「能发布的才进广场」
        for (f in folders) for (key in listOf("rb_reconsent_text", "rb_settings_note", "rb_auto_share_confirm_text")) {
            val t = strings(f).getValue(key)
            for (gone in listOf("步数少", "步數少", "short ones", "tareas cortas", "tarefas curtas", "короткие задачи", "tugas yang pendek",
                "المهام القصيرة", "手順の少ない", "단계가 적은", "能发布的", "能發布的")) assertFalse("$f $key 还有「$gone」", gone in t)
        }
        for (jargon in listOf("服务端", "服务器", "上传", "素材", "知识", "积分")) assertFalse("有「$jargon」", jargon in zh)
        val src = File("src/main/java/ai/xianhuang/agent/ui/AutoShareControl.kt").readText()
        assertTrue(src.contains("reconsentBody(stringResource(R.string.rb_auto_share_confirm_text), stringResource(R.string.rb_reconsent_more), links)"))
        assertTrue(src.contains("openInBrowser(context, ai.xianhuang.agent.about.HuangerLinks.LUSHU_RULES)"))
    }

    /** 三个入口都走同一个确认框;点「开启」、请求发出之前记当前版本(总开关关着不记,见 LushuReconsentTest)。 */
    @Test fun turnOnHooksAreWired() {
        fun src(name: String) = File("src/main/java/ai/xianhuang/agent/ui/$name").readText()
        assertTrue(src("LushuSettingsRows.kt").contains("rememberAutoShareControl(rb.prefs.autoShare)"))
        assertTrue(src("LushuScreen.kt").contains("rememberAutoShareControl(sw)"))
        assertTrue(src("LushuShareUi.kt").contains("rememberAutoShareControl(setting)"))
        assertTrue(src("AutoShareControl.kt").contains(
            "confirmOn = false; app?.let { runCatching { it.lushuUi.reconsent.enabledAutoShare() } }; send(true, false)"))
        // 只有这三处会打开自动发布
        val all = File("src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .sumOf { f -> Regex("""rememberAutoShareControl\(""").findAll(f.readText()).count() }
        assertEquals("定义一处 + 三个入口", 4, all)
    }
}
