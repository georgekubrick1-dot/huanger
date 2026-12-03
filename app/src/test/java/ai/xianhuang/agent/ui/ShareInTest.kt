package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareInTest {
    @Test fun titleAndLinkAreJoinedOnce() {
        assertEquals("好店推荐\nhttps://v.douyin.com/abc", ShareIn.of("好店推荐", "https://v.douyin.com/abc", emptyList())!!.text)
        // 小红书、抖音的正文里已经带标题:不重复
        assertEquals("好店推荐 https://xhslink.com/x", ShareIn.of("好店推荐", "好店推荐 https://xhslink.com/x", emptyList())!!.text)
    }

    @Test fun draftLeavesRoomForTheRequest() {
        assertEquals("https://a.b/c\n\n", ShareIn.of("", "https://a.b/c", emptyList())!!.draft())
        assertEquals("", ShareIn.of("", "", listOf("content://x/1"))!!.draft())
    }

    @Test fun emptyShareIsIgnoredAndLongTextCut() {
        assertNull(ShareIn.of("", " ", emptyList()))
        assertEquals(ShareIn.MAX_TEXT, ShareIn.of("", "字".repeat(9000), emptyList())!!.text.length)
        assertEquals(9, ShareIn.of("", "", (1..20).map { "content://x/$it" })!!.uris.size)
    }
}
