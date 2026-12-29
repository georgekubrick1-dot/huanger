package ai.xianhuang.agent.cap.phone.a11y

/**
 * 打开 App 后认「最上面的任务是不是它的」(0.6.13 OPPO 回归 P2)。
 *
 * 任务最上面那一页可能属于另一个包:ColorOS 设置的「电池」页是 `com.oplus.battery` 的页面,却开在设置自己的任务里;
 * 小米设置里的电量与性能是 `com.miui.securitycenter`,vivo 设置里的电池是 i管家 `com.iqoo.secure`,同样开在设置的任务里。
 * 上次任务留下的这种任务被挪回 Huanger 的屏(接着那一页做)时,只看最上面一页的包名就会误判成「没打开」。
 *
 * 规则:最上面一页就是 [target],或者最上面的任务本身就是 [target] 的(任务的根页面在 [target] 的包里,
 * 即 IHuangerShell.tasksOfPackage 列出了这个任务),都算打开了。只认 Huanger 自己这块屏上最上面的那一个任务,
 * 别的屏上、后面的任务都不算。
 */
internal object OpenedTask {
    /**
     * [topTask]:Huanger 屏上最上面的任务(没有为负);[topPackage]:它最上面一页的包(问不到为 null);
     * [targetTasks]:[target] 的任务 → 所在屏(IHuangerShell.tasksOfPackage 解析后,见 TaskMoves.parse),只在最上面一页不是 [target] 时才需要,
     * 所以传成惰性的。
     */
    fun ownedBy(target: String, topTask: Int, topPackage: String?, targetTasks: () -> Map<Int, Int>): Boolean {
        if (topPackage == target) return true
        if (topTask < 0 || topPackage == null) return false
        return topTask in targetTasks()
    }
}
