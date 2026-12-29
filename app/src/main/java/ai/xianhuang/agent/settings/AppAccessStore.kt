package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.access.AppAccessPolicy
import ai.xianhuang.agent.core.access.AppAccessState
import ai.xianhuang.agent.core.access.AppCategory
import ai.xianhuang.agent.core.access.AppClassification
import ai.xianhuang.agent.core.access.AppTier
import ai.xianhuang.agent.core.access.AppTierAdvice
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*

/** 应用权限与分类分开保存;没有记录的包名默认允许。 */
class AppAccessStore(private val file: File) : AppAccessPolicy {
    private val mutable = MutableStateFlow(load())
    val state = mutable.asStateFlow()
    @Volatile var sensitiveUi: Boolean = false
        private set
    private var sensitiveCount = 0

    /** 远程总闸 appAccessDefaultDeny(见 [FeatureFlags.APP_ACCESS_DEFAULT_DENY_REMOTE]);关着时默认不授权不生效,存着的状态不动。 */
    @Volatile var defaultDenyEnabled: () -> Boolean = { true }

    override fun current(): AppAccessState = mutable.value.let { s ->
        if (s.defaultDeny && !runCatching { defaultDenyEnabled() }.getOrDefault(true)) s.copy(defaultDeny = false) else s
    }

    @Synchronized fun protectUi(): AutoCloseable {
        sensitiveCount++
        sensitiveUi = true
        var closed = false
        return AutoCloseable { synchronized(this) {
            if (!closed) { closed = true; sensitiveCount--; sensitiveUi = sensitiveCount > 0 }
        } }
    }

    @Synchronized fun setBlocked(pkg: String, blocked: Boolean) = update {
        it.copy(blocked = if (blocked) it.blocked + pkg else it.blocked - pkg, shareAllowed = it.shareAllowed - pkg, stepConfirm = it.stepConfirm - pkg,
            allowed = if (blocked) it.allowed - pkg else it.allowed + pkg)
    }

    /** 授权这一个 App(授权卡上的「授权该应用」):授权访问,和设置页里改成「授权访问」一样。 */
    @Synchronized fun allow(pkg: String) = setTier(pkg, AppTier.Normal)

    /**
     * 新开通手机操作的用户(0.7.2.7):所有 App 默认不授权,用到时弹卡问。只在从没开通过手机操作的人第一次开通时调一次
     * (见 [AppAccessDefaults]);老用户已有的授权不动。已经有禁止访问 / 单个任务询问名单的(手动设过)也不动。
     */
    @Synchronized fun startDefaultDeny() {
        val s = current()
        if (!s.available || s.defaultDeny) return
        update { it.copy(defaultDeny = true) }
    }

    /** 安全中心里把「默认不授权」改回来(新授权的 App 要先问)或关掉(没记录的 App 是授权访问)。 */
    @Synchronized fun setDefaultDeny(on: Boolean) = update { it.copy(defaultDeny = on) }

    /**
     * 三档(0.7.1;0.7.3.4 改名,ADR 0063):禁止访问 = 禁用;单个任务询问;授权访问。放宽要不要先看风险说明由界面管([AppTier.loosens])。
     * 存盘的键没改(`blocked`、`stepConfirm`、`allowed`):旧版设成「每一步都确认」的 App 读出来就是「单个任务询问」,不用迁移。
     */
    @Synchronized fun setTier(pkg: String, tier: AppTier) = update {
        when (tier) {
            AppTier.Off -> it.copy(blocked = it.blocked + pkg, shareAllowed = it.shareAllowed - pkg, stepConfirm = it.stepConfirm - pkg, allowed = it.allowed - pkg)
            AppTier.StepConfirm -> it.copy(blocked = it.blocked - pkg, shareAllowed = it.shareAllowed - pkg, stepConfirm = it.stepConfirm + pkg, allowed = it.allowed + pkg)
            AppTier.Normal -> it.copy(blocked = it.blocked - pkg, shareAllowed = it.shareAllowed - pkg, stepConfirm = it.stepConfirm - pkg, allowed = it.allowed + pkg)
        }
    }

