package ai.xianhuang.agent.cap.sandbox

import ai.xianhuang.agent.core.workspace.NioFdSys
import ai.xianhuang.agent.core.workspace.WorkspaceFileGate

/** JVM 测试里的关口(按路径的近似;手机上是 AndroidFdSys.gate)。 */
internal val JVM_GATE = WorkspaceFileGate(NioFdSys)
