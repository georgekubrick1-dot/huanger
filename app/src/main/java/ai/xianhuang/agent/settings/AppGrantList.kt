package ai.xianhuang.agent.settings

import android.content.pm.PackageInfo
import android.content.pm.PackageManager

/**
 * 安全中心 › 应用权限 › 应用授权列表(0.7.2.2):按 App 列出三类权限类别(键同 PermissionDialogs.Kind.key):
 * - [Row.granted] 已授权:系统里这个 App 此刻真实的运行时授权(PackageManager 读,包括用户自己给的);
 * - [Row.byHuanger] 晃儿授权的:晃儿在系统授权框上替它点过允许的(取 [AskFirstStore.systemGrants] 记录);
 * - [Row.smart] 以后允许智能授权的:总开关开着时晃儿以后可以替它自动授予的([AskFirstStore.smartFor])。
 * 只列至少有一类不为空的 App。拼装是纯函数([build]),读系统在 [read]。
 */
object AppGrantList {
    data class App(val packageName: String, val label: String, val granted: Set<String>)

    /** 晃儿点过的一项:哪一档、凭什么点的、什么时候。 */
    data class HuangerGrant(val permission: String, val scope: ai.xianhuang.agent.core.action.AskFirst.GrantScope, val by: String, val at: Long)

    data class Row(
        val packageName: String?,
        val label: String,
        val granted: List<String>,
        val byHuanger: List<HuangerGrant>,
        val smart: List<String>,
    )

    /** Android 运行时权限 → 权限类别。没列的(安装时权限、特殊权限)不算。 */
    val PERMISSION_KINDS: Map<String, String> = buildMap {
        fun add(kind: String, vararg names: String) { for (n in names) put("android.permission.$n", kind) }
        add("location", "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION")
        add("camera", "CAMERA")
        add("microphone", "RECORD_AUDIO")
        add("contacts", "READ_CONTACTS", "WRITE_CONTACTS", "GET_ACCOUNTS")
        add("photos", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE", "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "READ_MEDIA_AUDIO",
            "READ_MEDIA_VISUAL_USER_SELECTED")
        add("notifications", "POST_NOTIFICATIONS")
        add("phone", "CALL_PHONE", "READ_PHONE_STATE", "READ_CALL_LOG", "WRITE_CALL_LOG", "READ_PHONE_NUMBERS", "ANSWER_PHONE_CALLS")
        add("sms", "SEND_SMS", "READ_SMS", "RECEIVE_SMS")
        add("calendar", "READ_CALENDAR", "WRITE_CALENDAR")
        add("nearby", "BLUETOOTH_SCAN", "BLUETOOTH_CONNECT", "BLUETOOTH_ADVERTISE", "NEARBY_WIFI_DEVICES")
    }

    /** 类别的固定顺序(界面上按这个排)。 */
    val ORDER = listOf("location", "camera", "microphone", "photos", "contacts", "notifications", "phone", "sms", "calendar", "nearby")

    private fun sorted(kinds: Collection<String>): List<String> =
        kinds.distinct().sortedWith(compareBy<String> { ORDER.indexOf(it).let { i -> if (i < 0) ORDER.size else i } }.thenBy { it })

    /** 一个包请求了且系统已授予的运行时权限类别。 */
    fun grantedKinds(requested: Array<String>?, flags: IntArray?): Set<String> {
        if (requested == null || flags == null) return emptySet()
        return requested.indices.filter { i -> i < flags.size && flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0 }
            .mapNotNull { PERMISSION_KINDS[requested[it]] }.toSet()
    }

    /**
     * 拼成列表:[apps] 本机可启动的 App(含系统授权),[records] 晃儿点过的记录(app 是授权框里读出的名字,也可能是包名),
     * [smartFor] 某个 App 以后可以智能授予的类别。晃儿点过、但对不上本机 App 的记录单列一行(按读出的名字)。
     */
    fun build(apps: List<App>, records: List<AskFirstStore.SystemGrant>, smartFor: (String?) -> Set<String>): List<Row> {
        val byApp = records.groupBy { it.app.trim() }
        val used = mutableSetOf<String>()
        val rows = apps.map { a ->
            val mine = (byApp[a.label].orEmpty() + byApp[a.packageName].orEmpty())
            used += a.label; used += a.packageName
            Row(a.packageName, a.label, sorted(a.granted), huanger(mine), sorted(smartFor(a.label) + smartFor(a.packageName)))
        }
        val orphans = byApp.filterKeys { it !in used }.map { (name, list) -> Row(null, name, emptyList(), huanger(list), sorted(smartFor(name.ifBlank { null }))) }
        return (rows + orphans).filter { it.granted.isNotEmpty() || it.byHuanger.isNotEmpty() || it.smart.isNotEmpty() }
            // 晃儿动过的在前,再按名字
            .sortedWith(compareBy<Row> { it.byHuanger.isEmpty() }.thenBy { it.smart.isEmpty() }.thenBy { it.label })
    }

    private fun huanger(list: List<AskFirstStore.SystemGrant>): List<HuangerGrant> =
        list.sortedByDescending { it.at }.distinctBy { it.permission }.map { HuangerGrant(it.permission, it.scope, it.by, it.at) }

    /** 读本机可启动的 App 和它们此刻的系统授权(IO 线程调)。读不到某个包就当它什么都没授权。 */
    fun read(pm: PackageManager, ownPackage: String): List<App> =
        ai.xianhuang.agent.cap.phone.a11y.launchableApps(pm, ownPackage).map { (pkg, label) ->
            val info = runCatching { pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS) }.getOrNull()
            App(pkg, label, grantedKinds(info?.requestedPermissions, info?.requestedPermissionsFlags))
        }
}
