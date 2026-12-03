package ai.xianhuang.agent.core.uistate

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class DevNamesTest {
    private fun el(n: Int, name: String, clickable: Boolean) =
        UiElement("@e$n", "ViewGroup", name, 540, 120, listOf(0, 0, 999, 999), null, clickable, false, false)

    @Test fun recognisesTrackingNames() {
        assertTrue(DevNames.matches("id_train_head_container#20261107004303#/pages/CommonPages/OrderDetailV2/index"))
        assertTrue(DevNames.matches("TCAtrainFirst_Commute_Center_GuideBanner_exposure"))
        assertTrue(DevNames.matches("order_card_exposure"))
        assertFalse(DevNames.matches("改签"))
        assertFalse(DevNames.matches("id card"))
        assertFalse(DevNames.matches("Identity"))
        assertFalse(DevNames.matches(""))
    }

    @Test fun dropsNonInteractiveTrackingAndBlanksClickableName() {
        val s = ScreenSnapshot("sid", "pkg", listOf(el(1, "TCAbanner_exposure", false), el(2, "id_btn_ok", true), el(3, "确定", true)), 1080, 2400)
        val (arr, _) = ScreenJson.elements(s, 10)
        assertEquals(listOf("@e2", "@e3"), arr.map { it.toString().substringAfter("\"ref\":\"").substringBefore('"') })
        assertTrue("\"name\":\"\"" in arr[0].toString())
        assertFalse("TCA" in ScreenText.render(s) || "id_btn" in ScreenText.render(s))
    }
}
