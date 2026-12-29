package ai.xianhuang.agent.core.cap.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** r2 B1 M1-20 原句(0.7.2.12 c-money):「第二个文件/群」不是分身。 */
class AppCopyR2Test {
    @Test fun secondThingIsNotAnAppCopy() {
        assertFalse(AppCopyRequest.asked(listOf("把相册里第二个文件发给小李")))
        assertFalse(AppCopyRequest.asked(listOf("微信里第二个群发一下通知")))
    }

    @Test fun realCopyStillCounts() {
        assertTrue(AppCopyRequest.asked(listOf("再用第二个B站")))
        assertTrue(AppCopyRequest.asked(listOf("用微信分身发")))
    }
}
