package ai.xianhuang.agent.core.cap.phone.pagerule

/** 本机环境:规则、流、开关按它过滤。brand 取 Build.MANUFACTURER 的小写;versionOf 给包名返回已装版本号,没装返回 null。 */
data class RuleContext(val brand: String, val sdk: Int, val versionOf: (String) -> Long?)
