package ai.xianhuang.agent.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleasesTest {
    private val github = """
        {
          "tag_name": "v0.2.0",
          "name": "Huanger 0.2.0",
          "html_url": "https://xianhuang.fun/huanger/releases/tag/v0.2.0",
          "published_at": "2026-11-05T08:30:00Z",
          "prerelease": false,
          "body": "### 新增\r\n- 附件面板\r\n",
          "assets": [
            {"name": "huanger-0.2.0-gpl-sources.tar.gz", "browser_download_url": "https://github.com/x/src.tar.gz"},
            {"name": "huanger-0.2.0.apk", "browser_download_url": "https://github.com/x/huanger-0.2.0.apk", "size": 12345, "digest": "sha256:abc"}
          ]
        }
    """.trimIndent()

    @Test
    fun readsGitHubRelease() {
        val r = Releases.fromGitHub(github)
        assertEquals("0.2.0", r.version)
        assertEquals("Huanger 0.2.0", r.name)
        assertEquals("2026-11-05", r.date)
        assertEquals("https://xianhuang.fun/huanger/releases/tag/v0.2.0", r.pageUrl)
        assertEquals("https://github.com/x/huanger-0.2.0.apk", r.apkUrl)
        assertEquals(r.apkUrl, r.downloadUrl)
        assertEquals(12345L, r.apkSize)
        assertEquals("sha256:abc", r.apkDigest)
        assertTrue(r.notes.contains("附件面板"))
    }

    @Test
    fun gitHubReleaseWithoutApkOrBody() {
        val r = Releases.fromGitHub("""{"tag_name":"0.3.0","name":"","body":null,"html_url":"https://xianhuang.fun/huanger/releases/tag/0.3.0","assets":[]}""")
        assertEquals("0.3.0", r.version)
        assertEquals("0.3.0", r.name)
        assertEquals("", r.notes)
        assertNull(r.apkUrl)
        assertNull(r.apkSize)
        assertNull(r.apkDigest)
        assertNull(r.date)
        assertEquals(r.pageUrl, r.downloadUrl)
    }

    @Test(expected = Exception::class)
    fun gitHubErrorBodyIsRejected() {
        Releases.fromGitHub("""{"message":"API rate limit exceeded","documentation_url":"https://docs.github.com"}""")
    }

    @Test
    fun storedReleaseRoundTrips() {
        val r = Releases.fromGitHub(github)
        assertEquals(r, Releases.fromJson(Releases.toJson(r)))
        val bare = r.copy(date = null, apkUrl = null)
        assertEquals(bare, Releases.fromJson(Releases.toJson(bare)))
    }

    private val split = """
        {
          "tag_name": "v0.1.40",
          "html_url": "https://xianhuang.fun/huanger/releases/tag/v0.1.40",
          "assets": [
            {"name": "Huanger-v0.1.40-arm64.apk", "browser_download_url": "https://github.com/x/Huanger-v0.1.40-arm64.apk", "size": 50, "digest": "sha256:arm"},
            {"name": "Huanger-v0.1.40.apk", "browser_download_url": "https://github.com/x/Huanger-v0.1.40.apk", "size": 80, "digest": "sha256:all"}
          ]
        }
    """.trimIndent()

    @Test
    fun arm64DevicePicksTheArm64Apk() {
        val r = Releases.fromGitHub(split, listOf("arm64-v8a", "armeabi-v7a", "armeabi"))
        assertEquals("https://github.com/x/Huanger-v0.1.40-arm64.apk", r.apkUrl)
        assertEquals(50L, r.apkSize)
        assertEquals("sha256:arm", r.apkDigest)
    }

    @Test
    fun otherDevicesPickTheUniversalApk() {
        for (abis in listOf(listOf("x86_64", "x86"), listOf("armeabi-v7a", "armeabi"), emptyList())) {
            val r = Releases.fromGitHub(split, abis)
            assertEquals(abis.toString(), "https://github.com/x/Huanger-v0.1.40.apk", r.apkUrl)
            assertEquals("sha256:all", r.apkDigest)
        }
    }

    @Test
    fun archApkForAnotherDeviceIsNotOffered() {
        val only = """{"tag_name":"v0.1.40","html_url":"https://xianhuang.fun/huanger/releases/tag/v0.1.40",
            "assets":[{"name":"Huanger-v0.1.40-arm64.apk","browser_download_url":"https://github.com/x/Huanger-v0.1.40-arm64.apk"}]}"""
        val r = Releases.fromGitHub(only, listOf("x86_64", "x86"))
        assertNull(r.apkUrl)
        assertEquals(r.pageUrl, r.downloadUrl)
        assertEquals("https://github.com/x/Huanger-v0.1.40-arm64.apk", Releases.fromGitHub(only, listOf("arm64-v8a")).apkUrl)
    }

    /** 0.7.1 起的后端清单(带了 caps):通用包与 arm64 小包,各自带能拼出自己的补丁。 */
    private val backend = """
        {
          "tag_name": "v0.7.1.0", "html_url": "https://api.example.com/v1/huanger/download/x",
          "assets": [
            {"name": "闲晃-v0.7.1.0.apk", "browser_download_url": "https://api.example.com/v1/huanger/download/0.7.1.0/all.apk",
             "size": 122000000, "digest": "sha256:${"a".repeat(64)}",
             "patches": [
               {"from": "sha256:${"1".repeat(64)}", "from_version_code": 109, "name": "p1",
                "browser_download_url": "https://api.example.com/v1/huanger/download/0.7.1.0/p1.xhdelta", "size": 6000000, "digest": "sha256:${"d".repeat(64)}"},
               {"from": "md5:abc", "browser_download_url": "https://x/bad.xhdelta"},
               {"from": "sha256:${"2".repeat(64)}"}
             ]},
            {"name": "闲晃-v0.7.1.0-arm64.apk", "browser_download_url": "https://api.example.com/v1/huanger/download/0.7.1.0/arm.apk",
             "size": 107000000, "digest": "sha256:${"b".repeat(64)}",
             "patches": [{"from": "sha256:${"3".repeat(64).uppercase()}", "browser_download_url": "https://api.example.com/v1/huanger/download/0.7.1.0/p3.xhdelta", "size": 5000000, "digest": "sha256:${"e".repeat(64)}"}]}
          ]
        }
    """.trimIndent()

    @Test
    fun backendManifestPicksAbiAndItsOwnPatches() {
        val arm = Releases.fromGitHub(backend, listOf("arm64-v8a", "armeabi-v7a"))
        assertEquals("https://api.example.com/v1/huanger/download/0.7.1.0/arm.apk", arm.apkUrl)
        assertEquals(107_000_000L, arm.apkSize)
        assertEquals(listOf(ApkPatch("3".repeat(64), "https://api.example.com/v1/huanger/download/0.7.1.0/p3.xhdelta", 5_000_000, "sha256:${"e".repeat(64)}")), arm.patches)
        val v7 = Releases.fromGitHub(backend, listOf("armeabi-v7a"))
        assertEquals("sha256:${"a".repeat(64)}", v7.apkDigest)
        // from 写法不对、缺地址的丢掉
        assertEquals(listOf("1".repeat(64)), v7.patches.map { it.fromSha256 })
        assertEquals(v7, Releases.fromJson(Releases.toJson(v7)))
        // 没有 patches 的旧清单
        assertTrue(Releases.fromGitHub(split, listOf("arm64-v8a")).patches.isEmpty())
    }
}
