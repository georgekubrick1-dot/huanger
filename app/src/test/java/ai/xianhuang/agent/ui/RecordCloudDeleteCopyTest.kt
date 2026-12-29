package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** 删除云端副本这一行的文案(进度、结果都显示在这一行的副标题位置)。 */
class RecordCloudDeleteCopyTest {
    @Test fun copy() {
        assertEquals("正在删除 81/512", RecordCloudDeleteCopy.progress(81, 512))
        assertEquals("已删除 512 份云端记录", RecordCloudDeleteCopy.done(512))
        assertEquals("删除未完成：网络错误", RecordCloudDeleteCopy.failed("网络错误"))
        assertEquals("删除未完成：", RecordCloudDeleteCopy.failed(null))
        assertEquals("删除本账号云端副本", RecordCloudDeleteCopy.TITLE)
    }
}
