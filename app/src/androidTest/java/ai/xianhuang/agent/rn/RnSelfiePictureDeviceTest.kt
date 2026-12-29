package ai.xianhuang.agent.rn

import android.app.Activity
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 系统相机兼容提示不改变 TakePicture 的输出与取消契约;是否响应前置需另作真机验收。 */
@RunWith(AndroidJUnit4::class)
class RnSelfiePictureDeviceTest {
    @Test fun requestsFrontCameraAndKeepsOutputAndCancellation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val target = Uri.parse("content://test/selfie.jpg")
        val contract = RnMember.SelfiePicture()
        val intent = contract.createIntent(context, target)
        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, intent.action)
        @Suppress("DEPRECATION")
        assertEquals(target, intent.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT))
        assertEquals(1, intent.getIntExtra("android.intent.extras.CAMERA_FACING", -1))
        assertEquals(1, intent.getIntExtra("android.intent.extras.LENS_FACING_FRONT", -1))
        assertTrue(intent.getBooleanExtra("android.intent.extra.USE_FRONT_CAMERA", false))
        assertEquals(null, intent.component)
        assertEquals(null, intent.`package`)
        assertTrue(contract.parseResult(Activity.RESULT_OK, null))
        assertFalse(contract.parseResult(Activity.RESULT_CANCELED, null))
    }
}
