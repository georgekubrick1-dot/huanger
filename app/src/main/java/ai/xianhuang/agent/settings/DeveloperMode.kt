package ai.xianhuang.agent.settings

import ai.xianhuang.agent.account.HuangerPoints
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/** 开发者模式(含连接电脑 MCP)的资格:只给畅享会员(premium 档且没过期)。纯函数,在电脑上测。 */
object DeveloperAccess {
    const val TIER = "premium"

    /** 畅享会员的到期时刻;不是畅享(没登录、别的档、老后端没给档位)为 null。 */
    fun premiumUntil(points: HuangerPoints?): Long? = points?.takeIf { it.memberTier == TIER }?.memberUntil

    fun eligible(points: HuangerPoints?, now: Long = System.currentTimeMillis()): Boolean =
        premiumUntil(points)?.let { it > now } ?: false

    /** 设置页开关的样子:没资格时置灰点不了、显示「畅享会员可用」,已开着的按关着显示。 */
    data class Toggle(val enabled: Boolean, val checked: Boolean, val showMemberNote: Boolean)

    fun toggle(eligible: Boolean, on: Boolean) = Toggle(enabled = eligible, checked = eligible && on, showMemberNote = !eligible)
}

/**
 * 开发者模式的开关和最近一次确认的畅享到期时刻,存在 developer-mode.json。
 * 到期时刻在每次刷新点数时更新([updateMembership]),让冷启动(含电脑经 adb 起服务)时不用等联网也能判。
 * 资格 = 开关开着 && 记下的到期时刻还没到;失去资格时 [updateMembership] 把开关关掉。
 */
class DeveloperModeSettings(dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val file = File(dir, "developer-mode.json")
    private val _enabled: MutableStateFlow<Boolean>
    private val _premiumUntil: MutableStateFlow<Long?>

    init {
        val o = runCatching { Json.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull()
        _enabled = MutableStateFlow((o?.get("enabled") as? JsonPrimitive)?.booleanOrNull ?: false)
        _premiumUntil = MutableStateFlow((o?.get("premiumUntil") as? JsonPrimitive)?.longOrNull)
    }

    /** 用户打开的开关本身(不含资格)。 */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    val premiumUntil: StateFlow<Long?> = _premiumUntil.asStateFlow()

    fun eligible(): Boolean = _premiumUntil.value?.let { it > clock() } ?: false

    /** 开着且有资格:连接电脑只在这时可用。 */
    fun active(): Boolean = _enabled.value && eligible()

    /** 打开要有资格,没资格时不改、返回 false;关掉随时可以。 */
    @Synchronized fun setEnabled(on: Boolean): Boolean {
        if (on && !eligible()) return false
        if (_enabled.value == on) return true
        _enabled.value = on
        save()
        return true
    }

    /**
     * 新的会员信息:[signedIn] 为 false(退出登录)或拿到了点数时更新到期时刻;登录着但还没取到点数时不动。
     * 更新后没资格就关掉开关。返回这次是否把开着的开关关掉了。
     */
    @Synchronized fun updateMembership(signedIn: Boolean, points: HuangerPoints?): Boolean {
        if (signedIn && points == null) return revokeIfExpired()
        val until = if (signedIn) DeveloperAccess.premiumUntil(points) else null
        if (until != _premiumUntil.value) { _premiumUntil.value = until; save() }
        return revokeIfExpired()
    }

    /** 到期了就关开关(启动时、定期检查时调)。 */
    @Synchronized fun revokeIfExpired(): Boolean {
        if (!_enabled.value || eligible()) return false
        _enabled.value = false
        save()
        return true
    }

    private fun save() {
        dir().mkdirs()
        val text = buildJsonObject {
            put("enabled", _enabled.value)
            _premiumUntil.value?.let { put("premiumUntil", it) }
        }.toString()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    private fun dir() = file.parentFile!!
}
