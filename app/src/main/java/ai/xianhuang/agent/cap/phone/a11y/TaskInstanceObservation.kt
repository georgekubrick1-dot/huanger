package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.uistate.AppInstance
import ai.xianhuang.agent.core.uistate.ThirdPartyLocation

/** Reads are not atomic. Both identity axes are always queried against one captured task id. */
internal fun observeTaskInstance(
    top: () -> Int,
    packageOf: (Int) -> String?,
    userOf: (Int) -> Int,
): AppInstance? {
    val task = top()
    if (task < 0) return null
    val pkg = packageOf(task) ?: return null
    val user = userOf(task)
    if (!ThirdPartyLocation.validTarget(pkg, user) || packageOf(task) != pkg ||
        userOf(task) != user || top() != task) return null
    return AppInstance(pkg, user)
}
