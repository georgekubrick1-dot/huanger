package ai.xianhuang.agent.core.uistate

/**
 * 系统运行时权限框(App 调 requestPermissions 后系统弹出的「允许 / 使用时允许 / 仅本次 / 不允许」那一页)。
 *
 * 0.6.14 OPPO S7(run 20261113-001134-a0stej):百度地图在副屏上弹出 com.android.permissioncontroller/GrantPermissionsActivity,
 * 晃儿点「使用时允许」5 次都停在投递前的目标核对(dispatch_target_changed)。投递边界据此认出它,把它当成本任务的合法目标
 * (见 app 的 DispatchWindow);接管卡片据此按权限的种类写标题,不再写「风控验证」。
 *
 * 只认包名和页面类名都对得上的:包是各家的权限控制器(AOSP/谷歌的 permissioncontroller、老版本的 packageinstaller、
 * 小米 lbe、OPPO/一加 securitypermission、vivo permissionmanager、华为/荣耀的权限控制器),页面是授权请求页
 * (GrantPermissionsActivity 一类)。同一个包里的权限管理设置页(列表、开关)不算:那是设置,不是 App 发起的授权请求。
 * 调用方还要另外确认包是系统自带的(第三方包起这样的名字不算)。
 */
object PermissionDialogs {
    /** 已知的权限框所在的包;另外凡是以 `.permissioncontroller` 结尾的系统包都算(各家自己的权限控制器模块)。 */
    val PACKAGES = setOf(
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.lbe.security.miui", "com.miui.securitycenter",
        "com.coloros.securitypermission", "com.oplus.securitypermission", "com.coloros.safecenter", "com.oplus.safecenter",
        "com.vivo.permissionmanager", "com.iqoo.secure",
        "com.huawei.permissioncontroller", "com.hihonor.permissioncontroller", "com.huawei.systemmanager", "com.hihonor.systemmanager",
        "com.samsung.android.permissioncontroller",
    )

    /** 授权请求页的类名(取最后一段):AOSP 的 GrantPermissionsActivity,各家改名的 …PermissionRequest… / …GrantPermission…。 */
    private val GRANT_ACTIVITY = Regex("(?i)(GrantPermissions?Activity|PermissionRequest\\w*Activity|RequestPermissions?Activity|PermissionDialog\\w*Activity|GrantPermission\\w*)$")

    fun isDialogPackage(packageName: String?): Boolean =
        packageName != null && (packageName in PACKAGES || packageName.endsWith(".permissioncontroller"))

    fun isGrantActivity(className: String?): Boolean =
        className != null && GRANT_ACTIVITY.containsMatchIn(className.substringAfterLast('.').substringAfterLast('$'))

    /** 包和最上面一页都是权限框;[isSystem] 问包是不是系统自带的。 */
    fun isRuntimePermissionDialog(packageName: String?, className: String?, isSystem: (String) -> Boolean): Boolean =
        isDialogPackage(packageName) && isGrantActivity(className) && isSystem(packageName!!)

    /** 权限的种类,给接管卡片写标题用;值也是界面文字的键尾(takeover_permission_<kind>)。 */
    enum class Kind(val key: String, val words: List<String>) {
        Location("location", listOf("位置", "定位", "location", "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION")),
        Camera("camera", listOf("相机", "摄像头", "拍照", "拍摄照片", "camera")),
        Microphone("microphone", listOf("麦克风", "录音", "录制音频", "microphone", "RECORD_AUDIO")),
        Contacts("contacts", listOf("通讯录", "联系人", "contacts")),
        Photos("photos", listOf("照片", "视频", "媒体", "音乐和音频", "文件", "存储", "相册", "photos", "media", "storage", "files")),
        Notifications("notifications", listOf("通知", "notification")),
        Phone("phone", listOf("拨打电话", "通话记录", "电话", "phone calls", "call logs", "CALL_PHONE", "READ_PHONE_STATE")),
        Sms("sms", listOf("短信", "sms", "text messages")),
        Calendar("calendar", listOf("日历", "calendar")),
        Nearby("nearby", listOf("附近的设备", "附近设备", "蓝牙", "nearby devices", "bluetooth")),
    }

    /**
     * 按 [texts] 的先后(权限框标题在前,模型的话在后)认出是哪一种权限;一条里提到几种时取最先出现的那种。都认不出为 null。
     */
    fun kindOf(texts: List<String?>): Kind? {
        for (t in texts) {
            if (t.isNullOrBlank()) continue
            val hit = Kind.entries.mapNotNull { k ->
                k.words.mapNotNull { w -> t.indexOf(w, ignoreCase = true).takeIf { it >= 0 } }.minOrNull()?.let { k to it }
            }.minByOrNull { it.second }
            if (hit != null) return hit.first
        }
        return null
    }

    /** 此刻读到的这一屏是不是权限框:它的包(读得到的包,或读不出窗口时最上面任务的包)是权限框的包。 */
    fun dialogPackageOf(s: ScreenSnapshot?): String? =
        (s?.packageName ?: s?.unreadableApp)?.takeIf(::isDialogPackage)

    /** 接管时要写的权限种类:前台是权限框时,按窗口标题、屏上的字、模型的话认;不是权限框为 null,认不出种类为 [ANY]。 */
    fun takeoverKind(s: ScreenSnapshot?, message: String?): String? {
        dialogPackageOf(s) ?: return null
        val texts = s!!.windows.map { it.title } + s.elements.map { it.name } + listOf(message)
        return kindOf(texts)?.key ?: ANY
    }

    /** 是权限框但认不出是哪种权限。 */
    const val ANY = "any"
}
