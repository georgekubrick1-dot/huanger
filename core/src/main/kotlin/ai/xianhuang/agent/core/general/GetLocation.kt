package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.geo.Gcj02
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Concurrency
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.fail
import ai.xianhuang.agent.core.tool.okObj
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.math.roundToLong

/** 手机此刻的位置:经纬度(WGS-84)、精度(米)、定位时间,以及能解析出来时的地址。 */
data class DeviceLocation(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float?,
    val atMs: Long,
    val address: String? = null,
)

/** 取位置的结果:拿到了,或为什么拿不到。 */
sealed interface LocationResult {
    data class Ok(val location: DeviceLocation) : LocationResult
    /** 用户这次没给定位权限(拒绝、没回答,或是没人在看的任务里不去问)。 */
    data object NoPermission : LocationResult
    /** 定位权限被系统屏蔽:拒绝过且系统不会再弹授权框,只能去系统设置里打开。 */
    data object Blocked : LocationResult
    /** 手机的定位总开关关着。 */
    data object Disabled : LocationResult
    /** 一时没定到位(室内、超时)。 */
    data object Unavailable : LocationResult
}

/** App 一侧提供的取位置入口。 */
fun interface LocationSource {
    suspend fun current(): LocationResult

    /**
     * 不打扰地取一次位置(接任务开局用,0.6.18.1):已经有定位权限才取,没有就返回 [LocationResult.NoPermission],
     * 绝不弹授权框、不发通知。默认实现一律当没有权限(不认识的来源不冒险去问)。
     */
    suspend fun ifGranted(): LocationResult = LocationResult.NoPermission
}

const val GET_LOCATION = "get_location"

/**
 * 查手机此刻在哪:附近推荐、导航、天气、「我在哪」之类要用位置时调。只读,不动屏幕。
 * 没给权限时 App 弹授权框并等用户回答,给了就在这一次里返回位置;没给返回 no_permission,
 * 系统已不再弹框时返回 permission_blocked。两种都让模型改问用户在哪,不马上重试。
 * 结果同时给两组坐标:latitude/longitude 是手机原样的 WGS-84,`gcj02` 是换成国内地图坐标的
 * (闲晃业务工具的 location 要它),境外坐标两组相同。
 */
internal object GetLocation : AgentTool {
    override val verb = Verb.GetLocation
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef(GET_LOCATION, Prompts.tool(GET_LOCATION), emptyMap(), emptyList())

    override fun available(ctx: ToolContext) = ctx.config.location != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution =
        when (val r = ctx.config.location!!.current()) {
            is LocationResult.Ok -> ToolExecution(okObj {
                val l = r.location
                put("latitude", l.latitude)
                put("longitude", l.longitude)
                l.accuracyMeters?.let { put("accuracyMeters", it.toInt()) }
                put("ageSeconds", ((System.currentTimeMillis() - l.atMs) / 1000).coerceAtLeast(0))
                l.address?.let { put("address", it) }
                put("coordinateSystem", "WGS-84")
                val (gLat, gLng) = Gcj02.fromWgs84(l.latitude, l.longitude)
                putJsonObject("gcj02") {
                    put("latitude", round6(gLat))
                    put("longitude", round6(gLng))
                }
            })
            LocationResult.NoPermission -> fail("no_permission", "Location permission was not granted. Tell the user they can choose to authorize location or provide/select an address manually. Do not change permissions or retry immediately. App permission and merchant-app permission differ; verify the delivery address and store distance before purchase, and never replace the address automatically.")
            LocationResult.Blocked -> fail("permission_blocked", "Location permission is blocked. Offer the user a choice to authorize it in Settings or provide/select an address manually; do not change system permissions yourself. Permission alone is not a location fix or proof of the nearest store. Verify delivery address and distance before purchase.")
            LocationResult.Disabled -> fail("location_off", "The phone location service is off. Tell the user they may choose to enable it or provide/select an address manually. Do not enable it or replace the delivery address yourself; verify address and distance before purchase.")
            LocationResult.Unavailable -> fail("unavailable", "No usable location fix is available. Do not claim to know the nearest store. Offer a manual address, verify the delivery address and distance before purchase, and only retry location if appropriate; never replace the address automatically.")
        }

    override fun observations(o: JsonObject, r: ToolExecution, log: ai.xianhuang.agent.core.tool.EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        val addr = (r.content["address"] as? JsonPrimitive)?.contentOrNull
        val lat = (r.content["latitude"] as? JsonPrimitive)?.contentOrNull
        val lng = (r.content["longitude"] as? JsonPrimitive)?.contentOrNull
        val gcj = r.content["gcj02"] as? JsonObject
        val gLat = (gcj?.get("latitude") as? JsonPrimitive)?.contentOrNull
        val gLng = (gcj?.get("longitude") as? JsonPrimitive)?.contentOrNull
        val gcjText = if (gLat != null && gLng != null) "GCJ-02 ($gLat, $gLng)" else null
        val text = listOfNotNull("手机当前位置:", addr, "WGS-84 ($lat, $lng)", gcjText).joinToString(" ")
        return listOf(Observation(ObsKind.Fact, text, source = "location"))
    }

    /** 保留 6 位小数(约 0.1 米),和手机给的精度相当。 */
    private fun round6(v: Double): Double = (v * 1e6).roundToLong() / 1e6
}
