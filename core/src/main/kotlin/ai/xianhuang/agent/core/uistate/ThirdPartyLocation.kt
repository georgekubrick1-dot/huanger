package ai.xianhuang.agent.core.uistate

/** Observations are not an atomic location fix and never authorize changing permissions/address. */
enum class LocationTruth { Yes, No, Unknown }
data class AppInstance(val packageName: String, val userId: Int)
data class ThirdPartyLocationState(
    val packageName: String,
    val userId: Int,
    val installed: LocationTruth = LocationTruth.Unknown,
    val fine: LocationTruth = LocationTruth.Unknown,
    val coarse: LocationTruth = LocationTruth.Unknown,
    val systemEnabled: LocationTruth = LocationTruth.Unknown,
) {
    val precision: String get() = when {
        fine == LocationTruth.Yes && coarse == LocationTruth.Yes -> "precise_permission"
        fine == LocationTruth.No && coarse == LocationTruth.Yes -> "approximate_permission"
        fine == LocationTruth.No && coarse == LocationTruth.No -> "permission_denied"
        else -> "unknown"
    }
}

/** Narrow parsers: no guessed check-permission command, no other-user or install-permission grants. */
object ThirdPartyLocation {
    /**
     * Non-atomic package/user permission snapshot. Equal observations do not prove task continuity:
     * same-package/user task replacement and A→B→A transitions are not detected.
     */
    suspend fun observe(screen: ScreenPort, expectedPackage: String, expectedUser: Int? = null): ThirdPartyLocationState? {
        suspend fun instance() = try { screen.observedAppInstance() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { null }
        val target = instance()?.takeIf {
            it.packageName == expectedPackage && validTarget(it.packageName, it.userId) &&
                (expectedUser == null || it.userId == expectedUser)
        } ?: return null
        val state = probe(target.packageName, target.userId, screen::systemCommand)
        return state.takeIf { instance() == target }
    }

    /** Host-observed package/user axes, not a model guess or host app user; no task-continuity/location-fix claim. */
    suspend fun probe(packageName: String, userId: Int,
        command: suspend (String) -> SystemCommandResult?): ThirdPartyLocationState {
        require(validTarget(packageName, userId)) { "invalid package/user target" }
        suspend fun read(cmd: String): SystemCommandResult? = try {
            command(cmd)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) { null }
        val present = installed(read("cmd package list packages --user $userId $packageName"), packageName)
        val permissions = if (present == LocationTruth.Yes)
            permissions(read(PackageDumpQuery.command(packageName, LOCATION_PERMISSIONS)), packageName, userId)
        else LocationTruth.Unknown to LocationTruth.Unknown
        // AOSP R has a location shell but lacks this read-only operation. Discover exact support first.
        val help = complete(read("cmd location help"))
        val supportsRead = help?.lineSequence()?.any {
            Regex("^\\s*is-location-enabled(?:\\s|$).*").matches(it)
        } == true
        val enabled = if (supportsRead)
            systemEnabled(read("cmd location is-location-enabled --user $userId")) else LocationTruth.Unknown
        return ThirdPartyLocationState(packageName, userId, present, permissions.first, permissions.second, enabled)
    }

    /** 整份 dumpsys package 可能远超输出上限(荣耀 X60 GT 上百度地图 21 万字节),只取这两条权限所需的行。 */
    private val LOCATION_PERMISSIONS = listOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION")

    fun validTarget(packageName: String, userId: Int) =
        userId >= 0 && Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+").matches(packageName)

    private fun complete(result: SystemCommandResult?): String? {
        if (result == null || result.exitCode != 0) return null
        val text = result.output
        if (text.isBlank() || text.length >= 30_000 || Regex("(?i)unknown command|unknown option|exception|truncat|timed? out|permission denial").containsMatchIn(text)) return null
        return text
    }

    fun installed(result: SystemCommandResult?, packageName: String): LocationTruth =
        if (complete(result)?.lineSequence()?.map(String::trim)?.any { it == "package:$packageName" } == true)
            LocationTruth.Yes else LocationTruth.Unknown

    fun systemEnabled(result: SystemCommandResult?): LocationTruth = when (complete(result)?.trim()) {
        "true" -> LocationTruth.Yes
        "false" -> LocationTruth.No
        else -> LocationTruth.Unknown
    }

    fun permissions(result: SystemCommandResult?, packageName: String, userId: Int): Pair<LocationTruth, LocationTruth> {
        val unknown = LocationTruth.Unknown to LocationTruth.Unknown
        if (!validTarget(packageName, userId)) return unknown
        val text = complete(result) ?: return unknown
        val lines = text.lines()
        // Exactly one package section; shared-UID attribution is deliberately unsupported.
        val packages = lines.withIndex().filter { Regex("^\\s*Package \\[${Regex.escape(packageName)}\\] \\(.*\\):\\s*$").matches(it.value) }
        if (packages.size != 1 || Regex("(?i)sharedUser(Id)?=").containsMatchIn(text)) return unknown
        val start = packages.single().index + 1
        val end = (start until lines.size).firstOrNull { PackageDumpQuery.endsPackageSection(lines[it]) } ?: lines.size
        val section = lines.subList(start, end)
        val users = section.withIndex().filter { Regex("^\\s*User $userId:.*").matches(it.value) }
        if (users.size != 1 || !Regex("\\binstalled=true\\b").containsMatchIn(users.single().value)) return unknown
        val userStart = users.single().index + 1
        val userEnd = (userStart until section.size).firstOrNull { Regex("^\\s*User \\d+:").containsMatchIn(section[it]) } ?: section.size
        val userLines = section.subList(userStart, userEnd)
        val runtime = userLines.indexOfFirst { it.trim() == "runtime permissions:" }
        if (runtime < 0) return unknown
        val indent = userLines[runtime].takeWhile(Char::isWhitespace).length
        val grants = userLines.drop(runtime + 1).takeWhile { it.isBlank() || it.takeWhile(Char::isWhitespace).length > indent }
        fun permission(name: String): LocationTruth {
            val hits = grants.mapNotNull { Regex("^\\s*android\\.permission\\.$name: granted=(true|false),.*$").matchEntire(it)?.groupValues?.get(1) }
            return when (hits.singleOrNull()) { "true" -> LocationTruth.Yes; "false" -> LocationTruth.No; else -> LocationTruth.Unknown }
        }
        return permission("ACCESS_FINE_LOCATION") to permission("ACCESS_COARSE_LOCATION")
    }
}
