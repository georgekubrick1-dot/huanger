package ai.xianhuang.agent.core.cap.biz

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.run.*
import ai.xianhuang.agent.core.tool.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class BizConfirmationBoundaryTest {
    private fun item(): BizToolItem = BizToolItem("biz_route_decide",group="biz_route",kind="mutation",risk="outward",needLogin=true,confirm=true,
        parameters=Json.parseToJsonElement(checkNotNull(javaClass.getResourceAsStream("/contracts/biz_route_decide-v1.json")).bufferedReader().use { it.readText() }).jsonObject)

    @Test fun confirmationKeepsOperationAndStopsIdentityManifestSteerAndBadIdChanges() = runBlocking {
        for (mode in listOf("normal","account_during_invoke","account_during_prompt","manifest_during_invoke","manifest_during_prompt","steer","cancel","id_number","id_empty","id_null",
            "logout_during_invoke","logout_during_prompt","write_revoked","schema_during_prompt","no_answer","job_cancelled")) {
            var account = "A"
            var signedIn = true
            var writeVerified = true
            val original = item()
            var manifest = BizManifest(18,listOf(original))
            val pending = MutableStateFlow(false)
            var confirms = 0
            var prompts = 0
            var invokes = 0
            var seenReason: JsonElement? = null
            val port = object : BizToolPort {
                override fun verifiedNonPayment(item: BizToolItem,args: JsonObject) = writeVerified && RouteNonPaymentContract.accepts("https://api.example.com",item,args)
                override suspend fun invoke(name: String,args: JsonObject,meta: BizCallMeta): BizToolResult {
                    invokes++
                    seenReason=args["reason"]
                    if(mode=="account_during_invoke") account="B"
                    if(mode=="logout_during_invoke") signedIn=false
                    if(mode=="manifest_during_invoke") manifest=manifest.copy(manifestVersion=19)
                    val id: JsonElement = when(mode) { "id_number" -> JsonPrimitive(12); "id_empty" -> JsonPrimitive(""); "id_null" -> JsonNull; else -> JsonPrimitive("c1") }
                    return BizToolResult.Ok(buildJsonObject { put("needConfirm",true);put("confirmationId",id);put("summary","免费报名管理") },18)
                }
                override suspend fun batch(calls: List<Pair<String,JsonObject>>,meta: BizCallMeta) = emptyList<BizToolResult>()
                override suspend fun confirm(confirmationId: String,meta: BizCallMeta): BizToolResult {
                    confirms++; assertEquals("c1",confirmationId)
                    return BizToolResult.Ok(buildJsonObject { put("done",true) },18)
                }
            }
            val tools=BizTools(port,{manifest},{signedIn},identity={account})
            val d=toolDispatcher(FakeScreen(),runSpec=RunSpec(RunId("r"),"goal","conv"),bizTools=tools)
            d.ctx[USER_PROMPT]=UserPrompt { _,_ ->
                prompts++
                if(mode=="account_during_prompt") account="B"
                if(mode=="logout_during_prompt") signedIn=false
                if(mode=="write_revoked") writeVerified=false
                if(mode=="manifest_during_prompt") manifest=manifest.copy(manifestVersion=19)
                if(mode=="schema_during_prompt") manifest=manifest.copy(tools=listOf(original.copy(parameters=JsonObject(original.parameters + ("additionalProperties" to JsonPrimitive(true))))))
                if(mode=="steer") pending.value=true
                if(mode=="job_cancelled") kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!.cancel()
                when(mode) {
                    "no_answer" -> null
                    "cancel" -> RemoteBizTool.CANCEL
                    else -> RemoteBizTool.CONFIRM
                }
            }
            kotlinx.coroutines.coroutineScope {
                val child = launch(SteerSignal(pending)) {
                    d.execute(Part.ToolCall("c","biz_route_decide","""{"applicationId":"a1","decision":"reject","reason":"行程不合适"}"""),ActionPass())
                }
                child.join()
                assertEquals(mode,mode=="job_cancelled",child.isCancelled)
            }
            assertEquals(mode,1,invokes)
            assertEquals(mode,JsonPrimitive("行程不合适"),seenReason)
            assertEquals(mode,if(mode=="normal") 1 else 0,confirms)
            assertEquals(mode,if(mode.endsWith("during_invoke") || mode.startsWith("id_")) 0 else 1,prompts)
        }
    }
}
