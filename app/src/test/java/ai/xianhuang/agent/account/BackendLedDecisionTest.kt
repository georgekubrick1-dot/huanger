package ai.xianhuang.agent.account

import ai.xianhuang.agent.core.decision.Decider
import ai.xianhuang.agent.core.decision.DecisionMode
import ai.xianhuang.agent.core.decision.DecisionPolicy
import ai.xianhuang.agent.core.decision.DecisionQuestion
import ai.xianhuang.agent.core.decision.DecisionStatus
import ai.xianhuang.agent.core.decision.FakeDecisionModel
import ai.xianhuang.agent.core.decision.HttpDecisionModel
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.settings.FeatureFlagsCapsuleTest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 正式包没手动设过开发者选项时,每个场景的档跟着后端(0.7.3.5):后端给这个场景明确下发了档才用,
 * 拿不准就是关、不发决策请求。定档照任务运行的走法:`FeatureFlags.decisionCap` → [DecisionAccess.policyFor]。
 */
class BackendLedDecisionTest {
    private val roles = DecisionPolicy.KNOWN_ROLES
    private val off = DecisionMode.Off
    private val shadow = DecisionMode.Shadow
    private val on = DecisionMode.On

    /** 正式包(其余的包)、没手动设过开发者选项时的上限。 */
    private val prod = DecisionCap(on, followsBackend = true)

    private fun status(body: String): DecisionStatus = HttpDecisionModel.parseStatus(body)!!

    /** 后端下发的样子:[modes] 里的场景各是什么档(没列的不下发),整体档 [mode]。 */
    private fun listed(modes: Map<String, String>, enabled: Boolean = true, mode: String = "off"): DecisionStatus =
        status("""{"enabled":$enabled,"model":"m","mode":"$mode","roles":{${modes.entries.joinToString(",") { "\"${it.key}\":\"${it.value}\"" }}}}""")

    private fun all(mode: String, except: String? = null): Map<String, String> = (roles - setOfNotNull(except)).associateWith { mode }

    /** 0.7.3.6 删掉的场景:后端名单照旧列着,App 不认。 */
    private val removed = listOf("intent_gate", "playway_match", "lushu_pick", "message_react", "soft_replay")

    /** 2026-12 正式服下发的样子:三个场景启用、三个影子,名单里还没有 message_react。 */
    private val prodToday = listed(mapOf(
        "intent_gate" to "on", "topic_shift" to "on", "message_route" to "on",
        "playway_match" to "shadow", "lushu_pick" to "shadow", "soft_replay" to "shadow",
    ))

    private fun policy(status: DecisionStatus?, signedIn: Boolean = true, ownModels: Boolean = false, cap: DecisionCap = prod): DecisionPolicy =
        DecisionAccess.policyFor(cap, signedIn, ownModels, status)

    /** 后端给 [role] 下发 [wire] 时正式包实际的档。 */
    private fun expected(@Suppress("UNUSED_PARAMETER") role: String, wire: String): DecisionMode =
        DecisionMode.parse(wire)!!

    /** 整体拿不准的情况(名字 → 算出的策略):每个场景都该是关。后端明明给每个场景都下发了启用的,也不用。 */
    private fun unsure(): Map<String, DecisionPolicy> = mapOf(
        "状态还没取到(刚装好、断网、老后端没有这个接口)" to policy(null),
        "老后端没下发 roles" to policy(status("""{"enabled":true,"model":"m"}""")),
        "老后端没下发 roles,只有整体档" to policy(status("""{"enabled":true,"model":"m","mode":"on"}""")),
        "roles 是空的,整体档是启用也不顶替" to policy(listed(emptyMap(), mode = "on")),
        "后端 enabled 为 false" to policy(listed(all("on"), enabled = false)),
        "没登录" to policy(listed(all("on")), signedIn = false),
        "用自己的模型" to policy(listed(all("on")), ownModels = true),
        "没登录又用自己的模型" to policy(listed(all("shadow")), signedIn = false, ownModels = true),
        "不在灰度比例里(所有场景下发 off)" to policy(listed(all("off"))),
        "每个场景的档都认不出" to policy(listed(all("full"))),
    )

