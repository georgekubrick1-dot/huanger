package ai.xianhuang.agent.core.cap.biz

import ai.xianhuang.agent.core.biz.BizJson
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 合同测试:后端导出的工具清单快照(后端仓库 packages/shared/contracts/tool-manifest.json,
 * 复制到 test/resources/contracts/backend-tool-manifest.json)里的每个修改类工具,App 都能放行;
 * 带客户端行为声明的工具,App 都认识。后端改清单后重新复制快照,这里不过就说明 App 要跟着改。
 */
class BackendManifestContractTest {
    @Serializable private data class Snapshot(val manifestVersion: Int, val tools: List<BizToolItem>)

    private val snapshot: Snapshot = BizJson.decodeFromString(
        checkNotNull(javaClass.getResourceAsStream("/contracts/backend-tool-manifest.json")) { "missing backend manifest snapshot" }
            .bufferedReader().use { it.readText() })

    @Test fun snapshotIsAtLeastTheVersionThatDeclaresClientBehaviour() {
        assertTrue("manifestVersion ${snapshot.manifestVersion}", snapshot.manifestVersion >= 19)
    }

    @Test fun everyMutationIsDeclaredNonPaymentOrKnownLocally() {
        val mutations = snapshot.tools.filter { it.mutation }
        assertTrue(mutations.isNotEmpty())
        for (t in mutations) {
            assertTrue("${t.name}: payment=${t.payment}", t.payment == "none" || (t.payment == null && RouteNonPaymentContract.knownLocal(t.name)))
            // 声明了 payment=none 的,在正式主机上不看参数直接放行。
            if (t.payment == "none") assertTrue(t.name, RouteNonPaymentContract.accepts("https://api.example.com", t, kotlinx.serialization.json.JsonObject(emptyMap())))
        }
        // 旧清单回退:本地契约认识当前所有修改类工具(去掉 payment 也能放行它们的合法调用由 RouteNonPaymentContractTest 覆盖)。
        for (t in mutations) assertTrue("${t.name} unknown to local fallback", RouteNonPaymentContract.knownLocal(t.name))
    }

    @Test fun everyDeclaredInteractionIsUnderstood() {
        val known = setOf("brief_card")
        for (t in snapshot.tools.filter { it.interaction != null }) {
            assertTrue("${t.name}: interaction=${t.interaction}", t.interaction in known)
            assertTrue(t.name, RouteBrief.isBrief(t))
        }
        assertEquals(listOf(RouteBrief.TOOL), snapshot.tools.filter { RouteBrief.isBrief(it) }.map { it.name })
    }

    @Test fun keepLinksIsDeclaredOnlyForUnionSearch() {
        assertEquals(listOf(UnionLinks.TOOL), snapshot.tools.filter { UnionLinks.isUnion(it) }.map { it.name })
    }
}
