package ai.xianhuang.agent.core.routebook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 本机不分享的原因码:码表稳定、与后端 CLIENT_REJECT_REASONS 同一份,脱敏器每一处拒绝都有码。 */
class ShareRejectCodeTest {
    /**
     * 已发布的码,顺序与后端 routebook-rules.ts 的 CLIENT_REJECT_REASONS 逐条一致(后端迁移的 CHECK 也是这份)。
     * 改这里 = 改线上接口合同:只能在末尾追加,同时改后端。
     */
    private val published = listOf(
        "mismatch", "setting_wrong", "param_left",
        "disabled", "too_short", "too_many_steps", "too_many_slots", "slots_unread", "no_app", "bad_package", "too_many_apps",
        "bad_tool", "bad_selector", "bad_bounds", "bad_slot_ref", "bad_args", "web_link", "free_text", "args_too_long",
        "bad_input", "input_not_slot", "route_param_left", "route_sensitive", "route_too_large",
        "label_personal", "label_wrong_app",
        "route_missing", "late_unrecordable", "late_too_short", "draft_error", "upload_failed", "upload_limited", "other",
        "wrong_target",
    )

    @Test fun wireCodesArePinnedAndFitServerColumn() {
        assertEquals(published, ShareRejectCode.entries.map { it.wire })
        assertTrue(ShareRejectCode.entries.all { Regex("^[a-z][a-z0-9_]{0,23}$").matches(it.wire) })
    }
}
