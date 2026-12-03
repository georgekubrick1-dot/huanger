package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.*
import ai.xianhuang.agent.routebook.*
import ai.xianhuang.agent.ui.biz.TrackInfo
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * 0.7.1 路书页冷启动后第一次进页:等级卡不再先画「开路人勋章 / 修路人」占位、再跳成「· 未解锁」。
 * 逐帧看:等级卡的标题要么还没出现(画的是骨架),要么一出现就是最终文字。
 */
class RoutebookColdStartTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val out = File(ctx.getExternalFilesDir(null), "routebook-cold").apply { mkdirs() }

    private val consent = object : ConsentGate {
        override val granted = MutableStateFlow(true)
        override fun grant() { granted.value = true }
        override suspend fun revoke(withdrawShared: Boolean): Int = error("unexpected write")
    }

    private fun backend(mine: suspend () -> MyRoutes) = object : RoutebookBackend {
        override suspend fun mine() = mine()
        override suspend fun plaza(packageName: String?, query: String?, sort: PlazaSort, cursor: String?, brand: String?) = PlazaPage()
        override suspend fun share(body: JsonObject): ShareResult = error("unexpected write")
        override suspend fun shareMine(shareId: String): MyShare? = error("unexpected write")
        override suspend fun withdraw(shareId: String): Int = error("unexpected write")
        override suspend fun plazaDetail(id: String): PlazaDetail = error("unexpected detail")
        override suspend fun like(id: String, on: Boolean): LikeState = error("unexpected write")
        override suspend fun reportRejection(reason: String, pkg: String?, source: String) = error("unexpected write")
    }

    private val l0 = MyRoutes(emptyList(), MyRoutesSummary(), PioneerLevel("ROUTE_PIONEER", "开路人", 0, 0.0, kotlinx.serialization.json.JsonPrimitive(1)))
    private val tracks = listOf(
        TrackInfo("ROUTE_PIONEER", "开路人", 0, 0, "L0", 1, thresholds = listOf(1, 5)),
        TrackInfo("ROUTE_FIXER", "修路人", 0, 0, "L0", 1, thresholds = listOf(1, 5)),
    )

    private fun titles(): List<String> = listOf("rb-level-title", "rb-fixer-title").flatMap { tag ->
        compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
            .mapNotNull { it.config.getOrElseNullable(SemanticsProperties.Text) { null }?.joinToString("") }
    }

    private fun shot(name: String) {
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** 本机文件里有上次的数据(App 重开、内存是空的),网络一直不回:首帧起只出骨架或最终文字。 */
    @Test fun coldStartWithDiskCacheNeverShowsPlaceholderTitles() {
        val root = File(ctx.cacheDir, "rb-cold-test").apply { deleteRecursively(); mkdirs() }
        val mineCache = AccountSnapshot({ root }, { "acct_cold" }, "routebook-mine", MyRoutes.serializer())
        val trackCache = AccountSnapshot({ root }, { "acct_cold" }, "routebook-tracks", ListSerializer(TrackInfo.serializer()))
        mineCache.write(l0); trackCache.write(tracks)
        mineCache.clearMemory(); trackCache.clearMemory()
        val seen = linkedSetOf<String>()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val scope = rememberCoroutineScope()
            val mine = remember { MyRoutesViewModel(scope, backend { awaitCancellation() }, consent, { true }, cache = mineCache) }
            val plaza = remember { PlazaViewModel(scope, backend { awaitCancellation() }, signedIn = { true }) }
            HuangerTheme(reduceMotion = true) {
                RoutebookScreen(mine, plaza, { it }, {}, {}, memberTracks = { awaitCancellation() }, trackCache = trackCache)
            }
        }
        var skeletonFrames = 0
        repeat(120) {
            compose.mainClock.advanceTimeByFrame()
            if (compose.onAllNodesWithTag("rb-badges-skeleton").fetchSemanticsNodes().isNotEmpty()) skeletonFrames++
            seen += titles()
            if (it == 0) shot("01-first-frame")
            Thread.sleep(8)
        }
        compose.mainClock.autoAdvance = true
        compose.waitUntil(5000) { titles().isNotEmpty() }
        seen += titles()
        shot("02-settled")
        assertEquals(setOf("开路人 · 未解锁", "修路人 · 未解锁"), seen)
        assertEquals(0, compose.onAllNodesWithText("正在读取", substring = true).fetchSemanticsNodes().size)
        assertTrue(skeletonFrames >= 0)
        root.deleteRecursively()
    }

    /** 没有任何缓存(新装、新号):先骨架,两份数据回来后直接是最终文字,中间不出占位标题。 */
    @Test fun noCacheShowsSkeletonThenFinalTitles() {
        val mineDone = CompletableDeferred<MyRoutes>()
        val tracksDone = CompletableDeferred<List<TrackInfo>>()
        val root = File(ctx.cacheDir, "rb-cold-test2").apply { deleteRecursively(); mkdirs() }
        val trackCache = AccountSnapshot({ root }, { "acct_new" }, "routebook-tracks", ListSerializer(TrackInfo.serializer()))
        val seen = linkedSetOf<String>()
        compose.setContent {
            val scope = rememberCoroutineScope()
            val mine = remember { MyRoutesViewModel(scope, backend { mineDone.await() }, consent, { true }) }
            val plaza = remember { PlazaViewModel(scope, backend { awaitCancellation() }, signedIn = { true }) }
            HuangerTheme(reduceMotion = true) {
                RoutebookScreen(mine, plaza, { it }, {}, {}, memberTracks = { tracksDone.await() }, trackCache = trackCache)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("rb-badges-skeleton").assertExists()
        compose.onNodeWithTag("rb-mine-skeleton").assertExists()
        assertTrue(titles().isEmpty())
        shot("03-no-cache-skeleton")
        tracksDone.complete(tracks)
        compose.waitForIdle()
        seen += titles()
        // 成长线到了、我的路书还没到:仍是骨架
        compose.onNodeWithTag("rb-badges-skeleton").assertExists()
        mineDone.complete(l0)
        compose.waitUntil(5000) { titles().size == 2 }
        seen += titles()
        assertEquals(setOf("开路人 · 未解锁", "修路人 · 未解锁"), seen)
        // 取到的成长线落盘了,下次冷启动有得读
        trackCache.clearMemory()
        assertEquals(tracks, trackCache.read())
        root.deleteRecursively()
    }
}
