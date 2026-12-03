package ai.xianhuang.agent.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageMigrationTest {
    @Test
    fun onlyTheOldPackageIsLegacy() {
        assertTrue(PackageMigration.isLegacy("ai.xianhuang.agent"))
        assertFalse(PackageMigration.isLegacy("xianhuang.mobile"))
        assertFalse(PackageMigration.isLegacy("ai.xianhuang.agent.dev"))
    }

    /** 新包和过渡版都问新包名的清单;不带参数的那份只给 0.4.x 旧包。 */
    @Test
    fun bothBuildsAskForTheNewPackageRelease() {
        assertEquals("https://g/huanger/v1/app/latest?pkg=xianhuang.mobile", PackageMigration.releaseApi("ai.xianhuang.agent", "https://g/huanger/v1"))
        assertEquals("https://g/huanger/v1/app/latest?pkg=xianhuang.mobile", PackageMigration.releaseApi("xianhuang.mobile", "https://g/huanger/v1"))
    }

    @Test
    fun newSignerIsTheMobileReleaseCertificate() {
        assertEquals("a13cac264c51eb2dc0a163d795536461a2c2e8e5c5bf2c42ba29a5b73031a00d", PackageMigration.NEW_SIGNER)
        ApkIntegrity.requireSameSigner(setOf(PackageMigration.NEW_SIGNER), setOf(PackageMigration.NEW_SIGNER), emptySet())
    }

    @Test(expected = ApkRejected::class)
    fun oldCertificateIsNotAcceptedAsTheNewPackage() {
        ApkIntegrity.requireSameSigner(setOf(PackageMigration.NEW_SIGNER),
            setOf("8b40a943510c1cd8f3431c8bc78ce7ad1979dfcaf8be859d6084dda6859704bd"), emptySet())
    }
}
