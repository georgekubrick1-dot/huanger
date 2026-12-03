package ai.xianhuang.agent.core.ride

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.vision.JvmTestImageOps
import ai.xianhuang.agent.core.visual.Recall
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ride_result_card:注册、出卡、裁地图、没地图照出卡。滴滴、高德只是测试数据。 */
class RideResultCardToolTest {

    private class Port : RideCardPort {
        val batches = mutableListOf<BizCardBatch>()
        val maps = mutableListOf<ByteArray>()
        override fun runId() = "turn-1"
        override fun saveMap(png: ByteArray): String { maps += png; return "/maps/${maps.size}.png" }
        override fun publish(batch: BizCardBatch) { batches += batch }
    }

    private fun tools(port: RideCardPort?, spec: RunSpec = RunSpec(RunId("r"), "帮我打车", "c1")) =
        toolDispatcher(FakeScreen(), conversationId = "c1", imageOps = JvmTestImageOps, runSpec = spec, rideCards = port)

    private suspend fun call(t: ToolDispatcher, json: String) = t.execute(Part.ToolCall("x", "ride_result_card", json), ActionPass()).content

    /** 一张 1080x2400 的假截图,按编号放进回看(和读屏留下的一样)。 */
    private fun ToolDispatcher.shot(id: Int) = ctx.shots.remember(Recall(id, 1, "some.app", JvmTestImageOps.encode(1080, 2400) { x, _ -> x % 256 }, ""))

    @Test fun offeredOnlyWithPort() {
        assertTrue("ride_result_card" in tools(Port()).definitions().map { it.name })
        assertFalse("ride_result_card" in tools(null).definitions().map { it.name })
    }

    @Test fun notOfferedToChildOrReadOnlyRuns() {
        val child = RunSpec(RunId("c"), "子任务", "c1", provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended))
        val withWeb = toolDispatcher(FakeScreen(), web = ai.xianhuang.agent.core.cap.web.FakeWebPort(), conversationId = "c1", runSpec = child, rideCards = Port())
        assertFalse("ride_result_card" in withWeb.definitions().map { it.name })
        val check = RunSpec(RunId("k"), "看看", "c1", readOnly = true)
        assertFalse("ride_result_card" in tools(Port(), check).definitions().map { it.name })
    }

    @Test fun didiFullCardWithMap() = runBlocking {
        val port = Port(); val t = tools(port); t.shot(12)
        val r = call(t, """{"status":"司机已接单","platform":"滴滴出行","eta":"4分钟","distance":"1.2公里","plate":"鄂A·F7Q29",
            "pickup":"三五酒店（奥特莱斯店）","dropoff":"新苗幼儿园","price":"约10.7元","phoneTail":"8109","screenshotId":12,"mapBox":[0,90,999,520]}""")
        assertEquals(JsonPrimitive(true), r["shown"]); assertEquals(JsonPrimitive(true), r["map"])
        val b = port.batches.single()
        assertEquals("turn-1", b.runId); assertEquals(RideResult.TOOL, b.tool)
        val card = b.items.single()
        assertEquals("/maps/1.png", card.extra[RideResult.K_MAP])
        val ride = RideResult.of(card.entityType, card.extra)!!
        assertEquals("滴滴出行", ride.platform); assertEquals("乘车人手机尾号8109", ride.phoneLine)
        // 裁出来的是原图 1080 宽、约 (520-90)/999*2400 高的一块
        val crop = JvmTestImageOps.decode(port.maps.single())
        assertEquals(1080, crop.w); assertTrue(crop.h in 1000..1040)
    }

    @Test fun amapNoTailFixedPriceNoMap() = runBlocking {
        val port = Port(); val t = tools(port)
        val r = call(t, """{"platform":"高德打车","eta":"约3分钟到达","distance":"800米","plate":"鄂A·D12345","pickup":"光谷广场","dropoff":"武汉站","price":"一口价 23元","phoneTail":""}""")
        assertEquals(JsonPrimitive(false), r["map"])
        val ride = RideResult.of(RideResult.TYPE, port.batches.single().items.single().extra)!!
        assertEquals("一口价 23元", ride.price); assertNull(ride.priceLabel)
        assertEquals(RideResult.PHONE_FALLBACK, ride.phoneLine)
        assertTrue(r["missing"].toString().contains("phoneTail"))
    }

    @Test fun etaAndDistanceEmptyStillShowsCard() = runBlocking {
        val port = Port(); val t = tools(port)
        val r = call(t, """{"platform":"某某出行","plate":"京B·12345","eta":"","distance":""}""")
        assertEquals(JsonPrimitive(true), r["shown"])
        val ride = RideResult.of(RideResult.TYPE, port.batches.single().items.single().extra)!!
        assertNull(ride.etaTag); assertEquals("某某出行", ride.subLine)
    }

    @Test fun mapProblemsStillShowCardWithoutMap() = runBlocking {
        val port = Port(); val t = tools(port); t.shot(3)
        // 截图不在回看里
        assertEquals(JsonPrimitive("screenshot_not_kept"), call(t, """{"plate":"A1","screenshotId":99,"mapBox":[0,0,999,400]}""")["mapNote"])
        // 框太小
        assertEquals(JsonPrimitive("map_box_invalid"), call(t, """{"plate":"A1","screenshotId":3,"mapBox":[0,0,20,20]}""")["mapNote"])
        // 框格式不对
        assertEquals(JsonPrimitive("map_box_invalid"), call(t, """{"plate":"A1","screenshotId":3,"mapBox":"top"}""")["mapNote"])
        assertEquals(3, port.batches.size)
        assertTrue(port.batches.all { it.items.single().extra[RideResult.K_MAP] == null })
        assertTrue(port.maps.isEmpty())
    }

    @Test fun descriptionCoversAllAppsAndTwoExamples() {
        val d = tools(Port()).definitions().first { it.name == "ride_result_card" }
        assertTrue(d.description.contains("every ride-hailing app"))
        assertTrue(d.description.contains("滴滴出行") && d.description.contains("高德打车"))
        for (k in RideResult.FIELDS + listOf("screenshotId", "mapBox")) assertTrue(k, d.parametersJsonSchema.contains("\"$k\""))
        assertNotNull(d.parametersJsonSchema)
    }
}
