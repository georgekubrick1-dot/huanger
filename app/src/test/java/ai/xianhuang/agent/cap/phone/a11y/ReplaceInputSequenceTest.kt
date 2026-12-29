package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.cap.phone.shell.AsciiTextKeys
import org.junit.Assert.assertEquals
import org.junit.Test

class ReplaceInputSequenceTest {
    @Test fun replacePrefersNodeSelectAllBeforeKeyFallback() {
        val steps = mutableListOf<String>()
        val result = ReplaceInputSequence.prepareAndPaste(
            replace = true,
            trySelectAll = { steps += "node_select_all"; true },
            ctrlSelectAll = { steps += "ctrl_a"; AsciiTextKeys.DISPATCHED },
            deleteKey = { steps += "del"; true },
            paste = { steps += "paste"; AsciiTextKeys.DISPATCHED },
        )
        assertEquals(AsciiTextKeys.DISPATCHED, result)
        assertEquals(listOf("node_select_all", "paste"), steps)
    }

    @Test fun replaceFallsBackToCtrlAAndDelWhenNodeSelectAllUnavailable() {
        val steps = mutableListOf<String>()
        val result = ReplaceInputSequence.prepareAndPaste(
            replace = true,
            trySelectAll = { steps += "node_select_all"; false },
            ctrlSelectAll = { steps += "ctrl_a"; AsciiTextKeys.DISPATCHED },
            deleteKey = { steps += "del"; true },
            paste = { steps += "paste"; AsciiTextKeys.DISPATCHED },
        )
        assertEquals(AsciiTextKeys.DISPATCHED, result)
        assertEquals(listOf("node_select_all", "ctrl_a", "del", "paste"), steps)
    }

    @Test fun appendSkipsSelectAllAndDelete() {
        val steps = mutableListOf<String>()
        val result = ReplaceInputSequence.prepareAndPaste(
            replace = false,
            trySelectAll = { steps += "node_select_all"; true },
            ctrlSelectAll = { steps += "ctrl_a"; AsciiTextKeys.DISPATCHED },
            deleteKey = { steps += "del"; true },
            paste = { steps += "paste"; AsciiTextKeys.DISPATCHED },
        )
        assertEquals(AsciiTextKeys.DISPATCHED, result)
        assertEquals(listOf("paste"), steps)
    }

    @Test fun stopsBeforeDeleteOrPasteWhenCtrlSelectAllIsNotDeliveredOrUnconfirmed() {
        for (outcome in listOf(AsciiTextKeys.NOT_SENT, AsciiTextKeys.UNCONFIRMED)) {
            val steps = mutableListOf<String>()
            val result = ReplaceInputSequence.prepareAndPaste(
                replace = true,
                trySelectAll = { steps += "node_select_all"; false },
                ctrlSelectAll = { steps += "ctrl_a"; outcome },
                deleteKey = { steps += "del"; true },
                paste = { steps += "paste"; AsciiTextKeys.DISPATCHED },
            )
            assertEquals(outcome, result)
            assertEquals(listOf("node_select_all", "ctrl_a"), steps)
        }
    }

    @Test fun stopsBeforePasteWhenDeleteFailsAfterCtrlSelectAll() {
        val steps = mutableListOf<String>()
        val result = ReplaceInputSequence.prepareAndPaste(
            replace = true,
            trySelectAll = { steps += "node_select_all"; false },
            ctrlSelectAll = { steps += "ctrl_a"; AsciiTextKeys.DISPATCHED },
            deleteKey = { steps += "del"; false },
            paste = { steps += "paste"; AsciiTextKeys.DISPATCHED },
        )
        assertEquals(AsciiTextKeys.UNCONFIRMED, result)
        assertEquals(listOf("node_select_all", "ctrl_a", "del"), steps)
    }

    @Test fun selectAllAndDeleteUsesNodeSelectionOrCtrlAFallback() {
        val byNode = mutableListOf<String>()
        assertEquals(
            AsciiTextKeys.DISPATCHED,
            ReplaceInputSequence.selectAllAndDelete(
                trySelectAll = { byNode += "node_select_all"; true },
                ctrlSelectAll = { byNode += "ctrl_a"; AsciiTextKeys.DISPATCHED },
                deleteKey = { byNode += "del"; true },
            ),
        )
        assertEquals(listOf("node_select_all", "del"), byNode)

        val byKeys = mutableListOf<String>()
        assertEquals(
            AsciiTextKeys.DISPATCHED,
            ReplaceInputSequence.selectAllAndDelete(
                trySelectAll = { byKeys += "node_select_all"; false },
                ctrlSelectAll = { byKeys += "ctrl_a"; AsciiTextKeys.DISPATCHED },
                deleteKey = { byKeys += "del"; true },
            ),
        )
        assertEquals(listOf("node_select_all", "ctrl_a", "del"), byKeys)
    }
}
