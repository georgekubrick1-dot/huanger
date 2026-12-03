package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.action.DispatchStopped

/** Transport negotiation is separate from execution: an uncertain execution is never retried. */
internal fun negotiateCheckedInput(probe: () -> Int?, execute: () -> Pair<Boolean, Pair<Boolean, Int>>?): Int {
    val version = try { probe() } catch (_: Exception) { null }
    if (version != 1) throw DispatchStopped("guarded_input_unsupported")
    val reply = try { execute() } catch (_: Exception) { null }
        ?: throw DispatchStopped("guarded_input_partial_or_unknown")
    val (stopped, result) = reply
    val (attempted, value) = result
    if (stopped) throw DispatchStopped(if (attempted) "guarded_input_partial_or_unknown" else "guarded_input_denied_before_first")
    // 0 = not sent, 1 = dispatched, 2 = uncertain. Only a proven pre-send failure may return 0.
    if (value !in 0..2 || (attempted && value == 0) || (!attempted && value != 0)) {
        throw DispatchStopped("guarded_input_partial_or_unknown")
    }
    return value
}
