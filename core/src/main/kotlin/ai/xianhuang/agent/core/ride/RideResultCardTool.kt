package ai.xianhuang.agent.core.ride

import ai.xianhuang.agent.core.tool.markShown
import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.int
import ai.xianhuang.agent.core.tool.ok
import ai.xianhuang.agent.core.tool.str
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 打车结果卡的宿主一侧:存裁好的地图、把卡片批次交给对话界面。 */
interface RideCardPort {
    /** 这一轮的运行编号(对话里 Turn.runId);还不知道时为 null。 */
    fun runId(): String?
    /** 存下裁好的地图 PNG,返回文件路径;存不了为 null(卡片照出,不带地图)。 */
    fun saveMap(png: ByteArray): String?
    fun publish(batch: BizCardBatch)
}

/**
 * ride_result_card:叫到车、司机接单后,把接单页读到的信息做成一张打车结果卡放进对话(见 [RideResult])。
 * 不认哪个打车 App:平台名、价格都按模型从页面读到的原文;地图由模型给截图编号和 0–999 网格的范围,App 自己裁。
 * 只在对话里出一张卡,不动屏幕、不改任何账号里的东西(只读风险、不碰屏)。
 */
internal object RideResultCardTool : AgentTool {
    override val verb = Verb.RideResultCard
    override val label = "打车结果卡"
    override val risk = Risk.Read
    override val offScreen = true

    override val def = ToolDef(RideResult.TOOL, Prompts.tool(RideResult.TOOL), mapOf(
        "status" to str("Order state only, e.g. 司机已接单 / 司机正在赶来. Never the car type or driver."),
        "platform" to str("Ride-hailing app name as the user sees it, e.g. 滴滴出行, 高德打车."),
        "eta" to str("How soon the driver arrives, as shown, e.g. 4分钟."),
        "distance" to str("How far the driver is, as shown, e.g. 1.2公里."),
        "plate" to str("Licence plate as shown."),
        "pickup" to str("Pickup point as shown."),
        "dropoff" to str("Drop-off point as shown."),
        "price" to str("Price exactly as shown, e.g. 约10.7元 / 一口价 23元. Do not convert."),
        "phoneTail" to str("Last 4 digits of the passenger's phone when the page shows them; omit otherwise."),
        "screenshotId" to int("screenshotId (an integer, not a snapshotId) from the read that showed the driver-accepted screen, to cut the map from.", 1),
        "mapBox" to buildJsonObject {
            put("type", "array"); put("minItems", 4); put("maxItems", 4)
            put("items", buildJsonObject { put("type", "integer"); put("minimum", 0); put("maximum", 999) })
            put("description", "Map area on that screen as [left, top, right, bottom] on the 0-999 grid. Omit when there is no map.")
        },
    ), emptyList())

    override fun available(ctx: ToolContext) = ctx.config.rideCards != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val port = ctx.config.rideCards ?: return fail("unavailable", "Ride result cards are not available in this task.")
        val ride = RideResult.parse { k -> a.str(k, min = 0, max = 200) }
        val shotId = a.int("screenshotId", 1, Int.MAX_VALUE)
        // 地图框坐标可以是 0(贴左、贴顶),不走只认正整数的 intList;读不出就当没给(不出地图,卡片照出)
        val box = (a.o["mapBox"] as? kotlinx.serialization.json.JsonArray)
            ?.map { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()?.toInt() ?: return@map null }
            ?.takeIf { l -> l.size == 4 && l.all { it != null } }?.map { it!! }
        val badBox = a.o["mapBox"] != null && box == null
        val (mapPath, mapNote) = if (badBox) null to "map_box_invalid" else map(ctx, port, shotId, box)
        val runId = port.runId() ?: ctx.config.runSpec?.id?.value ?: "ride"
        val id = "ride-" + (shotId ?: ctx.clock())
        port.publish(BizCardBatch(runId, RideResult.TOOL, listOf(ride.toCard(id, mapPath)), ctx.clock()))
        return ok {
            // 只是显示:字段模型自填,不作为下单证据(F3E B4)
            markShown("ride card")
            put("shown", true); put("map", mapPath != null)
            mapNote?.let { put("mapNote", it) }
            put("missing", buildJsonArray {
                listOf("platform" to ride.platform, "eta" to ride.eta, "distance" to ride.distance, "plate" to ride.plate,
                    "pickup" to ride.pickup, "dropoff" to ride.dropoff, "price" to ride.price, "phoneTail" to ride.phoneTail)
                    .filter { it.second == null }.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.first)) }
            })
        }
    }

    /** 裁地图:任何一步不行都不出地图,只说明原因(卡片照出)。 */
    private fun map(ctx: ToolContext, port: RideCardPort, shotId: Int?, box: List<Int>?): Pair<String?, String?> {
        if (shotId == null || box == null) return null to null
        val ops = ctx.config.imageOps ?: return null to "no_image_tools"
        val png = ctx.shots.recalls.lastOrNull { it.id == shotId }?.png ?: return null to "screenshot_not_kept"
        val crop = runCatching {
            val (w, h) = ops.size(png)
            RideMapBox.normalized(box, w, h)?.let { ops.crop(png, it) }
        }.getOrNull() ?: return null to "map_box_invalid"
        return (runCatching { port.saveMap(crop) }.getOrNull() ?: return null to "map_not_saved") to null
    }
}