    @Test fun prodDefaultFollowsTheBackend() {
        assertEquals(prod, FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs(), decisionDefault = prod).decisionCap())
    }

    @Test fun eachRoleUsesTheModeTheBackendNamesForIt() {
        for (role in roles) for ((wire, mode) in listOf("off" to off, "shadow" to shadow, "on" to on)) {
            // 其余场景配成别的档、整体档也配成别的,都不影响这个场景
            val rest = if (mode == on) "off" else "on"
            val p = policy(listed(all(rest, except = role) + (role to wire), mode = rest))
            assertEquals("$role $wire", expected(role, wire), p.modeFor(role))
            assertEquals("$role $wire", mode, p.modeFor(role))
            for (other in roles - role) assertEquals("$role $wire: $other", expected(other, rest), p.modeFor(other))
        }
    }

    @Test fun backendConfigMapsOneToOne() {
        // 正式服现在的配置原样生效:所以发版前后端要先把这 6 个场景设成关
        val today = policy(prodToday)
        for (role in listOf("topic_shift", "message_route")) assertEquals(role, on, today.modeFor(role))
        // 0.7.3.6 删掉的场景(含 soft_replay):后端名单照旧列着(老 App 还在用),这里一律关
        for (role in removed) assertEquals(role, off, today.modeFor(role))
        // 后端只给删掉的场景下发启用(比如 0.7.3.5 计划里的「只开表情」):没有场景要问,不建客户端
        for (role in removed) assertEquals(role, DecisionPolicy.OFF, policy(listed(all("off") + (role to "on"), mode = "on")))
    }

    @Test fun offUntilTheStatusIsFetched() {
        val p = policy(null)
        assertEquals(DecisionPolicy.OFF, p)
        for (role in roles) assertEquals(role, off, p.modeFor(role))
    }

    @Test fun offForARoleTheBackendDoesNotList() {
        for (role in roles) {
            // 别的场景都启用、整体档也是启用,没列出的这个场景仍是关
            val p = policy(listed(all("on", except = role), mode = "on"))
            assertEquals(role, off, p.modeFor(role))
            for (other in roles - role) assertEquals("$role: $other", expected(other, "on"), p.modeFor(other))
        }
        assertEquals(DecisionPolicy.OFF, policy(status("""{"enabled":true,"model":"m","mode":"on"}""")))
        assertEquals(DecisionPolicy.OFF, policy(listed(emptyMap(), mode = "on")))
    }

    @Test fun offWhenTheBackendSaysDisabled() {
        assertEquals(DecisionPolicy.OFF, policy(listed(all("on"), enabled = false)))
        assertEquals(DecisionPolicy.OFF, policy(listed(all("shadow"), enabled = false, mode = "on")))
    }

    @Test fun offWhenSignedOut() {
        assertEquals(DecisionPolicy.OFF, policy(listed(all("on")), signedIn = false))
        assertEquals(DecisionPolicy.OFF, policy(listed(all("shadow")), signedIn = false))
    }

    @Test fun offOnOwnModels() {
        assertEquals(DecisionPolicy.OFF, policy(listed(all("on")), ownModels = true))
        assertEquals(DecisionPolicy.OFF, policy(listed(all("shadow")), ownModels = true))
    }

    @Test fun offOutsideTheRollout() {
        // 桶外的账号:后端把名单里的场景全部下发成 off
        val p = policy(listed(all("off")))
        assertEquals(DecisionPolicy.OFF, p)
        for (role in roles) assertEquals(role, off, p.modeFor(role))
    }

    @Test fun unrecognisedModesAndUnknownRolesAreOff() {
        for (role in roles) assertEquals(role, off, policy(listed(all("on", except = role) + (role to "full"))).modeFor(role))
        // App 不认识的场景:后端下发了启用也不用
        assertEquals(off, policy(listed(all("on") + ("not_a_role" to "on"))).modeFor("not_a_role"))
    }

    @Test fun everyUnsureCaseIsOffForEveryRoleAndBuildsNoClient() {
        for ((case, p) in unsure()) {
            // 整份策略就是 OFF、consults 为假:DecisionAccess.forRun 不给客户端
            assertEquals(case, DecisionPolicy.OFF, p)
            assertFalse(case, p.consults)
            for (role in roles) assertEquals("$case: $role", off, p.modeFor(role))
        }
    }

    @Test fun unitTestBuildIsNotAnEvalBuild() {
        assertFalse(ai.xianhuang.agent.BuildConfig.EVAL_BUILD)
    }

    // ---- 拿不准时一次决策请求都不发 ----

    private val events = CopyOnWriteArrayList<RunEvent>()
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private fun decisions() = events.filterIsInstance<RunEvent.Decision>()
    private val question = mapOf("q" to DecisionQuestion.Noul("q"))

    @Test fun unsureNeverAsksTheDecisionModelForAnyRole() = runBlocking {
        val fake = FakeDecisionModel(fallback = { _, _ -> FakeDecisionModel.noul(0.99) })
        for ((case, p) in unsure()) for (role in roles) {
            val decider = Decider(fake, p, sink)
            assertFalse("$case: $role", decider.activeFor(role))
            assertNull("$case: $role", decider.ask(role, JsonObject(emptyMap()), question))
        }
        // 没列出的那个场景不问,列出的照问
        for (role in roles) {
            val decider = Decider(fake, policy(listed(all("on", except = role))), sink)
            assertNull(role, decider.ask(role, JsonObject(emptyMap()), question))
            assertEquals(role, 0, fake.calls.size)
        }
        assertTrue(decisions().isEmpty())
        val asked = Decider(fake, policy(listed(all("on"))), sink).ask("topic_shift", JsonObject(emptyMap()), question)
        assertTrue(asked != null && fake.calls.single().role == "topic_shift")
    }

    // ---- 人选的档、Dev 包默认:和以前一样,不跟后端那套「拿不准就是关」 ----

    @Test fun devDefaultAndManualChoicesKeepTheOldRules() {
        val dev = DecisionCap(shadow)
        // 状态没取到:按「可能开着」,每个场景都用上限
        for (role in roles) assertEquals(role, shadow, policy(null, cap = dev).modeFor(role))
        for (role in roles) assertEquals(role, on, policy(null, cap = DecisionCap(on)).modeFor(role))
        // 老后端没下发 roles:每个场景都用上限
        for (role in roles) assertEquals(role, shadow, policy(status("""{"enabled":true,"model":"m"}"""), cap = dev).modeFor(role))
        // 下发了 roles:取较低的一档;没列的场景用整体档
        val p = policy(prodToday, cap = dev)
        for (role in roles) assertEquals(role, shadow, p.modeFor(role))
        assertEquals(off, p.modeFor("message_react"))
        assertEquals(shadow, policy(listed(mapOf("message_route" to "on"), mode = "on"), cap = dev).modeFor("topic_shift"))
        assertEquals(on, policy(prodToday, cap = DecisionCap(on)).modeFor("topic_shift"))
        // 手动选了关、没登录、用自己的模型、后端关着:关
        assertEquals(DecisionPolicy.OFF, policy(listed(all("on")), cap = DecisionCap(off)))
        assertEquals(DecisionPolicy.OFF, policy(listed(all("on")), signedIn = false, cap = dev))
        assertEquals(DecisionPolicy.OFF, policy(listed(all("on")), ownModels = true, cap = dev))
        assertEquals(DecisionPolicy.OFF, policy(listed(all("on"), enabled = false), cap = dev))
        // 所有场景都是关时不建客户端
        assertEquals(DecisionPolicy.OFF, policy(listed(all("off")), cap = dev))
    }
}
