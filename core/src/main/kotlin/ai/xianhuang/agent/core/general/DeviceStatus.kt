package ai.xianhuang.agent.core.general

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
import ai.xianhuang.agent.core.tool.okObj
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** 手机本身的状态(系统接口读出来的,不是沙箱):存储、电量、内存、亮度、网络、机型。读不到的项为 null。 */
data class DeviceStatusInfo(
    val storageTotalBytes: Long?, val storageFreeBytes: Long?,
    val batteryPercent: Int?, val charging: Boolean?,
    val memoryTotalBytes: Long?, val memoryAvailableBytes: Long?,
    /** 0–100;自动亮度开着时另说。 */
    val brightnessPercent: Int?, val autoBrightness: Boolean?,
    val network: String?, val model: String?, val android: String?,
    /** 插着电源(充电器/USB/无线);插着也可能不在充(充电保护、已充满)。 */
    val pluggedIn: Boolean? = null,
    /** 打开网页链接的默认 App(名称);没设默认、读不到为 null。改默认浏览器前先看它(铺量 #39)。 */
    val defaultBrowser: String? = null,
    /** 电池电压(毫伏)。 */
    val batteryVoltageMv: Int? = null,
    /** 进出电池的电流大小(毫安,不带正负:各家正负号不一致,方向看 [charging]);见 [batteryCurrentMa]。 */
    val batteryCurrentMa: Int? = null,
)

/**
 * 系统报的瞬时电流换成毫安、去掉正负。规范是微安,但有的机型(三星等)直接报毫安,充电时是正是负各家也不一样:
 * 绝对值大于 30000 的按微安算(手机电流到不了 30 安),其余按毫安;0 和读不到(系统给 Int.MIN_VALUE)算没有。
 * 报微安的机型上不到 30 毫安的电流会被当成毫安:只有充满、插着不充时才这么小,App 一侧那时不读。
 */
fun batteryCurrentMa(raw: Int): Int? {
    if (raw == 0 || raw == Int.MIN_VALUE) return null
    val abs = Math.abs(raw.toLong())
    return (if (abs > 30_000) abs / 1000 else abs).toInt().takeIf { it > 0 }
}

/** App 一侧读手机状态的入口。 */
fun interface DeviceStatusSource {
    suspend fun read(): DeviceStatusInfo
}

const val DEVICE_STATUS = "system_status"

/**
 * 读手机本身的存储、电量、内存、亮度、网络:「手机还剩多少空间」「电量多少」这类问题直接问系统,
 * 不要去设置里翻、更不要在沙箱里跑 df(那是沙箱的磁盘,不是手机)。只读,不动屏幕。
 */
internal object DeviceStatus : AgentTool {
    override val verb = Verb.DeviceStatus
    override val label = "读手机状态"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef(DEVICE_STATUS, Prompts.tool(DEVICE_STATUS), emptyMap(), emptyList())

    override fun available(ctx: ToolContext) = ctx.config.deviceStatus != null

    private fun gb(b: Long) = Math.round(b / 1e9 * 10) / 10.0

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val s = ctx.config.deviceStatus!!.read()
        return ToolExecution(okObj {
            s.storageTotalBytes?.let { put("storageTotalGB", gb(it)) }
            s.storageFreeBytes?.let { put("storageFreeGB", gb(it)) }
            if (s.storageTotalBytes != null && s.storageFreeBytes != null) put("storageUsedGB", gb(s.storageTotalBytes - s.storageFreeBytes))
            s.batteryPercent?.let { put("batteryPercent", it) }
            s.charging?.let { put("charging", it) }
            s.pluggedIn?.let { put("pluggedIn", it) }
            s.batteryVoltageMv?.let { put("batteryVoltageV", Math.round(it / 10.0) / 100.0) }
            s.batteryCurrentMa?.let { put("batteryCurrentMa", it) }
            // 功率 = 电池电压 × 进出电池的电流:充电时是充进电池的,比充电器输出略低(不含手机自己在用的);没在充时是手机的耗电
            if (s.batteryVoltageMv != null && s.batteryCurrentMa != null && s.charging != null) {
                val w = Math.round(s.batteryVoltageMv.toLong() * s.batteryCurrentMa / 1e5) / 10.0
                put(if (s.charging && s.pluggedIn != false) "chargingPowerW" else "dischargingPowerW", w)
            }
            s.memoryTotalBytes?.let { put("memoryTotalGB", gb(it)) }
            s.memoryAvailableBytes?.let { put("memoryAvailableGB", gb(it)) }
            s.brightnessPercent?.let { put("brightnessPercent", it) }
            s.autoBrightness?.let { put("autoBrightness", it) }
            s.network?.let { put("network", it) }
            s.model?.let { put("model", it) }
            s.android?.let { put("android", it) }
            s.defaultBrowser?.let { put("defaultBrowser", it) }
            put("unit", "GB = 10^9 bytes, as the phone's Settings shows")
        })
    }

    override fun observations(o: JsonObject, r: ToolExecution, log: ai.xianhuang.agent.core.tool.EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        // 证据按用户看到的说法写(「总空间:512 GB」),核查和评测按「标签:值」对得上回答
        val c = r.content
        fun v(k: String) = (c[k] as? JsonPrimitive)?.contentOrNull
        // 整数也写成一位小数的样子各给一份(4 GB 和 4.0 GB),回答怎么写都对得上
        fun gbText(k: String) = v(k)?.toDoubleOrNull()?.let { if (it == Math.floor(it)) "${it.toLong()} GB(${it.toLong()}.0 GB)" else "$it GB" }
        val usedPct = v("storageUsedGB")?.toDoubleOrNull()?.let { u -> v("storageTotalGB")?.toDoubleOrNull()?.takeIf { it > 0 }?.let { Math.round(u * 100 / it) } }
        fun yes(k: String) = v(k)?.let { if (it == "true") "是" else "否" }
        val lines = listOfNotNull(
            gbText("storageTotalGB")?.let { "存储总空间:$it" }, gbText("storageUsedGB")?.let { "已用:$it" }, gbText("storageFreeGB")?.let { "剩余:$it" },
            usedPct?.let { "已用占比:约 $it%" },
            v("batteryPercent")?.let { "电量:$it%" }, yes("charging")?.let { "正在充电:$it" }, yes("pluggedIn")?.let { "插着电源:$it" },
            v("batteryVoltageV")?.let { "电池电压:$it V" }, v("batteryCurrentMa")?.let { "电池电流:$it mA" },
            v("chargingPowerW")?.let { "充电功率:约 $it W" }, v("dischargingPowerW")?.let { "耗电功率:约 $it W" },
            gbText("memoryTotalGB")?.let { "运行内存:$it" }, gbText("memoryAvailableGB")?.let { "可用内存:$it" },
            v("brightnessPercent")?.let { "屏幕亮度:$it%" }, yes("autoBrightness")?.let { "自动亮度:$it" },
            v("network")?.let { "网络:$it" }, v("model")?.let { "机型:$it" }, v("android")?.let { "Android 版本:$it" },
            v("defaultBrowser")?.let { "默认浏览器:$it" },
        )
        return listOf(Observation(ObsKind.Fact, "手机状态\n" + lines.joinToString("\n"), source = "device"))
    }
}
