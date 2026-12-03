package ai.xianhuang.agent.core.agent

/** 服务端下发的提速开关默认值(已按本机品牌和版本取好):键是 SpeedFlags 的开关名;没下发返回空表。 */
fun interface SpeedOverrides { fun current(): Map<String, Boolean> }
