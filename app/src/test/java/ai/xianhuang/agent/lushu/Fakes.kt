package ai.xianhuang.agent.lushu

import ai.xianhuang.agent.account.MyLushu
import ai.xianhuang.agent.account.MyShare
import ai.xianhuang.agent.account.PlazaDetail
import ai.xianhuang.agent.account.PlazaPage
import ai.xianhuang.agent.account.PlazaSort
import ai.xianhuang.agent.account.ShareResult
import ai.xianhuang.agent.core.lushu.GoalVerdict
import ai.xianhuang.agent.core.lushu.PreviewStep
import ai.xianhuang.agent.core.lushu.ShareDraft
import ai.xianhuang.agent.core.lushu.DraftNode
import ai.xianhuang.agent.core.lushu.DraftScreen
import ai.xianhuang.agent.core.lushu.DraftStep
import ai.xianhuang.agent.core.lushu.DraftTree
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 路书界面单测用的假后端:记下每次调用,结果可改。 */
internal class FakeBackend : LushuBackend {
    val shared = mutableListOf<JsonObject>()
    val withdrawn = mutableListOf<String>()
    var shareResult: () -> ShareResult = { ShareResult(created = true, shareId = "rs_1", bookId = "rb_1", lifecycle = "pending", rebate = 120.0, pathId = "p1", role = "pioneer", match = "new_book") }
    var mineResult: () -> MyLushu = { MyLushu() }
    var plazaCalls = mutableListOf<Triple<String?, String?, Pair<PlazaSort, String?>>>()
    var plazaResult: (String?) -> PlazaPage = { PlazaPage() }
    var detailResult: (String) -> PlazaDetail = { error("no detail") }

    var withdrawResult: (String) -> Int = { if (it == "*") 3 else 1 }
    override suspend fun share(body: JsonObject): ShareResult { shared += body; return shareResult() }
    override suspend fun mine(): MyLushu = mineResult()
    override suspend fun withdraw(shareId: String): Int { withdrawn += shareId; return withdrawResult(shareId) }
    /** 手动分享过的 shareId;[shareMineResult] 可抛错(409 not_pending 等)。 */
    val sharedMine = mutableListOf<String>()
    var shareMineResult: (String) -> MyShare? = { null }
    override suspend fun shareMine(shareId: String): MyShare? { sharedMine += shareId; return shareMineResult(shareId) }
    val plazaBrandsSent = mutableListOf<String?>()
    override suspend fun plaza(packageName: String?, query: String?, sort: PlazaSort, cursor: String?, brand: String?): PlazaPage {
        plazaCalls += Triple(packageName, query, sort to cursor); plazaBrandsSent += brand; return plazaResult(cursor)
    }
    var brandsResult: () -> List<ai.xianhuang.agent.account.PlazaBrand>? = { null }
    override suspend fun plazaBrands() = brandsResult()
    override suspend fun plazaDetail(id: String) = detailResult(id)
    val likes = mutableListOf<Pair<String, Boolean>>()
    var likeResult: (String, Boolean) -> ai.xianhuang.agent.account.LikeState = { _, on -> ai.xianhuang.agent.account.LikeState(if (on) 1 else 0, on) }
    override suspend fun like(id: String, on: Boolean): ai.xianhuang.agent.account.LikeState { likes += id to on; return likeResult(id, on) }
    /** 上报过的本机不分享原因:(reason, package, source)。 */
    val rejections = mutableListOf<Triple<String, String?, String>>()
    var rejectionResult: () -> Unit = {}
    override suspend fun reportRejection(reason: String, pkg: String?, source: String) { rejections += Triple(reason, pkg, source); rejectionResult() }
}

internal class FakeConsent(initial: Boolean = false) : ConsentGate {
    private val _g = MutableStateFlow(initial)
    override val granted: StateFlow<Boolean> = _g
    var revoked = 0
    override fun grant() { _g.value = true }
    override suspend fun revoke(withdrawShared: Boolean): Int { _g.value = false; revoked++; return if (withdrawShared) 3 else 0 }
    /** 在重新同意弹窗里同意过当前版本(lushu-v5)。 */
    var v5 = false
    override fun uploadVersion() = if (v5) "lushu-v5" else "lushu-v3"
    override fun agreedCurrent() = _g.value && v5
}

internal class MemStore : ShareAskPolicy.Store {
    val longs = mutableMapOf<String, Long>()
    val strings = mutableMapOf<String, String?>()
    override fun getLong(key: String) = longs[key] ?: 0L
    override fun getString(key: String) = strings[key]
    override fun put(key: String, value: Long) { longs[key] = value }
    override fun put(key: String, value: String?) { strings[key] = value }
}

internal fun draft(steps: Int = 6, publishable: Boolean = true): ShareDraft {
    val step = DraftStep("phone_tap", JsonObject(emptyMap()), null,
        DraftScreen("com.example.app", listOf(DraftNode("首页", "other"))), DraftScreen("com.example.app", listOf(DraftNode("结果", "other"))))
    return ShareDraft(
        "在示例 App 查北京到上海的车票",
        DraftTree(listOf("com.example.app"), emptyMap(), List(steps) { step }),
        listOf(PreviewStep("打开 App", "打开 App"), PreviewStep("输入", "输入▢"), PreviewStep("点击", "点击『查询』")),
        GoalVerdict(publishable, "", "light"),
    )
}

internal fun share(id: String, status: String = "shared", pioneer: Boolean = false) =
    MyShare(id, at = 1, task = "查车票", packageName = "com.example.app", steps = 6, rebate = 50.0, status = status, uses = 3,
        role = if (pioneer) ShareResult.ROLE_PIONEER else ShareResult.ROLE_CONTRIBUTOR)

internal fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.content

internal class FakeAuto(var on: Boolean = false) : AutoShareSwitch {
    override val enabled get() = on
    override fun set(on: Boolean) { this.on = on }
}
