package ai.xianhuang.agent.core.uistate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class GestureDispatchTest {
    @Test fun nodeActionMayHaveSideEffectBeforeReturningFalseAndMustNotBeResent() = runTest {
        var actions = 0
        var remoteEffects = 0
        var coordinates = 0
        val ok = dispatchNodeClickOnce(
            action = { actions++; remoteEffects++; false },
            coordinate = { coordinates++; remoteEffects++; true },
        )
        assertFalse(ok)
        assertEquals(1, actions)
        assertEquals(1, remoteEffects)
        assertEquals(0, coordinates)
    }

    @Test fun absentNodeActionCanUseOneCoordinateDispatch() = runTest {
        var coordinates = 0
        assertTrue(dispatchNodeClickOnce(null) { coordinates++; true })
        assertEquals(1, coordinates)
    }

    @Test fun onlyProvenNotDispatchedUsesExactlyOneFallback() = runTest {
        for (outcome in GestureDispatch.entries) {
            var native = 0
            var fallback = 0
            val ok = dispatchGestureOnce({ native++; outcome }, { fallback++; true })
            assertEquals(1, native)
            assertEquals(if (outcome == GestureDispatch.NotDispatched) 1 else 0, fallback)
            assertEquals(outcome == GestureDispatch.Completed || outcome == GestureDispatch.NotDispatched, ok)
        }
    }
    @Test fun nativeCancellationDoesNotInjectFallback() = runTest {
        var fallback = 0
        try {
            dispatchGestureOnce({ throw CancellationException("cancelled after native entry") }, { fallback++; true })
            fail("cancellation must propagate")
        } catch (_: CancellationException) { }
        assertEquals(0, fallback)
    }
}
