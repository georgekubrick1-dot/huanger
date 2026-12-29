package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 0.7.3.8 β(0.7.3.7 J §6-1):App 被挪到主屏后,模型下一次动屏幕之前一直在读晃儿那块黑屏。宿主要了 gatesReads 时,
 * 读当前屏的步骤也过关卡,并装上 [ReadingStep](宿主的关卡据此只在被挪走时让它等);没要的宿主照旧只有动屏幕的步骤过关卡。
 */
class ReadingStepGateTest {
    private suspend fun run(gatesReads: Boolean, vararg tools: String): List<String> {
        val seen = mutableListOf<String>()
        val d = toolDispatcher(FakeScreen())
        val ex = ActionExecutor(d, OperationGuards(), ConfirmationGate(), { seen += if (ReadingStep.on()) "read" else "write" },
            ActionRecorder(RunSink.NONE), gatesReads = gatesReads)
        tools.forEachIndexed { i, t -> ex.run(Part.ToolCall("c$i", t, if (t == "phone_tap") """{"x":100,"y":100}""" else "{}"), Origin.Model(i + 1)) }
        return seen
    }

    @Test fun readsPassTheGateMarkedAsReadsWhenTheHostAsks() = runTest {
        assertEquals(listOf("read", "read", "write"), run(true, "phone_observe", "phone_list_elements", "phone_tap"))
    }

    @Test fun withoutTheHostAskingOnlyWritesPassTheGate() = runTest {
        assertEquals(listOf("write"), run(false, "phone_observe", "phone_list_elements", "phone_tap"))
    }
}
