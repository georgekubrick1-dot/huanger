package ai.xianhuang.agent.chat

/** 展示身份与执行收件箱使用同一个稳定消息 id，不靠文字或位置匹配。 */
internal fun steerBodyId(messageId: String): String = "steer:$messageId"
