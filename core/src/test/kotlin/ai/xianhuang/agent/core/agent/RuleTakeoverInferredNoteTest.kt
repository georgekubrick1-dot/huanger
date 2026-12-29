package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * G-5/G-6(0.7.2.12):引擎按客户端从原话推出的意图和搜索词动手后,交还说明要写明这是「客户端推断」、可能不对,
 * 并带上推出来的那个词,让模型先对照用户原话(反例:「美团上别搜了,直接看我收藏的那家火锅店」被推成搜「火锅」)。
 */
class RuleTakeoverInferredNoteTest {
    @Test fun noteNamesInferenceAndCarriesKeyword() {
        val note = RuleTakeover.inferredNote("search", mapOf("query" to "火锅"))
        assertTrue(note, note.contains("客户端推断"))
        assertTrue(note, note.contains("may be wrong"))
        assertTrue(note, note.contains("「火锅」"))
        assertTrue(note, note.contains("search"))
        assertTrue(note, note.contains("original request"))
    }

    /** 打车目的地被抽成整串(r2 M1-12):整串原样写进说明,模型能看出它不对。 */
    @Test fun rideDestinationIsQuotedVerbatim() {
        val note = RuleTakeover.inferredNote("ride_to", mapOf("destination" to "公司接上小王再去机场"))
        assertTrue(note, note.contains("destination=「公司接上小王再去机场」"))
        assertTrue(note, note.contains("客户端推断"))
    }

    /** 无槽的流(读经期)只写意图,不出现空的槽值列表。 */
    @Test fun noSlotsOnlyIntent() {
        val note = RuleTakeover.inferredNote("read_period", emptyMap())
        assertTrue(note, note.contains("\"read_period\""))
        assertFalse(note, note.contains("「」"))
    }
}

/** G-7:开局直达落在系统权限框上,引擎不按返回替用户拒绝,交还的话让模型决定或问用户。 */
class RuleTakeoverPermissionNoteTest {
    @Test fun permissionDialogIsHandedBackNotDenied() {
        val note = RuleTakeover.PERMISSION_NOTE
        assertTrue(note, note.contains("did not answer"))
        assertTrue(note, note.contains("ask the user"))
        assertFalse(note, note.contains("denied"))
    }
}
