package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.action.PaySwitches
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 安全中心 › 付款保护的两个开关(0.7.1.2,见 [PaySwitches]):「帮你下单」「推进到付款」,默认都开。存成一个小 JSON 文件,
 * 先写临时文件再改名,写一半断电不会留下坏文件;读不懂按默认。
 *
 * 迁移:0.7.1.2 以前这里存「自主模式」(`autonomous`)。自主模式删掉了,由这两个开关取代:
 * 曾打开过自主模式的用户两个都开;其他用户按新默认,也两个都开。旧字段读到后丢掉,下次保存不再写。
 */
class ApprovalStore(private val file: File) {
    private val _pay: MutableStateFlow<PaySwitches>

    init {
        val o = runCatching { Json.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull()
        _pay = MutableStateFlow(migrate(o))
        // 旧文件(只有 autonomous)迁移后马上写成新格式
        if (o != null && (o.containsKey(LEGACY_AUTONOMOUS) || !o.containsKey(PLACE_ORDER))) runCatching { save() }
    }

    val pay: StateFlow<PaySwitches> = _pay.asStateFlow()

    @Synchronized fun setPlaceOrder(on: Boolean) { _pay.value = _pay.value.copy(placeOrder = on); save() }

    @Synchronized fun setAdvanceToPay(on: Boolean) { _pay.value = _pay.value.copy(advanceToPay = on); save() }

    @Synchronized private fun save() {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(buildJsonObject {
            put(PLACE_ORDER, _pay.value.placeOrder)
            put(ADVANCE_TO_PAY, _pay.value.advanceToPay)
        }.toString())
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        const val PLACE_ORDER = "placeOrder"
        const val ADVANCE_TO_PAY = "advanceToPay"
        const val LEGACY_AUTONOMOUS = "autonomous"

        /** 读到的内容 → 两个开关。新格式照存的;旧格式(自主模式开或关)和没有文件都按两个都开。 */
        fun migrate(o: JsonObject?): PaySwitches {
            fun flag(k: String) = (o?.get(k) as? JsonPrimitive)?.booleanOrNull
            if (o == null || flag(PLACE_ORDER) == null) return PaySwitches.DEFAULT
            return PaySwitches(placeOrder = flag(PLACE_ORDER) ?: true, advanceToPay = flag(ADVANCE_TO_PAY) ?: true)
        }
    }
}
