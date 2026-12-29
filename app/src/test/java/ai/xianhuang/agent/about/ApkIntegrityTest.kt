package ai.xianhuang.agent.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkIntegrityTest {
    @get:Rule val temp = TemporaryFolder()

    private val prod = "https://api.example.com"
    private val test = "https://test-api.example.com/huanger/api"

    @Test fun acceptsOfficialApk() {
        // 旧入口给的地址:正式包、测试包都接受
        for (root in listOf(prod, test)) {
            ApkIntegrity.requireOfficialUrl("https://xianhuang.fun/huanger/download/v0.2.0/Huanger.apk", root)
        }
        // 新入口:根地址 + /v1/huanger/download/
        ApkIntegrity.requireOfficialUrl("https://api.example.com/v1/huanger/download/0.5.6/%E9%97%B2%E6%99%83-v0.5.6-arm64.apk?src=oss", prod)
        ApkIntegrity.requireOfficialUrl("https://api.example.com/v1/huanger/download/0.5.6/x.apk", "$prod/")
        ApkIntegrity.requireOfficialUrl("https://test-api.example.com/huanger/api/v1/huanger/download/0.5.6/x.apk?src=oss", test)
        // 默认用本包编进去的根地址
        ApkIntegrity.requireOfficialUrl("https://xianhuang.fun/huanger/download/v0.2.0/Huanger.apk")
        // 0.6.2 起业务后端给的下载地址
        ApkIntegrity.requireOfficialUrl("${ai.xianhuang.agent.BuildConfig.HUANGER_API.trimEnd('/')}/v1/huanger/download/0.6.2/%E9%97%B2%E6%99%83-v0.6.2.apk?src=oss")
    }

    @Test fun patchesOnlyFromTheNewEntry() {
        ApkIntegrity.requireOfficialUrl("https://api.example.com/v1/huanger/download/0.7.1/a-from-0123456789ab.xhdelta?src=oss", prod, patch = true)
        for (url in listOf(
            "https://api.example.com/v1/huanger/download/0.7.1/a.apk",            // 补丁地址不能是安装包
            "https://xianhuang.fun/huanger/download/0.7.1/a.xhdelta",               // 旧入口不给补丁
            "https://evil.test/v1/huanger/download/0.7.1/a.xhdelta",
        )) {
            try {
                ApkIntegrity.requireOfficialUrl(url, prod, patch = true)
                throw AssertionError(url)
            } catch (_: IllegalArgumentException) {
            }
        }
        // 安装包地址也不能是补丁
        try {
            ApkIntegrity.requireOfficialUrl("https://api.example.com/v1/huanger/download/0.7.1/a.xhdelta", prod)
            throw AssertionError("xhdelta as apk")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test fun rejectsUntrustedNewEntryDownloads() {
        for ((root, url) in listOf(
            prod to "http://api.example.com/v1/huanger/download/0.5.6/x.apk",
            prod to "https://api.example.com:8443/v1/huanger/download/0.5.6/x.apk",
            prod to "https://user:pass@api.example.com/v1/huanger/download/0.5.6/x.apk",
            prod to "https://api.example.com/v1/huanger/download/0.5.6/x.zip",
            prod to "https://api.example.com/v1/huanger/download/0.5.6/x.apk/",
            prod to "https://api.example.com/v1/huanger/download/../../v1/media/x.apk",
            prod to "https://api.example.com/v1/huanger/download/%2e%2e/%2e%2e/media/x.apk",
            prod to "https://api.example.com/v1/media/x.apk",
            prod to "https://api.example.com.evil.test/v1/huanger/download/0.5.6/x.apk",
            prod to "https://evil.test/v1/huanger/download/0.5.6/x.apk",
            // 别的环境的新入口不认:正式包不接受测试服地址,测试包不接受正式服地址
            prod to "https://test-api.example.com/huanger/api/v1/huanger/download/0.5.6/x.apk",
            test to "https://api.example.com/v1/huanger/download/0.5.6/x.apk",
            test to "https://test-api.example.com/v1/huanger/download/0.5.6/x.apk",
            test to "https://test-api.example.com/huanger/api/v1/huanger/download/../../../other/x.apk",
            // 根地址不是 https 时新入口也不认
            "http://10.0.2.2:3000" to "http://10.0.2.2:3000/v1/huanger/download/0.5.6/x.apk",
        )) rejects { ApkIntegrity.requireOfficialUrl(url, root) }
    }

    @Test fun rejectsUntrustedDownloads() {
        for (url in listOf(
            "https://api.example.com/v1/other/download/0.6.2/x.apk",
            "https://api.example.com/huanger/download/0.6.2/x.apk",
            "http://xianhuang.fun/huanger/releases/download/v0.2.0/Huanger.apk",
            "https://github.com.evil.test/xianhuang/Huanger/releases/download/v0.2.0/Huanger.apk",
            "https://github.com/other/Huanger/releases/download/v0.2.0/Huanger.apk",
            "https://xianhuang.fun/huanger/download/../../other.apk",
            "https://xianhuang.fun/huanger/download/%2e%2e/%2E%2e/%2e%2e/%2e%2e/other/x.apk",
            "https://objects.githubusercontent.com/xianhuang/Huanger/releases/download/v0.2.0/Huanger.apk",
            "https://xianhuang.fun/huanger/download/v0.2.0/Huanger.zip",
            "https://xianhuang.fun/huanger/releases/tag/v0.2.0",
            "https://user:pass@xianhuang.fun/huanger/releases/download/v0.2.0/Huanger.apk",
            "https://github.com:8443/xianhuang/Huanger/releases/download/v0.2.0/Huanger.apk",
        )) rejects { ApkIntegrity.requireOfficialUrl(url) }
    }

    @Test fun verifiesSizeAndDigestAndRejectsPartialOrModifiedFiles() {
        val file = temp.newFile().apply { writeText("abc") }
        val digest = "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        ApkIntegrity.verify(file, 3, digest)
        ApkIntegrity.verify(file, null, null) // 兼容没有附件摘要的旧发布元数据。
        rejects { ApkIntegrity.verify(file, 4, digest) }
        rejects { ApkIntegrity.verify(file, 3, "sha256:bad") }
        rejects { ApkIntegrity.verify(file, 3, "md5:" + "0".repeat(64)) }
        file.writeText("abd")
        rejects { ApkIntegrity.verify(file, 3, digest) }
        file.writeText("")
        rejects { ApkIntegrity.verify(file, null, null) }
    }

    @Test fun signerMustMatchInstalledOrCarryItInHistory() {
        ApkIntegrity.requireSameSigner(setOf("a"), setOf("a"), setOf("a"))
        // 新包轮换到新证书,旧证书在签名历史里
        ApkIntegrity.requireSameSigner(setOf("a"), setOf("b"), setOf("a", "b"))
        for ((installed, archive, history) in listOf(
            Triple(setOf("a"), setOf("b"), setOf("b")),
            Triple(setOf("a"), emptySet(), emptySet()),
            Triple(emptySet(), setOf("a"), setOf("a")),
            Triple(setOf("a", "b"), setOf("a"), emptySet()),
        )) {
            try {
                ApkIntegrity.requireSameSigner(installed, archive, history)
                throw AssertionError("签名不同应拒绝: $installed / $archive")
            } catch (e: ApkRejected) {
                assertEquals(ApkRejected.Reason.Signer, e.reason)
            }
        }
    }

    @Test fun progressHandlesUnknownSizeAndLargeApks() {
        assertNull(ApkDownloadState(bytes = 10).percent)
        assertEquals(50, ApkDownloadState(bytes = 3_000_000_000, total = 6_000_000_000).percent)
        assertEquals(100, ApkDownloadState(bytes = 101, total = 100).percent)
    }

    private fun rejects(block: () -> Unit) {
        try {
            block()
        } catch (_: IllegalArgumentException) {
            return
        } catch (e: ApkRejected) {
            assertEquals(ApkRejected.Reason.Corrupt, e.reason)
            return
        }
        throw AssertionError("应拒绝不可信或不完整的 APK")
    }
}
