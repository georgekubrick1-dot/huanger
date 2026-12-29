package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.EvidenceLog
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolExecution
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GetLocationTest {
    private fun call(result: LocationResult): JsonObject = runBlocking {
        toolDispatcher(FakeScreen(), location = { result })
            .execute(Part.ToolCall("l", GET_LOCATION, "{}"), ActionPass()).content
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    @Test fun okReturnsCoordinates() {
        val r = call(LocationResult.Ok(DeviceLocation(31.2, 121.5, 20f, System.currentTimeMillis(), "上海")))
        assertEquals(JsonPrimitive(true), r["ok"])
        assertEquals("上海", r.text("address"))
    }

    @Test fun okAlsoReturnsGcj02ForBizTools() {
        val r = call(LocationResult.Ok(DeviceLocation(30.5928, 114.3055, 20f, System.currentTimeMillis())))
        assertEquals("WGS-84", r.text("coordinateSystem"))
        assertEquals(30.5928, r.getValue("latitude").jsonPrimitive.double, 0.0)
        val g = r.getValue("gcj02").jsonObject
        // 后端 wgsToGcj 给 (30.590390564305725, 114.31094488843175),保留 6 位小数
        assertEquals(30.590391, g.getValue("latitude").jsonPrimitive.double, 0.0)
        assertEquals(114.310945, g.getValue("longitude").jsonPrimitive.double, 0.0)
    }

    @Test fun gcj02EqualsWgs84OutsideChina() {
        val r = call(LocationResult.Ok(DeviceLocation(51.5, -0.12, null, System.currentTimeMillis())))
        val g = r.getValue("gcj02").jsonObject
        assertEquals(51.5, g.getValue("latitude").jsonPrimitive.double, 0.0)
        assertEquals(-0.12, g.getValue("longitude").jsonPrimitive.double, 0.0)
    }

    @Test fun observationCarriesBothCoordinateSystems() {
        val l = DeviceLocation(30.5928, 114.3055, 20f, System.currentTimeMillis(), "武汉")
        val content = call(LocationResult.Ok(l))
        val obs = GetLocation.observations(JsonObject(emptyMap()), ToolExecution(content), EvidenceLog())
        val text = obs.single().text
        assertTrue(text, text.contains("武汉"))
        assertTrue(text, text.contains("WGS-84 (30.5928, 114.3055)"))
        assertTrue(text, text.contains("GCJ-02 (30.590391, 114.310945)"))
    }

    @Test fun noPermissionAsksUserInsteadOfRetrying() {
        val r = call(LocationResult.NoPermission)
        assertEquals(JsonPrimitive(false), r["ok"])
        assertEquals("no_permission", r.text("error"))
        val m = r.text("message")
        assertTrue(m, m.contains("choose to authorize location"))
        assertTrue(m, m.contains("address manually"))
        assertTrue(m, m.contains("Do not change permissions"))
        assertTrue(m, m.contains("store distance"))
        assertFalse(m, m.contains("then try again"))
    }

    @Test fun blockedPointsToSystemSettings() {
        val r = call(LocationResult.Blocked)
        assertEquals(JsonPrimitive(false), r["ok"])
        assertEquals("permission_blocked", r.text("error"))
        val m = r.text("message")
        assertTrue(m, m.contains("Settings"))
        assertTrue(m, m.contains("address manually"))
        assertTrue(m, m.contains("do not change system permissions"))
    }

    @Test fun unavailableLocationAlwaysOffersManualAddressWithoutNearestClaim() {
        for (state in listOf(LocationResult.Disabled, LocationResult.Unavailable)) {
            val r = call(state)
            assertEquals(JsonPrimitive(false), r["ok"])
            val m = r.text("message")
            assertTrue(m, m.contains("address"))
            assertTrue(m, m.contains("distance"))
            assertTrue(m, m.contains("yourself") || m.contains("never replace"))
        }
    }
}