    /** 按建议一次设好([AppTierAdvice]):只收紧不放宽,用户已设得更严的不动。 */
    @Synchronized fun applyAdvice(packages: Collection<String>) = update { s ->
        var next = s
        for (pkg in packages) {
            val want = AppTierAdvice.suggested(pkg, s.classifications[pkg]?.category)
            if (want.ordinal < next.tier(pkg).ordinal) next = when (want) {
                AppTier.Off -> next.copy(blocked = next.blocked + pkg, shareAllowed = next.shareAllowed - pkg, stepConfirm = next.stepConfirm - pkg, allowed = next.allowed - pkg)
                AppTier.StepConfirm -> next.copy(stepConfirm = next.stepConfirm + pkg)
                AppTier.Normal -> next
            }
        }
        next
    }

    /** 全部允许(授权卡上的「授权全部应用」和安全中心的同一按钮):清掉禁止访问、单个任务询问,并关掉默认不授权;可在安全中心改回。 */
    @Synchronized fun allowAll() = update { it.copy(blocked = emptySet(), shareAllowed = emptySet(), stepConfirm = emptySet(), defaultDeny = false) }
    @Synchronized fun setShareAllowed(pkg: String, allowed: Boolean) = update {
        it.copy(shareAllowed = if (allowed) it.shareAllowed + pkg else it.shareAllowed - pkg)
    }

    @Synchronized fun classify(values: Map<String, AppClassification>) = update { s ->
        s.copy(classifications = s.classifications + values.filter { (pkg, c) -> c.manual || s.classifications[pkg]?.manual != true })
    }

    @Synchronized fun blockPackages(packages: Set<String>) = update {
        it.copy(blocked = it.blocked + packages, shareAllowed = it.shareAllowed - packages, allowed = it.allowed - packages)
    }

    @Synchronized fun reset() = persist(AppAccessState(revision = current().revision + 1))

    private fun update(change: (AppAccessState) -> AppAccessState) {
        check(current().available) { "Application access settings must be reset before editing." }
        persist(change(current()).copy(revision = current().revision + 1))
    }

    private fun persist(next: AppAccessState) {
        file.parentFile?.mkdirs()
        val json = buildJsonObject {
            put("version", 1)
            put("blocked", JsonArray(next.blocked.sorted().map(::JsonPrimitive)))
            put("shareAllowed", JsonArray(next.shareAllowed.sorted().map(::JsonPrimitive)))
            // 0.7.1 起才有;旧版读不到这一项、照旧只认禁用名单
            put("stepConfirm", JsonArray(next.stepConfirm.sorted().map(::JsonPrimitive)))
            // 0.7.2.7 起才有:旧文件没有这两项 = 老用户,照旧没记录的 App 是授权访问
            put("defaultDeny", next.defaultDeny)
            put("allowed", JsonArray(next.allowed.sorted().map(::JsonPrimitive)))
            putJsonObject("classifications") {
                next.classifications.toSortedMap().forEach { (pkg, c) ->
                    putJsonObject(pkg) { put("category", c.category.name); put("reason", c.reason); put("manual", c.manual) }
                }
            }
        }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.toString())
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        mutable.value = next
    }

    private fun load(): AppAccessState {
        if (!file.exists()) return AppAccessState()
        return runCatching {
            val o = Json.parseToJsonElement(file.readText()).jsonObject
            require(o["version"]?.jsonPrimitive?.int == 1)
            fun strings(key: String) = o.getValue(key).jsonArray.map { it.jsonPrimitive.content }.toSet()
            val classes = o.getValue("classifications").jsonObject.mapValues { (_, value) ->
                val c = value.jsonObject
                AppClassification(AppCategory.valueOf(c.getValue("category").jsonPrimitive.content),
                    c.getValue("reason").jsonPrimitive.content, c.getValue("manual").jsonPrimitive.boolean)
            }
            val step = o["stepConfirm"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
            val blocked = strings("blocked")
            val defaultDeny = o["defaultDeny"]?.jsonPrimitive?.booleanOrNull ?: false
            val allowed = o["allowed"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
            AppAccessState(blocked, strings("shareAllowed"), classes, stepConfirm = step - blocked, defaultDeny = defaultDeny, allowed = allowed - blocked)
        }.getOrElse { AppAccessState(available = false) }
    }
}
