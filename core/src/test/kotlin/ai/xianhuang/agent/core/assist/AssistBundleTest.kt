package ai.xianhuang.agent.core.assist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistBundleTest {
    private fun route(id: String, tap: String) =
        """{"id":"$id","template":"t","packageName":"com.a.b","steps":[{"action":"launch"},{"action":"tap","target":"$tap"}]}"""

    @Test fun parsesRoutesAndSkeletons() {
        val b = AssistBundle.parse("""{"format":1,"revision":40,"routes":[${route("r1", "我的")}],"skeletons":{"com.a.b":"首页 —点「我的」→ 我的页\n"}}""")
        assertNotNull(b)
        assertEquals(40, b!!.revision)
        assertEquals(listOf("r1"), b.routes().map { it.id })
        assertEquals("首页 —点「我的」→ 我的页", b.skeleton("com.a.b"))
        assertNull(b.skeleton("com.x.y"))
    }

    @Test fun rejectsUnknownFormatBadRevisionAndNonJson() {
        assertNull(AssistBundle.parse("""{"format":2,"revision":40,"routes":[]}"""))
        assertNull(AssistBundle.parse("""{"format":1,"revision":0,"routes":[]}"""))
        assertNull(AssistBundle.parse("""{"format":1,"routes":[]}"""))
        assertNull(AssistBundle.parse("not json"))
        assertNull(AssistBundle.parse("[]"))
    }

    @Test fun dropsBadUnsafeAndDuplicateRoutesAndBadSkeletons() {
        val text = """{"format":1,"revision":41,"routes":[
            ${route("ok", "订单")},
            ${route("pay", "提交订单")},
            ${route("send", "发送")},
            ${route("ok", "我的")},
            {"id":"broken","template":"t","packageName":"com.a.b","steps":[{"action":"fly"}]},
            {"nope":1}
          ],"skeletons":{"com.a.b":"x","not a package":"y","com.c.d":"  ","com.e.f":3}}"""
        val b = AssistBundle.parse(text)!!
        assertEquals(listOf("ok"), b.routes().map { it.id })
        assertEquals("订单", b.routes().single().steps[1].target)
        assertEquals(setOf("com.a.b"), b.skeletons.keys)
    }

    @Test fun bundledRevisionReadsManifest() {
        assertEquals(29, AssistBundle.bundledRevision("""{"format":1,"revision":29}"""))
        assertEquals(0, AssistBundle.bundledRevision("""{"format":1,"pageRulesRevision":29}"""))
        assertEquals(0, AssistBundle.bundledRevision(null))
        assertEquals(0, AssistBundle.bundledRevision("garbage"))
    }

    @Test fun remoteReplacesBundledWholesale() {
        val bundled = AssistBundle(29, AssistRoutes.parse(route("old", "我的")).let(::listOf), mapOf("com.a.b" to "打包骨架", "com.c.d" to "打包另一份"))
        var remote: AssistBundle? = null
        val src = RemoteOrBundledAssistSource({ remote }, bundled)
        assertEquals(listOf("old"), src.routes().map { it.id })
        assertEquals("打包另一份", src.skeleton("com.c.d"))
        remote = AssistBundle(30, AssistRoutes.parse(route("new", "订单")).let(::listOf), mapOf("com.a.b" to "下发骨架"))
        assertEquals(listOf("new"), src.routes().map { it.id })
        assertEquals("下发骨架", src.skeleton("com.a.b"))
        // 整份换:下发里没有的骨架就是没有,不回落到打包的
        assertNull(src.skeleton("com.c.d"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bundledAssetsDeclareRevision() {
        val manifest = java.io.File(java.io.File("..").canonicalFile, "${AssistExport.DEFAULT_OUT}/${AssistExport.MANIFEST}").readText()
        assertTrue(AssistBundle.bundledRevision(manifest) >= 1)
    }
}
