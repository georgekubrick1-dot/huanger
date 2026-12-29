package ai.xianhuang.agent.core.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 返回控件的识别:返回键注入没被副屏上的 App 收到时,从一屏元素里认出「返回」控件做降级点击。
 * 只认名字精确/包含返回词的可点元素,或左上角无名字的图标型控件;认不到返回 null(不硬点)。
 */
class BackAffordanceTest {
    private fun el(
        ref: String,
        name: String,
        role: String = "TextView",
        clickable: Boolean = false,
        centerX: Int = 500,
        centerY: Int = 1000,
        editable: Boolean = false,
        resourceId: String? = null,
    ) = UiElement(
        ref = ref, role = role, name = name,
        centerX = centerX, centerY = centerY,
        bounds = listOf(centerX - 10, centerY - 10, centerX + 10, centerY + 10),
        resourceId = resourceId, clickable = clickable, editable = editable, scrollable = false,
    )

    @Test fun picksClickableBackLabel() {
        val list = listOf(
            el("@e1", "设置", role = "Button", clickable = true, centerX = 500, centerY = 500),
            el("@e2", "返回", role = "ImageButton", clickable = true, centerX = 50, centerY = 80),
        )
        assertEquals("@e2", BackAffordance.find(list, 1080, 2400)?.ref)
    }

    @Test fun picksBackByResourceIdWhenUnlabeled() {
        val list = listOf(
            el("@e1", "", role = "ImageButton", clickable = true, centerX = 50, centerY = 80, resourceId = "com.foo:id/action_bar_up"),
            el("@e2", "搜索", role = "Button", clickable = true, centerX = 400, centerY = 80),
        )
        assertEquals("@e1", BackAffordance.find(list, 1080, 2400)?.ref)
        // 不在左上角也认(资源 id 比位置可信)
        val mid = listOf(el("@e1", "", role = "ImageView", clickable = true, centerX = 540, centerY = 1200, resourceId = "com.foo:id/btn_back"))
        assertEquals("@e1", BackAffordance.find(mid, 1080, 2400)?.ref)
    }

    @Test fun ignoresUnrelatedResourceId() {
        val list = listOf(el("@e1", "", role = "ImageButton", clickable = true, centerX = 500, centerY = 500, resourceId = "com.foo:id/refresh"))
        assertNull(BackAffordance.find(list, 1080, 2400))
        // 末段要精确等于,不能是包含(feedback_back、backup 不算)
        val partial = listOf(el("@e1", "", role = "ImageButton", clickable = true, centerX = 500, centerY = 500, resourceId = "com.foo:id/backup"))
        assertNull(BackAffordance.find(partial, 1080, 2400))
    }

    @Test fun backResourceNamedHomeIsNotBack() {
        val list = listOf(el("@e1", "返回首页", role = "ImageButton", clickable = true, centerX = 500, centerY = 500, resourceId = "com.foo:id/back"))
        assertNull(BackAffordance.find(list, 1080, 2400))
    }

    @Test fun backLabelIsCaseInsensitive() {
        val list = listOf(el("@e1", "Navigate up", role = "ImageButton", clickable = true, centerX = 50, centerY = 80))
        assertEquals("@e1", BackAffordance.find(list, 1080, 2400)?.ref)
        val back = listOf(el("@e1", "Back", role = "ImageButton", clickable = true, centerX = 50, centerY = 80))
        assertEquals("@e1", BackAffordance.find(back, 1080, 2400)?.ref)
    }

    @Test fun ignoresNonClickableBackText() {
        val list = listOf(el("@e1", "返回", role = "TextView", clickable = false, centerX = 50, centerY = 80))
        assertNull(BackAffordance.find(list, 1080, 2400))
    }

    @Test fun fallsBackToTopLeftIconWhenNoLabel() {
        val list = listOf(
            el("@e1", "", role = "ImageButton", clickable = true, centerX = 40, centerY = 70),
            el("@e2", "搜索", role = "Button", clickable = true, centerX = 400, centerY = 80),
        )
        assertEquals("@e1", BackAffordance.find(list, 1080, 2400)?.ref)
    }

    @Test fun unnamedIconAwayFromTopLeftIsNotBack() {
        val list = listOf(el("@e1", "", role = "ImageButton", clickable = true, centerX = 1000, centerY = 70))
        assertNull(BackAffordance.find(list, 1080, 2400))
    }

    @Test fun exactLabelPreferredOverContains() {
        val list = listOf(
            el("@e1", "返回上一页", role = "Button", clickable = true, centerX = 500, centerY = 500),
            el("@e2", "返回", role = "ImageButton", clickable = true, centerX = 50, centerY = 80),
        )
        assertEquals("@e2", BackAffordance.find(list, 1080, 2400)?.ref)
    }

    @Test fun containsLabelUsedWhenNoExact() {
        val list = listOf(el("@e1", "返回上一页", role = "Button", clickable = true, centerX = 500, centerY = 500))
        assertEquals("@e1", BackAffordance.find(list, 1080, 2400)?.ref)
    }

    @Test fun homeAndTopButtonsAreNotBack() {
        // 「返回首页」「返回顶部」去的不是上一页
        val list = listOf(
            el("@e1", "返回首页", role = "Button", clickable = true, centerX = 500, centerY = 500),
            el("@e2", "返回顶部", role = "Button", clickable = true, centerX = 1000, centerY = 2000),
        )
        assertNull(BackAffordance.find(list, 1080, 2400))
    }

    @Test fun feedbackDoesNotCountAsBack() {
        val list = listOf(el("@e1", "Feedback", role = "Button", clickable = true, centerX = 500, centerY = 500))
        assertNull(BackAffordance.find(list, 1080, 2400))
    }

    @Test fun editableFieldIsNeverBack() {
        val list = listOf(el("@e1", "返回", role = "EditText", clickable = true, editable = true, centerX = 50, centerY = 80))
        assertNull(BackAffordance.find(list, 1080, 2400))
    }

    @Test fun noCandidateReturnsNull() {
        val list = listOf(el("@e1", "正文", role = "TextView", clickable = false, centerX = 500, centerY = 1000))
        assertNull(BackAffordance.find(list, 1080, 2400))
        assertNull(BackAffordance.find(list, 0, 0))
    }
}
