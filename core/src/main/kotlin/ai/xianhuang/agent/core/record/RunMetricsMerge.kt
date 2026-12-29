package ai.xianhuang.agent.core.record

/**
 * 几段运行合成一个「运行过程」的小结(0.6.14,一轮和并进它的跟进,见 core.followup.FollowupLink):
 * 次数、token、耗时、步数逐段相加(用时是各段实际在跑的时间之和,不算两段之间等着的那几十分钟);
 * 目标、开始时刻、首次反馈、结局取第一段(用户发起的那一轮),全部结束了才算结束。只有一段时原样返回。
 */
fun RunMetrics.Companion.merged(parts: List<RunMetrics>): RunMetrics? {
    if (parts.size <= 1) return parts.firstOrNull()
    val first = parts.first()
    fun sumOrNull(f: (RunMetrics) -> Long?): Long? = parts.mapNotNull(f).takeIf { it.isNotEmpty() }?.sum()
    return first.copy(
        totalMs = parts.sumOf { it.totalMs },
        ended = parts.all { it.ended },
        modelCalls = parts.sumOf { it.modelCalls },
        lightCalls = parts.sumOf { it.lightCalls },
        callsWithoutUsage = parts.sumOf { it.callsWithoutUsage },
        inputTokens = parts.sumOf { it.inputTokens },
        outputTokens = parts.sumOf { it.outputTokens },
        cachedTokens = parts.sumOf { it.cachedTokens },
        allCalls = sumOrNull { it.allCalls?.toLong() }?.toInt(),
        allInputTokens = sumOrNull { it.allInputTokens },
        allOutputTokens = sumOrNull { it.allOutputTokens },
        modelMs = parts.sumOf { it.modelMs },
        retryWaitMs = parts.sumOf { it.retryWaitMs },
        observeMs = parts.sumOf { it.observeMs },
        actMs = parts.sumOf { it.actMs },
        uiWaitMs = parts.sumOf { it.uiWaitMs },
        observeCalls = parts.sumOf { it.observeCalls },
        actCalls = parts.sumOf { it.actCalls },
        steps = parts.sumOf { it.steps },
        shownSteps = parts.sumOf { it.displaySteps },
    )
}
