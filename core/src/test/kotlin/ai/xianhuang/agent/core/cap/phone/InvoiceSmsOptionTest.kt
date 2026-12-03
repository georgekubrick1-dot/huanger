package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.action.PaymentResult
import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

/** 0.6.14:转转开票表单里的「短信通知：」「短信发送」被当成发短信。界面文字取自用户截图。 */
class InvoiceSmsOptionTest {
    private fun el(ref: String, name: String, top: Int, clickable: Boolean = false, editable: Boolean = false, focused: Boolean = false) =
        UiElement(ref, if (editable) "edit" else "text", name, 0, 0, listOf(40, top, 960, top + 60), null, clickable, editable, false, focused = focused)

    private val form = ScreenSnapshot("s1", "com.wuba.zhuanzhuan", listOf(
        el("@e1", "短信通知：", 80), el("@e2", "短信发送", 80, clickable = true),
        el("@e3", "电子发票申请", 160), el("@e4", "收票邮箱", 240),
        el("@e5", "user01@example.com", 240, editable = true, focused = true),
        el("@e6", "发票抬头", 320), el("@e7", "确定", 900, clickable = true),
    ), 1080, 2400)

    @Test fun smsOptionInInvoiceFormIsNotSending() {
        val tap = Json.parseToJsonElement("""{"ref":"@e2","snapshotId":"s1"}""").jsonObject
        assertNull(IrreversibleDetector.classify(GateTarget.Tap, tap, form, form))
        val enter = Json.parseToJsonElement("""{"ref":"@e5","snapshotId":"s1","text":"user01@example.com","pressEnter":"true"}""").jsonObject
        assertNull(IrreversibleDetector.classify(GateTarget.Enter, enter, form, form))
    }

    @Test fun pageLabelSkipsFormFieldNames() {
        assertEquals("电子发票申请", PaymentResult.pageLabel(form.elements.map { it.name }))
    }

    @Test fun onlyRealTextingTasksPreloadSmsTool() {
        assertEquals(emptyList<String>(), systemActionTools("在转转给已买的订单申请手机发票，发到 user01@example.com"))
        assertEquals(emptyList<String>(), systemActionTools("开票时短信通知选短信发送"))
        assertEquals(listOf("phone_compose_sms"), systemActionTools("给陆先生发短信说发票已开好"))
        assertEquals(listOf("phone_compose_sms"), systemActionTools("编辑短信草稿给 15988828034"))
    }

    @Test fun chatComposerEnterStillCountsAsSend() {
        val chat = ScreenSnapshot("c", "com.android.mms", listOf(
            el("@e1", "陆先生", 40), el("@e2", "发票已开好", 900, editable = true, focused = true)), 1080, 2400)
        val enter = Json.parseToJsonElement("""{"ref":"@e2","snapshotId":"c","text":"发票已开好","pressEnter":"true"}""").jsonObject
        assertNotNull(IrreversibleDetector.classify(GateTarget.Enter, enter, chat, chat))
    }
}
